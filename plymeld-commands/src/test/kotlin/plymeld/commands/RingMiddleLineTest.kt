package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.config.ConfigStack
import java.nio.file.Files

/**
 * A band between wall loops whose leftover hovers at two inner lines wide (Walls.arachne's thick leftovers): a tube 40 mm
 * across whose hole sits 0.02 mm off its middle, so the band between the walls round the outside and the walls round the
 * hole is a few microns over or under that width round the tube, as a band between two faceted outlines is. The band gets
 * one middle line, closed round it, on every layer, and the slice passes the pre-print check (each spot a few microns
 * over the width, a piece of infill area a fraction of a millimeter long that no infill line lands in, was a hole inside
 * the walls and cut the middle line open). Controls: the check refuses the same file with a millimeter of the middle line
 * taken out (made a travel); and a band wider than that by more than the beads' reach past the walls' bands and the slicing
 * tolerance a side keeps its infill (Walls.arachne, DECISIONS 89).
 */
class RingMiddleLineTest : StringSpec({
    val session = SliceSession()
    /** A tube [ro] round, its band [width] wide, its hole [e] off the middle along x, [h] tall, of [n] facets a circle. */
    fun tube(ro: Double, width: Double, e: Double, h: Double, n: Int = 360): List<DoubleArray> {
        val cx = 125.0; val cy = 125.0; val ri = ro - width
        fun o(k: Int) = doubleArrayOf(cx + ro * Math.cos(2 * Math.PI * k / n), cy + ro * Math.sin(2 * Math.PI * k / n))
        fun i(k: Int) = doubleArrayOf(cx + e + ri * Math.cos(2 * Math.PI * k / n), cy + ri * Math.sin(2 * Math.PI * k / n))
        fun v(p: DoubleArray, z: Double) = doubleArrayOf(p[0], p[1], z)
        fun t(a: DoubleArray, b: DoubleArray, c: DoubleArray) = a + b + c
        val out = ArrayList<DoubleArray>()
        for (k in 0 until n) {
            val o0 = o(k); val o1 = o(k + 1); val i0 = i(k); val i1 = i(k + 1)
            out += t(v(o0, h), v(o1, h), v(i1, h)); out += t(v(o0, h), v(i1, h), v(i0, h))
            out += t(v(o0, 0.0), v(i1, 0.0), v(o1, 0.0)); out += t(v(o0, 0.0), v(i0, 0.0), v(i1, 0.0))
            out += t(v(o0, 0.0), v(o1, 0.0), v(o1, h)); out += t(v(o0, 0.0), v(o1, h), v(o0, h))
            out += t(v(i0, 0.0), v(i1, h), v(i1, 0.0)); out += t(v(i0, 0.0), v(i0, h), v(i1, h))
        }
        return out
    }
    fun slice(width: Double): SliceSession.Written {
        val d = Files.createTempDirectory("plymeld-ring")
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        // layers 0.11 mm thick: the walls' spacing, and so the band's leftover, for that height
        Files.writeString(d.resolve("more.toml"), "[plan]\ntechnique.flat.layer.height = \"0.11 mm\"\n")
        Files.writeString(d.resolve("tube.stl"), TechniqueSamples.stl(tube(20.0, width, 0.02, 1.2)))
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "more.toml"), emptyList(), d), listOf(d.resolve("tube.stl")), null) { }
        return session.write(pr, d.resolve("tube.gcode"), { })
    }
    fun problems(w: SliceSession.Written, text: String = w.text) =
        session.check(SliceSession.Written(w.pr, w.plan, w.setup, w.output, text, w.partTools, w.prediction, w.reused), { }).problems

    /** One extruding move: the file's line, its layer's mark, its feature and width, its ends (mm). */
    class Move(val line: Int, val z: String, val type: String, val width: Double, val x0: Double, val y0: Double, val x1: Double, val y1: Double)
    fun moves(text: String): List<Move> {
        val out = ArrayList<Move>(); var x = Double.NaN; var y = Double.NaN; var z = ""; var type = ""; var width = 0.0
        for ((k, l) in text.lines().withIndex()) {
            if (l.startsWith(";Z:")) z = l.substring(3)
            if (l.startsWith(";TYPE:")) type = l.substring(6)
            if (l.startsWith(";WIDTH:")) width = l.substring(7).toDouble()
            if (!l.startsWith("G1 ") && !l.startsWith("G0 ")) continue
            var nx = x; var ny = y; var e = 0.0
            for (t in l.substringBefore(';').trim().split(' ').drop(1)) when (t[0]) { 'X' -> nx = t.substring(1).toDouble(); 'Y' -> ny = t.substring(1).toDouble(); 'E' -> e = t.substring(1).toDouble() }
            if (e > 0 && !x.isNaN() && (nx != x || ny != y)) out += Move(k, z, type, width, x, y, nx, ny)
            x = nx; y = ny
        }
        return out
    }
    // the middle line: the walls' lines wider than one and a half inner lines (0.44 mm here)
    fun middle(m: Move) = (m.type == "Inner wall" || m.type == "Outer wall") && m.width > 0.66

    val hovering by lazy { slice(3.38) }

    "a band whose leftover hovers at two inner lines gets one closed middle line on every layer, and the slice passes the pre-print check" {
        val p = problems(hovering)
        withClue(p.joinToString("\n")) { p.shouldBeEmpty() }
        val byLayer = moves(hovering.text).filter { middle(it) }.groupBy { it.z }
        // every layer above the first (laid at its own width) has its middle line, its run's two ends meeting
        byLayer.size shouldBeGreaterThan 8
        for ((z, ms) in byLayer) withClue("layer $z") {
            val runs = ArrayList<MutableList<Move>>()
            for (m in ms) if (runs.isNotEmpty() && runs.last().last().line == m.line - 1) runs.last().add(m) else runs.add(arrayListOf(m))
            runs.size shouldBe 1
            val r = runs.single()
            (Math.hypot(r.last().x1 - r.first().x0, r.last().y1 - r.first().y0) < 0.01) shouldBe true
        }
    }

    "control: the same file with a millimeter of the middle line taken out (made a travel) is refused" {
        val ms = moves(hovering.text)
        val layer = ms.filter { middle(it) }.map { it.z }.distinct()[4]
        val first = ms.first { middle(it) && it.z == layer }
        val cut = ms.filter { m -> middle(m) && m.z == layer && Math.hypot(m.x0 - first.x0, m.y0 - first.y0) < 1.0 && Math.hypot(m.x1 - first.x0, m.y1 - first.y0) < 1.0 }
            .map { it.line }.toHashSet()
        cut.size shouldBeGreaterThan 0
        val text = hovering.text.lines().mapIndexed { k, l -> if (k in cut) l.substringBefore(';').trim().split(' ').filter { it[0] != 'E' }.joinToString(" ") else l }.joinToString("\n")
        problems(hovering, text).any { "a hole inside the walls" in it } shouldBe true
    }

    "control: a band wider than two inner lines by more than the beads' reach and the slicing tolerance a side keeps its infill" {
        val wide = slice(3.6)
        val p = problems(wide)
        withClue(p.joinToString("\n")) { p.shouldBeEmpty() }
        moves(wide.text).filter { it.type == "Sparse infill" || it.type == "Internal solid infill" }.shouldNotBeEmpty()
    }
})
