package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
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
 * shelves alone: one temperature from the first layer to the last, the plate's top the shelves' top, no ruler post.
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
    fun run(args: List<String>): String {
        val out = d.resolve("${args.hashCode()}.gcode")
        val lines = ArrayList<String>()
        val status = Commands.invoke(args + cfs.flatMap { listOf("-cf", it) } + own.flatMap { listOf("-cv", it) } + listOf("-o", out.toString()), { lines += it }, { lines += it })
        withClue(lines.joinToString("\n")) { status shouldBe 0 }
        return Files.readString(out)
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

    "the plate's wave shelves print at the slice's wave overhangs' temperature and fan; the post beside them at its band's (control)" {
        val text = run(listOf("calibrate", "filament", "--tests", "waves,overhangs", "--temps", "195-215"))
        val ms = moves(text)
        val shelves = ms.filter { isShelf(it.cell) }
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

    "the wave shelves alone: one temperature, the slice's, from the first layer to the last; the plate's top the shelves'; no ruler post" {
        val text = run(listOf("calibrate", "filament", "--tests", "waves"))
        val ms = moves(text).filter { it.cell != "prime line" }
        ms.map { it.tempC }.distinct() shouldBe sliceTemp
        ms.filter { isShelf(it.cell) }.map { Math.round(it.fanPct) }.distinct() shouldBe sliceFan
        ms.none { it.cell == "post" } shouldBe true
        ms.maxOf { it.z } shouldBe ms.filter { it.cell == "wave shelf" || isShelf(it.cell) }.maxOf { it.z }
        // control: the plate with another test beside them has its post, and bands of other temperatures
        val both = moves(run(listOf("calibrate", "filament", "--tests", "waves,overhangs", "--temps", "195-215"))).filter { it.cell != "prime line" }
        both.any { it.cell == "post" } shouldBe true
        (both.map { it.tempC }.distinct().size > 1) shouldBe true
    }
})
