package plymeld.core

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/**
 * The lines down what a layer's walls and solid fills leave bare (FillGaps.down), on synthetic spots (µm):
 *  - each lies inside its spot, whatever its shape: a crescent and a ring, whose bounding boxes' middles lie outside them (the
 *    control: a line centered there would lie on what is laid), and a round spot, whose middle line is a point;
 *  - two spots with a laid line between them get a line each; controls: joined where the ground between them is bare, and
 *    where nothing says what is laid (a wall's middle lines, read from the outline alone).
 *  - the lines of many strips join as they do with every pair of ends read again before each join (Walls.joinEnds keeps what
 *    a join cannot change); control: joined across no gap they are more.
 * And which part of a bare spot open to a sparse infill's ground is a hole of its own (FillGaps.closedIn): what lies past a pinch,
 * however little wider than it; none where the ground only widens on the way there. Control: with the circles that tell them
 * apart a cell of the check's grid from each other, one that falls between two of them passes unseen.
 * And the line beside a spot swelling over it (FillGaps.swell): it lays less twice than the spot takes, read as the pre-print check reads
 * it (DoubledCheck) with each of the path's own moves a line of its own, so that a path over itself is read too. Control: the
 * same spot taken by the path's turn there, widened.
 */
class GapLinesTest : StringSpec({
    val minBead = 300L; val minFeature = 150L; val widest = 880L; val tol = 13L
    // the model's outline, far from the spots: they lie between lines
    val outline = listOf(Polygon(longArrayOf(-9000, -9000, 9000, -9000, 9000, 9000, -9000, 9000)))
    fun circle(cx: Double, cy: Double, r: Double, n: Int = 72) = Polygon(LongArray(2 * n) { i -> val a = 2 * Math.PI * (i / 2) / n; Math.round(if (i % 2 == 0) cx + r * Math.cos(a) else cy + r * Math.sin(a)) })
    fun down(spots: List<Polygon>, bare: List<Polygon> = spots, transition: Long = 300) = FillGaps.down(spots, bare, outline, minBead, minFeature, widest, 2.0, transition, tol, 0.25)
    fun inside(spot: List<Polygon>, x: Long, y: Long) = Polygons.group(spot).any { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } }
    /** Whether every point of [l], read at each eighth of each move, lies in [spot]. */
    fun within(l: CenterLine, spot: List<Polygon>) = (0 until l.xy.size / 2 - 1).all { k -> (0..8).all { q ->
        inside(spot, l.xy[2 * k] + (l.xy[2 * k + 2] - l.xy[2 * k]) * q / 8, l.xy[2 * k + 1] + (l.xy[2 * k + 3] - l.xy[2 * k + 1]) * q / 8) } }

    val shapes = linkedMapOf(
        "a crescent" to plymeld.geom.Booleans.difference(listOf(circle(0.0, 0.0, 900.0)), listOf(circle(0.0, 300.0, 850.0))),
        "a small crescent" to plymeld.geom.Booleans.difference(listOf(circle(0.0, 0.0, 330.0)), listOf(circle(0.0, 200.0, 330.0))),
        "a ring" to plymeld.geom.Booleans.difference(listOf(circle(0.0, 0.0, 800.0)), listOf(circle(0.0, 0.0, 500.0))),
        "a small ring" to plymeld.geom.Booleans.difference(listOf(circle(0.0, 0.0, 300.0)), listOf(circle(0.0, 0.0, 90.0))),
        "a round spot" to listOf(circle(0.0, 0.0, 150.0)))
    for ((name, spot) in shapes) "$name: every line laid in it lies inside it" {
        val ls = down(spot)
        ls.size shouldBeGreaterThan 0
        println("$name: " + ls.joinToString("; ") { l -> (0 until l.xy.size / 2).joinToString(" ") { "(${l.xy[2 * it]}, ${l.xy[2 * it + 1]}; ${l.widths[it]})" } })
        withClue(name) { ls.all { within(it, spot) } shouldBe true }
        // control: the middle of the spot's box is not in it, but the round one's
        val b = spot.map { it.bounds() }; val mx = (b.minOf { it[0] } + b.maxOf { it[2] }) / 2; val my = (b.minOf { it[1] } + b.maxOf { it[3] }) / 2
        withClue("$name's box's middle") { inside(spot, mx, my) shouldBe (name == "a round spot") }
    }

    "two spots with a laid line between them get a line each; controls: bare ground between them, or nothing said of what is laid, joins them" {
        fun box(x0: Long, y0: Long, x1: Long, y1: Long) = Polygon(longArrayOf(x0, y0, x1, y0, x1, y1, x0, y1))
        val spots = listOf(box(0, 0, 1500, 320), box(1800, 0, 3300, 320))
        fun crosses(ls: List<CenterLine>) = ls.any { l -> (0 until l.xy.size / 2).any { l.xy[2 * it] < 1500 } && (0 until l.xy.size / 2).any { l.xy[2 * it] > 1800 } }
        val apart = down(spots, transition = 1000)
        println("a laid line between: ${apart.map { it.xy.toList() }}")
        crosses(apart) shouldBe false
        apart.size shouldBe 2
        crosses(down(spots, bare = listOf(box(0, 0, 3300, 320)), transition = 1000)) shouldBe true
        crosses(Walls.centerLines(spots, minBead, minFeature, widest, 2.0, 1000, outline, minFeature, minFeature + 2 * tol, 0.25)) shouldBe true
    }

    "the lines of strips crossing at random, far groups of them together, join as they do with every pair of ends read again before each join; control: joined across no gap they are more" {
        val r = kotlin.random.Random(11); var joins = 0
        repeat(40) { i ->
            val strips = (0 until 3).flatMap { g -> List(r.nextInt(2, 9)) {
                val a = r.nextDouble() * Math.PI; val c = Math.cos(a); val s = Math.sin(a); val long = r.nextDouble(500.0, 2500.0); val half = r.nextDouble(90.0, 260.0)
                val x = 12000.0 * g + r.nextDouble(-1500.0, 1500.0); val y = r.nextDouble(-1500.0, 1500.0)
                Polygon(longArrayOf(-1, -1, 1, -1, 1, 1, -1, 1).let { q -> LongArray(8) { k -> val u = q[k / 2 * 2] * long; val v = q[k / 2 * 2 + 1] * half; Math.round(if (k % 2 == 0) x + u * c - v * s else y + u * s + v * c) } }) } }
            val area = plymeld.geom.Booleans.unionPositive(strips)
            val far = listOf(Polygon(longArrayOf(-90000, -90000, 90000, -90000, 90000, 90000, -90000, 90000)))
            fun lines(afresh: Boolean, across: Long = 700) = Walls.centerLines(area, minBead, minFeature, widest, 2.0, across, far, minFeature, minFeature + 2 * tol, 0.25, joinedAfresh = afresh).map { it.xy.toList() to it.widths.toList() }
            withClue("case $i") { lines(false) shouldBe lines(true) }
            joins += lines(false, across = 0).size - lines(false).size
        }
        println("$joins joins across gaps")
        joins shouldBeGreaterThan 20
    }

    val h = 200L; val w = 400L; val keep = minFeature + 2 * tol; val spacing = Walls.spacing(w, h)
    fun line(feature: Feature, vararg xy: Long) = ToolPath(feature, xy, false, w, h)
    /** The widest spot [paths] leave bare in [ground]. */
    fun spot(paths: List<ToolPath>, ground: Polygon): List<Polygon> {
        val cut = Walls.BeadCut(listOf(ground), tol, Int.MAX_VALUE)
        for (p in paths) cut.chain(p.xy.size / 2, false, { p.xy[2 * it] }, { p.xy[2 * it + 1] }) { w / 2 }
        return Polygons.group(plymeld.geom.Offset.offset(plymeld.geom.Offset.offset(cut.rest(), -keep / 2, plymeld.geom.Offset.Join.ROUND), keep / 2, plymeld.geom.Offset.Join.ROUND))
            .maxBy { (o, hs) -> o.signedAreaMm2() + hs.sumOf { it.signedAreaMm2() } }.let { (o, hs) -> listOf(o) + hs }
    }
    /** What lies twice of [paths] (mm2), each move of [was] a line of its own: a path's moves are those of the path it was that they lie nearest. */
    fun twice(paths: List<ToolPath>, was: List<ToolPath>): Double {
        var run = 0
        val segs = paths.flatMapIndexed { i, p -> val base = run; val q = was[i]; run += q.xy.size / 2
            (0 until p.xy.size / 2 - 1).map { k -> val mx = (p.xy[2 * k] + p.xy[2 * k + 2]) / 2.0; val my = (p.xy[2 * k + 1] + p.xy[2 * k + 3]) / 2.0
                val on = (0 until q.xy.size / 2 - 1).minBy { j -> val dx = (q.xy[2 * j + 2] - q.xy[2 * j]).toDouble(); val dy = (q.xy[2 * j + 3] - q.xy[2 * j + 1]).toDouble()
                    val t = (((mx - q.xy[2 * j]) * dx + (my - q.xy[2 * j + 1]) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0); Math.hypot(q.xy[2 * j] + t * dx - mx, q.xy[2 * j + 1] + t * dy - my) }
                val wide = p.widths.let { ws -> if (ws == null) p.widthUm.toDouble() else (ws[k] + ws[k + 1]) / 2.0 } / 1000.0
                plymeld.core.check.ModelCheck.Seg(p.xy[2 * k] / 1000.0, p.xy[2 * k + 1] / 1000.0, p.xy[2 * k + 2] / 1000.0, p.xy[2 * k + 3] / 1000.0, wide, false, infill = true, feature = p.feature.label, run = base + on).also { it.t = h / 1000.0 } } }
        return plymeld.core.check.DoubledCheck.read(segs.sortedBy { it.run }, 0.0, tol / 1000.0, 0.0, 0.0).spots.sumOf { it.areaMm2 }
    }
    // a hatch at 45 degrees turning at a line along its edge (x 0 on, at y 0): the notch between two turns
    val step = Math.round(spacing * Math.sqrt(2.0)); val deep = 4000L
    fun up(k: Int) = longArrayOf(k * step, 0)
    fun low(k: Int) = longArrayOf(k * step + deep, -deep)
    val hatch = line(Feature.SOLID, *(0..7).flatMap { k -> if (k % 2 == 0) listOf(low(k), up(k)) else listOf(up(k), low(k)) }.flatMap { it.toList() }.toLongArray())
    val edge = line(Feature.INNER_WALL, -2000, spacing + 90, 8000, spacing + 90)
    val notch = Polygon(longArrayOf(step + 60, -600, 2 * step + 60, -600, 2 * step + 60, spacing + 90, step + 60, spacing + 90))

    "a spot at a hatch's turn is taken by the line that runs past it, and little more lies twice; control: the turn widened over it" {
        val was = listOf(hatch, edge); val spot = spot(was, notch); val (o, hs) = Polygons.group(spot).single()
        val area = spot.sumOf { it.signedAreaMm2() }; val before = twice(was, was)
        val paths = was.toMutableList()
        FillGaps.swell(paths, o, hs, h, keep, tol, widest, Walls.sampleUm(minFeature)) shouldBe 0
        val grown = twice(paths, was) - before
        // the turn beside the spot, moved out half of what it widens by and wider by that
        val at = (0 until hatch.xy.size / 2).minBy { k -> (0 until o.size).minOf { Math.hypot((o.x(it) - hatch.xy[2 * k]).toDouble(), (o.y(it) - hatch.xy[2 * k + 1]).toDouble()) } }
        val b = o.bounds(); val by = 160L; val mx = (b[0] + b[2]) / 2.0 - hatch.xy[2 * at]; val my = (b[1] + b[3]) / 2.0 - hatch.xy[2 * at + 1]; val d = Math.hypot(mx, my)
        val turned = ToolPath(Feature.SOLID, hatch.xy.copyOf().also { it[2 * at] += Math.round(mx / d * by / 2); it[2 * at + 1] += Math.round(my / d * by / 2) }, false, w, h, widths = LongArray(hatch.xy.size / 2) { if (it == at) w + by else w })
        val atTurn = twice(listOf(turned, edge), was) - before
        println("a spot of %.4f mm2 at a hatch's turn: %.4f mm2 lies twice before; swelled over by the line past it %.4f more, by the turn %.4f more".format(area, before, grown, atTurn))
        // less than the spot itself takes, joints of the path's moves and all; the turn lays many times that
        (grown < area) shouldBe true
        (atTurn > 4 * area) shouldBe true
        // and the swell takes the spot: no line fits in what is left of it
        val left = Walls.BeadCut(spot, tol, Int.MAX_VALUE).also { c -> val p = paths[0]; c.chain(p.xy.size / 2, false, { p.xy[2 * it] }, { p.xy[2 * it + 1] }) { k -> (p.widths!![k] + p.widths[k + 1]) / 4 } }.rest()
        plymeld.geom.Offset.offset(left, -keep / 2, plymeld.geom.Offset.Join.ROUND).isEmpty() shouldBe true
    }

    "ground past a pinch is a hole of its own, however little wider than the pinch; none where it only widens toward the open ground; control: circles a cell of the check's grid apart miss it" {
        /** Bare ground as wide as [wide] says at each x, open to a sparse infill's past x 600. */
        fun ground(vararg wide: Pair<Long, Long>) = listOf(Polygon((wide.map { (x, w) -> listOf(x, -w / 2) } + wide.reversed().map { (x, w) -> listOf(x, w / 2) }).flatten().toLongArray()))
        fun holes(g: List<Polygon>, step: Long) = FillGaps.closedIn(g, keep, step) { p -> p.any { it.bounds()[2] > 600 } }
        val cell = Math.round(plymeld.core.check.HoleCheck.CELL_MM * 1000); val fine = FillGaps.CIRCLE_STEP_UM
        // (spot, pinch), each between two of the cell's circles or across one
        var missed = 0
        for ((spot, pinch) in listOf(246L to 230L, 244L to 224L, 220L to 204L, 240L to 212L)) {
            val g = ground(-125L to spot, 0L to spot, 250L to pinch, 600L to 300L, 900L to 300L)
            val found = holes(g, fine)
            println("a spot $spot um wide past a pinch of $pinch: ${found.map { p -> p.map { it.bounds().toList() } }}; circles a cell apart ${holes(g, cell).size}")
            withClue("$spot past $pinch") { found.size shouldBe 1; inside(found.single(), 0, 0) shouldBe true; (found.single().maxOf { it.bounds()[2] } < 400) shouldBe true }
            if (holes(g, cell).isEmpty()) missed++
        }
        missed shouldBeGreaterThan 0
        holes(ground(-125L to 200L, 0L to 210L, 250L to 230L, 600L to 300L, 900L to 300L), fine) shouldBe emptyList()
        // closed in all round, it is one whatever its width
        holes(ground(-125L to 200L, 0L to 210L, 250L to 230L, 500L to 300L), fine).size shouldBe 1
    }

    "a line that ends beside a spot does not swell over it; control: one that runs past it does" {
        val spot = circle(0.0, 0.0, 120.0)
        fun swells(vararg xy: Long) = FillGaps.swell(mutableListOf(line(Feature.SOLID, *xy)), spot, emptyList(), h, keep, tol, widest, Walls.sampleUm(minFeature))
        swells(-3000, 0, -340, 0) shouldBe -1
        swells(-3000, 340, 3000, 340) shouldBe 0
        // a turn back on itself beside the spot, and one no sharper than leaves its far side where it was
        swells(-3000, 1000, -340, 0, -3000, -1000) shouldBe -1
        swells(-3000, 500, 0, 340, 3000, 500) shouldBe 0
    }
})
