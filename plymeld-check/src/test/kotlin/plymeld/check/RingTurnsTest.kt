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
 * A top in round rings (concentric-inside-out) lays no stretch over an earlier one: no piece of SurfaceFill.circles turns more
 * than once round its middle, in the spirals its whole rings are laid as (SurfaceFill.spirals) no turn lies on the one before,
 * and in a written file no path meets itself again. A circle whose first and last points, worked
 * out apart, rounded to two points a micron from each other read as an arc of almost no angle, and was run on over its own
 * whole length: one path of two turns at full flow, a raised ring. It takes a middle half way between two microns (a box an
 * odd number of microns wide), so every shape is read with its middle there and on a whole micron.
 *
 * The shapes: ovals, stadiums, and rounded rectangles, five sizes, each at three spacings (the lines of thicker and thinner
 * layers). Read by plain geometry: the angle a piece sweeps round the middle; how far apart a path's crossings of a ray from
 * the middle lie, and by how much its beads lie over each other there. In written files (discs with a waved edge too) the
 * spirals leave no ground bare that the same tops laid in rings do not. Controls: a circle gone round twice reads two turns
 * and its whole width, and the file's own ring laid twice reads crossings on each other.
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
    /** As near the middle (um) a ray may meet a spiral's first chord twice: its start is a point there, rounded to microns. */
    val MIDDLE = 40.0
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

    "laid as spirals, no turn lies on the one before past what the narrowing end may, on ovals, stadiums, and rounded rectangles, with and without a round hole; control: a ring gone round twice does by its whole width" {
        /** The most two neighboring crossings of the path [xy], [ws] wide at its points, with rays from ([cx], [cy]) lie over each other; past a spiral's first chord. */
        fun over(xy: List<Long>, ws: List<Long>, cx: Double, cy: Double): Double = (0 until 48).maxOf { i ->
            val q = 2 * Math.PI * (i + 0.37) / 48; val ux = Math.cos(q); val uy = Math.sin(q); val at = ArrayList<Pair<Double, Double>>()
            for (k in 0 until xy.size / 2 - 1) { val x0 = xy[2 * k] - cx; val y0 = xy[2 * k + 1] - cy; val x1 = xy[2 * k + 2] - cx; val y1 = xy[2 * k + 3] - cy
                val c0 = ux * y0 - uy * x0; val c1 = ux * y1 - uy * x1; if ((c0 < 0) == (c1 < 0)) continue
                val u = c0 / (c0 - c1); val r = ux * (x0 + (x1 - x0) * u) + uy * (y0 + (y1 - y0) * u); if (r > MIDDLE) at += r to ws[k] + (ws[k + 1] - ws[k]) * u }
            at.sortedBy { it.first }.zipWithNext { (r0, w0), (r1, w1) -> (w0 + w1) / 2 - (r1 - r0) }.maxOrNull() ?: 0.0 }
        var spirals = 0; var rings = 0; var steps = 0; var most = 0.0; val wrong = ArrayList<String>()
        for (kind in 0..2) for ((a, b) in listOf(38.5 to 20.0, 12.0 to 7.0, 25.0 to 25.0, 30.0 to 11.0, 16.0 to 14.0)) for (s in listOf(397L, 420L, 450L)) for (half in listOf(false, true)) for (hole in listOf(0.0, 2.0, 2.15, 2.3)) {
            fun um(p: List<DoubleArray>) = Polygon(p.flatMap { listOf(Math.round(it[0] * 1000), Math.round(it[1] * 1000)) }.toLongArray())
            val region = um(moved(shape(kind, a, b), half)).let { o -> if (hole == 0.0) listOf(o) else plymeld.geom.Booleans.difference(listOf(o), listOf(um(Shapes.ellipse(0.0, 0.0, hole, hole, 120)))) }
            val w = s + 20; val keep = 124L; val tol = 12L
            val clipped = Offset.offset(region, -200); val bd = clipped[0].bounds(); val cx = (bd[0] + bd[2]) / 2.0; val cy = (bd[1] + bd[3]) / 2.0
            // (a full line's side at the reach where its center is at the region's edge, less the tolerance, as the planner's)
            val made = SurfaceFill.circles(clipped, s, 2 * w, w, Offset.offset(clipped, w / 2 - tol), 0.25, tol, keep)
            val laid = SurfaceFill.spirals(made, clipped, s, 2 * s, w, 0.25, tol, 2 * w, w)
            // the pieces of a spiral as the one path they are laid as
            var xy = ArrayList<Long>(); var ws = ArrayList<Long>(); val paths = ArrayList<Pair<List<Long>, List<Long>>>()
            for (p in laid) { if (p.arc != null || !p.step) { if (xy.isNotEmpty()) paths += xy to ws; xy = ArrayList(); ws = ArrayList() }
                if (p.arc == null && !p.closed) { xy += p.xy.toList(); ws += p.widths?.toList() ?: List(p.xy.size / 2) { w } } }
            if (xy.isNotEmpty()) paths += xy to ws
            if (made.count { it.closed } < 2) continue
            spirals += paths.size; if (paths.isEmpty()) rings++
            // steps from ring to ring: none, along an uneven wall either
            for ((p, _) in paths) steps += (1 until p.size / 2).count { k -> val r0 = Math.hypot(p[2 * k - 2] - cx, p[2 * k - 1] - cy); val r1 = Math.hypot(p[2 * k] - cx, p[2 * k + 1] - cy)
                maxOf(r0, r1) > 1.5 * s && Math.abs(r1 - r0) > maxOf(60.0, 0.5 * Math.hypot((p[2 * k] - p[2 * k - 2]).toDouble(), (p[2 * k + 1] - p[2 * k - 1]).toDouble())) }
            // what neighbors share (20 um here), and no more than is read as laid twice: the floor, and the tolerance a side
            for ((p, q) in paths) { val o = over(p, q, cx, cy); most = maxOf(most, o); if (o > 20 + keep + 2 * tol) wrong += "${names[kind]} ${2 * a} x ${2 * b} mm, hole $hole, spacing $s, middle $cx, $cy: %.0f um over the turn before".format(java.util.Locale.ROOT, o) }
        }
        println("$spirals spirals read, $rings shapes with none, $steps steps to a ring along an uneven wall; the most a turn lies over the one before: %.0f um".format(java.util.Locale.ROOT, most))
        withClue(wrong.joinToString("\n")) { wrong.shouldBeEmpty() }
        (spirals > 300 && rings == 0) shouldBe true
        steps shouldBe 0
        val round = List(2 * 145) { i -> val q = 2 * Math.PI * (i / 2) / 72; Math.round(5_000 * (if (i % 2 == 0) Math.cos(q) else Math.sin(q))) }
        (over(round, List(145) { 420L }, 0.0, 0.0) > 419) shouldBe true
    }

    "in the files, the spirals leave no ground bare that rings do not, wider or more, on ovals, stadiums, rounded rectangles, and discs with a waved edge, with and without a round hole; control: with no line wider than a line one of each leaves more" {
        var worst = 0.0; var least = 0.0; var caught = 0; var read = 0; var thin = 0; var wide = 0.0; val wrong = ArrayList<String>(); val steps = ArrayList<String>()
        val sizes = listOf(38.5 to 20.0, 12.0 to 7.0, 25.0 to 25.0, 30.0 to 11.0, 16.0 to 14.0)
        for (kind in 0..3) for ((n, size) in sizes.withIndex()) {
            val (a, b) = size; val h = if ((kind + n) % 2 == 0) 0.08 else 0.2; val hole = if (n % 2 == 0) 2.15 else 0.0
            val r = 5.0 + 3.13 * n
            val outline = if (kind < 3) moved(shape(kind, a, b), n % 2 == 0) else List(720) { i -> val q = 2 * Math.PI * i / 720; val d = r + 0.04 * (1 + n % 2) * Math.cos(5 * q); doubleArrayOf(d * Math.cos(q), d * Math.sin(q)) }
            val region = Shapes.um(outline.map { doubleArrayOf(it[0] + Models.CX, it[1] + Models.CY) }).let { o -> if (hole == 0.0) listOf(o) else plymeld.geom.Booleans.difference(listOf(o), listOf(Shapes.um(Shapes.ellipse(Models.CX, Models.CY, hole, hole, 120)))) }
            val bd = region.maxBy { Math.abs(it.signedAreaMm2()) }.bounds(); val cx = (bd[0] + bd[2]) / 2000.0; val cy = (bd[1] + bd[3]) / 2000.0
            val rig = Slicing.Rig("rings", Slicing.TWO_TOOLS.values + ("plan.technique.flat.layer.height" to "$h mm"), twoTools = true, layerMm = h)
            fun top(spiral: Boolean): Pair<WallCoverage.Layer, Double> {
                plymeld.core.Planner.ringSpirals = spiral
                val w = try { Slicing.write(listOf(Shapes.slabs(listOf(0.0, 5 * h)) { region }), rig, "plan.layer.top.pattern" to "concentric-inside-out") } finally { plymeld.core.Planner.ringSpirals = true }
                if (spiral) { val c = Slicing.checked(w); if (c.laidTwice.spots > 0 || c.problems.isNotEmpty()) wrong += "kind $kind size $n: laid twice ${c.laidTwice.spots} ${c.problems}" }
                val st = plymeld.model.SliceSettings.of(w.setup)
                return WallCoverage.read(w.g, st.filamentDiameterMm, st.flowRatio).layers.last { l -> l.segs.any { it.feature == "Top surface" } } to st.topWidthUm / 1000.0
            }
            val (now, line) = top(true); val (rings, _) = top(false)
            fun bare(l: List<WallCoverage.Seg>) = Bare.rays(l, region, cx, cy, 1.0) { it.feature == "Top surface" }
            val x = bare(now.segs); val y = bare(rings.segs)
            val z = bare(now.segs.map { s -> if (s.feature != "Top surface" || s.w <= line + 0.002) s else WallCoverage.Seg(s.x0, s.y0, s.x1, s.y1, line, s.feature, s.tool, s.path, s.s0, s.move) })
            read++; worst = maxOf(worst, x.widestMm - y.widestMm); least = maxOf(least, x.widestMm); wide = maxOf(wide, now.segs.filter { it.feature == "Top surface" }.maxOf { it.w } / line)
            // (in 0.08 mm layers: in thicker ones the beads' round sides cover most of what a tip leaves)
            if (h < 0.1) { thin++; if (z.widestMm > y.widestMm + 2e-3 || z.mm2 > y.mm2 * 1.01 + 0.01) caught++ }
            val here = now.segs.count { s -> s.feature == "Top surface" && s.length < 0.6 && Math.abs(Math.hypot(s.x1 - cx, s.y1 - cy) - Math.hypot(s.x0 - cx, s.y0 - cy)) > 0.6 * s.length && s.length > 0.2 }
            if (here > 0) steps += "${if (kind < 3) names[kind] else "waved disc"} $n"
            println("bare: ${if (kind < 3) names[kind] else "waved disc"} $n, hole $hole, $h mm layers: spiral $x | rings $y | no wider than a line $z")
            // (where a circle's chords fall moves its side by a few microns: one ring's own gap at a wall reads up to 4 um wider on one side than on the other)
            if (x.widestMm > y.widestMm + 2e-3 || x.mm2 > y.mm2 * 1.01 + 0.01) wrong += "kind $kind size $n: spiral $x, rings $y"
        }
        println("bare over $read tops: the spirals' widest %.4f mm, at most %.4f more than the rings'; the widest line %.2f of the top's; steps $steps; the control caught $caught of $thin".format(java.util.Locale.ROOT, least, worst, wide))
        withClue(wrong.joinToString("\n")) { wrong.shouldBeEmpty() }
        // (all but one, whose rings leave more themselves along its wall)
        (caught >= thin - 1 && thin >= 10) shouldBe true
        // (the smallest disc has no room between its edge and its hole for a spiral's two ends: rings)
        steps shouldBe listOf("waved disc 0")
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
         * The closest two crossings of one path along a ray from the middle ([cx], [cy]), over rays all round.
         */
        fun closest(paths: List<List<Seg>>, cx: Double, cy: Double): Double = paths.minOf { p -> (0 until 80).minOf { i ->
            val q = -Math.PI * (i + 0.37) / 40; val ux = Math.cos(q); val uy = Math.sin(q)
            val at = p.mapNotNull { s -> val c0 = ux * (s.y0 - cy) - uy * (s.x0 - cx); val c1 = ux * (s.y1 - cy) - uy * (s.x1 - cx)
                if ((c0 < 0) == (c1 < 0)) null else { val u = c0 / (c0 - c1); (ux * (s.x0 + (s.x1 - s.x0) * u - cx) + uy * (s.y0 + (s.y1 - s.y0) * u - cy)).takeIf { it > MIDDLE / 1000 } } }.sorted()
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
