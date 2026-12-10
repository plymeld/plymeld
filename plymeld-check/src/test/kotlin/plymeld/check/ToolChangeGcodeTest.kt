package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

import plymeld.model.withObjectSetups

/**
 * Multi-color step 5 end to end: the two-color Benchy on a machine of the bundled `flashforge-c5` model with two tools
 * (a filament each, idle 100 C below print: test values; the model's bundled heater placeholders, the default hold) written
 * as g-code, and the tool-change sequence read back from the TEXT: each park kept hot or set lower, never past the idle
 * temperature, a tool set lower reheated before its pickup, in time by the pre-print check's reading (ToolHeatCheck).
 */
class ToolChangeGcodeTest : StringSpec({
    "two-color Benchy on the C5: every change is park-old (kept or lower), T, wait-new, then a rise before any travel; reheats in time" {
        val base = testSetup(
            "hardware.machine.tm.model" to "flashforge-c5", "hardware.machine.tm.build.x" to "256 mm", "hardware.machine.tm.build.y" to "256 mm",
            "hardware.machine.tm.build.z" to "256 mm", "hardware.machine.tm.gcode.start" to "G90", "hardware.machine.tm.firmware.exclude_object" to false,
            "hardware.tool.t2.machine" to "tm", "hardware.tool.t2.index" to 2L, "hardware.tool.t2.bore" to "0.4 mm",
            "hardware.tool.t2.layer.height.min" to "0.08 mm", "hardware.tool.t2.layer.height.max" to "0.28 mm",
            "hardware.machine.tm.loadout.tool.t2.filament" to "test-pla-2",
            "hardware.filament.test-pla.temperature.idle" to "= filament.temperature.print - 100 C", "hardware.filament.test-pla-2.temperature.idle" to "= filament.temperature.print - 100 C",
            models = listOf(plymeld.config.ModelObject("test", listOf("A", "B"), listOf(1, 2), "benchy-dual.3mf")))
        val o = base.objects[0]
        val setup = base.withObjectSetups(listOf(plymeld.model.ObjectSetup(o.name, o.intent, "spool 1", o.overrides, listOf(
            plymeld.model.PartSetup("A", "spool 1", plymeld.model.Values(plymeld.model.Entity.INTENT, "A")),
            plymeld.model.PartSetup("B", "spool 2", plymeld.model.Values(plymeld.model.Entity.INTENT, "B"))))))
        // place the boat on the bed (the halves sit around the origin): center at (128, 128), bottom at 0
        val raw = benchyDualParts()
        val b = plymeld.core.decide.PoseDecision.merged(raw).bounds()
        val move = plymeld.core.decide.Pose("placed", plymeld.core.decide.Pose.IDENTITY, doubleArrayOf(128 - (b[0] + b[3]) / 2, 128 - (b[1] + b[4]) / 2, -b[2]))
        val out = java.io.StringWriter()
        plymeld.core.IncrementalSlicer(raw.map(move::apply), "test", "benchy-dual").slice(setup, out)
        val lines = out.toString().lines()
        // plymeld's changes come after the first layer starts; the start template has its own "T0"
        val firstLayer = lines.indexOfFirst { it.startsWith(";LAYER_CHANGE") || it.startsWith("; CHANGE_LAYER") }
        val tIdx = lines.indices.filter { it > firstLayer && Regex("T\\d").matches(lines[it].trim()) }
        println("  two-color Benchy, C5: ${tIdx.size} tool changes in ${lines.size} lines")
        (tIdx.size > 100) shouldBe true
        plymeld.core.Predict.toolChanges(out.toString()) shouldBe tIdx.size
        var toolNow = 0
        val printC = HashMap<Int, Int>(); val parkedLow = HashMap<Int, Int>()
        var kept = 0; var lowered = 0
        for (k in tIdx) {
            val newT = lines[k].trim().substring(1).toInt()
            // the old tool set lower for its park (never past its idle temperature, print - 100), or kept as it is (a park
            // too short to cool), then T, then the wait for the new tool
            val park = Regex("M104 S(\\d+) T(\\d)").matchEntire(lines[k - 1].trim())
            if (park != null) {
                park.groupValues[2].toInt() shouldBe toolNow
                printC[toolNow]?.let { p -> ((p - park.groupValues[1].toInt()) in 1..100) shouldBe true }
                parkedLow[toolNow] = k; lowered++
            } else kept++
            // a tool parked lower is reheated after its park, before its pickup
            parkedLow.remove(newT)?.let { at -> (at + 1 until k).any { lines[it].startsWith("M104 S") && lines[it].contains(" T$newT ; reheat") } shouldBe true }
            val wait = Regex("M109 S(\\d+) T(\\d)").matchEntire(lines[k + 1].trim())!!
            wait.groupValues[2].toInt() shouldBe newT
            printC[newT] = wait.groupValues[1].toInt()
            // the first motion after the swap is Z only (rise), before any X/Y
            val firstMove = (k + 2 until lines.size).first { lines[it].startsWith("G1 ") && (" X" in lines[it] || " Y" in lines[it] || " Z" in lines[it]) }
            (" Z" in lines[firstMove] && " X" !in lines[firstMove] && " Y" !in lines[firstMove]) shouldBe true
            toolNow = newT
        }
        println("  parks: $kept kept hot, $lowered set lower")
        (kept > 0) shouldBe true                                                 // a layer of a small boat is a short park: kept hot
        // every reheat in time, by the pre-print check's own reading (the C5's bundled heater placeholders, the default hold)
        val heater = plymeld.machine.NozzleHeat(2.0, 5.0, 1.0)
        val read = plymeld.core.check.ToolHeatCheck.check(lines.asSequence(), plymeld.core.check.ToolHeatCheck.Rule(mapOf(0 to heater, 1 to heater), 30.0),
            { it.startsWith(";LAYER_CHANGE") || it.startsWith("; CHANGE_LAYER") })
        read.problems.map { it.text } shouldBe emptyList()
        // the tower's share, counted from the text (extruded filament under "Prime tower")
        val byFeature = plymeld.core.Predict.filamentByFeature(out.toString())
        println("  purge tower %.0f mm of %.0f mm filament".format(java.util.Locale.ROOT, byFeature["Prime tower"] ?: 0.0, byFeature.values.sum()))
        // the tower's first layer at the first layer's speed, no faster than the model's lines there (it holds to the bed
        // like them); control: on a later layer it goes faster than that, at its own speed
        val feeds = HashMap<Pair<Int, String>, MutableSet<Double>>()
        var layer = -1; var feature = ""; var f = 0.0
        for (l in lines) {
            if (l.startsWith(";LAYER_CHANGE") || l.startsWith("; CHANGE_LAYER")) layer++
            if (l.startsWith(";TYPE:")) feature = l.substringAfter(':').trim()
            if (!l.startsWith("G1 ")) continue
            Regex(" F([0-9.]+)").find(l)?.let { f = it.groupValues[1].toDouble() }
            val e = Regex(" E(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: 0.0
            if (layer >= 0 && e > 0 && (" X" in l || " Y" in l)) feeds.getOrPut(layer to feature) { HashSet() } += f
        }
        val towerLayers = feeds.keys.filter { it.second == "Prime tower" }.map { it.first }.sorted()
        val modelFirst = feeds.filterKeys { it.first == 0 && it.second != "Prime tower" }.values.flatten().max()
        feeds.getValue(0 to "Prime tower").max() shouldBe (feeds.getValue(0 to "Prime tower").max().coerceAtMost(modelFirst))
        (feeds.getValue(towerLayers.first { it > 1 } to "Prime tower").max() > modelFirst) shouldBe true
    }
})
