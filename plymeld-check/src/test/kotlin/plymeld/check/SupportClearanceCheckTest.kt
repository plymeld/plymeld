package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.core.Beyond
import plymeld.core.CenterLine
import plymeld.core.LayerWalls
import plymeld.core.SupportStanding
import plymeld.core.Supports
import plymeld.core.check.ModelCheck
import plymeld.core.check.SupportStandingCheck
import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import java.util.Locale

/**
 * How near support is laid to the model: the generator's rule (Supports.Clearance), and the pre-print check's
 * support-clearance rule (ModelCheck, SupportClearanceCheck), which reads it from the g-code's lines.
 *
 * The generator, on stacks of outlines by hand (a slope, stairs, a foot flaring out under them, a slope in layers of unlike heights),
 * every line of a layer's support grown by half a line: clear of the model on every layer over it nearer than the top gap, of
 * the model on its own layer by the side gap, and of the model under it nearer than the bottom gap. Control: a roof whose
 * lines run to the edge of the area the side gap leaves, on the layers counted at one height, is found on each count.
 *
 * The check, on hand-written lines 0.4 mm wide beside, under, and over a wall's: found where they are closer than the
 * gaps, with how much and the nearest; controls: at the gaps nothing is said; with a gap of 0 that side is not judged; the
 * outline's own allowance (the slicing tolerance) is no finding. Reported, not refused. A wave bead is read as thick as it
 * is, hanging under its layer over support and beside it; controls: as thick as its layer, and hanging clear. A line widest
 * over moves shorter than 0.05 mm is as wide there as the file says and no wider elsewhere, and a wide move is not read past
 * its end into a narrower one's place; controls: the wide moves' plastic given throughout, each is that wide throughout.
 *
 * Beyond the outlines ([Supports.Params.beyond]): what the model lays there is kept off like the outline; control: without it.
 * A line of the model over the outer half of a roof's edge line alone is noticed (Beyond.near), and the roof made again
 * clear of it; controls: before that it lies over it, and a line past the bead's edge changes nothing.
 * A face with no room for a body between the gaps gets nothing and is told as such; controls: a layer more room, and the
 * bottom gap 0. So does one whose body starts in the air beside a steep wall; control: a gentler wall.
 * A face over a valley with room for a body under a part of it is held there and no further, more of it the wider the valley: no strip
 * of roof lies further than the step from a body, or off the model across the gap, though each lies within a step of the one before;
 * control: such a leaning sheet laid on by hand is found. The strip of a shelf in the side gap of its wall is not counted against it;
 * control: by the distance alone it is out of the roof's reach. A face with a body under its outer part and the model across the gap
 * under the rest is held but for its first strips, lower than the gaps; control: none of it high enough for a body. Support that runs on over nothing beside a column that stands is
 * taken away, and the face over it told; control: beside a wall its foot can stand by, it stays.
 */
class SupportClearanceCheckTest : StringSpec({
    fun u(v: Double) = Math.round(v * 1000)
    fun sq(x0: Double, y0: Double, x1: Double, y1: Double) = Polygon(longArrayOf(u(x0), u(y0), u(x1), u(y0), u(x1), u(y1), u(x0), u(y1)))
    fun area(set: List<Polygon>) = if (set.isEmpty()) 0.0 else Booleans.unionPositive(set).sumOf { it.signedAreaMm2() }
    val w = 400L; val side = 400L; val gap = 200L

    /** A stack: each layer's thickness (µm) and how far the model reaches in x (mm) from its middle, at a layer's middle height (mm). */
    class Stack(val name: String, val h: LongArray, half: (Double) -> Double) {
        val tops = LongArray(h.size).also { var z = 0L; for (j in h.indices) { z += h[j]; it[j] = z } }
        val model = List(h.size) { j -> val x = half((tops[j] - h[j] / 2) / 1000.0); listOf(sq(-x, -x, x, x)) }
    }
    val slope = { z: Double -> 3.0 + 3.9 * (z - 2.5).coerceIn(0.0, 2.0) }
    val stairs = { z: Double -> 3.0 + 0.5 * Math.floor((z - 2.5).coerceIn(0.0, 2.0) / 0.16) }
    val stacks = listOf(
        Stack("slope, 0.08 mm layers", LongArray(70) { 80 }, slope),
        Stack("stairs, 0.08 mm layers", LongArray(70) { 80 }, stairs),
        Stack("stairs over a flaring foot, 0.08 mm layers", LongArray(70) { 80 }) { z -> if (z < 1.0) 9.0 - 4 * z else stairs(z) },
        Stack("slope, layers of 0.08 to 0.28 mm", LongArray(40) { longArrayOf(80, 120, 280, 200, 100)[it % 5] }, slope),
    )
    /** How much of what [lines] lays on layer [j], every line [w] wide, lies too near [s]' model: over it, beside it, under it (mm²). */
    fun near(s: Stack, j: Int, lines: List<Polygon>): List<Double> {
        val beads = if (lines.isEmpty()) return listOf(0.0, 0.0, 0.0) else Offset.offset(lines, w / 2 - 2, Offset.Join.ROUND)
        fun on(ks: List<Int>) = ks.flatMap { s.model[it] }.let { if (it.isEmpty()) 0.0 else area(Booleans.intersection(beads, Booleans.unionPositive(it))) }
        return listOf(on((j + 1 until s.h.size).filter { s.tops[it - 1] - s.tops[j] < gap }),
            area(Booleans.intersection(beads, Offset.offset(s.model[j], side, Offset.Join.ROUND))),
            on((0 until j).filter { s.tops[j - 1] - s.tops[it] < gap }))
    }

    "the generator keeps every line clear of the model over, beside, and under it; control: a roof laid to the edge of its area is found" {
        for (s in stacks) withClue(s.name) {
            val p = Supports.Params(overhangStepUm = 200, xyGapUm = side, topGapUm = gap, interfaceTopLayers = 2, interfaceBottomLayers = 1,
                onPlateOnly = false, lineWidthUm = w, minWidthUm = 2 * w, grid = Supports.Grid(0.0, 2400), bottomGapUm = gap)
            val gen = Supports.generate(s.model, s.h, p, s.tops)
            val got = gen.indices.map { j -> near(s, j, gen[j].let { it.walls + it.interfaceTop + it.interfaceBottom }.let { if (it.isEmpty()) it else Booleans.unionPositive(it) }) }
            for (i in 0..2) got.sumOf { it[i] } shouldBe (0.0 plusOrMinus 1e-3)
            // the roof is there, and stands
            val reading = SupportStanding.read(gen, s.model, s.tops, SupportStanding.Params(200, side, w, 2000, gap))
            println("${s.name}: top interface %.1f mm2, %.1f %% of it unheld".format(Locale.ROOT, gen.sumOf { area(it.interfaceTop) }, 100 * SupportStanding.interfaceUnheldShare(gen, reading)))
            gen.sumOf { area(it.interfaceTop) } shouldBeGreaterThan 20.0

            // control: under each layer's own strip, the gap counted in layers of the first's thickness, less the side gap, its lines to its edge
            val layers = ((gap + s.h[0] - 1) / s.h[0]).toInt()
            val old = gen.indices.map { j -> val k = j + 1 + layers
                near(s, j, if (k >= s.h.size) emptyList() else Booleans.difference(Booleans.difference(s.model[k], s.model[k - 1]), Offset.offset(s.model[j], side))) }
            old.sumOf { it[0] } shouldBeGreaterThan 1.0
        }
        // and beside: a line along the edge of the area the side gap leaves reaches half a line into the gap
        val s = stacks[1]
        near(s, 30, Booleans.difference(listOf(sq(-9.0, -9.0, 9.0, 9.0)), Offset.offset(s.model[30], side)))[1] shouldBeGreaterThan 1.0
    }

    "the gaps are counted on the layers as they are: the empty layers over a roof reach the gap, one fewer would not" {
        val tops = longArrayOf(80, 200, 480, 680, 780, 860, 980)
        // from layer 1's top (0.2): 0.28 mm of one layer; from layer 3's (0.68): 0.1, 0.18, 0.3 mm of three
        Supports.overRoof(tops, 1, 200) shouldBe 3
        Supports.overRoof(tops, 3, 200) shouldBe 7
        Supports.overRoof(tops, 3, 180) shouldBe 6
        Supports.roofUnder(tops, 3, 200) shouldBe 1
        Supports.roofUnder(tops, 6, 180) shouldBe 3
        Supports.roofUnder(tops, 1, 200) shouldBe -1
        // support laid touching: the next layer
        Supports.overRoof(tops, 3, 0) shouldBe 4
        Supports.roofUnder(tops, 4, 0) shouldBe 3
        // layers fitted to a surface, a micrometer thin, are the gap; ten thin are not
        val g = Supports.Gap(null, 200)
        (g.keptUm(200) <= 199) shouldBe true
        (g.keptUm(200) > 190) shouldBe true
        Supports.Gap(0, 200).keptUm(200) shouldBe 0L
        Supports.Gap(null, 0).keptUm(200) shouldBe 1L
    }

    "support keeps its gaps from what the model lays outside its outline, over it and beside it; control: not told of it" {
        // a post with a level slab over it, and a line 0.4 mm wide hanging three layers down from the slab's underside
        val h = LongArray(60) { 80 }; val tops = LongArray(60) { (it + 1) * 80L }
        val model = List(60) { j -> if (j < 50) listOf(sq(-3.0, -3.0, 3.0, 3.0)) else listOf(sq(-10.0, -10.0, 10.0, 10.0)) }
        val hung = listOf(sq(6.0, -8.0, 6.4, 8.0))
        fun gen(beyond: Map<Int, List<Polygon>>) = Supports.generate(model, h, Supports.Params(overhangStepUm = 200, xyGapUm = side, topGapUm = gap, interfaceTopLayers = 2, interfaceBottomLayers = 1,
            onPlateOnly = false, lineWidthUm = w, minWidthUm = 2 * w, grid = Supports.Grid(0.0, 2400), bottomGapUm = gap, beyond = beyond), tops)
        fun tooNear(g: List<plymeld.core.LayerSupport>) = g.indices.sumOf { j -> val beads = SupportStanding.laid(g[j], w)
            if (beads.isEmpty()) 0.0 else (47..49).sumOf { m -> when {
                m == j -> area(Booleans.intersection(beads, Offset.offset(hung, side - 2)))
                m > j && tops[m - 1] - tops[j] < gap -> area(Booleans.intersection(beads, hung))
                else -> 0.0 } } }
        val clear = gen((47..49).associateWith { hung })
        tooNear(clear) shouldBe (0.0 plusOrMinus 1e-3)
        clear.sumOf { area(it.interfaceTop) } shouldBeGreaterThan 100.0
        tooNear(gen(emptyMap())) shouldBeGreaterThan 1.0
    }

    "a model's line over the outer half of a roof's edge line alone is kept clear of; controls: before it is, and a line past the bead's edge" {
        // a post with a level slab over it, 20 mm across, and a line 0.4 mm wide beside the slab's edge on the three layers under it
        val h = LongArray(60) { 80 }; val tops = LongArray(60) { (it + 1) * 80L }
        val model = List(60) { j -> if (j < 50) listOf(sq(-3.0, -3.0, 3.0, 3.0)) else listOf(sq(-10.0, -10.0, 10.0, 10.0)) }
        fun params(beyond: Map<Int, List<Polygon>>) = Supports.Params(overhangStepUm = 200, xyGapUm = side, topGapUm = gap, interfaceTopLayers = 2, interfaceBottomLayers = 1,
            onPlateOnly = false, lineWidthUm = w, minWidthUm = 2 * w, grid = Supports.Grid(0.0, 2400), bottomGapUm = gap, beyond = beyond)
        /** What support must be made again clear of for the line with its middle at [x], and how much of it lies over the roof's beads before and after (mm²). */
        fun at(x: Double): Triple<Map<Int, List<Polygon>>?, Double, Double> {
            val walls = List(60) { j -> LayerWalls(emptyList(), emptyList(), if (j in 47..49) listOf(CenterLine(longArrayOf(u(x), -8000, u(x), 8000), longArrayOf(w, w))) else emptyList()) }
            fun near(p: Supports.Params) = Beyond.near(Supports.generated(model, h, p, tops), model, tops, p, { 450L }, listOf(walls)) { emptyList() }
            fun over(p: Supports.Params) = Supports.generated(model, h, p, tops).layers[46].interfaceTop.let { r -> if (r.isEmpty()) 0.0 else
                area(Booleans.intersection(Offset.offset(r, w / 2 - 2, Offset.Join.ROUND), listOf(sq(x - 0.2, -8.0, x + 0.2, 8.0)))) }
            val more = near(params(emptyMap()))
            val then = params(more ?: emptyMap())
            near(then).shouldBeNull()
            return Triple(more, over(params(emptyMap())), over(then))
        }
        // the roof's lines run to the slab's edge at 10 mm, their beads to 10.2: the line's edge at 10.1, then at 10.25
        at(10.3).let { (more, before, after) -> more.shouldNotBeNull().keys shouldBe setOf(47, 48, 49); before shouldBeGreaterThan 1.0; after shouldBe (0.0 plusOrMinus 1e-3) }
        at(10.45).let { (more, before, _) -> more.shouldBeNull(); before shouldBe 0.0 }
    }

    "a face too low over the model for a body between the gaps gets no support, and is told; controls: a layer more room, a gap of 0, and a bore too narrow" {
        // a 20 mm block to 2 mm, a post, and a 12 mm slab [empty] layers over the block, at 0.08 mm: the gaps are three layers each, the interface two
        fun model(empty: Int) = List(25 + empty + 20) { j -> listOf(if (j < 25) sq(-10.0, -10.0, 10.0, 10.0) else if (j < 25 + empty) sq(-3.0, -3.0, 3.0, 3.0) else sq(-6.0, -6.0, 6.0, 6.0)) }
        fun gen(m: List<List<Polygon>>, bottom: Long = gap) = Supports.generated(m, LongArray(m.size) { 80 }, Supports.Params(overhangStepUm = 200, xyGapUm = side, topGapUm = gap, interfaceTopLayers = 2,
            interfaceBottomLayers = 1, onPlateOnly = false, lineWidthUm = w, minWidthUm = 2 * w, grid = Supports.Grid(0.0, 2400), bottomGapUm = bottom), LongArray(m.size) { (it + 1) * 80L })
        fun laid(g: Supports.Generated) = g.layers.sumOf { area(it.walls + it.base + it.interfaceTop + it.interfaceBottom) }
        for (empty in listOf(7, 8)) withClue("$empty layers over the block") {
            val g = gen(model(empty))
            laid(g) shouldBe 0.0
            g.bare.single().let { it.why shouldBe Supports.Why.LOW; it.pieces.keys shouldBe setOf(25 + empty); it.areaMm2 shouldBeGreaterThan 50.0 }
            g.faces.sumOf { area(it) } shouldBe 0.0
        }
        gen(model(9)).let { laid(it) shouldBeGreaterThan 100.0; it.bare.shouldBeEmpty(); area(it.faces[34]) shouldBeGreaterThan 50.0 }
        gen(model(8), bottom = 0).let { laid(it) shouldBeGreaterThan 100.0; it.bare.shouldBeEmpty() }
        // a bore 1.1 mm across up into a block: 0.3 mm between the side gaps, less than a line
        val bore = List(60) { j -> listOf(sq(-6.0, -6.0, 6.0, 6.0)) + if (j < 40) listOf(Polygon(longArrayOf(-550, -550, -550, 550, 550, 550, 550, -550))) else emptyList() }
        gen(bore).let { laid(it) shouldBe 0.0; it.bare.single().why shouldBe Supports.Why.NARROW }
    }

    /**
     * How much of the roof [g] lays under [model] lies on nothing (mm²), read here on its own: further than [step] from every body
     * under it, straight down through the interface alone, and not straight over the model across the [bottom] gap.
     */
    fun onNothing(g: List<plymeld.core.LayerSupport>, model: List<List<Polygon>>, tops: LongArray, step: Long, bottom: Long): Double {
        fun grown(set: List<Polygon>) = if (set.isEmpty()) set else Offset.offset(Booleans.unionPositive(set), step + 15, Offset.Join.ROUND)
        var foot: List<Polygon> = emptyList(); var sum = 0.0
        for (j in 1 until g.size) {
            val body = SupportStanding.laid(plymeld.core.LayerSupport(g[j - 1].base, emptyList(), g[j - 1].interfaceBottom, g[j - 1].walls), w)
            val over = (j - 1 downTo 0).let { ks -> val far = ks.firstOrNull { tops[j - 1] - tops[it] >= bottom } ?: 0; (far until j).flatMap { model[it] } }
            val up = if (foot.isEmpty() || g[j - 1].interfaceTop.isEmpty()) emptyList() else Booleans.intersection(grown(g[j - 1].interfaceTop), foot)
            foot = (grown(body) + over + up + (if (j == 1) grown(g[0].interfaceTop) else emptyList())).let { if (it.isEmpty()) it else Booleans.unionPositive(it) }
            if (g[j].interfaceTop.isNotEmpty()) sum += area(if (foot.isEmpty()) g[j].interfaceTop else Booleans.difference(g[j].interfaceTop, foot))
        }
        return sum
    }

    "a face close over a slope is held only where a body stands under its roof, more of it the wider the valley; control: strips each leaning on the one before are found" {
        // a hill whose top falls 0.08 mm in [a] mm to the right, bowed 0.1 mm in at the middle, and beside it a face rising 0.08 mm in 0.15 mm
        // to the left, [apart] mm from the hill where it starts: the valley between them narrows only slowly upward
        val n = 90; val tops = LongArray(n) { (it + 1) * 80L }
        fun gen(a: Double, apart: Double): Pair<List<List<Polygon>>, Supports.Generated> {
            val model = List(n) { j -> val e = 10 - a * (j - 30); val face = 10 + apart - 0.15 * (j - 30).coerceIn(0, 22)
                Booleans.unionPositive(listOf(sq(maxOf(face, e), 0.0, 20.0, 5.0), Polygon(longArrayOf(0, 0, u(e), 0, u(e - 0.1), 2500, u(e), 5000, 0, 5000)))) }
            return model to Supports.generated(model, LongArray(n) { 80 }, Supports.Params(overhangStepUm = 140, xyGapUm = side, topGapUm = 195, interfaceTopLayers = 2, interfaceBottomLayers = 1,
                onPlateOnly = false, lineWidthUm = w, grid = Supports.Grid(0.0, 2400), bottomGapUm = 195), tops)
        }
        fun loops(g: Supports.Generated) = g.layers.count { it.walls.isNotEmpty() }
        fun whole(b: Supports.Bare) = b.whole.values.sumOf { area(it) }
        val shares = listOf(1.4, 1.5, 1.6, 1.7).map { apart -> withClue("$apart mm apart") {
            val (model, g) = gen(0.13, apart)
            g.layers.sumOf { area(it.interfaceTop) } shouldBeGreaterThan 0.5
            onNothing(g.layers, model, tops, 140, 195) shouldBeLessThan 1e-3
            val b = g.bare.single(); b.why shouldBe Supports.Why.PART
            // where it is held, support lies under it: nothing held where there is no roof
            g.faces.indices.filter { g.faces[it].isNotEmpty() }.all { k -> (maxOf(0, k - 10) until k).any { g.layers[it].interfaceTop.isNotEmpty() } } shouldBe true
            1 - b.areaMm2 / whole(b)
        } }
        println("SupportClearanceCheckTest valley: held " + shares.joinToString { "%.0f %%".format(Locale.ROOT, 100 * it) })
        shares.zipWithNext().all { (a, b) -> b > a + 0.03 } shouldBe true
        (shares.first() in 0.1..0.5 && shares.last() in 0.7..0.95) shouldBe true
        // control: on the narrow valley's support, the strips of interface goes on up under the face, each 0.15 mm beside the last
        gen(0.13, 1.4).let { (model, g) ->
            val last = g.layers.indexOfLast { it.interfaceTop.isNotEmpty() }; val x = g.layers[last].interfaceTop.minOf { it.bounds()[0] } / 1000.0
            val sheet = g.layers.mapIndexed { j, l -> val e = x - 0.15 * (j - last); if (j !in last + 1..last + 8) l else plymeld.core.LayerSupport(l.base, listOf(sq(e, 1.0, e + 0.3, 4.0)), l.interfaceBottom, l.walls) }
            onNothing(sheet, model, tops, 140, 195) shouldBeGreaterThan 3.0
        }
        for ((a, apart) in listOf(0.13 to 2.0, 0.08 to 3.0)) withClue("$apart mm apart, the hill's top falling 0.08 mm in $a") {
            val (model, g) = gen(a, apart)
            g.bare.shouldBeEmpty(); (loops(g) > 10) shouldBe true
            SupportStanding.interfaceUnheldShare(g.layers, SupportStanding.read(g.layers, model, tops, SupportStanding.Params(140, side, w, 2000, 195))) shouldBeLessThan 0.2
        }
    }

    "a face leaning out over a plate is held but for its first strips, lower than the gaps, its interface near the wall straight over the plate across the gap; control: a face low over the plate everywhere, none" {
        // a fin leaning out 0.29 mm a layer of 0.2 mm (55 degrees) over a plate 1 mm thick: near the wall the face is too low for a
        // body, and further out a body stands on the plate; the control's fin is four layers tall
        fun gen(tall: Int): Supports.Generated { val n = 5 + tall
            val m = List(n) { j -> listOf(if (j < 5) sq(-10.0, -10.0, 10.0, 10.0) else sq(0.0, -2.5, 3.0 + (0.2 * j - 0.9) * Math.tan(Math.toRadians(55.0)), 2.5)) }
            return Supports.generated(m, LongArray(n) { 200 }, Supports.Params(overhangStepUm = 200, xyGapUm = side, topGapUm = 200, interfaceTopLayers = 3, interfaceBottomLayers = 1,
                onPlateOnly = false, lineWidthUm = w, grid = Supports.Grid(0.0, 2400), bottomGapUm = 200), LongArray(n) { (it + 1) * 200L }) }
        gen(15).let { g -> g.bare.single().let { b -> b.why shouldBe Supports.Why.PART
                (b.pieces.keys.max() < 5 + 2 + 3) shouldBe true; b.areaMm2 shouldBeLessThan 0.1 * b.whole.values.sumOf { area(it) } }
            area(g.layers[6].interfaceTop) shouldBeGreaterThan 2.0; g.layers[6].walls.shouldNotBeEmpty() }
        gen(4).let { g -> g.layers.sumOf { area(it.walls + it.interfaceTop) } shouldBe 0.0; g.bare.size shouldBe 1 }
    }

    "a body that starts in the air beside a wall holds nothing; control: beside a slope a foot can stand by" {
        // a wall leaning back [back] mm a layer, 0.4 mm lines, and a level shelf from the wall's top out to 1.5 mm past where
        // the valley's floor would be: the room beside the wall takes a line only from some way up
        val n = 120; val tops = LongArray(n) { (it + 1) * 80L }
        fun gen(back: Double) = List(n) { j -> val wall = sq(0.0, 0.0, 10 - back * (minOf(j, 100) - 20).coerceAtLeast(0), 6.0)
            Booleans.unionPositive(if (j < 20) listOf(sq(0.0, 0.0, 20.0, 6.0)) else if (j < 100) listOf(wall) else listOf(sq(0.0, 0.0, 10.0, 6.0))) }.let { model ->
            Supports.generated(model, LongArray(n) { 80 }, Supports.Params(overhangStepUm = 140, xyGapUm = side, topGapUm = 195, interfaceTopLayers = 2, interfaceBottomLayers = 1,
                onPlateOnly = false, lineWidthUm = w, grid = Supports.Grid(0.0, 2400), bottomGapUm = 195), tops) }
        // 0.0125 mm a layer, 81 degrees from level: 1 mm of room at the top, the first line 5 mm up; 0.03 mm a layer: 69 degrees
        gen(0.0125).let { g -> g.layers.sumOf { area(it.walls + it.interfaceTop) } shouldBe 0.0; g.bare.single().why shouldBe Supports.Why.NARROW }
        gen(0.03).let { g -> g.bare.shouldBeEmpty(); g.layers.sumOf { area(it.interfaceTop) } shouldBeGreaterThan 5.0 }
    }

    "the strip of a face in the side gap of its wall is not counted against it; control: it lies out of the roof's reach" {
        // a wall leaning back 0.03 mm a layer, or upright, under a level shelf 3 mm out from its top
        val n = 120; val tops = LongArray(n) { (it + 1) * 80L }; val step = 140L
        for (back in listOf(0.0, 0.03)) withClue("leaning back $back mm a layer") {
            val model = List(n) { j -> val at = 10 - back * (minOf(j, 100) - 20).coerceAtLeast(0)
                Booleans.unionPositive(if (j < 20) listOf(sq(0.0, 0.0, 20.0, 6.0)) else if (j < 100) listOf(sq(0.0, 0.0, at, 6.0)) else listOf(sq(0.0, 0.0, 13.0, 6.0))) }
            val g = Supports.generated(model, LongArray(n) { 80 }, Supports.Params(overhangStepUm = step, xyGapUm = side, topGapUm = 195, interfaceTopLayers = 2, interfaceBottomLayers = 1,
                onPlateOnly = false, lineWidthUm = w, grid = Supports.Grid(0.0, 2400), bottomGapUm = 195), tops)
            g.bare.shouldBeEmpty()
            val face = Booleans.difference(model[100], Offset.offset(model[99], step))
            area(g.faces[100]) shouldBe (area(face) plusOrMinus 1e-3)
            // the strip by the wall, 0.4 mm less a step on each side (further out by a leaning wall), as long as the wall
            val beads = Offset.offset(g.layers[96].interfaceTop, w / 2, Offset.Join.ROUND)
            area(Booleans.difference(face, Offset.offset(beads, step + 10, Offset.Join.ROUND))) shouldBeGreaterThan 0.1 * 6
        }
    }

    "support that hangs from a column that stands is taken away with what lies on it; control: beside a gentler wall it stands" {
        // the shelf again, over the same wall from y 0 to 6 alone, and over open floor from there to y 20: beside the wall the
        // support's lines, begun in the air, run on from the column over the floor (which reaches a step further along the wall each layer)
        val n = 120; val tops = LongArray(n) { (it + 1) * 80L }
        fun gen(back: Double) = List(n) { j -> val wall = sq(0.0, 0.0, 10 - back * (minOf(j, 100) - 20).coerceAtLeast(0), 6.0)
            Booleans.unionPositive(if (j < 20) listOf(sq(0.0, 0.0, 20.0, 20.0)) else if (j < 100) listOf(wall, sq(0.0, 6.0, 3.0, 20.0)) else listOf(sq(0.0, 0.0, 10.0, 20.0))) }.let { model ->
            model to Supports.generated(model, LongArray(n) { 80 }, Supports.Params(overhangStepUm = 140, xyGapUm = side, topGapUm = 195, interfaceTopLayers = 2, interfaceBottomLayers = 1,
                onPlateOnly = false, lineWidthUm = w, grid = Supports.Grid(0.0, 2400), bottomGapUm = 195), tops) }
        fun unheld(g: Pair<List<List<Polygon>>, Supports.Generated>) =
            SupportStanding.read(g.second.layers, g.first, tops, SupportStanding.Params(140, side + w / 2, w, 2000, 195)).sumOf { area(it.unheld) }
        fun beside(g: Supports.Generated) = g.layers.sumOf { l -> area(Booleans.intersection(Booleans.unionPositive(SupportStanding.laid(l, w)), listOf(sq(8.0, 0.0, 10.5, 3.0)))) }
        val steep = gen(0.0125); val gentle = gen(0.03)
        println("SupportClearanceCheckTest hanging: beside the steep wall %.2f mm2, on nothing %.3f; beside the gentle one %.2f, %.3f".format(Locale.ROOT, beside(steep.second), unheld(steep), beside(gentle.second), unheld(gentle)))
        // the face over what is taken away is told, about 0.8 by 6 mm of it, and the rest held
        steep.second.bare.single().let { b -> b.why shouldBe Supports.Why.PART; b.areaMm2 shouldBe (4.6 plusOrMinus 0.7); (b.bounds()[3] < 6500L) shouldBe true }
        gentle.second.bare.shouldBeEmpty()
        area(steep.second.layers[95].interfaceTop) shouldBeGreaterThan 50.0
        beside(steep.second) shouldBe 0.0
        unheld(steep) shouldBeLessThan 0.05
        beside(gentle.second) shouldBeGreaterThan 5.0
        unheld(gentle) shouldBeLessThan 0.05
    }

    // the check, on hand-written lines
    val post = testBox(100f, 100f, 0f, 104f, 104f, 2f)
    val reach = SupportStandingCheck.Reach(stepMm = 0.14, bridgeMm = 2.0, sideGapMm = 0.4, bottomGapMm = 0.2, topGapMm = 0.2)
    fun f(v: Double) = String.format(Locale.ROOT, "%.3f", v)
    /** A run along y (101 to 103) at [x], laid with E per mm for a 0.4 mm line on 0.08 mm. */
    fun line(feature: String, x: Double) =
        "G1 E-0.8 F2400\nG1 X${f(x)} Y101 F18000\nG1 E0.8 F2400\n; FEATURE: $feature\n; LINE_WIDTH: 0.4\nG1 F3000\nG1 X${f(x)} Y103 E0.0256\n"
    fun layer(z: Double, body: String) = "; CHANGE_LAYER\n; Z_HEIGHT: ${f(z)}\n; LAYER_HEIGHT: 0.08\nG1 Z${f(z)} F600\n$body"
    fun file(vararg layers: String) = "M83\nG28\nM109 S210\n" + layers.joinToString("") + "G1 E-0.8 F2400\nG1 Z5 F600\nM104 S0\n"
    fun check(text: String, r: SupportStandingCheck.Reach? = reach, tolMm: Double = 0.0) = ModelCheck.checkAll(text, listOf(post), 0.0, supportReach = r, slicingTolMm = tolMm)
    fun said(r: ModelCheck.Result) = r.said.filter { it.startsWith("support: laid closer") }
    /** Support on the layer at 0.08 mm at x 102, and the model's line at [x] on the layer [empty] empty layers over it. */
    fun over(empty: Int, x: Double = 102.0) = file(layer(0.08, line("Support interface", 102.0)), layer(0.08 * (empty + 2), line("Outer wall", x)))

    "a model's line over support nearer than the top gap is found, whatever part of the bead it covers; controls: three empty layers, none over it, a gap of 0" {
        val two = check(over(2))
        two.clearance.shouldNotBeNull().let { it.over.shortMm shouldBe (2.0 plusOrMinus 1e-6); it.over.nearestMm shouldBe (0.16 plusOrMinus 1e-6)
            it.beside.shortMm shouldBe 0.0; it.under.shortMm shouldBe 0.0; it.supportMm shouldBe (2.0 plusOrMinus 1e-6) }
        said(two).single() shouldContain "of its 2.0 mm of lines, 2.0 mm with less than 0.200 mm of empty layers between it and the model over it (on 1 layer(s); the nearest 0.160 mm, at 102.00, "
        two.problems.filter { "support" in it }.shouldBeEmpty()
        // half a line over: a strip of the bead 0.2 mm wide lies under it
        check(over(2, 102.2)).clearance.shouldNotBeNull().over.shortMm shouldBe (2.0 plusOrMinus 1e-6)
        said(check(over(3))).shouldBeEmpty()
        said(check(over(2, 102.4))).shouldBeEmpty()
        said(check(over(2), SupportStandingCheck.Reach(0.14, 2.0, 0.4, 0.2, 0.0))).shouldBeEmpty()
        check(over(2), null).clearance.shouldBeNull()
    }

    "a wave bead over support is read as thick as it is, hanging under its layer; controls: as thick as its layer, and clear of support" {
        val waves = SupportStandingCheck.Reach(0.14, 2.0, 0.4, 0.2, 0.2) { 0.45 }
        fun waved(empty: Int, x: Double) = file(layer(0.08, line("Support interface", 102.0)), layer(0.08 * (empty + 2), line("Wave overhang", x)))
        // four empty layers by the layers, 0.40 mm up; its underside 0.45 mm under its top hangs into support's layer
        check(waved(3, 102.0), waves).clearance.shouldNotBeNull().over.let { it.shortMm shouldBe (2.0 plusOrMinus 1e-6); it.nearestMm shouldBe (0.0 plusOrMinus 1e-6) }
        said(check(waved(3, 102.0))).shouldBeEmpty()
        // beside it: 0.6 mm middle to middle, less half of each bead (0.2 and 0.225)
        check(waved(3, 102.6), waves).clearance.shouldNotBeNull().beside.let { it.shortMm shouldBe (2.0 plusOrMinus 1e-6); it.nearestMm shouldBe (0.175 plusOrMinus 1e-3) }
        said(check(waved(3, 102.6))).shouldBeEmpty()
        // its underside 0.03 mm over support, and 0.27 mm: over it alone, then neither
        check(waved(5, 102.0), waves).clearance.shouldNotBeNull().over.nearestMm shouldBe (0.03 plusOrMinus 1e-6)
        said(check(waved(5, 102.6), waves)).shouldBeEmpty()
        said(check(waved(8, 102.0), waves)).shouldBeEmpty()
    }

    "a line widest over moves shorter than 0.05 mm is that wide there alone; control: that plastic throughout" {
        // a wall 0.8 mm wide over 0.2 mm of 0.02 mm moves, a third as wide as that before and after, two empty layers over support beside it
        val e = { wide: Double -> 0.08 * (wide - 0.08 * (1 - Math.PI / 4)) / 2.405 }
        fun wall(x: Double, thin: Double): String = buildString {
            append("G1 E-0.8 F2400\nG1 X${f(x)} Y101 F18000\nG1 E0.8 F2400\n; FEATURE: Outer wall\n; LINE_WIDTH: 0.8\nG1 F3000\n")
            fun to(y: Double, len: Double, w: Double) = append("G1 X${f(x)} Y${f(y)} E${String.format(Locale.ROOT, "%.6f", e(w) * len)}\n")
            to(101.9, 0.9, thin)
            for (i in 1..10) to(101.9 + 0.02 * i, 0.02, 0.8)
            to(103.0, 0.9, thin)
        }
        // support's bead ends 0.25 mm from the wall's middle: under the wide stretch, clear of the thin one
        fun near(thin: Double) = check(file(layer(0.08, line("Support interface", 102.45)), layer(0.24, wall(102.0, thin))))
            .clearance.shouldNotBeNull().over.shortMm
        // the wide stretch, 0.2 mm, and as far past it each way as support's round bead there still meets its side, 0.19 mm:
        // 0.59 mm, read in pieces 0.1 mm long
        near(0.3) shouldBe (0.59 plusOrMinus 0.11)
        near(0.8) shouldBe (2.0 plusOrMinus 0.05)
    }

    "a wide move is not read past its end into a narrower one's place; control: the narrower ones as wide" {
        // a wall coming in along x, its last 0.1 mm 0.7 mm wide, then turning along y; support past the turn, 0.25 mm from
        // the turn's middle to its bead's edge: clear of a line 0.3 mm wide, not of one 0.7 mm wide
        val e = { wide: Double -> 0.08 * (wide - 0.08 * (1 - Math.PI / 4)) / 2.405 }
        fun wall(thin: Double): String = buildString {
            append("G1 E-0.8 F2400\nG1 X103 Y102 F18000\nG1 E0.8 F2400\n; FEATURE: Outer wall\n; LINE_WIDTH: 0.7\nG1 F3000\n")
            fun to(x: Double, y: Double, len: Double, w: Double) = append("G1 X${f(x)} Y${f(y)} E${String.format(Locale.ROOT, "%.6f", e(w) * len)}\n")
            to(102.1, 102.0, 0.9, thin); to(102.0, 102.0, 0.1, 0.7); to(102.0, 103.0, 1.0, thin)
        }
        fun near(thin: Double) = check(file(layer(0.08, line("Support interface", 101.55)), layer(0.24, wall(thin)))).clearance.shouldNotBeNull().over.shortMm
        near(0.3) shouldBe 0.0
        near(0.7) shouldBeGreaterThan 0.9
    }

    "support beside the model nearer than the side gap, edge to edge, is found; controls: at the gap, and within the slicing tolerance of it" {
        fun beside(edge: Double) = file(layer(0.08, line("Outer wall", 102.0) + line("Support", 102.4 + edge)))
        val near = check(beside(0.2))
        near.clearance.shouldNotBeNull().beside.let { it.shortMm shouldBe (2.0 plusOrMinus 1e-6); it.nearestMm shouldBe (0.2 plusOrMinus 1e-3) }
        said(near).single() shouldContain "2.0 mm less than 0.400 mm beside the model, edge to edge (on 1 layer(s); the nearest 0.200 mm"
        said(check(beside(0.4))).shouldBeEmpty()
        said(check(beside(0.39))).size shouldBe 1
        said(check(beside(0.39), tolMm = 0.0125)).shouldBeEmpty()
        // on another layer it is not beside it
        said(check(file(layer(0.08, line("Outer wall", 102.0)), layer(0.16, line("Support", 102.6))))).shouldBeEmpty()
    }

    "support over the model nearer than the bottom gap is found, in whatever order the file lays the layers; control: three empty layers" {
        fun under(empty: Int) = listOf(layer(0.08, line("Outer wall", 102.0)), layer(0.08 * (empty + 2), line("Support", 102.0)))
        for (order in listOf(under(2), under(2).reversed()))
            check(file(*order.toTypedArray())).clearance.shouldNotBeNull().under.let { it.shortMm shouldBe (2.0 plusOrMinus 1e-6); it.nearestMm shouldBe (0.16 plusOrMinus 1e-6) }
        said(check(file(*under(3).toTypedArray()))).shouldBeEmpty()
    }
})
