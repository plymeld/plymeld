package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import plymeld.core.LayerSupport
import plymeld.core.SupportStanding
import plymeld.core.Supports
import plymeld.geom.Booleans
import plymeld.geom.Hatch
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/** Axis-aligned square, mm -> µm, counter-clockwise. */
private fun sq(x0: Double, y0: Double, x1: Double, y1: Double): Polygon {
    fun u(v: Double) = Math.round(v * 1000)
    return Polygon(longArrayOf(u(x0), u(y0), u(x1), u(y0), u(x1), u(y1), u(x0), u(y1)))
}

private fun areaMm2(set: List<Polygon>) = if (set.isEmpty()) 0.0 else Booleans.unionPositive(set).sumOf { it.signedAreaMm2() }

/**
 * Supports.generate: a roof of interface under each face and a sparse body straight down under it (its loop half a line
 * in, the area inside it for the planner's lines).
 *
 *  - A T (a slab on a pillar): the body stands on the plate, never cuts into the pillar grown by the side gap, the gap
 *    layer is empty, the roof is on the two layers under it, and the body under the slab is the same on every layer from
 *    the bed to the roof (straight down); control: the roof's own layers have no body.
 *  - The same slab over a block: the body over the block rests on it; from the bed only, none does; control: from the
 *    bed only, the slab's outer ring is still supported from the plate.
 *  - A rising tunnel open to the bed (its ceiling a stack of slivers a fraction of a line wide each): the ceiling and
 *    the cap keep their roof, a body standing in the tunnel's air under it, and no roof piece rests on nothing; control:
 *    a piece of roof put over nothing is found. A tunnel too narrow for a body's loop beside the
 *    side gap (a narrow hole's rising ceiling) gets no roof and no body; control: the wide tunnel's has both.
 *  - A sloped face: the roof under it is the face's downward area, every sliver's step zone included (one ribbon a
 *    layer, no step-wide slits), and SupportStanding reads none of its interface unheld; control: the strips beyond the
 *    step alone leave out area the roof covers. At a side gap of a whole line the interface's area is less than that, no
 *    line's middle running nearer the slope: its beads cover the roof but for a 0.04 mm strip on the slope's first and last
 *    layer, and it stands; control: by the interface's area alone more than a tenth is not covered.
 *  - A ledge out from a straight wall gets a body from the bed; control: the wall without the ledge gets none. Over an
 *    undercut, the ledge's roof stands on the undercut's top, and only as far as a step past it; control: a wider undercut
 *    holds more of it.
 *  - Each body line lies on a body line of the layer below (the lines the planner lays: on one phase, at the support's
 *    pitch); control: one layer's lines shifted half the pitch are found.
 *  - A face sloping along the lines faster than the step (the roof taking the body's edge a layer at a time): on every
 *    layer the loop beside the roof lies within the step of a line, the loop, or interface of the layer below, and the
 *    roof's interface stands; control: the loop at the body's edge, over a body laid to its edge below, is found on most
 *    layers.
 *  - The same input twice gives the same support. A straight column needs none.
 */
class SupportBodyTest : StringSpec({
    val h = 200L                                        // 0.2 mm layers
    val n = 100                                         // 20 mm tall
    val heights = LongArray(n) { h }
    // 45° at 0.2 mm layers: each layer may step out one layer height
    fun params(plateOnly: Boolean, lineUm: Long = 420) = Supports.Params(overhangStepUm = h, xyGapUm = 300, topGapUm = h, interfaceTopLayers = 2,
        interfaceBottomLayers = 0, onPlateOnly = plateOnly, lineWidthUm = lineUm, grid = Supports.Grid(0.0, 2000 + lineUm))
    fun all(ls: LayerSupport) = ls.walls + ls.base + ls.interfaceTop + ls.interfaceBottom
    /** What layer [ls] lays: its loops grown by half a line, its interfaces. */
    fun laid(ls: LayerSupport) = SupportStanding.laid(ls, 420)

    // a 4 x 4 pillar carrying a 30 x 30 slab from layer 80 up
    val pillar = sq(-2.0, -2.0, 2.0, 2.0)
    val slab = sq(-15.0, -15.0, 15.0, 15.0)
    val tShape = List(n) { j -> if (j < 80) listOf(pillar) else listOf(slab) }

    "T shape: the body stands on the plate straight down, never cuts into the pillar, and a roof sits under the slab" {
        val s = Supports.generate(tShape, heights, params(plateOnly = true))
        areaMm2(s[0].walls) shouldBeGreaterThan 1.0
        // never inside the pillar grown by the XY gap, on any layer
        for (j in 0 until 80) areaMm2(Booleans.intersection(Booleans.unionPositive(all(s[j])), Offset.offset(listOf(pillar), 300))) shouldBe 0.0
        // gap layer 79 is empty; the roof covers the overhang on 77..78
        all(s[79]).isEmpty() shouldBe true
        areaMm2(s[78].interfaceTop) shouldBeGreaterThan 800.0            // slab 900 minus the pillar and its gap
        areaMm2(s[77].interfaceTop) shouldBeGreaterThan 800.0
        s[76].interfaceTop.isEmpty() shouldBe true
        // straight down: every layer's body lays what the one under the roof does, from the bed up
        val under = areaMm2(laid(s[76]))
        under shouldBeGreaterThan 800.0
        for (j in 0..76) areaMm2(laid(s[j])) shouldBe (under plusOrMinus 1e-6)
        // control: the roof's own layers have no body (the roof is all that is under the slab there)
        (s[77].walls + s[78].walls).isEmpty() shouldBe true
    }

    // the same slab over a 20 x 20 block up to layer 40
    val onBlock = List(n) { j -> if (j < 40) listOf(sq(-10.0, -10.0, 10.0, 10.0)) else if (j < 80) listOf(pillar) else listOf(slab) }

    "the body over the block rests on it; from the bed only, none does" {
        val rest = Supports.generate(onBlock, heights, params(plateOnly = false))
        val only = Supports.generate(onBlock, heights, params(plateOnly = true))
        val overBlock = listOf(Offset.offset(listOf(sq(-10.0, -10.0, 10.0, 10.0)), -1000).first())
        areaMm2(Booleans.intersection(Booleans.unionPositive(rest[40].walls), overBlock)) shouldBeGreaterThan 1.0
        for (j in 40 until 80) if (all(only[j]).isNotEmpty()) areaMm2(Booleans.intersection(Booleans.unionPositive(all(only[j])), overBlock)) shouldBe 0.0
        // control: from the bed only, the slab's outer ring is still supported from the plate, its roof included
        areaMm2(only[0].walls) shouldBeGreaterThan 1.0
        areaMm2(only[78].interfaceTop) shouldBeGreaterThan 400.0
    }

    /**
     * The layers of [s]' top-interface pieces above the first layer that reach nothing on the layer below within the
     * overhang step (h): no support line's loop or interface there, and no model.
     */
    fun freeRoofs(s: List<LayerSupport>, outlines: List<List<Polygon>>): List<Int> = (1 until s.size).flatMap { j ->
        val laidBelow = laid(s[j - 1]) + outlines[j - 1]
        val under = if (laidBelow.isEmpty()) laidBelow else Offset.offset(laidBelow, h, Offset.Join.ROUND)
        Polygons.group(s[j].interfaceTop).filter { (o, hs) -> under.isEmpty() || Booleans.intersection(listOf(o) + hs, under).isEmpty() }.map { j }
    }

    // a block with a tunnel open to the bed: a hole [width] x 3 mm straight up to layer 30, then to layer 49 moving 0.3 mm
    // in y per layer, a step beyond what a layer holds (0.2 mm), so its ceiling is a stack of slivers 0.1 mm wide, each over
    // the tunnel's air and further from its wall than a step; then straight up to layer 59, closed at layer 60
    val block = sq(1.0, 1.0, 19.0, 19.0)
    fun tunnelAt(j: Int, width: Double): Polygon {
        val y0 = 2.0 + 0.3 * (j.coerceIn(30, 50) - 30)
        return sq(6.5, y0, 6.5 + width, y0 + 3.0).let { q -> Polygon(LongArray(q.size * 2) { i -> val k = q.size - 1 - i / 2; if (i % 2 == 0) q.x(k) else q.y(k) }) }
    }
    fun tunnel(width: Double) = List(n) { j -> if (j < 60) listOf(block, tunnelAt(j, width)) else listOf(block) }
    // inside the tunnel's shaft, any layer
    val shaft = listOf(sq(6.5, 2.0, 9.0, 11.0))

    "a rising tunnel's ceiling and cap keep their roof on a body in the tunnel's air; control: a roof piece over air is found" {
        val wide = tunnel(2.5)
        tunnelAt(40, 2.5).isCcw() shouldBe false
        val s = Supports.generate(wide, heights, params(plateOnly = false))
        freeRoofs(s, wide) shouldBe emptyList()
        // the ceiling's roof under its slivers, and a body under it, in the shaft
        (30..48).sumOf { areaMm2(Booleans.intersection(s[it].interfaceTop, shaft)) } shouldBeGreaterThan 2.0
        (0..48).sumOf { areaMm2(Booleans.intersection(s[it].walls.let { w -> if (w.isEmpty()) w else Offset.offset(w, 210) }, shaft)) } shouldBeGreaterThan 2.0
        // the cap (layer 60, over the tunnel's last opening) keeps its roof on layers 57 and 58, under the gap layer 59
        areaMm2(s[58].interfaceTop) shouldBeGreaterThan 2.0
        areaMm2(s[57].interfaceTop) shouldBeGreaterThan 2.0
        // control: a piece of roof put beside the block on layer 45, over nothing, is found
        val air = sq(25.0, 7.0, 25.5, 7.5)
        Booleans.intersection(Offset.offset(listOf(air), h), laid(s[44]) + wide[44]).isEmpty() shouldBe true
        val back = s.mapIndexed { j, l -> if (j == 45) LayerSupport(l.base, l.interfaceTop + air, l.interfaceBottom, l.walls) else l }
        freeRoofs(back, wide) shouldBe listOf(45)
    }

    "a tunnel too narrow for a body's loop beside the side gap gets no roof and no body; control: the wide one gets both" {
        // 0.9 mm wide: less the 0.3 mm gap on both sides, 0.3 mm, narrower than a 0.42 mm line
        val narrow = Supports.generate(tunnel(0.9), heights, params(plateOnly = false))
        narrow.all { all(it).isEmpty() } shouldBe true
        val wide = Supports.generate(tunnel(2.5), heights, params(plateOnly = false))
        (0 until n).sumOf { areaMm2(Booleans.intersection(wide[it].interfaceTop, shaft)) } shouldBeGreaterThan 2.0
    }

    // 0.08 mm layers, a 0.14 mm step (about 30 deg), 0.42 mm lines, a column two lines wide
    val fh = 80L
    val fn = 60
    val fineTops = LongArray(fn) { (it + 1) * fh }
    val fine = Supports.Params(overhangStepUm = 140, xyGapUm = 420, topGapUm = fh, interfaceTopLayers = 2, interfaceBottomLayers = 2,
        onPlateOnly = false, lineWidthUm = 420, minWidthUm = 840, grid = Supports.Grid(0.0, 2000 + 420))
    fun fineGen(model: List<List<Polygon>>, p: Supports.Params = fine) = Supports.generate(model, LongArray(fn) { fh }, p, fineTops)
    // a face advancing 0.23 mm a layer from layer 20 to 39: strips beyond the step 0.09 mm wide
    fun edge(j: Int) = 20.0 + 0.23 * (j - 19).coerceIn(0, 20)
    val wide = List(fn) { j -> listOf(sq(0.0, 0.0, edge(j), 20.0)) }

    "a sloped face's roof is its downward area, one ribbon a layer, and stands; control: the strips beyond the step leave slits" {
        // a side gap of half a line, so that a slope this steep has room for a line under each layer's strip right at the top gap
        val near = Supports.Params(overhangStepUm = 140, xyGapUm = 210, topGapUm = fh, interfaceTopLayers = 2, interfaceBottomLayers = 2,
            onPlateOnly = false, lineWidthUm = 420, minWidthUm = 840, grid = Supports.Grid(0.0, 2000 + 420))
        val s = fineGen(wide, near)
        val strips = Supports.overhangs(wide, near, fineTops)
        var slits = 0.0
        for (j in 17..37) {
            // the downward areas of the two layers over the gap layer, less where a line's middle may not run: within the side
            // gap and half a line of the wall, and within half a line of the gap layer's
            val off = Booleans.union(Offset.offset(wide[j], 420), Offset.offset(wide[j + 1], 210))
            val down = (j + 2..j + 3).map { Booleans.difference(wide[it], wide[it - 1]) }.flatten()
            val roof = Booleans.difference(Booleans.unionPositive(down), off)
            areaMm2(Booleans.intersection(s[j].interfaceTop, roof)) shouldBe (areaMm2(roof) plusOrMinus 0.01 * areaMm2(roof))
            val stripsOnly = Booleans.difference(Booleans.unionPositive((j + 2..j + 3).flatMap { strips[it] }), off)
            slits += areaMm2(roof) - areaMm2(stripsOnly)
        }
        // control: the strips alone cover less, by a step-wide slit each
        slits shouldBeGreaterThan 21 * 0.1 * 20.0
        val reading = SupportStanding.read(s, wide, fineTops, SupportStanding.Params(140, 210, 420, 2000))
        SupportStanding.interfaceUnheldShare(s, reading) shouldBeLessThan 1e-3

        // at a side gap of a whole line no middle runs under a layer's own strip right at the top gap: a line under the next
        // layer's strip reaches back under it, and the roof the beads lay is the same downward area, and stands
        val far = fineGen(wide); val missed = java.util.TreeMap<Int, Double>(); var all = 0.0; var cut = 0.0
        for (j in 17..37) {
            val down = (j + 2..j + 3).map { Booleans.difference(wide[it], wide[it - 1]) }.flatten()
            val roof = Booleans.difference(Booleans.unionPositive(down), Offset.offset(wide[j], 420))
            fun left(set: List<Polygon>) = if (set.isEmpty()) areaMm2(roof) else areaMm2(Booleans.difference(roof, set))
            all += areaMm2(roof); missed[j] = left(Offset.offset(far[j].interfaceTop, 210)); cut += left(far[j].interfaceTop)
        }
        val unheld = SupportStanding.interfaceUnheldShare(far, SupportStanding.read(far, wide, fineTops, SupportStanding.Params(140, 420, 420, 2000)))
        println("SupportBodyTest slope at a one-line gap: roof %.2f mm2, not covered by its beads %.3f (by its area alone %.3f), interface %.2f mm2, unheld share %.5f".format(all, missed.values.sum(), cut, far.sumOf { areaMm2(it.interfaceTop) }, unheld))
        unheld shouldBeLessThan 1e-3
        // the beads cover the whole roof on every layer but the first and last of the slope, whose 0.04 mm strip past the side gap has no
        // next layer's strip, and so no line, to reach back from: 0.04 x 20 mm on each, 1.6 of the roof's 98.8 mm2
        for ((j, mm2) in missed) withClue("layer $j") { mm2 shouldBe ((if (j == 18 || j == 37) 0.8 else 0.0) plusOrMinus 0.01) }
        cut shouldBeGreaterThan 0.1 * all
    }

    "a ledge from a straight wall gets a body from the bed; over an undercut its roof stands on the undercut's top; no further than a step past it; controls: no ledge, and a wider undercut's roof" {
        // a ledge 1.2 x 2 mm out from a wall, from layer 30 to 34; the wall is undercut to 20.8 up to layer 26, 19.8 above
        val nub = sq(19.8, 9.0, 21.0, 11.0)
        fun model(low: Double, withNub: Boolean) = List(fn) { j ->
            val wall = sq(0.0, 0.0, if (j <= 26) low else 19.8, 20.0)
            if (withNub && j in 30..34) Booleans.union(listOf(wall), listOf(nub)) else listOf(wall)
        }
        val under = listOf(sq(20.2, 7.0, 24.0, 13.0))
        fun body(gen: List<LayerSupport>) = gen.subList(0, 27).sumOf { l -> if (l.walls.isEmpty()) 0.0 else areaMm2(Booleans.intersection(laid(l), under)) }
        body(fineGen(model(19.8, true))) shouldBeGreaterThan 1.0
        val undercut = model(20.8, true)
        val s = fineGen(undercut)
        areaMm2(s[28].interfaceTop) shouldBeGreaterThan 0.2
        freeRoofs(s, undercut).filter { it < 30 } shouldBe emptyList()
        fineGen(model(19.8, false)).all { all(it).isEmpty() } shouldBe true
        // the roof's room is from 20.43 to 21: over an undercut to 20.4 it is laid to a step past that, 20.54
        fun reaches(low: Double) = fineGen(model(low, true)).filter { it.interfaceTop.isNotEmpty() }.maxOf { l -> l.interfaceTop.maxOf { it.bounds()[2] } }
        reaches(20.4).toDouble() shouldBe (20540.0 plusOrMinus 20.0)
        reaches(20.6).toDouble() shouldBe (20740.0 plusOrMinus 20.0)
    }

    "each body line lies on a body line of the layer below; control: one layer's lines half a pitch off are found" {
        val s = fineGen(wide)
        val pitch = 2000L + 420L
        // the planner's body lines: inside the loop, at support_angle, the support's pitch, on Hatch's global phase
        fun linesOf(j: Int, offsetUm: Double = 0.0) = Hatch.indexed(s[j].base, 0.0, pitch, offsetUm).first
        /** The body lines of layer [j] whose middle lies over layer j - 1's body but on none of its lines. */
        fun offLine(j: Int, mine: LongArray, below: LongArray): Int {
            var off = 0
            for (i in 0 until mine.size / 4) {
                val mx = (mine[4 * i] + mine[4 * i + 2]) / 2; val my = (mine[4 * i + 1] + mine[4 * i + 3]) / 2
                if (s[j - 1].base.none { Polygons.contains(it, mx, my) }) continue
                val on = (0 until below.size / 4).any { k ->
                    Math.abs(below[4 * k + 1] - my) <= 1 && Math.abs(below[4 * k + 3] - my) <= 1 &&
                        mx in minOf(below[4 * k], below[4 * k + 2])..maxOf(below[4 * k], below[4 * k + 2])
                }
                if (!on) off++
            }
            return off
        }
        var checked = 0
        for (j in 1 until 20) {
            val mine = linesOf(j); val below = linesOf(j - 1)
            offLine(j, mine, below) shouldBe 0
            checked += mine.size / 4
        }
        (checked > 50) shouldBe true
        // control: layer 10's lines half a pitch off
        (offLine(10, linesOf(10, pitch / 2.0), linesOf(9)) > 0) shouldBe true
    }

    "the same input twice gives the same support" {
        fun key(gen: List<LayerSupport>) = gen.map { l -> listOf(l.walls, l.base, l.interfaceTop, l.interfaceBottom).map { ps -> ps.map { it.xy.toList() } } }
        key(fineGen(wide)) shouldBe key(fineGen(wide))
        key(Supports.generate(onBlock, heights, params(plateOnly = true))) shouldBe key(Supports.generate(onBlock, heights, params(plateOnly = true)))
    }

    "a face sloping along the body's lines, faster than the step: the loop beside the roof lies on a line or loop below; control: at the body's edge it would not" {
        // a fin whose front runs along the lines (x) and moves out in -y 0.23 mm a layer from layer 10 to 49, more than the
        // 0.14 mm step: the roof takes the body's edge 0.23 mm a layer, and the body narrows upward faster than the step
        fun front(j: Int) = 12.0 - 0.23 * (j - 9).coerceIn(0, 40)
        val fin = List(fn) { j -> listOf(sq(0.0, front(j), 10.0, 20.0)) }
        val s = fineGen(fin)
        val pitch = 2000L + 420L
        val w = 420L; val step = 140L
        /** Whether a support bead along x through [xs] at y [yc] lies within the step of a body line, loop, or interface of [below]. */
        fun heldBy(below: LayerSupport, yc: Long, xs: List<Long>): Boolean {
            val lines = Hatch.indexed(below.base, 0.0, pitch).first
            val itf = (below.interfaceTop + below.interfaceBottom).let { if (it.isEmpty()) it else Offset.offset(it, step) }
            return xs.all { x ->
                val onLine = (0 until lines.size / 4).any { k -> Math.abs(lines[4 * k + 1] - yc) <= step && x in minOf(lines[4 * k], lines[4 * k + 2])..maxOf(lines[4 * k], lines[4 * k + 2]) }
                val onLoop = below.walls.any { pg -> (0 until pg.size).any { i ->
                    val i2 = (i + 1) % pg.size
                    pg.y(i) == pg.y(i2) && Math.abs(pg.y(i) - yc) <= step && x in minOf(pg.x(i), pg.x(i2))..maxOf(pg.x(i), pg.x(i2))
                } }
                val onItf = itf.any { Polygons.contains(it, x, yc - w / 2) } && itf.any { Polygons.contains(it, x, yc + w / 2) }
                onLine || onLoop || onItf
            }
        }
        /** Layer [j] as the body would be laid with its edge where the roof meets it: the body up to the edge, its loop half a line in. */
        fun atEdge(j: Int): LayerSupport {
            val body = listOf(sq(0.0, front(fn - 1), 10.0, front(j + 3)))
            return LayerSupport(Offset.offset(body, -w), listOf(sq(0.0, front(j + 3), 10.0, front(j) - 0.42)), emptyList(), Offset.offset(body, -w / 2))
        }
        val xs = (1..9).map { it * 1000L }
        var read = 0; var hang = 0
        for (j in 1 until fn) {
            if (s[j].walls.isEmpty() || s[j].interfaceTop.isEmpty()) continue
            // the loop's edge beside the roof: its highest y
            val edge = s[j].walls.maxOf { pg -> (0 until pg.size).maxOf { pg.y(it) } }
            withClue("layer $j: the loop beside the roof at y ${edge / 1000.0}") { heldBy(s[j - 1], edge, xs) shouldBe true }
            read++
            // control: with the loop half a line inside the body's edge on this layer and the one below, it lies the face's
            // advance out from the loop below and, mostly, further than the step from every line
            if (!heldBy(atEdge(j - 1), Math.round(front(j + 3) * 1000) - w / 2, xs)) hang++
        }
        withClue("$read layers read, $hang hanging with the loop at the body's edge") { (read >= 20) shouldBe true; (hang > read / 2) shouldBe true }
        // and the roof's interface stands, as the area reading reads it
        SupportStanding.interfaceUnheldShare(s, SupportStanding.read(s, fin, fineTops, SupportStanding.Params(step, 420, 420, 2000))) shouldBeLessThan 1e-3
    }

    "control: a straight column needs no support" {
        val column = List(n) { listOf(pillar) }
        Supports.generate(column, heights, params(plateOnly = false)).all { all(it).isEmpty() } shouldBe true
    }
})
