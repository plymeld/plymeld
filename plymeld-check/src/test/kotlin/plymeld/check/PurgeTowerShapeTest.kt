package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.core.Feature
import plymeld.core.PurgeTower

/**
 * The purge tower's least side and its brim: a tower 40 mm tall whose purge alone makes it about 9 mm square is widened
 * and deepened to half its height (20 mm) with side_share.min 0.5, its bands beyond the purge laid as ribs; a brim 4.8 mm wide makes its first layer so much wider on every side, one sheet, counted in its footprint. Controls: no
 * minimum leaves it as the purge makes it; no brim, the footprint the tower's own.
 */
class PurgeTowerShapeTest : StringSpec({
    val tops = LongArray(200) { (it + 1) * 200L }                  // 200 layers of 0.2 mm: 40 mm
    val changes = IntArray(200) { 1 }
    fun tower(share: Double, brim: Long) = PurgeTower.square(100_000, 100_000, 15.0, 400, 2_000, changes, tops, 
        minSideShare = share, brimUm = brim, firstLineUm = 500, fillAngleDeg = 45.0, wallOverlap = 0.25)
    fun size(t: PurgeTower) = t.footprint.bounds().let { b -> (b[2] - b[0]) to (b[3] - b[1]) }

    "each side at least half its 40 mm height; control: without the minimum, the purge alone makes it narrower" {
        val plain = tower(0.0, 0)
        val min = tower(0.5, 0)
        (plain.widthUm < 20_000 && plain.depthUm < 20_000) shouldBe true
        (min.widthUm >= 20_000 && min.depthUm >= 20_000) shouldBe true
        // a change's band, deepened or not: its purge lines, ribs from there to the band's far end, and its wall
        for (t in listOf(plain, min)) {
            val g = t.layer(100, 1).purges.single()
            // (the purge: from its longest line to one corner, and from that line's start to the other)
            val purge = g.takeWhile { it.xy[0] == g[0].xy[0] && it.xy[1] == g[0].xy[1] }; val wall = g.last(); val ribs = g.drop(purge.size).dropLast(1)
            wall.closed shouldBe true
            fun ys(p: plymeld.core.ToolPath) = (0 until p.xy.size / 2).map { p.xy[2 * it + 1] }
            val sp = plymeld.core.Walls.spacing(400, 200)
            (ribs.flatMap(::ys).max() in 100_000 + t.depthUm - 201 - sp..100_000 + t.depthUm - 399) shouldBe true      // fused with the wall: a bead spacing from its middle, or an end on its inner edge
            (ribs.flatMap(::ys).min() in purge.flatMap(::ys).max() + 1..purge.flatMap(::ys).max() + 400) shouldBe true
            // of one diagonal, as near 45 degrees as its grid comes out even, no further apart along the purge lines than the spacing asked for
            val us = ribs.flatMap { p -> (1 until p.xy.size / 2).map { k -> doubleArrayOf((p.xy[2 * k] - p.xy[2 * k - 2]).toDouble(), (p.xy[2 * k + 1] - p.xy[2 * k - 1]).toDouble(), p.xy[2 * k].toDouble(), p.xy[2 * k + 1].toDouble()) }.filter { it[1] != 0.0 && Math.hypot(it[0], it[1]) > 400 && it[0] / it[1] in 0.8..1.25 } }
                .map { Math.round(it[2] - (it[3] - 100_000) * it[0] / it[1]) }.sorted().fold(ArrayList<Long>()) { a, u -> if (a.isEmpty() || u - a.last() > 20) a += u; a }
            (us.size >= 3) shouldBe true
            (us.zipWithNext { a, b -> b - a }.max() <= 2_020) shouldBe true
        }
    }
    "the first layer's brim is in the footprint and on no other layer; control: no brim, the footprint the tower's own" {
        val t = tower(0.0, 4_800)
        fun left(l: PurgeTower.Layer) = (l.base + l.purges.flatten()).minOf { p -> (0 until p.xy.size / 2).minOf { p.xy[2 * it] } }
        left(t.layer(0, 1)) shouldBe 100_000 - 4_800 + 250                       // its wall's middle, half a line in
        left(t.layer(1, 1)) shouldBe 100_000 + 200L
        (0..2).forEach { i -> (t.layer(i, 1).base + t.layer(i, 1).purges.flatten()).none { it.feature == Feature.BRIM } shouldBe true }
        val (w, d) = size(t)
        w shouldBe t.widthUm + 2 * 4_800
        d shouldBe t.depthUm + 2 * 4_800
        val none = tower(0.0, 0)
        size(none) shouldBe (none.widthUm to none.depthUm)
    }
    "after a change the new filament lays its purge lines first and the tower's wall last, above the first layer; control: the same lines, the wall among them" {
        val t = tower(0.0, 0)
        // the first layer's wall is its sheet's, laid by the tool in hand before the purges
        t.layer(0, 1).let { l -> (l.base.single().closed && l.purges.single().none { it.closed }) shouldBe true }
        tower(0.0, 4_800).layer(0, 1).let { l -> (l.base.first().closed && l.base.count { it.closed } == 1 && l.purges.single().none { it.closed }) shouldBe true }
        for (i in listOf(1, 2, 100, 199)) {
            val g = t.layer(i, 1).purges.single()
            g.first().closed shouldBe false                                      // inside the tower, not its edge
            g.last().closed shouldBe true                                        // the wall, by a nozzle already flowing
            g.count { it.closed } shouldBe 1
            // its first line starts inside the wall (at or past its inner edge, 0.4 mm in), not on the wall's own line
            val (x0, y0) = g.first().xy[0] to g.first().xy[1]
            (x0 >= 100_000 + 400 && y0 >= 100_000 + 400) shouldBe true
        }
    }
    "consecutive changes start their purge at different places inside the tower, laying as much each time; control: within the wall" {
        val t = tower(0.0, 0)
        fun length(xy: LongArray) = (1 until xy.size / 2).sumOf { k -> Math.hypot((xy[2 * k] - xy[2 * k - 2]).toDouble(), (xy[2 * k + 1] - xy[2 * k - 1]).toDouble()) }
        for (from in listOf(1, 100)) {
            val groups = (from until from + 4).map { t.layer(it, 1).purges.single() }
            val starts = groups.map { it.first().xy[0] to it.first().xy[1] }
            println("starts from layer $from: $starts")
            starts.toSet().size shouldBe 4                                       // four places, not one point
            for ((x, y) in starts) (x >= 100_000 + 400 && x <= 100_000 + t.widthUm - 400 && y >= 100_000 + 400 && y <= 100_000 + t.depthUm - 400) shouldBe true
            // the same purge each time, wherever it starts (within a line's length of rounding)
            val purged = groups.map { g -> g.filter { !it.closed }.sumOf { length(it.xy) } }
            (purged.max() - purged.min() <= t.widthUm.toDouble()) shouldBe true
        }
    }
    "the tower's first layer is laid at the first layer's line width and spacing, the layers above at its own; control: without it, at its own" {
        fun first(firstLine: Long?) = (if (firstLine == null) PurgeTower.square(100_000, 100_000, 15.0, 400, 2_000, changes, tops, fillAngleDeg = 45.0, wallOverlap = 0.25)
            else PurgeTower.square(100_000, 100_000, 15.0, 400, 2_000, changes, tops, firstLineUm = firstLine, fillAngleDeg = 45.0, wallOverlap = 0.25))
        val t = first(500)
        val l0 = t.layer(0, 1).purges.single()
        // (to the little a line is widened or narrowed by to fill the band evenly)
        l0.all { it.widthUm in 490..510 } shouldBe true                          // the band's lines, the wall
        // the lines lie a first-layer line's spacing apart: at 45 degrees, by y - x
        val at = l0.first().xy.let { xy -> (1 until xy.size / 2).filter { Math.abs((xy[2 * it] - xy[2 * it - 2]) - (xy[2 * it + 1] - xy[2 * it - 1])) <= 2 && xy[2 * it] != xy[2 * it - 2] }.map { (xy[2 * it + 1] - xy[2 * it]) / Math.sqrt(2.0) } }
        (at.size > 10) shouldBe true
        at.zipWithNext { a, b -> Math.abs(b - a) }.all { Math.abs(it - plymeld.core.Walls.spacing(500, 200)) < 10 } shouldBe true
        t.layer(1, 1).purges.single().all { it.widthUm in 390..410 } shouldBe true
        // the first layer's whole band laid solid: as much plastic across it at 0.5 mm lines as at 0.4 (within a line)
        fun mm3(g: List<plymeld.core.ToolPath>) = g.filter { !it.closed }.sumOf { p -> (1 until p.xy.size / 2).sumOf { k -> Math.hypot((p.xy[2 * k] - p.xy[2 * k - 2]).toDouble(), (p.xy[2 * k + 1] - p.xy[2 * k - 1]).toDouble()) } * p.widthUm }
        val plain = first(null)
        plain.layer(0, 1).purges.single().all { it.widthUm in 390..410 } shouldBe true
        println("first layer: lines 0.5 mm, %.0f; at 0.4 mm, %.0f (mm x um)".format(java.util.Locale.ROOT, mm3(l0) / 1000, mm3(plain.layer(0, 1).purges.single()) / 1000))
    }
    "the tower's first layer, wider than the tower by its brim, is one sheet: lines across all of it and a wall round its outside, nothing laid round the tower; control: loops as an object's brim has are not that" {
        val w = 500L; val sp = plymeld.core.Walls.spacing(w, 200)
        /** Of the sheet [ps]: how much of [t]'s first layer's outline the lines' own share covers, how many closed loops there are, and how many lines cross from outside the tower's front edge to inside it. */
        fun read(t: PurgeTower, ps: List<plymeld.core.ToolPath>): Triple<Double, Int, Int> {
            fun segs(p: plymeld.core.ToolPath) = p.xy.size.let { n -> (0 until (if (p.closed) n / 2 else n / 2 - 1)).map { k -> val j = (k + 1) % (n / 2); doubleArrayOf(p.xy[2 * k] / 1000.0, p.xy[2 * k + 1] / 1000.0, p.xy[2 * j] / 1000.0, p.xy[2 * j + 1] / 1000.0) } }
            val all = ps.flatMap(::segs); val y0 = t.yUm / 1000.0; val x0 = t.xUm / 1000.0; val x1 = x0 + t.widthUm / 1000.0
            return Triple(all.sumOf { Math.hypot(it[2] - it[0], it[3] - it[1]) } * sp / 1000 / t.footprint.signedAreaMm2(), ps.count { it.closed },
                all.count { (it[1] - y0) * (it[3] - y0) < 0 && it[0] + (it[2] - it[0]) * (y0 - it[1]) / (it[3] - it[1]) in x0..x1 })
        }
        // no change on the first layer: the whole of it one sheet, by the tool in hand
        val later = IntArray(200) { if (it == 0) 0 else 1 }
        fun whole(brim: Long, c: IntArray = later) = PurgeTower.square(100_000, 100_000, 15.0, 400, 2_000, c, tops, brimUm = brim, firstLineUm = w, fillAngleDeg = 45.0, wallOverlap = 0.25)
        val t = whole(4_800); val l = t.layer(0, 0)
        l.purges.size shouldBe 0
        val (covered, closed, crossing) = read(t, l.base)
        println("one sheet: %.3f of its outline in lines, $closed closed loop, $crossing lines across the tower's front edge, ${l.base.size} paths".format(java.util.Locale.ROOT, covered))
        (covered in 0.97..1.03) shouldBe true
        closed shouldBe 1
        (crossing >= 0.9 * t.widthUm / 1000.0 / (sp / 1000.0 * Math.sqrt(2.0))) shouldBe true       // one every spacing, at 45 degrees
        l.base.all { it.feature == Feature.TOWER && it.widthUm == w } shouldBe true
        // its wall starts away from its corners, along a side
        l.base.first().let { b -> b.closed shouldBe true; (b.xy[0] in 100_000 + 2_000..100_000 + t.widthUm - 2_000 || b.xy[1] in 100_000 + 2_000..100_000 + t.depthUm - 2_000) shouldBe true }
        // a change on the first layer purges where it does on any, by its own tool, as much as it needs; the sheet is round it
        val c = whole(4_800, changes); val lc = c.layer(0, 1); val none = whole(0, changes).layer(0, 1)
        lc.purges.single().map { it.xy.toList() } shouldBe none.purges.single().map { it.xy.toList() }
        val (round, loops, _) = read(c, lc.base + lc.purges.single())
        println("round a purge: %.3f, $loops closed loop, ${lc.base.size} paths of the sheet".format(java.util.Locale.ROOT, round))
        (round in 0.97..1.06) shouldBe true                                       // the sheet's line ends and the purge's reach into each other as into a wall, all round so small a purge
        loops shouldBe 1
        /** How much of [c]'s first layer's outline (mm2), to a tenth of a line, no line of [ps] covers. */
        fun bare(ps: List<plymeld.core.ToolPath>): Double {
            val step = 50L; val b = c.footprint.bounds(); val nx = ((b[2] - b[0]) / step).toInt(); val ny = ((b[3] - b[1]) / step).toInt(); val laid = Array(ny) { BooleanArray(nx) }; val reach = w / 2.0
            for (p in ps) for (k in 0 until (if (p.closed) p.xy.size / 2 else p.xy.size / 2 - 1)) {
                val j = (k + 1) % (p.xy.size / 2); val ax = p.xy[2 * k].toDouble(); val ay = p.xy[2 * k + 1].toDouble(); val dx = p.xy[2 * j] - ax; val dy = p.xy[2 * j + 1] - ay; val l2 = dx * dx + dy * dy
                for (r in Math.floor((minOf(ay, ay + dy) - reach - b[1]) / step).toInt().coerceAtLeast(0) until Math.ceil((maxOf(ay, ay + dy) + reach - b[1]) / step).toInt().coerceAtMost(ny))
                    for (q in Math.floor((minOf(ax, ax + dx) - reach - b[0]) / step).toInt().coerceAtLeast(0) until Math.ceil((maxOf(ax, ax + dx) + reach - b[0]) / step).toInt().coerceAtMost(nx)) {
                        val x = b[0] + (q + 0.5) * step; val y = b[1] + (r + 0.5) * step; val s = if (l2 == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
                        if (Math.hypot(x - ax - s * dx, y - ay - s * dy) <= reach) laid[r][q] = true
                    }
            }
            val corner = 4_800 * 4_800 * (4 - Math.PI)                            // outside the outline's round corners
            return (laid.sumOf { row -> row.count { !it } } * step.toDouble() * step - corner) / 1e6
        }
        // no bare strip between the two; controls: a purge a line's width narrower on a side leaves one, and none at all its whole area
        val gap = bare(lc.base + lc.purges.single())
        val apart = bare(lc.base + lc.purges.single().map { p -> plymeld.core.ToolPath(p.feature, LongArray(p.xy.size) { k -> if (k % 2 == 0) maxOf(p.xy[k], lc.purges.single().minOf { q -> (0 until q.xy.size / 2).minOf { q.xy[2 * it] } } + w) else p.xy[k] }, p.closed, p.widthUm, p.heightUm) })
        println("bare: %.2f mm2; the purge a line narrower, %.2f".format(java.util.Locale.ROOT, gap, apart))
        (gap < 0.01 * c.footprint.signedAreaMm2() && apart > gap + 0.5 * w / 1000.0 * (c.depthUm / 1000.0 - 2)) shouldBe true
        // with no brim the first layer is the tower's own outline, its wall round it
        none.base.single().closed shouldBe true
        // control
        val asObject = plymeld.core.Brim.loops(listOf(plymeld.geom.Polygon(longArrayOf(t.xUm, t.yUm, t.xUm + t.widthUm, t.yUm, t.xUm + t.widthUm, t.yUm + t.depthUm, t.xUm, t.yUm + t.depthUm))), 250, 4_800, w, 200, 40.0)
            .map { plymeld.core.ToolPath(Feature.BRIM, it.xy, true, w, 200) }
        read(t, asObject).let { (_, n, x) -> (n >= 8) shouldBe true; x shouldBe 0 }
    }
})
