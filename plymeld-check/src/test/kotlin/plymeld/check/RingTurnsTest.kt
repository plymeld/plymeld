package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Models
import plymeld.check.catalog.Shapes
import plymeld.check.catalog.Slicing
import plymeld.core.SurfaceFill
import plymeld.geom.Offset
import plymeld.geom.Polygon

/**
 * A ring of a top in round rings (concentric-inside-out) is laid once: no piece of SurfaceFill.circles turns more than once
 * round its middle, and in a written file no ring's path meets itself again. A circle whose first and last points, worked
 * out apart, rounded to two points a micron from each other read as an arc of almost no angle, and was run on over its own
 * whole length: one path of two turns at full flow, a raised ring. It takes a middle half way between two microns (a box an
 * odd number of microns wide), so every shape is read with its middle there and on a whole micron.
 *
 * The shapes: ovals, stadiums, and rounded rectangles, five sizes, each at three spacings (the lines of thicker and thinner
 * layers). Read by plain geometry: the angle a piece sweeps round the middle; in a file, how far apart a path's crossings
 * of a ray from the middle lie. Controls: a circle gone round twice reads two turns, and the file's own ring laid twice
 * reads crossings on each other.
 */
class RingTurnsTest : StringSpec({
    /** Shape [kind] (0 an oval, 1 a stadium, 2 a rounded rectangle), [a] by [b] mm from its middle to its sides, round (0, 0), mm. */
    fun shape(kind: Int, a: Double, b: Double): List<DoubleArray> {
        if (kind == 0) return Shapes.ellipse(0.0, 0.0, a, b, n = 240)
        val c = if (kind == 1) minOf(a, b) else minOf(a, b) * 0.4
        return (0 until 240).map { k -> val t = 2 * Math.PI * (k + 0.5) / 240
            doubleArrayOf(Math.signum(Math.cos(t)) * (a - c) + c * Math.cos(t), Math.signum(Math.sin(t)) * (b - c) + c * Math.sin(t)) }
    }
    val names = listOf("oval", "stadium", "rounded rectangle")
    /** [half]: its right side (and its back) a micron further out, so its box's middle lies half way between two microns. */
    fun moved(p: List<DoubleArray>, half: Boolean) = p.map { q -> doubleArrayOf(q[0] + (if (half && q[0] > 0) 0.001 else 0.0), q[1] + (if (half && q[1] > 0) 0.001 else 0.0)) }
    /** The turns [xy] makes round ([cx], [cy]). */
    fun turns(xy: LongArray, closed: Boolean, cx: Double, cy: Double): Double {
        val m = xy.size / 2; var t = 0.0
        for (k in 0 until if (closed) m else m - 1) { val j = (k + 1) % m
            t += Math.IEEEremainder(Math.atan2(xy[2 * j + 1] - cy, xy[2 * j] - cx) - Math.atan2(xy[2 * k + 1] - cy, xy[2 * k] - cx), 2 * Math.PI) }
        return Math.abs(t) / (2 * Math.PI)
    }

    "no ring turns more than once round its middle, on ovals, stadiums, and rounded rectangles; control: a ring gone round twice reads two turns" {
        var rings = 0; val wrong = ArrayList<String>()
        for (kind in 0..2) for ((a, b) in listOf(38.5 to 20.0, 12.0 to 7.0, 25.0 to 25.0, 30.0 to 11.0, 16.0 to 14.0)) for (s in listOf(397L, 420L, 450L)) for (half in listOf(false, true)) {
            val region = listOf(Polygon(moved(shape(kind, a, b), half).flatMap { listOf(Math.round(it[0] * 1000), Math.round(it[1] * 1000)) }.toLongArray()))
            val w = s + 20
            val clipped = Offset.offset(region, -200)
            val bd = clipped[0].bounds(); val cx = (bd[0] + bd[2]) / 2.0; val cy = (bd[1] + bd[3]) / 2.0
            val pieces = SurfaceFill.circles(clipped, s, 2 * w, w, Offset.offset(region, 50), 0.25, 12)
            val whole = pieces.count { it.closed }
            rings += whole
            for (p in pieces) { val t = turns(p.xy, p.closed, cx, cy)
                if (t > 1 + 1e-6) wrong += "${names[kind]} ${2 * a} x ${2 * b} mm, spacing $s, middle $cx, $cy: a ring ${Math.round(Math.hypot(p.xy[0] - cx, p.xy[1] - cy))} um out turns %.3f times".format(java.util.Locale.ROOT, t) }
            withClue("${names[kind]} ${2 * a} x ${2 * b} mm, spacing $s") { (whole > 10) shouldBe true }
        }
        println("$rings whole rings read, ${wrong.size} of more than a turn${wrong.take(3)}")
        withClue(wrong.joinToString("\n")) { wrong.shouldBeEmpty() }
        val round = LongArray(2 * 145) { i -> val q = 2 * Math.PI * (i / 2) / 72; Math.round(5_000 * (if (i % 2 == 0) Math.cos(q) else Math.sin(q))) }
        (Math.abs(turns(round, false, 0.0, 0.0) - 2) < 1e-6) shouldBe true
    }

    "in the files, no ring's path meets itself again, and the check finds nothing laid twice; control: a ring laid twice does both" {
        class Seg(val x0: Double, val y0: Double, val x1: Double, val y1: Double)
        /** Per layer and top-surface path of [g]: its moves. */
        fun tops(g: String): List<List<Seg>> {
            val out = ArrayList<ArrayList<Seg>>(); var last: TechniqueRender.Move? = null
            for (m in TechniqueRender.read(g).moves) { if (m.feature == "Top surface") {
                val p = last
                if (p == null || p.feature != m.feature || p.layer != m.layer || Math.hypot(p.x1 - m.x0, p.y1 - m.y0) > 1e-6) out += ArrayList<Seg>()
                out.last() += Seg(m.x0, m.y0, m.x1, m.y1) }
                last = m }
            return out
        }
        /**
         * The closest two crossings of one path along a ray from the middle ([cx], [cy]), over rays on the side away from the
         * rings' back, where the steps between joined rings lie.
         */
        fun closest(paths: List<List<Seg>>, cx: Double, cy: Double): Double = paths.minOf { p -> (0 until 40).minOf { i ->
            val q = -Math.PI * (i + 0.37) / 40; val ux = Math.cos(q); val uy = Math.sin(q)
            val at = p.mapNotNull { s -> val c0 = ux * (s.y0 - cy) - uy * (s.x0 - cx); val c1 = ux * (s.y1 - cy) - uy * (s.x1 - cx)
                if ((c0 < 0) == (c1 < 0)) null else { val u = c0 / (c0 - c1); (ux * (s.x0 + (s.x1 - s.x0) * u - cx) + uy * (s.y0 + (s.y1 - s.y0) * u - cy)).takeIf { it > 0 } } }.sorted()
            at.zipWithNext { r0, r1 -> r1 - r0 }.minOrNull() ?: Double.MAX_VALUE } }
        for (h in listOf(0.08, 0.2)) for (kind in 0..2) {
            val outline = moved(shape(kind, 25.0, 17.0), true).map { doubleArrayOf(it[0] + Models.CX, it[1] + Models.CY) }
            val rig = Slicing.Rig("rings", Slicing.ONE_TOOL.values + ("plan.technique.flat.layer.height" to "$h mm"), twoTools = false, layerMm = h)
            val w = Slicing.write(listOf(Shapes.prism(outline, 0.0, 3 * h)), rig, "plan.layer.top.pattern" to "concentric-inside-out")
            val b = w.plan.parts[0].bounds(); val cx = (b[0] + b[3]) / 2.0; val cy = (b[1] + b[4]) / 2.0
            val paths = tops(w.g); val near = closest(paths, cx, cy)
            val c = Slicing.checked(w)
            println("${names[kind]}, $h mm layers: ${paths.size} top paths, crossings no closer than %.3f mm; laid twice ${c.laidTwice.spots}; ${c.problems}".format(java.util.Locale.ROOT, near))
            // no closer than a quarter of the top's line (neighboring rings lie most of a line apart, a narrowed one half)
            withClue("${names[kind]}, $h mm layers") {
                (near > plymeld.model.SliceSettings.of(w.setup).topWidthUm / 4000.0) shouldBe true
                c.laidTwice.spots shouldBe 0
                c.problems.shouldBeEmpty()
            }
            // control: the longest top path's moves written again after it, without stopping
            val lines = w.g.lines(); val starts = lines.indices.filter { lines[it].startsWith(";TYPE:Top surface") || lines[it].startsWith("; FEATURE: Top surface") }
            fun run(i: Int): IntRange { var a = i; while (!(lines[a].startsWith("G1 ") && " E" in lines[a] && (" X" in lines[a] || " Y" in lines[a]) && " E-" !in lines[a])) a++
                var e = a; while (e + 1 < lines.size && lines[e + 1].let { it.startsWith("G1 ") && " E" in it && (" X" in it || " Y" in it) && " E-" !in it }) e++
                return a..e }
            val r = starts.map { run(it) }.maxBy { it.last - it.first }
            // (a move along one axis writes that one alone: the other as last written)
            fun last(i: Int, c: Char): Double { var k = i; while (true) { lines[k].takeIf { it.startsWith("G1 ") }?.split(" ")?.firstOrNull { it.startsWith(c) }?.let { return it.drop(1).toDouble() }; k-- } }
            fun xy(i: Int) = last(i, 'X') to last(i, 'Y')
            // its outermost turn: back from its end until it comes round to its last point
            val (ex, ey) = xy(r.last); var from = r.last - 10
            while (from > r.first && xy(from).let { (x, y) -> Math.hypot(x - ex, y - ey) } > 0.25) from--
            val doubled = (lines.subList(0, r.last + 1) + lines.subList(from + 1, r.last + 1) + lines.subList(r.last + 1, lines.size)).joinToString("\n")
            val again = closest(tops(doubled), cx, cy); val found = Slicing.checked(w, doubled).laidTwice
            println("   control: %.3f mm; ${found.words()}".format(java.util.Locale.ROOT, again))
            (again < 0.01) shouldBe true
            (found.spots > 0) shouldBe true
        }
    }
})
