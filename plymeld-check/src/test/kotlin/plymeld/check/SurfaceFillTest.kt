package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import plymeld.core.SurfaceFill
import plymeld.geom.Polygon

private fun rect(x0: Double, y0: Double, x1: Double, y1: Double, hole: Boolean = false): Polygon {
    fun u(v: Double) = Math.round(v * 1000)
    val ccw = longArrayOf(u(x0), u(y0), u(x1), u(y0), u(x1), u(y1), u(x0), u(y1))
    return if (!hole) Polygon(ccw) else Polygon(longArrayOf(u(x0), u(y0), u(x0), u(y1), u(x1), u(y1), u(x1), u(y0)))
}

private fun lengthMm(xy: LongArray, closed: Boolean): Double {
    val m = xy.size / 2; val segs = if (closed) m else m - 1
    return (0 until segs).sumOf { k -> val j = (k + 1) % m; Math.hypot((xy[2 * j] - xy[2 * k]).toDouble(), (xy[2 * j + 1] - xy[2 * k + 1]).toDouble()) } / 1000
}

/** Concentric and Archimedean-chords fills (patterns a 3MF project can set per part), checked against plain geometry. */
class SurfaceFillTest : StringSpec({
    "concentric: 10 loops in a 20 x 10 rectangle at 0.5 mm, covering its area" {
        val loops = SurfaceFill.concentric(listOf(rect(0.0, 0.0, 20.0, 10.0)), 500)
        loops.size shouldBe 10                                              // insets 0.25, 0.75 ... 4.75 of a 5 mm half-height
        (loops.sumOf { lengthMm(it.xy, true) } * 0.5) shouldBe (200.0 plusOrMinus 200.0 * 0.05)
        for (lp in loops) for (k in 0 until lp.size) { (lp.x(k) in 0..20_000) shouldBe true; (lp.y(k) in 0..10_000) shouldBe true }
    }

    "archimedean chords: covers a square with a hole, stays inside it, and leaves the hole empty" {
        val region = listOf(rect(0.0, 0.0, 20.0, 20.0), rect(7.0, 7.0, 13.0, 13.0, hole = true))
        val lines = SurfaceFill.archimedeanChords(region, 400, 800)
        (lines.sumOf { lengthMm(it, false) } * 0.4) shouldBe (364.0 plusOrMinus 364.0 * 0.05)
        var inHole = 0; var outside = 0
        for (pl in lines) for (k in 0 until pl.size / 2) {
            val x = pl[2 * k]; val y = pl[2 * k + 1]
            if (x < -1 || x > 20_001 || y < -1 || y > 20_001) outside++
            if (x in 7_001..12_999 && y in 7_001..12_999) inHole++
        }
        outside shouldBe 0
        inHole shouldBe 0
        // control: without the hole the same spiral does go through the middle
        val full = SurfaceFill.archimedeanChords(listOf(rect(0.0, 0.0, 20.0, 20.0)), 400, 800)
        val middle = full.sumOf { pl -> (0 until pl.size / 2).count { k -> pl[2 * k] in 7_001..12_999 && pl[2 * k + 1] in 7_001..12_999 } }
        (middle > 0) shouldBe true
    }

    // concentric rings centered around the center, not the nearest hole
    "concentric, cut: rings follow the OUTER edge only, cut at an off-center hole; control: plain concentric wraps the hole" {
        // the hole off the 0.5 mm grid, so rings wrapped around it cannot land on the outer-edge levels by chance
        val region = listOf(rect(0.0, 0.0, 40.0, 40.0), rect(24.1, 16.1, 30.1, 22.1, hole = true))
        /** How far (mm) a point is off the nearest ring level: rings sit at 0.25, 0.75, ... mm from the square's edge. */
        fun offLevel(x: Long, y: Long): Double {
            val d = minOf(x, 40_000 - x, y, 40_000 - y) / 1000.0
            val k = Math.round((d - 0.25) / 0.5)
            return Math.abs(d - (0.25 + 0.5 * k))
        }
        val pieces = SurfaceFill.concentricCut(region, 500, 800)
        var worst = 0.0; var nearHole = 0
        for (pc in pieces) for (k in 0 until pc.xy.size / 2) {
            val x = pc.xy[2 * k]; val y = pc.xy[2 * k + 1]
            worst = maxOf(worst, offLevel(x, y))
            // outside the hole grown by half a line (round corners: at least 0.25 / sqrt 2 in each axis)
            val dx = maxOf(24_100 - x, x - 30_100, 0); val dy = maxOf(16_100 - y, y - 22_100, 0)
            if (maxOf(dx, dy) < 170) nearHole++
        }
        worst shouldBe (0.0 plusOrMinus 0.015)                             // every point on an outer-edge ring
        nearHole shouldBe 0
        (pieces.count { !it.closed } > 0) shouldBe true                   // some rings are cut
        (pieces.sumOf { lengthMm(it.xy, it.closed) } * 0.5) shouldBe (1564.0 plusOrMinus 1564.0 * 0.06)   // 1600 - 36 mm2
        // control: offsetting the region with its hole bends rings around the hole, off the outer-edge levels
        val wrapped = SurfaceFill.concentric(region, 500)
        val off = wrapped.maxOf { lp -> (0 until lp.size).maxOf { k -> offLevel(lp.x(k), lp.y(k)) } }
        (off > 0.05) shouldBe true
    }

    // circles around a common middle; toward the oval's ends there is no room for full circles, so arcs are laid
    "circles: round rings around the oval's middle, full in the middle and arcs at the ends, none in a hole; control: concentric's loops are not round" {
        // an oval 150 x 75 mm (an ellipse of 360 vertices) around (100, 100), a 10 mm square hole off its middle
        val oval = Polygon(LongArray(720) { k -> val a = 2 * Math.PI * (k / 2) / 360; if (k % 2 == 0) Math.round(100_000 + 75_000 * Math.cos(a)) else Math.round(100_000 + 37_500 * Math.sin(a)) })
        val hole = rect(130.0, 95.0, 140.0, 105.0, hole = true)
        val region = listOf(oval, hole)
        val s = 500L
        val pieces = SurfaceFill.circles(region, s, 800).map { if (it.closed) it.xy + longArrayOf(it.xy[0], it.xy[1]) else it.xy }
        /** How far (mm) a point is off the nearest ring: rings at 0.25, 0.75, ... mm from (100, 100). */
        fun offRing(x: Long, y: Long): Double { val r = Math.hypot(x - 100_000.0, y - 100_000.0) / 1000.0; return Math.abs(r - (0.25 + 0.5 * Math.round((r - 0.25) / 0.5))) }
        var worst = 0.0; var inHole = 0
        for (pl in pieces) for (k in 0 until pl.size / 2) {
            worst = maxOf(worst, offRing(pl[2 * k], pl[2 * k + 1]))
            if (pl[2 * k] in 130_200..139_800 && pl[2 * k + 1] in 95_200..104_800) inHole++
        }
        val full = pieces.count { pl -> pl[0] == pl[pl.size - 2] && pl[1] == pl[pl.size - 1] }
        println("circles: ${pieces.size} pieces, $full full circles, worst off a ring %.4f mm".format(java.util.Locale.ROOT, worst))
        worst shouldBe (0.0 plusOrMinus 0.015)                           // every point on a circle around the middle
        inHole shouldBe 0
        (full > 50) shouldBe true                                        // whole circles where they fit (radius < 37.5 mm)
        (pieces.size > full) shouldBe true                               // and arcs where they do not
        // no arc ends where another starts: a ring cut by the hole is one arc through its start, not two meeting there
        val starts = pieces.map { it[0] to it[1] }.toSet()
        val joins = pieces.count { pl -> pl.size >= 4 && !(pl[0] == pl[pl.size - 2] && pl[1] == pl[pl.size - 1]) && (pl[pl.size - 2] to pl[pl.size - 1]) in starts }
        println("arcs ending where another starts: $joins")
        joins shouldBe 0
        val area = Math.PI * 75 * 37.5 - 100
        (pieces.sumOf { lengthMm(it, false) } * 0.5) shouldBe (area plusOrMinus area * 0.04)
        // control: concentric loops follow the outline, off the circles
        val loops = SurfaceFill.concentric(listOf(oval), s)
        (loops.maxOf { lp -> (0 until lp.size).maxOf { k -> offRing(lp.x(k), lp.y(k)) } } > 0.05) shouldBe true
    }

    // the circles running on past their arcs beside the oval's edge and the hole's, narrowed to the ground left
    "circles running on: narrowed lines stay within the reach, beside the outline and the hole; control: none without the reach" {
        val oval = Polygon(LongArray(720) { k -> val a = 2 * Math.PI * (k / 2) / 360; if (k % 2 == 0) Math.round(100_000 + 75_000 * Math.cos(a)) else Math.round(100_000 + 37_500 * Math.sin(a)) })
        val hole = rect(130.0, 95.0, 140.0, 105.0, hole = true)
        val region = listOf(oval, hole)
        val w = 500L; val s = 450L
        // the line centers' region and the plastic's, as the planner gives them: 0.2 mm in, 0.05 mm past the edges
        val clipped = plymeld.geom.Offset.offset(region, -200)
        val reach = plymeld.geom.Offset.offset(region, 50)
        val pieces = SurfaceFill.circles(clipped, s, 2 * w, w, reach, 0.25, 12)
        val narrowed = pieces.filter { it.widths != null }
        println("circles running on: ${pieces.size} pieces, ${narrowed.size} narrowed, ${narrowed.sumOf { p -> p.widths!!.count { it < w } }} narrowed points")
        (narrowed.size > 0) shouldBe true
        val groups = plymeld.geom.Polygons.group(reach)
        fun inReach(x: Double, y: Double) = groups.any { (o, hs) -> plymeld.geom.Polygons.contains(o, Math.round(x), Math.round(y)) &&
            hs.none { plymeld.geom.Polygons.contains(it, Math.round(x), Math.round(y)) } }
        var nearHole = 0; var outside = 0; var narrowest = Long.MAX_VALUE
        for (p in narrowed) for (k in 0 until p.xy.size / 2) {
            val x = p.xy[2 * k].toDouble(); val y = p.xy[2 * k + 1].toDouble(); val wk = p.widths!![k]
            narrowest = minOf(narrowest, wk)
            if (wk < w && x in 129_000.0..141_000.0 && y in 94_000.0..106_000.0) nearHole++
            // the line's cross-section, across the circle round (100, 100), within the reach but for the tolerance
            val r = Math.hypot(x - 100_000, y - 100_000); val ux = (x - 100_000) / r; val uy = (y - 100_000) / r
            for (e in listOf(-1.0, 1.0)) { val d = e * (wk / 2.0 - 12); if (!inReach(x + d * ux, y + d * uy)) outside++ }
        }
        println("narrowed points beside the hole: $nearHole, narrowest ${narrowest} um, cross-section ends outside the reach: $outside")
        (nearHole > 0) shouldBe true
        outside shouldBe 0
        (narrowest >= w / 2) shouldBe true
        // control: without the reach the circles stop at their arcs
        SurfaceFill.circles(clipped, s, 2 * w).none { it.widths != null } shouldBe true
    }

    // between its arcs in a cross's side arms, a circle just past the tips of the other two finds ground there for a line
    // narrowed: over a narrow arm at a single point, over a wide one along a stretch
    "circles running on: ground between two arcs that holds a single point of the line is left; control: a wider one is a piece of its own" {
        val w = 500L; val s = 450L
        val tip = 4_700L                                                     // the circle of radius 10.5 x 450 = 4725 um passes just over it
        fun cross(half: Long) = listOf(Polygon(longArrayOf(-10_000, -2_000, -half, -2_000, -half, -tip, half, -tip, half, -2_000, 10_000, -2_000,
            10_000, 2_000, half, 2_000, half, tip, -half, tip, -half, 2_000, -10_000, 2_000)))
        /** The circles, with the plastic's reach over the arms' tips ([tips]) or cut off just past the line centers' region there. */
        fun laid(half: Long, tips: Boolean): List<SurfaceFill.Piece> {
            val clipped = plymeld.geom.Offset.offset(cross(half), -200)
            val reach = plymeld.geom.Offset.offset(cross(half), 50)
            val cut = if (tips) reach else plymeld.geom.Booleans.intersection(reach, listOf(rect(-20.0, -4.6, 20.0, 4.6)))
            return SurfaceFill.circles(clipped, s, 2 * w, w, cut, 0.25, 12)
        }
        fun text(ps: List<SurfaceFill.Piece>) = ps.map { Triple(it.xy.toList(), it.closed, it.widths?.toList()) }
        // the narrow arm (0.44 mm): what is laid is what is laid without the ground over its tips
        val narrow = laid(220, true)
        (narrow.isNotEmpty()) shouldBe true
        text(narrow) shouldBe text(laid(220, false))
        // control: over the wide arm (2 mm) the circle does lay a narrowed piece at each tip, and nothing else changes
        val wide = text(laid(1_000, true)); val without = text(laid(1_000, false))
        val added = wide - without.toSet()
        added.size shouldBe 2
        (wide - added.toSet()) shouldBe without
        for ((xy, closed, widths) in added) {
            closed shouldBe false
            (widths!!.any { it < w }) shouldBe true
            for (k in 0 until xy.size / 2) { (Math.abs(xy[2 * k]) <= 1_050) shouldBe true; (Math.abs(xy[2 * k + 1]) in 4_300..tip + 50) shouldBe true }
        }
    }

    "circles in a corner's tip: an arc shorter than two line widths is laid where the ground without it is wider than the narrowest place a line is laid in; controls: without the rule, or none that wide, it is left out" {
        val w = 500L; val s = 450L; val floor = 176L
        val wedge = listOf(Polygon(longArrayOf(-6_000, 0, 4_000, -4_000, 4_000, 4_000)))
        val clipped = plymeld.geom.Offset.offset(wedge, -200); val reach = plymeld.geom.Offset.offset(wedge, 50)
        fun laid(keep: Long) = SurfaceFill.circles(clipped, s, 2 * w, w, reach, 0.25, 12, keep)
        fun um(p: SurfaceFill.Piece) = (1 until p.xy.size / 2).sumOf { Math.hypot((p.xy[2 * it] - p.xy[2 * it - 2]).toDouble(), (p.xy[2 * it + 1] - p.xy[2 * it - 1]).toDouble()) }
        fun key(p: SurfaceFill.Piece) = p.xy.toList()
        val without = laid(0).map { key(it) }
        val short = laid(floor).filter { key(it) !in without }
        println("a wedge's tip: ${short.size} short arcs laid, ${short.map { um(it).toInt() }} um long")
        // every other arc as it was
        (laid(floor).map { key(it) }.filter { it in without }) shouldBe without
        (short.isNotEmpty()) shouldBe true
        short.all { um(it) < 2 * w } shouldBe true
        // each lies on ground that wide: a disc as wide as the floor fits in the reach past the bead of the ring inside it
        // (read at every point of the arc, at each distance from the middle its bead covers)
        for (p in short) (0 until p.xy.size / 2).any { k ->
            val r = Math.hypot(p.xy[2 * k] + 1_000.0, p.xy[2 * k + 1].toDouble())
            (0..50).any { q -> val rho = r - s + w / 2.0 + floor / 2.0 + q * 10; val x = -1_000 + (p.xy[2 * k] + 1_000) / r * rho; val y = p.xy[2 * k + 1] / r * rho
                rho <= r + w / 2.0 && (0 until 24).all { a -> plymeld.geom.Polygons.contains(reach[0], Math.round(x + 86 * Math.cos(a * Math.PI / 12)), Math.round(y + 86 * Math.sin(a * Math.PI / 12))) } }
        } shouldBe true
        laid(5_000).map { key(it) } shouldBe without
    }

    "a circle that touches the region's side at one of its own points stays in the region; control: a region a little wider" {
        // a rectangle whose half width is a circle's radius: that circle touches both sides in their middles, and leaves over
        // the top and the bottom. What it lays inside: two arcs of 2 asin(half height / radius)
        val s = 450L; val half = 1_000L
        for (k in 3..40) for (more in listOf(0L, 7L)) {
            val a = s * (2 * k + 1) / 2
            val region = listOf(Polygon(longArrayOf(-a - more, -half, a + more, -half, a + more, half, -a - more, half)))
            val laid = SurfaceFill.circles(region, s, 0)
            withClue("radius $a um, sides $more um past it") {
                laid.all { p -> (0 until p.xy.size / 2).all { Math.abs(p.xy[2 * it]) <= a + more + 1 && Math.abs(p.xy[2 * it + 1]) <= half + 1 } } shouldBe true
                // the circle that touches: its points lie on its radius (its chords' points within their tolerance)
                val own = laid.filter { p -> Math.abs(Math.hypot(p.xy[0].toDouble(), p.xy[1].toDouble()) - a) < s / 4 }
                val length = own.sumOf { p -> (1 until p.xy.size / 2).sumOf { Math.hypot((p.xy[2 * it] - p.xy[2 * it - 2]).toDouble(), (p.xy[2 * it + 1] - p.xy[2 * it - 1]).toDouble()) } }
                length shouldBe ((4 * a * Math.asin(half.toDouble() / a)) plusOrMinus a * 0.02)
            }
        }
    }

    "a ring that crosses a hole's edges but enters it nowhere stays one closed ring; control: a ring entering it is cut" {
        // a ring grazing a hole's grown area reads as crossing its edges with no stretch inside (a crossing a fraction of a
        // micron deep): here exactly, a hole given twice, once each way round, which cancel, so nothing is kept out
        val ring = Polygon(longArrayOf(0, 0, 10_000, 0, 10_000, 10_000, 0, 10_000))
        val hole = Polygon(longArrayOf(9_000, 5_000, 11_000, 7_000, 13_000, 5_000, 11_000, 3_000))
        val pieces = SurfaceFill.outOfHoles(listOf(ring), listOf(hole, hole.reversed()), 0, 100)
        pieces.size shouldBe 1
        pieces[0].closed shouldBe true
        // control: the hole once crosses the ring's side, which is cut round it
        val cut = SurfaceFill.outOfHoles(listOf(ring), listOf(hole), 0, 100)
        cut.size shouldBe 1
        cut[0].closed shouldBe false
    }
})
