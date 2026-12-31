package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import plymeld.core.LayerSupport
import plymeld.core.SupportStanding
import plymeld.core.Supports
import plymeld.geom.Polygon
import java.util.Locale

/**
 * SupportStanding: whether support stands (each layer's laid area within the overhang step of what is held on the layer
 * below, read from the bed up, a short piece held at both ends counting as a bridge) and holds (the share of each
 * face's footprint with held interface under it).
 *
 * Controls, on stacks of support built by hand: a column straight up from the bed is held; one layer of it shifted 1 mm
 * reads unheld there (and the layer above, where it lies over the gap the shift left); shifted by the step it is held.
 * A roof with no body under it reads 0 % held, the same roof on a body 100 %. A strip spanning two body strips 1.6 mm
 * apart is a bridge, held; 3.6 mm apart (more than the spacing) it is not; a strip held along one side only is not.
 *
 * The generator (Supports.generate, the body under every roof) held to what a support that stands meets: a block whose
 * underside rises 0.3, 0.5, and 0.75 mm a layer at 0.08 mm layers and 0.3 and 0.5 mm a layer at 0.2 mm layers, and a level
 * underside on a post (a T): under 2 % of the top interface unheld, and every face over 95 % held where an interface line may run right at the top gap
 * (at 0.3 mm a layer at 0.2 mm layers none may, and the face is held a layer lower); the reading covers
 * exactly what was laid. The controls above are what makes each of these able to fail (a roof with no body reads 0 %
 * held and all of its interface unheld).
 */
class SupportStandingTest : StringSpec({
    fun u(v: Double) = Math.round(v * 1000)
    fun sq(x0: Double, y0: Double, x1: Double, y1: Double) = Polygon(longArrayOf(u(x0), u(y0), u(x1), u(y0), u(x1), u(y1), u(x0), u(y1)))
    fun area(set: List<Polygon>) = set.sumOf { it.signedAreaMm2() }

    // the bundled support values for a 0.4 mm bore: lines 0.4 mm wide, the side gap one line, the body's lines 2 mm
    // apart. TEST VALUE: an overhang step of 0.14 mm (about 30 deg at 0.08 mm layers), stricter than the bundled filaments' half line
    val step = 140L
    val standing = SupportStanding.Params(stepUm = step, sideGapUm = 400, lineWidthUm = 400, spacingUm = 2000, bottomGapUm = 1)
    fun tops(n: Int, h: Long) = LongArray(n) { (it + 1) * h }
    fun body(vararg squares: Polygon) = LayerSupport(squares.toList(), emptyList(), emptyList())

    "a column from the bed is held; one layer shifted 1 mm reads unheld there and above; shifted by the step it is held" {
        val n = 10
        val none = List(n) { emptyList<Polygon>() }
        fun column(shiftUm: Long) = List(n) { j -> val dx = if (j == 5) shiftUm / 1000.0 else 0.0; body(sq(dx, 0.0, 3.0 + dx, 3.0)) }
        val straight = SupportStanding.read(column(0), none, tops(n, 200), standing)
        straight.sumOf { it.unheldMm2 } shouldBe 0.0
        val shifted = SupportStanding.read(column(1000), none, tops(n, 200), standing)
        // layer 5 (x 1 to 4) over layer 4 (x 0 to 3): x 3.14 to 4 unheld; layer 6 (x 0 to 3) over what layer 5 holds (x 1
        // to 3.14): x 0 to 0.86 unheld, and every layer above it over that gap
        shifted[5].unheldMm2 shouldBe ((1.0 - 0.14) * 3.0 plusOrMinus 0.01)
        shifted[6].unheldMm2 shouldBe ((1.0 - 0.14) * 3.0 plusOrMinus 0.01)
        shifted[4].unheldMm2 shouldBe 0.0
        val byStep = SupportStanding.read(column(step), none, tops(n, 200), standing)
        byStep.sumOf { it.unheldMm2 } shouldBeLessThan 1e-3
        // and 20 µm past the step: a sliver unheld
        SupportStanding.read(column(step + 20), none, tops(n, 200), standing)[5].unheldMm2 shouldBeGreaterThan 0.03
    }

    // a slab 6 x 6 mm floating from layer 20 to 24 (nothing under it in the model), its roof under the top gap (layer 19)
    // on layers 17 and 18
    val fn = 25
    val slab = sq(0.0, 0.0, 6.0, 6.0)
    val floating = List(fn) { j -> if (j >= 20) listOf(slab) else emptyList() }
    val fp = Supports.Params(overhangStepUm = step, xyGapUm = 400, topGapUm = 200, interfaceTopLayers = 2, interfaceBottomLayers = 0,
        onPlateOnly = false, lineWidthUm = 400, minWidthUm = 800, grid = Supports.Grid(0.0, 2000 + 400))
    /** Each face's held share; [beside]: its footprint read less where no interface line may run, for the model beside it. */
    fun holding(model: List<List<Polygon>>, gen: List<LayerSupport>, p: Supports.Params, t: LongArray, beside: Boolean = false): Map<Int, Double> {
        val oh = Supports.overhangsAndStacks(model, p, t, t, p.minWidthUm)
        val faces = Supports.Faces(oh.byLayer, oh.stacks, t, p.minWidthUm)
        return SupportStanding.holding(faces, model.size, gen, SupportStanding.read(gen, model, t, standing), { Supports.roofUnder(t, it, p.topGapUm) },
            if (beside) Supports.Clearance(model, t, p) else null)
    }

    "a roof with no body under it holds 0 %; control: the same roof on a body from the bed holds 100 %" {
        val t = tops(fn, 200)
        val roofOnly = List(fn) { j -> if (j == 17 || j == 18) LayerSupport(emptyList(), listOf(slab), emptyList()) else body() }
        val onBody = List(fn) { j -> if (j == 17 || j == 18) LayerSupport(emptyList(), listOf(slab), emptyList()) else if (j < 17) body(slab) else body() }
        val bare = holding(floating, roofOnly, fp, t)
        bare.size shouldBe 1
        bare.values.single() shouldBe 0.0
        SupportStanding.interfaceUnheldShare(roofOnly, SupportStanding.read(roofOnly, floating, t, standing)) shouldBe (1.0 plusOrMinus 1e-9)
        val held = holding(floating, onBody, fp, t)
        held.values.single() shouldBe (1.0 plusOrMinus 1e-6)
        SupportStanding.interfaceUnheldShare(onBody, SupportStanding.read(onBody, floating, t, standing)) shouldBe (0.0 plusOrMinus 1e-9)
    }

    "a strip spanning two body strips 1.6 mm apart is a bridge; 3.6 mm apart, or held along one side, it is not" {
        val n = 3
        val none = List(n) { emptyList<Polygon>() }
        // on layer 1, two body strips along y; on layer 2 a strip across them (along x), each end over a body strip
        fun span(gapMm: Double): List<LayerSupport> {
            val a = sq(0.0, 0.0, 0.4, 5.0); val b = sq(0.4 + gapMm, 0.0, 0.8 + gapMm, 5.0)
            return listOf(body(a, b), body(a, b), body(sq(0.0, 2.0, 0.8 + gapMm, 2.4)))
        }
        SupportStanding.read(span(1.6), none, tops(n, 200), standing)[2].unheldMm2 shouldBe 0.0
        SupportStanding.read(span(3.6), none, tops(n, 200), standing)[2].unheldMm2 shouldBeGreaterThan 0.5
        // control: a strip 1 mm wide hanging off one body strip's side, held along that side only
        val side = listOf(body(sq(0.0, 0.0, 0.4, 5.0)), body(sq(0.0, 0.0, 0.4, 5.0)), body(sq(0.0, 0.0, 1.4, 5.0)))
        SupportStanding.read(side, none, tops(n, 200), standing)[2].unheldMm2 shouldBe ((1.0 - 0.14) * 5.0 plusOrMinus 0.01)
    }

    // the generator with the bundled values for a 0.4 mm bore (a column two lines wide), the top gap 0.2 mm in whole
    // layers, two interface layers; support kept a layer off the model's top
    fun bodyOf(model: List<List<Polygon>>, h: Long): Triple<List<LayerSupport>, Supports.Params, LongArray> {
        val n = model.size
        val t = tops(n, h)
        val p = Supports.Params(overhangStepUm = step, xyGapUm = 400, topGapUm = 200, interfaceTopLayers = 2, interfaceBottomLayers = 0,
            onPlateOnly = false, lineWidthUm = 400, minWidthUm = 800, grid = Supports.Grid(0.0, 2000 + 400), bottomGapUm = 1)
        val gen = Supports.generate(model, LongArray(n) { h }, p, t)
        return Triple(Supports.clearAboveModel(gen, model, t, p), p, t)
    }
    /** [rightUnder]: whether a line has room under each layer's strip right at the top gap; false: only a layer lower. */
    fun measure(name: String, model: List<List<Polygon>>, h: Long, rightUnder: Boolean = true) {
        val (gen, p, t) = bodyOf(model, h)
        val reading = SupportStanding.read(gen, model, t, standing)
        // the reading covers exactly what was laid, held and unheld together
        for (j in gen.indices) {
            val laid = area(SupportStanding.laid(gen[j], 400))
            area(reading[j].held) + reading[j].unheldMm2 shouldBe (laid plusOrMinus maxOf(1e-3, 1e-4 * laid))
        }
        val itf = gen.sumOf { area(it.interfaceTop) }
        itf shouldBeGreaterThan 1.0
        val unheld = SupportStanding.interfaceUnheldShare(gen, reading)
        val whole = holding(model, gen, p, t)
        val faces = holding(model, gen, p, t, beside = true)
        faces.isEmpty() shouldBe false
        println(String.format(Locale.ROOT, "SupportStandingTest %s: top interface %.1f mm2, %.1f %% of it unheld; %d face(s), the least held %.1f %% (%.1f %% of its whole footprint, the side gap of the model included)",
            name, itf, 100 * unheld, faces.size, 100 * faces.values.min(), 100 * whole.values.min()))
        unheld shouldBeLessThan 0.02
        if (rightUnder) for (f in faces.values) f shouldBeGreaterThan 0.95 else faces.values.max() shouldBe 0.0
    }
    // a 10 x 10 mm block whose side at x = 10 steps out [advance] mm a layer from layer [from] for 16 layers: an underside
    // rising from 2 mm over the bed
    fun ramp(advanceMm: Double, from: Int, n: Int) = List(n) { j -> listOf(sq(0.0, 0.0, 10.0 + advanceMm * (j - from + 1).coerceIn(0, 16), 10.0)) }

    "a ramp's underside stands and is held: 0.3, 0.5, and 0.75 mm a layer at 0.08 mm layers, 0.3 and 0.5 at 0.2 mm" {
        measure("ramp 0.3 mm a layer at 0.08 mm layers", ramp(0.3, 25, 47), 80)
        measure("ramp 0.5 mm a layer at 0.08 mm layers", ramp(0.5, 25, 47), 80)
        measure("ramp 0.75 mm a layer at 0.08 mm layers", ramp(0.75, 25, 47), 80)
        measure("ramp 0.5 mm a layer at 0.2 mm layers", ramp(0.5, 10, 32), 200)
        // the strip of the layer over the gap layer ends 0.6 mm from the wall beside the roof, as near as a line's middle may
        // run (the side gap and half a line): its roof is the interface a layer lower, which stands
        measure("ramp 0.3 mm a layer at 0.2 mm layers", ramp(0.3, 10, 32), 200, rightUnder = false)
    }

    "a level underside on a post (a T) stands and is held" {
        // a 4 x 4 mm post to 3.2 mm, a 16 x 16 mm slab over it to 4 mm, at 0.08 mm layers
        val t = List(50) { j -> if (j < 40) listOf(sq(3.0, 3.0, 7.0, 7.0)) else listOf(sq(-3.0, -3.0, 13.0, 13.0)) }
        measure("T", t, 80)
    }
})
