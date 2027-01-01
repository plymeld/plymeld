package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import plymeld.core.LayerSupport
import plymeld.core.SupportStanding
import plymeld.core.Supports
import plymeld.geom.Booleans
import plymeld.geom.Offset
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
 * apart is a bridge, held; 3.6 mm apart (more than the spacing) it is not; a strip held along one side only is not. A face
 * whose whole footprint lies in the side gap has nothing to read, and reads as nothing, not as held or bare.
 *
 * The generator (Supports.generate, the body under every roof) held to what a support that stands meets: a block whose
 * underside rises 0.3, 0.5, and 0.75 mm a layer at 0.08 mm layers and 0.3 and 0.5 mm a layer at 0.2 mm layers, and a level
 * underside on a post (a T): none of the top interface unheld (under 0.1 %), and every face held whole (to 0.2 %), its footprint
 * beside the side gap covered by the beads of interface that stands right at the top gap; the reading covers exactly what
 * was laid. One case is held less: at 0.3 mm a layer at 0.2 mm layers the face's top strip has no line at the top gap, only a
 * layer lower (its room there ends as near the wall as a line's middle may run, and no strip over it brings a line whose
 * bead reaches back under it): 14 of its 15 strips, 93.3 %. Control: the same roof with its lines half a line short of its
 * edge is found in every case (and a roof with no body reads 0 % held and all of its interface unheld).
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
    /** The highest layer whose top lies the top gap or more under layer [k]'s bottom: the reading's own count, not the generator's. */
    fun roofUnder(t: LongArray, k: Int, gapUm: Long) = (0 until k).lastOrNull { t[k - 1] - t[it] >= gapUm } ?: -1
    /** Each face's held share; [beside]: its footprint read less the side gap of the model (where support is kept off). */
    fun holding(model: List<List<Polygon>>, gen: List<LayerSupport>, p: Supports.Params, t: LongArray, beside: Boolean = false, sideUm: Long = p.xyGapUm): Map<Int, Double?> {
        val oh = Supports.overhangsAndStacks(model, p, t, t, p.minWidthUm)
        val faces = Supports.Faces(oh.byLayer, oh.stacks, t, p.minWidthUm)
        return SupportStanding.holding(faces, model.size, gen, SupportStanding.read(gen, model, t, standing), p.lineWidthUm, { roofUnder(t, it, p.topGapUm) },
            if (beside) model else null, sideUm)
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
        held.values.single().shouldNotBeNull() shouldBe (1.0 plusOrMinus 1e-6)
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
        return Triple(Supports.generate(model, LongArray(n) { h }, p, t), p, t)
    }
    /** Reads the support under [model]; [share]: how much of its face must be held right at the top gap. The support, for more. */
    fun measure(name: String, model: List<List<Polygon>>, h: Long, share: Double = 1.0): List<LayerSupport> {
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
        val whole = holding(model, gen, p, t).values.map { it.shouldNotBeNull() }
        val faces = holding(model, gen, p, t, beside = true).values.map { it.shouldNotBeNull() }
        // control: the same roof with its lines half a line short of its area's edge
        val short = holding(model, gen.map { LayerSupport(it.base, Offset.offset(it.interfaceTop, -200), it.interfaceBottom, it.walls) }, p, t, beside = true).values.map { it.shouldNotBeNull() }
        faces.isEmpty() shouldBe false
        println(String.format(Locale.ROOT, "SupportStandingTest %s: top interface %.1f mm2, %.1f %% of it unheld; %d face(s), the least held %.1f %% (%.1f %% of its whole footprint, the side gap of the model included); its lines half a line short: %.1f %%",
            name, itf, 100 * unheld, faces.size, 100 * faces.min(), 100 * whole.min(), 100 * short.min()))
        unheld shouldBeLessThan 1e-3
        for (f in faces) f shouldBe (share plusOrMinus 0.002)
        short.min() shouldBeLessThan share - 0.01
        return gen
    }
    // a 10 x 10 mm block whose side at x = 10 steps out [advance] mm a layer from layer [from] for 16 layers: an underside
    // rising from 2 mm over the bed
    fun ramp(advanceMm: Double, from: Int, n: Int) = List(n) { j -> listOf(sq(0.0, 0.0, 10.0 + advanceMm * (j - from + 1).coerceIn(0, 16), 10.0)) }

    "a ramp's underside stands and is held: 0.3, 0.5, and 0.75 mm a layer at 0.08 mm layers, 0.3 and 0.5 at 0.2 mm" {
        measure("ramp 0.3 mm a layer at 0.08 mm layers", ramp(0.3, 25, 47), 80)
        measure("ramp 0.5 mm a layer at 0.08 mm layers", ramp(0.5, 25, 47), 80)
        measure("ramp 0.75 mm a layer at 0.08 mm layers", ramp(0.75, 25, 47), 80)
        measure("ramp 0.5 mm a layer at 0.2 mm layers", ramp(0.5, 10, 32), 200)
        // each strip's room right at the top gap is 0.4 to 0.6 mm from the wall beside its roof, and a line's middle may run no
        // nearer than 0.6: what covers it is the bead of the line under the next strip, and the top one, layer 25's, has no next
        // (of the 16 strips the first lies whole in the side gap)
        val gen = measure("ramp 0.3 mm a layer at 0.2 mm layers", ramp(0.3, 10, 32), 200, share = 14.0 / 15)
        val room = listOf(sq(14.6, 0.0, 14.8, 10.0))
        /** How much of the top strip's room the interface of layer [j] covers with its beads (mm²). */
        fun over(j: Int) = gen[j].interfaceTop.let { if (it.isEmpty()) 0.0 else area(Booleans.intersection(room, Offset.offset(it, 200, Offset.Join.ROUND))) }
        over(23) shouldBe 0.0
        over(22) shouldBe (2.0 plusOrMinus 0.02)
    }

    "a face whose whole footprint lies in the side gap reads as nothing, not as held or bare; control: with room beside the gap it is read" {
        val model = ramp(0.3, 10, 32)
        val (gen, p, t) = bodyOf(model, 200)
        // the strips' room ends 0.6 mm from the wall beside their roof
        holding(model, gen, p, t, beside = true, sideUm = 610).values.toList() shouldBe listOf(null)
        holding(model, gen, p, t, beside = true, sideUm = 590).values.single().shouldNotBeNull()
    }

    "a level underside on a post (a T) stands and is held" {
        // a 4 x 4 mm post to 3.2 mm, a 16 x 16 mm slab over it to 4 mm, at 0.08 mm layers
        val t = List(50) { j -> if (j < 40) listOf(sq(3.0, 3.0, 7.0, 7.0)) else listOf(sq(-3.0, -3.0, 13.0, 13.0)) }
        measure("T", t, 80)
    }
})
