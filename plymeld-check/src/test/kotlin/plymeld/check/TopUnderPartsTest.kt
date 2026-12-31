package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Slicing
import plymeld.core.LayerRegions
import plymeld.core.Planner
import plymeld.core.Regions
import plymeld.geom.Booleans
import plymeld.geom.Polygon
import plymeld.model.SliceSettings

private fun square(x0: Double, y0: Double, x1: Double, y1: Double): Polygon {
    fun u(v: Double) = Math.round(v * 1000)
    return Polygon(longArrayOf(u(x0), u(y0), u(x1), u(y0), u(x1), u(y1), u(x0), u(y1)))
}
private fun mm2(ps: List<Polygon>) = ps.sumOf { it.signedAreaMm2() }

/**
 * A top surface runs under what stands on it (the same pattern as with nothing on
 * top): a 30 x 30 slab 10 layers tall with a 6 x 6 post standing on its
 * middle, walls 1 mm, top shell 3 layers, the surface layer one of them. Control: without the option the
 * post's footprint is a hole in the top surface and sparse infill runs up under it. Under the footprint the
 * solid goes as deep as beside it: on even layers, on layers of varying height (against the thickness of the
 * slab above each layer) and in a sliced file.
 */
class TopUnderPartsTest : StringSpec({
    val outlines = List(20) { i -> if (i < 10) listOf(square(0.0, 0.0, 30.0, 30.0)) else listOf(square(12.0, 12.0, 18.0, 18.0)) }
    val inners = List(20) { i -> if (i < 10) listOf(square(1.0, 1.0, 29.0, 29.0)) else listOf(square(13.0, 13.0, 17.0, 17.0)) }
    val middle = listOf(square(12.0, 12.0, 18.0, 18.0))

    // the slab and the post as two parts: where each carries on to the next layer
    val slabPart = List(20) { i -> if (i < 10) listOf(square(0.0, 0.0, 30.0, 30.0)) else emptyList() }
    val postPart = List(20) { i -> if (i >= 10) listOf(square(12.0, 12.0, 18.0, 18.0)) else emptyList() }
    fun cover(parts: List<List<List<Polygon>>>) = List(20) { i ->
        if (i + 1 >= 20) emptyList() else Booleans.normalize(parts.flatMap { p -> if (p[i].isEmpty() || p[i + 1].isEmpty()) emptyList() else Booleans.intersection(p[i], p[i + 1]) })
    }

    "on, the post another part: the slab's top is whole (784 mm2), and solid under the post's footprint for the shell's 3 layers, the top one of them" {
        val r = Regions.classify(outlines, inners, 3, 3, topUnderParts = true, selfCover = cover(listOf(slabPart, postPart)))
        mm2(r[9].topSurface) shouldBe (784.0 plusOrMinus 1e-6)
        for (j in 7..8) mm2(Booleans.intersection(r[j].sparse, middle)) shouldBe (0.0 plusOrMinus 1e-6)
        mm2(Booleans.intersection(r[6].sparse, middle)) shouldBe (36.0 plusOrMinus 1e-6)     // below the shell: sparse again
        mm2(r[19].topSurface) shouldBe (16.0 plusOrMinus 1e-6)                              // the post's own top as before
    }

    // equal squares of the slab's inside, under the post and beside it
    val under = listOf(square(13.0, 13.0, 17.0, 17.0)); val beside = listOf(square(4.0, 4.0, 8.0, 8.0))
    /** Those of the slab's [n] layers that are sparse in [window]: each is sparse in all of it or in none. */
    fun sparseIn(r: List<LayerRegions>, n: Int, window: List<Polygon>): List<Int> = (0 until n).filter { j ->
        val a = mm2(Booleans.intersection(r[j].sparse, window))
        withClue("layer $j: $a of 16 mm2 sparse") { (a < 1e-6 || Math.abs(a - 16.0) < 1e-6) shouldBe true }
        a > 1.0
    }

    "on every layer of the slab, sparse under the post's footprint exactly where it is beside it; control: off, sparse up to the top" {
        val on = Regions.classify(outlines, inners, 3, 3, topUnderParts = true, selfCover = cover(listOf(slabPart, postPart)))
        sparseIn(on, 10, beside) shouldBe listOf(3, 4, 5, 6)                                // 3 bottom layers under it, 3 top layers over it
        sparseIn(on, 10, under) shouldBe listOf(3, 4, 5, 6)
        sparseIn(Regions.classify(outlines, inners, 3, 3), 10, under) shouldBe (3..9).toList()
    }

    "layers of varying height: under the footprint as beside it, solid exactly where less than the shell's 0.9 mm of the slab lies above" {
        // the slab's layers 0.2, six of 0.25 and two of 0.125 mm (its top at 1.95 mm), the post's 0.2 mm
        val slabHs = listOf(200L) + List(6) { 250L } + List(2) { 125L }
        val m = slabHs.size; val hs = slabHs + List(8) { 200L }
        val tops = LongArray(hs.size) { i -> hs.take(i + 1).sum() }
        val outs = List(hs.size) { i -> if (i < m) outlines[0] else outlines[19] }
        val ins = List(hs.size) { i -> if (i < m) inners[0] else inners[19] }
        val self = List(hs.size) { i -> if (i == m - 1 || i == hs.size - 1) emptyList() else outs[i] }
        val s = SliceSettings.of(testSetup("plan.layer.top.thickness" to "0.9 mm", "plan.layer.bottom.thickness" to "0 mm"))
        val counts = Planner.shellCounts(s, tops)
        val r = Regions.classify(outs, ins, s.topLayers, s.bottomLayers, topAt = counts.top, bottomAt = counts.bottom, topUnderParts = true, selfCover = self)
        // the reference: the slab's own thickness above each layer (0.75 mm over layer 4, 1.0 mm over layer 3)
        val want = (0 until m).filter { j -> slabHs.drop(j + 1).sum() >= 900 }
        want shouldBe listOf(0, 1, 2, 3)
        sparseIn(r, m, beside) shouldBe want
        sparseIn(r, m, under) shouldBe want
    }

    "sliced: the slab's highest sparse infill is on the same layer under a block of another part as beside it; control: off, higher" {
        // a 40 x 40 x 4 mm slab and a 10 x 10 x 3 mm block standing on its middle, on two tools: 0.2 mm layers, a shell of 0.6 mm
        val parts = listOf(testBox(100f, 100f, 0f, 140f, 140f, 4f), testBox(115f, 115f, 4f, 125f, 125f, 7f))
        /** The height of the slab's highest sparse infill in a square 1 mm inside the block's footprint, and in as large a one beside it. */
        fun highestSparse(on: Boolean): Pair<Double, Double> {
            val w = Slicing.write(parts, Slicing.TWO_TOOLS, "plan.layer.top.under_parts" to on)
            val b = w.plan.parts[1].bounds()
            val ms = TechniqueRender.read(w.g).moves.filter { it.feature == "Sparse infill" && it.layerZ < 4.0 + 1e-6 }
            fun highest(x0: Double, y0: Double) = ms.filter { m -> (0..50).any { k ->
                val x = m.x0 + (m.x1 - m.x0) * k / 50; val y = m.y0 + (m.y1 - m.y0) * k / 50
                x > x0 && x < x0 + 8 && y > y0 && y < y0 + 8 } }.maxOf { it.layerZ }
            return highest(b[0] + 1.0, b[1] + 1.0) to highest(b[0] - 11.0, b[1] + 1.0)
        }
        val (underOn, besideOn) = highestSparse(true)
        besideOn shouldBe (3.4 plusOrMinus 1e-6)                                            // solid at 3.6, 3.8 and the top, 4.0
        underOn shouldBe (3.4 plusOrMinus 1e-6)
        val (underOff, besideOff) = highestSparse(false)
        besideOff shouldBe (3.4 plusOrMinus 1e-6)
        (underOff > 3.5) shouldBe true
    }

    "control: off, the footprint is a hole in the top surface and sparse runs up under the post" {
        val r = Regions.classify(outlines, inners, 3, 3)
        mm2(r[9].topSurface) shouldBe (748.0 plusOrMinus 1e-6)
        (mm2(Booleans.intersection(r[8].sparse, middle)) > 1.0) shouldBe true
    }

    "a hairline top (another part covering all but a 0.05 mm ring) has no inside to fill, with or without the line-width test (it is not mostly exposed either)" {
        val big = List(20) { i -> if (i < 10) listOf(square(0.0, 0.0, 30.0, 30.0)) else listOf(square(1.05, 1.05, 28.95, 28.95)) }
        val bigInner = List(20) { i -> if (i < 10) listOf(square(1.0, 1.0, 29.0, 29.0)) else listOf(square(2.05, 2.05, 27.95, 27.95)) }
        val over = List(20) { i -> if (i >= 10) listOf(square(1.05, 1.05, 28.95, 28.95)) else emptyList() }
        val sc = cover(listOf(slabPart, over))
        val r = Regions.classify(big, bigInner, 3, 3, topUnderParts = true, selfCover = sc, topLineUm = 440)
        (mm2(r[9].topSurface) < 10.0) shouldBe true                                         // the hairline only
        (mm2(Regions.classify(big, bigInner, 3, 3, topUnderParts = true, selfCover = sc)[9].topSurface) < 10.0) shouldBe true
    }

    "a floor with another part standing on all but a 1 mm rim (exposed 108 mm2 vs 676 mm2 covered) is not mostly exposed: it stays" {
        val core = List(20) { i -> if (i >= 10) listOf(square(2.0, 2.0, 28.0, 28.0)) else emptyList() }
        val outs = List(20) { i -> if (i < 10) listOf(square(0.0, 0.0, 30.0, 30.0)) else listOf(square(2.0, 2.0, 28.0, 28.0)) }
        val ins = List(20) { i -> if (i < 10) listOf(square(1.0, 1.0, 29.0, 29.0)) else listOf(square(3.0, 3.0, 27.0, 27.0)) }
        val r = Regions.classify(outs, ins, 3, 3, topUnderParts = true, selfCover = cover(listOf(slabPart, core)), topLineUm = 440)
        mm2(r[9].topSurface) shouldBe (108.0 plusOrMinus 1e-6)                             // the rim only: 28 x 28 - 26 x 26
    }

    "control: on, but the post is the slab's own part rising further: nothing else stands there, the hole stays" {
        val one = List(20) { i -> outlines[i] }
        mm2(Regions.classify(outlines, inners, 3, 3, topUnderParts = true, selfCover = cover(listOf(one)))[9].topSurface) shouldBe (748.0 plusOrMinus 1e-6)
        mm2(Regions.classify(outlines, inners, 3, 3, topUnderParts = true, selfCover = null)[9].topSurface) shouldBe (748.0 plusOrMinus 1e-6)
    }
})
