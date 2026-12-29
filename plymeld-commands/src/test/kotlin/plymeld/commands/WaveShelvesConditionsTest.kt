package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path

/**
 * The filament plate's wave shelves print at the conditions a slice lays wave overhangs at: a ledge sliced with the sample
 * config (its filament's print temperature and part fan set apart from every band's) lays its wave overhang at a nozzle
 * temperature and part fan read from its g-code, and the plate's waved shelves and their controls print at the same, read
 * from the plate's g-code; the control, the post beside them on the same layers, at its band's, which differ. The wave
 * shelves alone: one temperature from the bases' top to the last layer, the plate's top the gauges' (their steps up above
 * the shelves' top, nothing else there), no ruler post.
 * They are written whatever the filament's minimum layer time, the number of shelves, and the moves the machine's end g-code makes.
 * Every plate's first layer, the bands' and the shelves' alike, at the filament's first-layer temperature (the sample's:
 * the print temperature + 5 C), and what follows it at its own, waited for before the first layer that is read.
 */
class WaveShelvesConditionsTest : StringSpec({
    val root = Path.of("..").toAbsolutePath().normalize()
    val cfs = Files.newDirectoryStream(root.resolve("test-models/config"), "0*.toml").use { it.map { p -> p.toString() }.sorted() }
    val d = Files.createTempDirectory("plymeld-wave-conditions")
    // the filament's print temperature and part fan, set apart from the bands' (the plates below step through 195-215 C, the
    // bands' fans half and one and a half the filament's)
    val own = listOf("hardware.filament.pla-white.temperature.print=207 C", "hardware.filament.pla-white.cooling.fan=60%")

    /** An ASCII STL of boxes, each (x0, y0, z0, x1, y1, z1). */
    fun stl(vararg boxes: DoubleArray): String = buildString {
        append("solid ledge\n")
        for (b in boxes) {
            val v = listOf(doubleArrayOf(b[0], b[1], b[2]), doubleArrayOf(b[3], b[1], b[2]), doubleArrayOf(b[3], b[4], b[2]), doubleArrayOf(b[0], b[4], b[2]),
                doubleArrayOf(b[0], b[1], b[5]), doubleArrayOf(b[3], b[1], b[5]), doubleArrayOf(b[3], b[4], b[5]), doubleArrayOf(b[0], b[4], b[5]))
            val faces = listOf(listOf(0, 2, 1), listOf(0, 3, 2), listOf(4, 5, 6), listOf(4, 6, 7), listOf(0, 1, 5), listOf(0, 5, 4),
                listOf(1, 2, 6), listOf(1, 6, 5), listOf(2, 3, 7), listOf(2, 7, 6), listOf(3, 0, 4), listOf(3, 4, 7))
            for (f in faces) { append("facet normal 0 0 0\nouter loop\n"); for (i in f) append("vertex ${v[i][0]} ${v[i][1]} ${v[i][2]}\n"); append("endloop\nendfacet\n") }
        }
        append("endsolid ledge\n")
    }

    /** An extruding move: the cell (a plate's) or feature (a slice's) it is in, its z, the nozzle's set temperature and the part fan (%). */
    class Move(val cell: String, val feature: String, val z: Double, val tempC: Int, val fanPct: Double)
    fun moves(g: String): List<Move> {
        val out = ArrayList<Move>()
        var cell = ""; var feature = ""; var x = 0.0; var y = 0.0; var z = 0.0; var t = 0; var fan = 0.0
        for (line in g.lines()) {
            fun v(c: Char) = Regex(" $c(-?[0-9.]+)").find(line)?.groupValues?.get(1)?.toDouble()
            when {
                line.startsWith("; CELL: ") -> cell = line.removePrefix("; CELL: ").trim()
                line.startsWith(";TYPE:") || line.startsWith("; FEATURE:") -> feature = line.substringAfter(':').trim()
                line.startsWith("M104 ") || line.startsWith("M109 ") -> v('S')?.let { t = it.toInt() }
                line.startsWith("M106 ") -> fan = (v('S') ?: 255.0) / 255.0 * 100
                line.startsWith("M107") -> fan = 0.0
                line.startsWith("G1 ") || line.startsWith("G0 ") || line.startsWith("G2 ") || line.startsWith("G3 ") -> {
                    val nx = v('X') ?: x; val ny = v('Y') ?: y; v('Z')?.let { z = it }
                    val e = v('E')
                    if (e != null && e > 0 && (nx != x || ny != y)) out += Move(cell, feature, z, t, fan)
                    x = nx; y = ny
                }
            }
        }
        return out
    }
    fun run(args: List<String>, configs: List<String> = emptyList()): String {
        val out = d.resolve("${args.hashCode()}.gcode")
        val lines = ArrayList<String>()
        val status = Commands.invoke(args + (cfs + configs).flatMap { listOf("-cf", it) } + own.flatMap { listOf("-cv", it) } + listOf("-o", out.toString()), { lines += it }, { lines += it })
        withClue(lines.joinToString("\n")) { status shouldBe 0 }
        return plymeld.gcode.CommentLines.join(Files.readString(out))   // its long comments joined back
    }
    fun isShelf(c: String) = Regex("""^(waves|as laid) \d+$""").matches(c)

    // the slice: a base block with a shelf 8 mm over air, its underside laid with wave overhangs (the default technique)
    Files.writeString(d.resolve("ledge.stl"), stl(doubleArrayOf(0.0, 0.0, 0.0, 20.0, 10.0, 4.0), doubleArrayOf(0.0, 8.0, 4.0, 20.0, 18.0, 5.2)))
    val sliced = moves(run(listOf("slice", "-cv", "plan.pose=as-given", "-cv", "plan.placement=center", "-m", d.resolve("ledge.stl").toString())))
    val waved = sliced.filter { it.feature == "Wave overhang" }
    val sliceTemp = waved.map { it.tempC }.distinct()
    val sliceFan = waved.map { Math.round(it.fanPct) }.distinct()

    "the slice's wave overhangs: one temperature and fan, the filament's print temperature and part fan" {
        waved.shouldNotBeEmpty()
        sliceTemp shouldBe listOf(207)
        sliceFan shouldBe listOf(60L)
    }

    "the wave shelves alone are written at any minimum layer time, for one shelf or several, with an end g-code that lifts and moves away" {
        val end = d.resolve("end.toml")
        Files.writeString(end, "[hardware.machine.example-corexy]\ngcode.end = \"\"\"\nG1 Z{max_layer_z + 10}\nG1 X150 Y150 E-1.2\nM104 S0\n\"\"\"\n")
        // run() fails where the plate's check refuses it, or a control is not caught
        for ((time, reaches) in listOf("3 s" to "15,20,25,30", "3 s" to "20", "0 s" to "15,20", "30 s" to "15,20")) withClue("$time, $reaches")
            { run(listOf("calibrate", "filament", "--tests", "waves", "--no-level", "--wave-reaches", reaches,
                "-cv", "hardware.filament.pla-white.cooling.layer.time.min=$time"), listOf(end.toString())).contains("G1 X150 Y150") shouldBe true }
    }

    "the plate's wave shelves print at the slice's wave overhangs' temperature and fan; the post beside them at its band's (control)" {
        val text = run(listOf("calibrate", "filament", "--tests", "waves,overhangs", "--temps", "195-215", "--wave-controls", "all"))
        val ms = moves(text)
        val shelves = ms.filter { isShelf(it.cell) }
        shelves.any { it.cell.startsWith("as laid ") } shouldBe true
        shelves.shouldNotBeEmpty()
        shelves.map { it.tempC }.distinct() shouldBe sliceTemp
        shelves.map { Math.round(it.fanPct) }.distinct() shouldBe sliceFan
        text shouldContain ", the shelves at 207 C, fan 60 %"
        // control: on the same layers the post prints at its band's, which is not the shelves'
        val zs = shelves.map { it.z }.toSet()
        val post = ms.filter { it.cell == "post" && it.z in zs }
        post.shouldNotBeEmpty()
        for (p in post) withClue("post at z ${p.z}") { (p.tempC to Math.round(p.fanPct)) shouldNotBe (sliceTemp[0] to sliceFan[0]) }
    }

    // the filament's first-layer temperature: the sample's pla-generic's, its print temperature + 5 C
    val firstC = 212
    /** The moves on the plate's first layer (its lowest z) and those above it. */
    fun firstAndRest(ms: List<Move>): Pair<List<Move>, List<Move>> { val z0 = ms.minOf { it.z }; return ms.partition { it.z == z0 } }

    "the wave shelves alone: the first layer at the filament's first-layer temperature, then one temperature, the slice's, to the last layer; the plate's top the gauges'; no ruler post" {
        val text = run(listOf("calibrate", "filament", "--tests", "waves"))
        val ms = moves(text).filter { it.cell != "prime line" }
        val (first, rest) = firstAndRest(ms)
        first.map { it.tempC }.distinct() shouldBe listOf(firstC)
        rest.map { it.tempC }.distinct() shouldBe sliceTemp
        text shouldContain "; first_layer_temperature = $firstC C, fan off"
        text shouldContain "the layers above it heating to band 1's 207 C, waited for (M109) with the head parked before band 1's first layer"
        ms.filter { isShelf(it.cell) }.map { Math.round(it.fanPct) }.distinct() shouldBe sliceFan
        ms.none { it.cell == "post" } shouldBe true
        // the gauges' steps up stand above the shelves' top (two steps of 1 mm above their 3-layer underside: 1.4 mm higher), and nothing else does
        val shelfTop = ms.filter { it.cell.startsWith("wave shelf ") || isShelf(it.cell) }.maxOf { it.z }
        ms.maxOf { it.z } shouldBe ms.filter { it.cell == "wave gauge" }.maxOf { it.z }
        (ms.maxOf { it.z } - shelfTop) shouldBe (1.4 plusOrMinus 1e-6)
        ms.filter { it.z > shelfTop + 1e-6 }.map { it.cell }.toSet() shouldBe setOf("wave gauge")
        // control: the plate with another test beside them has its post, and bands of other temperatures; its first layer the same
        val both = moves(run(listOf("calibrate", "filament", "--tests", "waves,overhangs", "--temps", "195-215"))).filter { it.cell != "prime line" }
        both.any { it.cell == "post" } shouldBe true
        (both.map { it.tempC }.distinct().size > 1) shouldBe true
        firstAndRest(both).first.map { it.tempC }.distinct() shouldBe listOf(firstC)
    }

    "the banded plate: the first layer at the filament's first-layer temperature, not band 1's; band 1 waited for before its first layer" {
        val text = run(listOf("calibrate", "filament", "--tests", "overhangs", "--temps", "195-215"))
        val ms = moves(text).filter { it.cell != "prime line" }
        val (first, rest) = firstAndRest(ms)
        first.map { it.tempC }.distinct() shouldBe listOf(firstC)
        // band 1, 215 C: waited for (M109) after the bases' last extrusion and before band 1's first
        val ls = text.lines()
        val wait = ls.indexOfFirst { it.startsWith("M109 S215") }
        (wait > ls.indexOfFirst { it.startsWith("M109 S$firstC") }) shouldBe true
        // each extrusion's line and cell: the wait after the bases' last line and before the tests' first
        var cell = ""; val ext = ArrayList<Pair<Int, String>>()
        for ((k, l) in ls.withIndex()) {
            if (l.startsWith("; CELL: ")) cell = l.removePrefix("; CELL: ").trim().removePrefix("adhesion:")
            else if (Regex("G1 X[-0-9.]+ Y[-0-9.]+ E[0-9.]+.*").matches(l)) ext += k to cell
        }
        val lastBase = ext.last { it.second.startsWith("base ") }.first
        val firstTest = ext.first { !it.second.startsWith("base ") && it.second != "post" && it.second != "prime line" }.first
        withClue("the wait for band 1 at line $wait, the bases' last line $lastBase, the tests' first $firstTest") { (wait in lastBase..firstTest) shouldBe true }
        text shouldContain "; first_layer_temperature = $firstC C, fan off (the filament's first-layer temperature: hardware.filament.pla-white.temperature.first_layer = filament.temperature.print + 5 C"
        // control: band 1's temperature is not the first layer's, so the two are told apart
        rest.map { it.tempC }.max() shouldBe 215
    }

    "the banded plate's first layer takes a first-layer window read at its own temperature, not band 1's (control)" {
        // a window for the sample's plate and nozzle: one reading at the first layer's temperature, or only at band 1's
        val w = "hardware.filament.pla-white.first_layer.window.textured-pei"
        fun plate(readAtC: Int): Pair<String, String> {
            val out = d.resolve("window-$readAtC.gcode"); val lines = ArrayList<String>()
            val window = listOf("$w.bore=0.4 mm", "$w.\"$readAtC C\".height.min=0.28 mm", "$w.\"$readAtC C\".speed.max=50 mm/s")
            val status = Commands.invoke(listOf("calibrate", "filament", "--tests", "overhangs", "--temps", "195-215") + cfs.flatMap { listOf("-cf", it) } +
                (own + window).flatMap { listOf("-cv", it) } + listOf("-o", out.toString()), { lines += it }, { lines += it })
            withClue(lines.joinToString("\n")) { status shouldBe 0 }
            // the messages as one text, their wrapped lines rejoined
            return plymeld.gcode.CommentLines.join(Files.readString(out)) to lines.joinToString("\n").replace("\n  ", " ")
        }
        // at the first layer's temperature: used, its height and speed the plate's first layer's, and no warning about it
        val (used, usedSaid) = plate(firstC)
        used shouldContain "; first_layer_height = 0.28 mm"
        withClue(usedSaid) { usedSaid shouldContain "first layer 0.28 mm thick"; usedSaid shouldContain "at 50 mm/s"; usedSaid.contains("outside that: not used") shouldBe false }
        val z0 = moves(used).filter { it.cell != "prime line" }.minOf { it.z }
        z0 shouldBe 0.28
        // control: read only at band 1's temperature, as a first layer at band 1's would have taken it: not used now, the
        // warning naming the temperature the first layer prints at and where it comes from
        val (notUsed, notSaid) = plate(215)
        notUsed shouldContain "; first_layer_height = 0.2 mm"
        withClue(notSaid) {
            // the value the plate set, as the plate's, and how the filament worked it out: its formula and the value it read
            notSaid shouldContain "the first layer prints at $firstC C (hardware.filament.pla-white.temperature.first_layer, plymeld calibrate (the filament's first-layer temperature: " +
                "hardware.filament.pla-white.temperature.first_layer = filament.temperature.print + 5 C, bundled "
            notSaid shouldContain "; with hardware.filament.pla-white.temperature.print = 207 C, command line --config-value 'hardware.filament.pla-white.temperature.print=207 C')"
            notSaid shouldContain "outside that: not used"
            // not band 1's, which the window was read at
            notSaid.contains("the first layer prints at 215 C") shouldBe false
        }
    }
})
