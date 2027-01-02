package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import plymeld.core.Feature
import plymeld.core.PurgeTower
import plymeld.core.ToolPath
import plymeld.core.check.FlowCheck
import plymeld.core.check.TowerCheck
import plymeld.model.Entity
import plymeld.model.ObjectSetup
import plymeld.model.PartSetup
import plymeld.model.Values
import plymeld.model.withObjectSetups
import java.util.Locale

/**
 * Every line of the purge tower is held, and the pre-print check's tower rule ([TowerCheck]), both from written g-code. The
 * model: a block in the first filament beside which a small one in each other filament stands at the bottom and again at
 * the top, so between them many layers change no tool. At 0.08 and 0.2 mm layers, on two, three, and four tools.
 *
 * Sparse (plan.mechanism.purge.tower.fill), at the purge's own size and widened by side_share.min: between the
 * changes the tower is a wall and ribs, on every layer at its own height, and purging resumes over those. Held: the whole of every tower layer's line area lies over the tower's plastic under it or is a bridge
 * between two places that do; the ribs stand on ribs, as much of them along one diagonal as along the other, none across another; the purge itself is never a bridge; every wall is met by a line at the
 * ribs' spacing on every layer above the first. Solid: every layer up to the last change is the whole tower, at the layer's own height, with no bridge.
 *
 * Controls, a tower written by hand the way one that breaks is laid (ribs along X that take turns from layer to layer,
 * then a layer of purge lines along them): refused, naming the layer; the same lines across ribs in one place, as bridges,
 * pass; not laid as bridges, or past the filament's span, they are refused.
 */
class TowerHeldTest : StringSpec({
    class Sliced(val text: String, val rule: TowerCheck.Rule, val purgeMm3: Double, val flow: FlowCheck.Rule)
    /**
     * [tools] parts, one a tool: A 20 mm square and 10 [unit] tall, each other one a block beside it over the lowest 2 [unit]
     * and the highest 2; or with [on] (two tools, 0.08 mm layers over a 0.2 mm first), B on the layers it names alone, of 120.
     */
    fun slice(tools: Int, layer: String, unit: Float, vararg extra: Pair<String, Any>, on: ((Int) -> Boolean)? = null): Sliced {
        val names = ('A' until 'A' + tools).map { it.toString() }
        val toolValues = (2..tools).flatMap { t -> listOf(
            "hardware.tool.t$t.machine" to "tm", "hardware.tool.t$t.index" to t.toLong(), "hardware.tool.t$t.bore" to "0.4 mm",
            "hardware.tool.t$t.layer.height.min" to "0.08 mm", "hardware.tool.t$t.layer.height.max" to "0.28 mm",
            "hardware.filament.test-pla-$t.like" to "pla-generic", "hardware.machine.tm.loadout.tool.t$t.filament" to "test-pla-$t") }
        val base = testSetup(
            "hardware.machine.tm.model" to "flashforge-c5", "hardware.machine.tm.build.x" to "256 mm", "hardware.machine.tm.build.y" to "256 mm",
            "hardware.machine.tm.build.z" to "256 mm", "hardware.machine.tm.gcode.start" to "G90", "hardware.machine.tm.firmware.exclude_object" to false,
            "plan.mechanism.purge.tower.x" to Unset, "plan.mechanism.purge.tower.y" to Unset, "plan.mechanism.purge.tower.fill" to "sparse",
            "plan.technique.flat.layer.height" to layer, *toolValues.toTypedArray(), *extra,
            models = listOf(plymeld.config.ModelObject("test", names, (1..tools).toList(), "stack.3mf")))
        val o = base.objects[0]
        val setup = base.withObjectSetups(listOf(ObjectSetup(o.name, o.intent, "spool 1", o.overrides,
            names.mapIndexed { k, n -> PartSetup(n, "spool ${k + 1}", Values(Entity.INTENT, n)) })))
        fun both(a: plymeld.mesh.TriangleSoup, b: plymeld.mesh.TriangleSoup) =
            plymeld.mesh.TriangleSoup(a.coords.copyOf(9 * a.count) + b.coords.copyOf(9 * b.count), a.count + b.count)
        val parts = if (on != null) listOf(testBox(100f, 100f, 0f, 120f, 120f, 9.72f), (0 until 120).filter(on).map { i ->
            testBox(120f, 100f, if (i == 0) 0f else 0.12f + 0.08f * i, 126f, 106f, 0.2f + 0.08f * i) }.reduce(::both))
        else listOf(testBox(100f, 100f, 0f, 120f, 120f, 10 * unit)) + (1 until tools).map { k ->
            val y = 100f + 7 * (k - 1)
            both(testBox(120f, y, 0f, 126f, y + 6, 2 * unit), testBox(120f, y, 8 * unit, 126f, y + 6, 10 * unit)) }
        val out = java.io.StringWriter()
        plymeld.core.IncrementalSlicer(parts, "test", "stack").slice(setup, out)
        return Sliced(out.toString(), TowerCheck.Rule.of(setup), (plymeld.model.Resolver.resolve(setup, "hardware.filament.purge.volume", plymeld.model.Context()).value as Number).toDouble(), FlowCheck.Rule.of(setup))
    }
    /** The straight printing moves of [feature] in [text]: the layer's top, the ends, and the feed (mm/s). */
    fun moves(text: String, feature: String): List<DoubleArray> {
        val out = ArrayList<DoubleArray>(); var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var f = 0.0; var on = false
        for (l in text.lineSequence()) {
            if (l.startsWith("; FEATURE:") || l.startsWith(";TYPE:")) { on = l.substringAfter(':').trim() == feature; continue }
            if (!l.startsWith("G1 ") && !l.startsWith("G0 ")) continue
            val c = l.substringBefore(';').trim().split(' ')
            fun v(k: Char) = c.firstOrNull { it.startsWith(k) }?.substring(1)?.toDouble()
            val nx = v('X') ?: x; val ny = v('Y') ?: y; z = v('Z') ?: z; v('F')?.let { f = it / 60 }
            if (on && (v('E') ?: 0.0) > 0 && (nx != x || ny != y)) out += doubleArrayOf(z, x, y, nx, ny, f)
            x = nx; y = ny
        }
        return out
    }
    /** A rib: as near 45 degrees as its grid comes out even in the tower. */
    fun diagonal(m: DoubleArray) = Math.abs(m[4] - m[2]) > 0.1 && Math.abs(m[3] - m[1]) / Math.abs(m[4] - m[2]) in 0.8..1.25
    /** What a tool laid on the tower after a change to it, on the layer of its first line there: before its first bridge (mm3, by the filament's own flow), and whether it laid one. */
    class Visit(val z: Double, val tool: Int, var mm3: Double = 0.0, var bridged: Boolean = false)
    fun visits(text: String, rule: TowerCheck.Rule): List<Visit> {
        val out = ArrayList<Visit>(); var on: Visit? = null; var fresh = false; var tool = -1
        var x = 0.0; var y = 0.0; var z = 0.0; var feature = ""
        for (l in text.lineSequence()) {
            if (l.startsWith("; FEATURE:") || l.startsWith(";TYPE:")) { feature = l.substringAfter(':').trim(); continue }
            val c = l.substringBefore(';').trim()
            if (Regex("T\\d+").matches(c)) { tool = c.substring(1).toInt(); fresh = true; on = null; continue }
            if (!c.startsWith("G1 ") && !c.startsWith("G0 ")) continue
            val w = c.split(' ').drop(1).associate { it[0] to it.substring(1).toDouble() }
            val nx = w['X'] ?: x; val ny = w['Y'] ?: y; z = w['Z'] ?: z
            if ((w['E'] ?: 0.0) > 0 && (nx != x || ny != y) && feature.startsWith("Prime tower")) {
                if (fresh) { on = Visit(z, tool).also { out += it }; fresh = false }
                on?.takeIf { it.z == z && !it.bridged }?.let { v ->
                    if (feature == "Prime tower, bridge") v.bridged = true
                    else v.mm3 += w.getValue('E') * (rule.byTool[tool] ?: rule.plastic).let { it.filamentMm2 / it.flow } }
            }
            x = nx; y = ny
        }
        return out
    }
    /** Every change's whole purge before its first bridge, of [s] whose purges all go into the tower; how many changes laid a bridge. */
    fun purgedFirst(name: String, s: Sliced): Int {
        val b = visits(s.text, s.rule).filter { it.bridged }
        println("$name: ${b.size} changes lay bridges, after at least ${b.minOfOrNull { it.mm3 }} of ${s.purgeMm3} mm3")
        // (the file's rounding of E, 0.00001 mm a move)
        for (v in b) if (v.mm3 < s.purgeMm3 - 0.02) error("$name: tool ${v.tool} at z ${v.z}: ${v.mm3} of ${s.purgeMm3} mm3 before its first bridge")
        return b.size
    }
    /** Every tower line held, a layer of bridges where purging resumes, and each rib over the one under it, at the heights [sparse] without a change. */
    fun held(name: String, s: Sliced, sparse: ClosedFloatingPointRange<Double>) {
        val ls = TowerCheck.read(s.text, s.rule)
        val worst = ls.minBy { it.heldShare }
        println("$name: ${ls.size} tower layers, the least held %.1f %% (z %.2f), the most laid as bridges %.0f %%".format(Locale.ROOT, 100 * worst.heldShare, worst.z, ls.maxOf { 100 * it.bridgedMm2 / it.areaMm2 }))
        (ls.size > 20) shouldBe true
        for (l in ls) l.unheld.firstOrNull()?.let { error("$name: ${l.unheld.size} stretches over nothing at z ${l.z}, the first ${it.mm} mm from ${it.x}, ${it.y}, line ${it.line}") }
        TowerCheck.check(s.text, s.rule) shouldBe emptyList()
        purgedFirst(name, s)
        // the case is there: layers of ribs, and bridges over them where purging resumes
        (ls.minOf { it.areaMm2 } < ls.maxOf { it.areaMm2 } / 2) shouldBe true
        (ls.any { it.bridgedMm2 > 0 }) shouldBe true
        // the ribs: lines at 45 degrees, in the same places (by x - y, to the file's rounding) on every layer without a change
        val byLayer = moves(s.text, "Prime tower").filter { diagonal(it) && it[0] in sparse }.groupBy { it[0] }.mapValues { (_, v) -> v.map { Math.round((it[1] - it[2]) * 100) }.toSortedSet().toList() }
        (byLayer.size >= 5) shouldBe true
        (byLayer.values.first().size >= 2) shouldBe true
        for (v in byLayer.values) { v.size shouldBe byLayer.values.first().size; for ((a, b) in v.zip(byLayer.values.first())) (Math.abs(a - b) <= 1) shouldBe true }
        // and the wall is met as often as the ribs are apart
        (ls.drop(1).maxOf { it.bare?.mm ?: 0.0 } in 0.5..s.rule.wallMm!!) shouldBe true
    }

    "every line of the tower is held, on models with a long stretch without a tool change; purging resumes over a layer of bridges" {
        held("3 tools, 0.08 mm", slice(3, "0.08 mm", 0.5f), 1.4..3.1)
        held("3 tools, 0.08 mm, widened", slice(3, "0.08 mm", 0.5f, "plan.mechanism.purge.tower.side_share.min" to "5"), 1.4..3.1)
        held("2 tools, 0.2 mm", slice(2, "0.2 mm", 1f), 2.7..7.1)
        held("4 tools, 0.2 mm, widened", slice(4, "0.2 mm", 1f, "plan.mechanism.purge.tower.side_share.min" to "3"), 2.7..7.1)
    }

    val fill = "plan.mechanism.purge.tower.fill"
    "a sparse tower is on every layer at the layer's own height, its ribs as long along one diagonal as along the other and none across another; controls: one diagonal's ribs alone, and two ribs crossed" {
        /** The share of the longer diagonal's length the other's has. */
        fun balance(ms: List<DoubleArray>): Double { fun mm(up: Boolean) = ms.filter { diagonal(it) && ((it[3] - it[1]) * (it[4] - it[2]) > 0) == up }.sumOf { Math.hypot(it[3] - it[1], it[4] - it[2]) }
            return minOf(mm(true), mm(false)) / maxOf(mm(true), mm(false)) }
        /** Whether two of [ms] cross: the ends of each on both sides of the other. */
        fun crossed(ms: List<DoubleArray>): Int { fun side(a: DoubleArray, x: Double, y: Double) = Math.signum((a[3] - a[1]) * (y - a[2]) - (a[4] - a[2]) * (x - a[1]))
            return ms.indices.sumOf { i -> (i + 1 until ms.size).count { j -> val a = ms[i]; val b = ms[j]
                side(a, b[1], b[2]) * side(a, b[3], b[4]) < 0 && side(b, a[1], a[2]) * side(b, a[3], a[4]) < 0 } } }
        for ((tools, layer, unit) in listOf(Triple(3, "0.08 mm", 0.5f), Triple(2, "0.2 mm", 1f), Triple(4, "0.2 mm", 1f))) for (share in listOf("0", "3")) {
            val s = slice(tools, layer, unit, "plan.mechanism.purge.tower.side_share.min" to share); val ls = TowerCheck.read(s.text, s.rule); val h = layer.removeSuffix(" mm").toDouble()
            for ((a, b) in ls.zipWithNext()) (Math.abs(b.z - a.z - h) < 0.0015) shouldBe true
            (ls.size >= 45) shouldBe true
            // between the changes, below the floor of the purges that resume (0.8 mm, and its first layer)
            val idle = moves(s.text, "Prime tower").filter { it[0] > 2.2 * unit && it[0] < 8 * unit - 1 }.groupBy { it[0] }
            (idle.size >= 20) shouldBe true
            println("$tools tools, $layer, side_share $share: ${ls.size} layers, diagonals ${idle.values.minOf(::balance)}, wall bare ${ls.drop(1).maxOf { it.bare?.mm ?: 0.0 }} of ${s.rule.wallMm} mm")
            for (ms in idle.values) { (balance(ms) > 0.9) shouldBe true; crossed(ms) shouldBe 0 }
            TowerCheck.check(s.text, s.rule) shouldBe emptyList()
            FlowCheck.check(s.text, s.flow) shouldBe emptyList()
            // controls
            val one = idle.values.first().filter { diagonal(it) && (it[3] - it[1]) * (it[4] - it[2]) > 0 }
            (balance(one) < 0.9) shouldBe true
            crossed(listOf(doubleArrayOf(0.0, 0.0, 0.0, 4.0, 4.0), doubleArrayOf(0.0, 0.0, 4.0, 4.0, 0.0))) shouldBe 1
        }
    }
    "a solid tower is laid whole on every layer, with a change or without, in lines no thicker than the layer and none a bridge; control: a sparse one is not" {
        fun layers(text: String) = Regex("(?m)^G1 Z([0-9.]+)$").findAll(text).map { it.groupValues[1].toDouble() }.toSet()
        for ((tools, layer, unit) in listOf(Triple(2, "0.08 mm", 0.5f), Triple(3, "0.08 mm", 0.5f), Triple(4, "0.08 mm", 0.5f), Triple(2, "0.2 mm", 1f), Triple(3, "0.2 mm", 1f), Triple(4, "0.2 mm", 1f))) {
            val s = slice(tools, layer, unit, fill to "solid")
            val ls = TowerCheck.read(s.text, s.rule)
            val said = TowerCheck.words(ls, s.rule)!!
            println("$tools tools, $layer, solid: $said")
            TowerCheck.check(s.text, s.rule) shouldBe emptyList()
            FlowCheck.check(s.text, s.flow) shouldBe emptyList()
            val h = layer.removeSuffix(" mm").toDouble()
            // every layer there is, each a layer's height over the one before
            for ((a, b) in ls.zipWithNext()) (Math.abs(b.z - a.z - h) < 0.0015) shouldBe true
            (ls.size >= 50) shouldBe true
            // all of its outline filled, on every layer
            // (a little over, most where the tower is smallest: its lines' ends and turns reach into the wall, as an object's infill does)
            for (l in ls) (l.fillShare in 0.98..1.08) shouldBe true
            moves(s.text, "Prime tower, bridge").size shouldBe 0
            purgedFirst("$tools tools, $layer, solid", s) shouldBe 0
            said shouldStartWith "purge tower, solid (plan.mechanism.purge.tower.fill): "
            // control: the same model's sparse tower
            val c = slice(tools, layer, unit); val cs = TowerCheck.read(c.text, c.rule)
            (cs.minOf { it.fillShare } < 0.6) shouldBe true
            (moves(c.text, "Prime tower, bridge").isNotEmpty()) shouldBe true
            TowerCheck.words(cs, c.rule)!! shouldStartWith "purge tower, sparse (plan.mechanism.purge.tower.fill): "
            FlowCheck.check(c.text, c.flow) shouldBe emptyList()
        }
    }

    /** By layer, the direction (degrees from X, 0 to 180) most of the length of [feature]'s lines of 1 mm or more lies along. */
    fun directions(text: String, feature: String): java.util.SortedMap<Double, Int> = moves(text, feature).filter { Math.hypot(it[3] - it[1], it[4] - it[2]) >= 1 }.groupBy { it[0] }
        .mapValues { (_, ms) -> ms.groupBy { Math.floorMod(Math.round(Math.toDegrees(Math.atan2(it[4] - it[2], it[3] - it[1]))).toInt(), 180) }.maxBy { (_, v) -> v.sumOf { Math.hypot(it[3] - it[1], it[4] - it[2]) } }.key }.toSortedMap()
    /** The layers of [d] whose lines run the way those under them do. */
    fun alike(d: java.util.SortedMap<Double, Int>) = d.entries.zipWithNext().count { (a, b) -> Math.floorMod(b.value - a.value, 180).let { it !in 89..91 } }
    "the tower's lines cross the ones under them on every layer, in the directions of the model's own solid layers, in either fill; control: every second layer alone runs one way" {
        for ((angle, want) in listOf("45 deg" to setOf(45, 135), "30 deg" to setOf(30, 120), "0 deg" to setOf(0, 90))) for (f in listOf("solid", "sparse")) {
            val s = slice(3, "0.2 mm", 1f, fill to f, "plan.layer.infill.angle" to angle)
            TowerCheck.check(s.text, s.rule) shouldBe emptyList()
            FlowCheck.check(s.text, s.flow) shouldBe emptyList()
            // a sparse tower's where it purges on every layer: between, it is ribs
            val d = directions(s.text, "Prime tower").let { if (f == "solid") it else it.headMap(1.9) }
            println("$f, $angle: ${d.size} layers, ${d.values.groupingBy { it }.eachCount()}")
            (d.size >= 9) shouldBe true
            d.values.toSet() shouldBe want
            alike(d) shouldBe 0
            // the model's own solid lines on the same layers
            val model = (directions(s.text, "Bottom surface") + directions(s.text, "Internal solid infill")).filterKeys { it in d.keys }
            (model.size >= 2) shouldBe true
            for ((z, a) in model) d[z] shouldBe a
            // control
            val second = d.entries.filterIndexed { i, _ -> i % 2 == 0 }.associate { it.key to it.value }.toSortedMap()
            alike(second) shouldBe second.size - 1
        }
    }

    /** Each tower visit right after a tool change: the lines it lays on that layer, in order, each a straight run (x0, y0, x1, y1, its z), the wall's and the bridges' not told apart. */
    fun afterChanges(text: String): List<List<DoubleArray>> {
        val out = ArrayList<ArrayList<DoubleArray>>(); var on: ArrayList<DoubleArray>? = null; var fresh = false
        var x = 0.0; var y = 0.0; var z = 0.0; var feature = ""
        for (l in text.lineSequence()) {
            if (l.startsWith("; FEATURE:") || l.startsWith(";TYPE:")) { feature = l.substringAfter(':').trim(); continue }
            val c = l.substringBefore(';').trim()
            if (Regex("T\\d+").matches(c)) { fresh = true; on = null; continue }
            if (!c.startsWith("G1 ") && !c.startsWith("G0 ")) continue
            val w = c.split(' ').drop(1).associate { it[0] to it.substring(1).toDouble() }
            val nx = w['X'] ?: x; val ny = w['Y'] ?: y; z = w['Z'] ?: z
            if ((w['E'] ?: 0.0) > 0 && (nx != x || ny != y)) {
                if (feature == "Prime tower") { if (fresh) { on = ArrayList(); out += on }; on?.takeIf { it.isEmpty() || it[0][4] == z }?.add(doubleArrayOf(x, y, nx, ny, z)) }
                fresh = false
            }
            x = nx; y = ny
        }
        return out
    }
    "after every tool change the tower's first line is its band's longest, within a line's spacing, inside the wall, in either fill, on the first layer too; control: a solid tower's layers that follow no change start in a corner, on a short line" {
        fun mm(m: DoubleArray) = Math.hypot(m[2] - m[0], m[3] - m[1])
        for (f in listOf("solid", "sparse")) for ((tools, layer, unit) in listOf(Triple(3, "0.2 mm", 1f), Triple(2, "0.08 mm", 0.5f))) {
            val s = slice(tools, layer, unit, fill to f)
            TowerCheck.check(s.text, s.rule) shouldBe emptyList()
            // the tower's outline, by its own lines: the wall's middle
            val all = moves(s.text, "Prime tower"); val xs = all.flatMap { listOf(it[1], it[3]) }; val ys = all.flatMap { listOf(it[2], it[4]) }
            fun inside(x: Double, y: Double) = x > xs.min() + 0.1 && x < xs.max() - 0.1 && y > ys.min() + 0.1 && y < ys.max() - 0.1
            /** By how much the first line of [v], inside the wall, is shorter than the longest there (mm); sparse, than the longest the way it runs with a line beside it, which a rib has not. */
            fun short(v: List<DoubleArray>): Double {
                val lines = v.filter { inside(it[0], it[1]) && inside(it[2], it[3]) }; val a = lines[0].let { Math.atan2(it[3] - it[1], it[2] - it[0]) }
                val along = lines.filter { f == "solid" || (Math.abs(Math.sin(Math.atan2(it[3] - it[1], it[2] - it[0]) - a)) < 0.02 && lines.count { o -> Math.abs((o[0] - it[0]) * Math.sin(a) - (o[1] - it[1]) * Math.cos(a)) in 0.2..0.5 } >= 1) }
                return (along + listOf(lines[0])).maxOf(::mm) - mm(lines[0])
            }
            val visits = afterChanges(s.text)
            println("$f, $tools tools, $layer: ${visits.size} changes, the first line ${visits.minOf { mm(it[0]) }} to ${visits.maxOf { mm(it[0]) }} mm, at most ${visits.maxOf(::short)} mm short of the longest")
            (visits.size >= 10 && visits.any { it[0][4] < 0.3 }) shouldBe true
            for (v in visits) {
                // it starts inside the tower, not on its wall
                inside(v[0][0], v[0][1]) shouldBe true
                if (short(v) > 0.46) error("$f, $tools tools, $layer: at z ${v[0][4]} the first line after a change, from ${v[0][0]}, ${v[0][1]}, is ${mm(v[0])} mm, ${short(v)} mm short of the longest")
            }
            if (f == "solid") {
                val changed = visits.map { it[0][4] }.toSet()
                val still = all.filter { it[0] !in changed }.groupBy { it[0] }.values.map { ms -> ms.map { doubleArrayOf(it[1], it[2], it[3], it[4], it[0]) } }
                println("  ${still.size} layers follow no change: their first line at least ${still.minOf(::short)} mm short")
                (still.size >= 10 && still.all { short(it) > 2 }) shouldBe true
            }
        }
    }

    "the tower's first layer is laid by the tool in hand, a wall round it, then its lines, before anything a change purges, no line of it a brim's, in either fill" {
        for (f in listOf("solid", "sparse")) {
            // each of the first layer's lines on the plate beside the model, in turn: what it is, its tool, and where
            class Line(val feature: String, val tool: String, val xy: MutableList<Pair<String, String>> = ArrayList())
            val lines = ArrayList<Line>(); var tool = ""; var feature = ""; var last = ""
            val s = slice(3, "0.2 mm", 1f, fill to f, "plan.mechanism.purge.tower.brim.enabled" to true)
            for (l in s.text.substringBefore("G1 Z0.4\n").lineSequence()) {
                if (Regex("T\\d").matches(l)) { tool = l; last = "" }
                if (l.startsWith("; FEATURE:") || l.startsWith(";TYPE:")) { feature = l.substringAfter(':').trim(); last = "" }
                val m = Regex("G1 X(\\S+) Y(\\S+)( E[0-9.]+)?.*").matchEntire(l) ?: continue
                if (m.groupValues[3].isEmpty()) { last = ""; continue }
                if (last.isEmpty()) lines += Line(feature, tool)
                lines.last().xy += m.groupValues[1] to m.groupValues[2]; last = l
            }
            lines.none { it.feature == "Brim" } shouldBe true
            val tower = lines.filter { it.feature == "Prime tower" }
            val sheet = tower.takeWhile { it.tool == tower[0].tool }; val purges = tower.drop(sheet.size)
            (purges.map { it.tool }.distinct().size to (sheet[0].tool in purges.map { it.tool })) shouldBe (2 to false)
            fun xs(ls: List<Line>) = ls.flatMap { l -> l.xy.map { it.first.toDouble() } }
            fun ys(ls: List<Line>) = ls.flatMap { l -> l.xy.map { it.second.toDouble() } }
            // the wall goes round all of it, the purges lie inside it on every side by more than a line
            val wall = listOf(sheet[0])
            (xs(tower).min() == xs(wall).min() && xs(tower).max() == xs(wall).max() && ys(tower).min() == ys(wall).min() && ys(tower).max() == ys(wall).max()) shouldBe true
            (xs(purges).min() - xs(wall).min() > 1 && xs(wall).max() - xs(purges).max() > 1 && ys(purges).min() - ys(wall).min() > 1 && ys(wall).max() - ys(purges).max() > 1) shouldBe true
        }
    }

    "no line is laid faster than its filament melts, with its flow raised too; controls: one tower line, or one of the model's, sped up, or the limit a little lower, is refused" {
        for (f in listOf("solid", "sparse")) {
            // a filament that melts 6 mm3/s: every hidden line, and the tower's thick ones, are held to it, the flow ratio and a bridge's counted
            val low = (listOf("") + listOf("-2", "-3")).flatMap { n -> listOf("hardware.filament.test-pla$n.melt.flow.max" to "6 mm3/s", "hardware.filament.test-pla$n.flow" to "120%") }
            val s = slice(3, "0.08 mm", 0.5f, fill to f, "plan.mechanism.purge.tower.speed" to "300 mm/s", "plan.layer.bridge.flow" to "150%", *low.toTypedArray())
            FlowCheck.check(s.text, s.flow) shouldBe emptyList()
            TowerCheck.check(s.text, s.rule) shouldBe emptyList()
            // what the check says of a file that passes: the most asked for, here the limit itself
            val said = FlowCheck.words(FlowCheck.read(s.text, s.flow))!!
            println(said)
            Regex("flow: every line within what its filament melts; the most asked for is 5\\.4 of 5\\.4 mm3/s \\(.+ at z [0-9.]+\\)").matches(said) shouldBe true
            // what it is held to is what it is laid at
            val tight = FlowCheck.Rule(FlowCheck.Limit(s.flow.plate.filamentMm2, s.flow.plate.mm3s * 0.99), s.flow.byTool.mapValues { (_, l) -> FlowCheck.Limit(l.filamentMm2, l.mm3s * 0.99) })
            FlowCheck.check(s.text, tight).single().let { println(it); it shouldContain "of Prime tower" }
            // a file with a line past its limit is not said to pass
            FlowCheck.words(FlowCheck.read(s.text, tight)) shouldBe null
            /** The file with the feed of the first lines of [feature] past the middle of it raised twenty times. */
            fun faster(feature: String): String {
                val ls = s.text.lines().toMutableList(); var on = false
                for (i in ls.indices) {
                    if (ls[i].startsWith("; FEATURE:") || ls[i].startsWith(";TYPE:")) on = ls[i].substringAfter(':').trim() == feature
                    if (on && i > ls.size / 2 && Regex("G1 F\\d+").matches(ls[i])) { ls[i] = "G1 F${ls[i].substring(4).toInt() * 20}"; return ls.joinToString("\n") }
                }
                error("no feed of $feature")
            }
            for (feature in listOf("Prime tower", "Sparse infill", "Inner wall"))
                FlowCheck.check(faster(feature), s.flow).single().let { println(it); it shouldContain "a line of $feature at z " }
        }
    }

    /** B on the layers of every fifth and seventh, and on every other. */
    val fewApart = { i: Int -> i % 5 == 0 || i % 7 == 0 }
    val everyOther = { i: Int -> i % 2 == 0 }
    "every line is held with tool changes every few layers, a first layer thicker than the rest, purging into the infill, other bridge flows, and a line's end coasted or its start pushed back into" {
        fun allHeld(name: String, s: Sliced) {
            val ls = TowerCheck.read(s.text, s.rule)
            println("$name: ${ls.size} tower layers, ${ls.sumOf { it.unheld.size }} stretches over nothing, bridges on ${ls.count { it.bridgedMm2 > 0 }}")
            (ls.size > 20) shouldBe true
            TowerCheck.check(s.text, s.rule) shouldBe emptyList()
        }
        val pu = "plan.mechanism.purge"
        for ((share, on) in listOf("0" to fewApart, "3" to fewApart, "0" to everyOther))
            slice(2, "0.08 mm", 1f, "$pu.tower.side_share.min" to share, on = on).let { s ->
                allHeld("changes few layers apart, side_share $share", s); purgedFirst("changes few layers apart, side_share $share", s) }
        slice(4, "0.08 mm", 0.5f).let { s ->
            allHeld("three changes a layer after a long stretch", s)
            purgedFirst("three changes a layer after a long stretch", s)
            // what the slice says of it: which share and which length are meant
            val said = TowerCheck.words(TowerCheck.read(s.text, s.rule), s.rule)!!
            println(said)
            said shouldContain "% of its line area (length times width) within the overhang step ("
            said shouldContain "mm between the places so held (up to "
        }
        allHeld("the same, each purging into its infill first", slice(4, "0.08 mm", 0.5f, "$pu.into" to "infill"))
        allHeld("a 0.28 mm first layer", slice(3, "0.08 mm", 0.5f, "plan.mechanism.adhesion.first_layer.height" to "0.28 mm"))
        allHeld("into the infill", slice(3, "0.2 mm", 1f, "$pu.into" to "infill_and_object"))
        for (flow in listOf("70%", "130%")) allHeld("bridge flow $flow", slice(3, "0.08 mm", 0.5f, "plan.layer.bridge.flow" to flow))
        val re = "hardware.filament.test-pla.retract"; val re2 = "hardware.filament.test-pla-2.retract"
        allHeld("coast and spread restore", slice(2, "0.2 mm", 1f, "$re.coast.distance" to "0.6 mm", "$re2.coast.distance" to "0.6 mm", "$re.return.distance" to "3 mm", "$re2.return.distance" to "3 mm"))
        // the coasted end is the bridge's last reach onto the wall: read as laid only as far as the filament coasts
        val coasted = slice(2, "0.2 mm", 1f, "$re.coast.distance" to "0.6 mm", "$re2.coast.distance" to "0.6 mm")
        allHeld("coasted", coasted)
        coasted.rule.let { r -> TowerCheck.check(coasted.text, TowerCheck.Rule(r.stepMm, r.spanMm, r.plastic.let { TowerCheck.Plastic(it.flow, it.bridgeFlow, it.filamentMm2) })).size shouldBe 1 }
        // each line's thickness by its own filament's flow: one of them half the other's. By one flow for both, sound layers read as over nothing
        val half = slice(2, "0.2 mm", 1f, "hardware.filament.test-pla-2.flow" to "50%")
        allHeld("one filament at half the other's flow", half)
        TowerCheck.check(half.text, TowerCheck.Rule(half.rule.stepMm, half.rule.spanMm, half.rule.plastic)).size shouldBe 1
        allHeld("density 5 %, 0.28 mm layers", slice(2, "0.28 mm", 1f, "plan.layer.infill.density" to "5%", "$pu.tower.side_share.min" to "2"))
    }

    "the ribs stand no further apart than the filament bridges, whatever the infill's spacing; control: with a longer span, further" {
        fun ribs(span: String): Int {
            val s = slice(2, "0.2 mm", 1f, "plan.layer.infill.density" to "3%", "hardware.filament.test-pla.bridge.span.max" to span,
                "hardware.filament.test-pla-2.bridge.span.max" to span, "plan.mechanism.purge.tower.side_share.min" to "3")
            TowerCheck.check(s.text, s.rule) shouldBe emptyList()
            return moves(s.text, "Prime tower").filter { diagonal(it) && it[0] in 4.9..5.1 }.map { Math.round((it[1] - it[2]) * 50) }.distinct().size
        }
        (ribs("3 mm") > ribs("40 mm")) shouldBe true
    }

    "a tower's bridges are laid no faster than the bridge speed, whatever the tower's; control: the rest of it at its own" {
        val t = slice(2, "0.2 mm", 1f, "plan.mechanism.purge.tower.speed" to "150 mm/s").text
        // the test setup's bridge speed is 50 mm/s, as its first layer's
        fun fastest(feature: String) = moves(t, feature).filter { it[0] > 0.3 }.maxOf { it[5] }
        (fastest("Prime tower, bridge") in 1.0..50.01) shouldBe true
        (fastest("Prime tower") > 50.01) shouldBe true
    }

    "the same slice twice is the same file, byte for byte" {
        for (f in listOf("solid", "sparse")) (slice(3, "0.08 mm", 0.5f, fill to f).text == slice(3, "0.08 mm", 0.5f, fill to f).text) shouldBe true
    }

    // ---- towers written by hand: 20 mm square, 0.4 mm lines, 0.2 mm layers ----
    val rule = TowerCheck.Rule(0.2, 40.0, TowerCheck.Plastic(1.0, 1.0, Math.PI * 1.75 * 1.75 / 4))
    class Hand {
        val out = StringBuilder(); var z = 0.0
        fun layer(dz: Double = 0.2) { z += dz; out.append("G1 Z%.3f\n".format(Locale.ROOT, z)) }
        fun line(feature: String, h: Double, vararg p: Double) {
            out.append("; FEATURE: $feature\n; LINE_WIDTH: 0.4\nG1 X%.3f Y%.3f F9000\n".format(Locale.ROOT, p[0], p[1]))
            for (k in 2 until p.size step 2) out.append("G1 X%.3f Y%.3f E%.5f\n".format(Locale.ROOT, p[k], p[k + 1],
                Math.hypot(p[k] - p[k - 2], p[k + 1] - p[k - 1]) * h * (0.4 - h * (1 - Math.PI / 4)) / (Math.PI * 1.75 * 1.75 / 4)))
        }
        fun wall() = line("Prime tower", 0.2, 0.2, 0.2, 19.8, 0.2, 19.8, 19.8, 0.2, 19.8, 0.2, 0.2)
        fun along(ys: List<Double>, feature: String = "Prime tower", h: Double = 0.2) { for (y in ys) line(feature, h, 0.4, y, 19.6, y) }
        fun across(xs: List<Double>) { for (x in xs) line("Prime tower", 0.2, x, 0.4, x, 19.6) }
    }
    val dense = (0 until 53).map { 0.58 + 0.36 * it }

    "a tower whose ribs take turns and whose purge resumes along them is refused, naming the layer; control: across ribs in one place, as bridges, it passes" {
        val old = Hand().apply {
            layer(); wall(); along(dense)
            repeat(6) { layer(); wall(); along(if (it % 2 == 0) listOf(4.0, 12.0) else listOf(8.0, 16.0)) }
            layer(); wall(); along(dense)
        }.out.toString()
        val p = TowerCheck.check(old, rule)
        println(p)
        p.size shouldBe 1
        // the first rib with none under it: two of them, each 18.8 mm between the wall's reach at either end
        p[0] shouldContain "the purge tower's layer at z 0.600 has 37.6 mm of line over nothing"
        p[0] shouldContain "The tower's layer under it, at z 0.400"
        p[0] shouldContain "6 of the tower's layers have such a line, the last at z 1.600"
        // the layer of purge laid along them is mostly over nothing
        (TowerCheck.read(old, rule).last().heldShare < 0.2) shouldBe true

        fun fixed(feature: String) = Hand().apply {
            layer(); wall(); along(dense)
            repeat(6) { layer(); wall(); across(listOf(4.0, 8.0, 12.0, 16.0)) }
            layer(); wall(); along(dense, feature)
            layer(); wall(); along(dense)
        }.out.toString()
        TowerCheck.check(fixed("Prime tower, bridge"), rule) shouldBe emptyList()
        // not laid as bridges, or spanning further than the filament bridges: refused
        TowerCheck.check(fixed("Prime tower"), rule).single() shouldContain "at z 1.600"
        TowerCheck.check(fixed("Prime tower, bridge"), TowerCheck.Rule(0.2, 2.0, rule.plastic)).single() shouldContain "at most 2 mm apart"
    }

    "a change's whole purge is laid on plastic and never as a bridge, with what the next purge needs laid after it: three changes resuming after a long stretch without one, their purges unequal; controls: the wall laid after the bridges leaves them part of the purge, and a floor two lines short is refused" {
        // 0.08 mm layers over a 0.2 mm first: three changes a layer on the lowest 13 and the highest 20 of 120, none between
        val n = 120; val tops = LongArray(n) { 200L + 80 * it }
        val changes = IntArray(n) { if (it < 13 || it >= 100) 3 else 0 }
        // what each change purges here, in turn: the infill took the rest
        val needs = List(n) { i -> List(changes[i]) { k -> listOf(30.0, 12.0, 21.0)[(i + k) % 3] } }
        val t = PurgeTower.square(0, 0, 30.0, 400, 5000, changes, tops, fillAngleDeg = 45.0, wallOverlap = 0.25)
        val plan = t.plan(needs); val layers = (0 until n).map { if (it <= t.top) plan.layer(it) else null }.filterNotNull()
        /** The tower as a file, the path [short] of layer [at] with its first [keep] lines alone. */
        fun text(at: Int = -1, short: ToolPath? = null, keep: Int = 0, order: (List<ToolPath>) -> List<ToolPath> = { it }) = Hand().apply {
            for ((i, l) in layers.withIndex()) {
                layer(tops[i] / 1000.0 - z)
                for ((k, ps) in (listOf(l.base) + l.purges.map(order)).withIndex()) { if (k > 0) out.append("T$k\n"); for (p in ps) {
                    val xy = if (i == at && p === short) p.xy.copyOf(4 * keep) else p.xy
                    val pts = xy.map { it / 1000.0 } + (if (p.closed) listOf(xy[0] / 1000.0, xy[1] / 1000.0) else emptyList())
                    if (pts.size >= 4) line(p.feature.label, p.heightUm / 1000.0, *pts.toDoubleArray())
                } }
            }
        }.out.toString()
        TowerCheck.check(text(), rule) shouldBe emptyList()
        /** Of each change that lays a bridge, what is missing of its purge (mm3) before the first one. */
        fun missing(text: String): List<Double> = visits(text, rule).also { it.size shouldBe changes.sum() }.zip(needs.flatten()).filter { (v, _) -> v.bridged }.map { (v, need) -> need - v.mm3 }
        val short = missing(text())
        println("before its first bridge, each of ${short.size} changes has laid its purge and ${short.map { -it }.min()} mm3 or more besides")
        (short.size > 3 && short.all { it < 0.02 }) shouldBe true
        // control: the wall laid last, after the bridges, leaves part of its change's purge to them
        val last = missing(text(order = { ps -> ps.filter { !it.closed } + ps.filter { it.closed } }))
        println("the wall last: up to ${last.max()} mm3 of a purge is bridged")
        (last.max() > 1.0) shouldBe true
        // the case is there: on the first layer to purge again, a change that lays bridges after its purge
        layers[100].purges[0].let { p -> p.any { it.closed } && p.any { it.feature == Feature.TOWER_BRIDGE } } shouldBe true
        // the floor under each of the three, laid at z 8.12 and purged on the layer after: without the lines under the purge's last
        // two (a floor reaches a line past that), refused
        val at = (99 downTo 0).first { i -> layers[i].base.any { it.feature == Feature.TOWER_BRIDGE } }
        at shouldBe 99
        val floors = layers[at].base.filter { it.feature == Feature.TOWER_BRIDGE }
        floors.size shouldBe 3
        fun rows(p: ToolPath) = (0 until p.xy.size / 4).map { p.xy[4 * it + 1] }
        for ((f, purge) in floors.zip(layers[100].purges.map { g -> g.filter { !it.closed && it.feature == Feature.TOWER && it.xy[0] == g[0].xy[0] && it.xy[1] == g[0].xy[1] }.maxOf { p -> (0 until p.xy.size / 2).maxOf { p.xy[2 * it + 1] } } })) {
            val keep = rows(f).count { it < purge - 560 }
            (rows(f).size - keep in 2..4) shouldBe true
            TowerCheck.check(text(at, f, keep), rule).single() shouldContain "the purge tower's layer at z 8.200"
        }
    }

    "a band laid every third layer is read on what lies three layers down, not on the layer before it; controls: nothing there, or the band laid one layer thick, is refused" {
        val a = dense.take(26); val b = dense.drop(27)                // two bands, one behind the other
        fun tower(first: List<Double>, thick: Double) = Hand().apply {
            layer(); along(first)
            layer(0.08); along(b, h = 0.08)                           // the other band alone, twice: nothing of this one in the layer before
            layer(0.08); along(b, h = 0.08)
            layer(0.08); along(b, h = 0.08); along(a, h = thick)
        }.out.toString()
        TowerCheck.check(tower(dense, 0.24), rule) shouldBe emptyList()
        TowerCheck.check(tower(b, 0.24), rule).single() shouldContain "the purge tower's layer at z 0.440"
        TowerCheck.check(tower(dense, 0.08), rule).single() shouldContain "the purge tower's layer at z 0.440"
    }

    "one line of a few millimeters over nothing is refused, on a layer otherwise held; control: shorter than a piece of this reading, or on a rib, it passes" {
        // a layer of ribs at x 4, 8, 12, and 16, and a line along the one at 8 but 1.5 mm beside it, [mm] long
        fun stray(mm: Double, x: Double = 9.5) = Hand().apply {
            layer(); wall(); along(dense)
            repeat(3) { layer(); wall(); across(listOf(4.0, 8.0, 12.0, 16.0)) }
            layer(); wall(); across(listOf(4.0, 8.0, 12.0, 16.0)); line("Prime tower", 0.2, x, 10.0, x, 10.0 + mm)
        }.out.toString()
        val p = TowerCheck.check(stray(3.0), rule).single()
        println(p)
        p shouldContain "the purge tower's layer at z 1.000 has 3.0 mm of line over nothing (1.2 of its 63.3 mm2)"
        p shouldContain "from X9.50 Y10.00"
        TowerCheck.check(stray(0.3), rule).size shouldBe 1
        TowerCheck.check(stray(0.1), rule) shouldBe emptyList()
        TowerCheck.check(stray(3.0, x = 8.1), rule) shouldBe emptyList()
    }

    "a wall with nothing beside it for longer than the ribs are apart is refused, on any layer above the first; controls: met at that spacing it passes, and a line a bead spacing from it meets it where one a line's width away does not" {
        val walls = TowerCheck.Rule(0.2, 40.0, rule.plastic, wallMm = 4.6)
        /** Solid, then layers of a wall and [inside], then solid as bridges. */
        fun tower(inside: Hand.() -> Unit) = Hand().apply {
            layer(); wall(); along(dense)
            repeat(4) { layer(); wall(); inside() }
        }.out.toString()
        // ribs from the front wall to the back one, the nearest 3.8 mm from the side walls: nothing beside those, 19.6 mm long
        val p = TowerCheck.check(tower { across(listOf(4.0, 8.0, 12.0, 16.0)) }, walls).single()
        println(p)
        p shouldContain "the purge tower's wall at z 0.400 has no line beside it for 19.6 mm from X19.80 Y0.20, more than its ribs' spacing (4.6 mm)"
        p shouldContain "4 of the tower's layers have such a wall, the last at z 1.000"
        // the walls not read: every line of it is held
        TowerCheck.check(tower { across(listOf(4.0, 8.0, 12.0, 16.0)) }, rule) shouldBe emptyList()
        // and with lines met by the side walls as well, over the same lines each layer
        val ys = listOf(4.0, 8.0, 12.0, 16.0)
        TowerCheck.check(tower { across(ys); for (y in ys) { line("Prime tower", 0.2, 0.4, y, 3.8, y); line("Prime tower", 0.2, 16.2, y, 19.6, y) } }, walls) shouldBe emptyList()
        // a line all along each wall: fused a bead spacing from it (0.357 mm), not fused a line's width from it
        fun beside(d: Double) = tower { line("Prime tower", 0.2, 0.2 + d, 0.2 + d, 19.8 - d, 0.2 + d, 19.8 - d, 19.8 - d, 0.2 + d, 19.8 - d, 0.2 + d, 0.2 + d) }
        TowerCheck.check(beside(0.357), walls) shouldBe emptyList()
        TowerCheck.check(beside(0.4), walls).single() shouldContain "at z 0.400"
        // the wall's back half met on its second layer by nothing but a line of the fourth, thick enough to reach down to it: refused for the second and third
        fun later(thick: Double, own: Boolean) = Hand().apply {
            layer(); wall(); along(dense)
            repeat(3) { layer(0.08); wall(); along(dense.take(26), h = 0.08); if (it == 2 || own) along(dense.drop(26) + 19.443, h = if (own) 0.08 else thick) }
        }.out.toString()
        TowerCheck.check(later(0.24, false), walls).single().let { println(it); it shouldContain "the purge tower's wall at z 0.280 has no line beside it for"; it shouldContain "2 of the tower's layers have such a wall, the last at z 0.360" }
        TowerCheck.check(later(0.08, true), walls) shouldBe emptyList()
    }

    "a layer laid as thick as the gap under it lies on the layer before the gap; control: laid thinner, on nothing" {
        fun over(thickMm: Double) = Hand().apply { layer(); wall(); along(dense); layer(); layer(); along(dense, h = thickMm) }.out.toString()
        TowerCheck.check(over(0.4), rule) shouldBe emptyList()
        TowerCheck.check(over(0.2), rule).size shouldBe 1
    }
})
