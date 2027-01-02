package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.util.Locale

/**
 * A brim, an object's and the purge tower's, read from written g-code: laid against the first layer as it is laid, its loops
 * as far apart as the two walls of the same file's first layer, which fuse, and with no gap its first loop as far from the wall. A gap asked for lies
 * between the lines' edges, from the outline as laid, drawn in by the plate's first-layer squish. Controls: a gap of 0.1 mm leaves the lines apart; the brim laid from the model's
 * outline, as if the squish were not there, would too.
 */
class BrimTest : StringSpec({
    /** The first layer's lines along Y on the left of x [within], by feature: their x, left to right (mm). */
    fun left(text: String, within: Double): Map<String, List<Double>> {
        val out = HashMap<String, MutableSet<Double>>(); var x = Double.NaN; var y = Double.NaN; var z = 0.0; var feature = ""
        for (l in text.lineSequence()) {
            if (l.startsWith("; FEATURE:") || l.startsWith(";TYPE:")) { feature = l.substringAfter(':').trim(); continue }
            if (!l.startsWith("G1 ") && !l.startsWith("G0 ")) continue
            val w = l.substringBefore(';').trim().split(' ').drop(1).associate { it[0] to it.substring(1).toDouble() }
            z = w['Z'] ?: z
            val nx = w['X'] ?: x; val ny = w['Y'] ?: y
            if (z < 0.25 && (w['E'] ?: 0.0) > 0 && Math.abs(nx - x) < 0.0015 && Math.abs(ny - y) > 5 && nx < within) out.getOrPut(feature) { sortedSetOf() } += nx
            x = nx; y = ny
        }
        return out.mapValues { (_, v) -> v.toList() }
    }
    fun near(a: Double, b: Double) = Math.abs(a - b) < 0.0025                       // the file's rounding of two places, and the plan's
    /** A 20 mm box, its left face at x 100, 1 mm high. */
    fun box(vararg extra: Pair<String, Any>): Map<String, List<Double>> {
        val setup = testSetup("hardware.machine.tm.firmware.arcs" to false, "plan.mechanism.adhesion.prime.enabled" to false, "plan.mechanism.adhesion.brim.enabled" to true, *extra)
        val out = java.io.StringWriter()
        plymeld.core.IncrementalSlicer(listOf(testBox(100f, 100f, 0f, 120f, 120f, 1f)), "test", "box").slice(setup, out)
        return left(out.toString(), 110.0)
    }
    val gap = "plan.mechanism.adhesion.brim.gap"

    "an object's brim with no gap lies as far from its first wall as its walls do from one another, and its loops too, however far the first layer is drawn in; controls: a gap asked for, and the brim laid from the model's outline" {
        for (squish in listOf("0 mm", "0.1 mm", "0.25 mm")) {
            val m = box(gap to "0 mm", "hardware.plate.pei.first_layer.squish" to squish)
            val brim = m.getValue("Brim"); val outer = m.getValue("Outer wall").min(); val inner = m.getValue("Inner wall").min()
            val fused = inner - outer
            println("squish $squish: brim ${brim.takeLast(2)}, outer wall $outer, inner $inner: %.3f mm apart; ${brim.size} loops".format(Locale.ROOT, outer - brim.max()))
            (fused in 0.4..0.499) shouldBe true                                      // the walls themselves overlap: 0.5 mm lines
            near(outer - brim.max(), fused) shouldBe true
            (brim.size >= 10) shouldBe true
            brim.zipWithNext { a, b -> b - a }.all { near(it, fused) } shouldBe true
            // control: half a line out from the model's outline at x 100, it lay apart from the wall
            (outer - (100 - 0.25) > 0.499) shouldBe true
            // control: a gap is a gap, edge to edge
            val apart = box(gap to "0.1 mm", "hardware.plate.pei.first_layer.squish" to squish)
            near(apart.getValue("Outer wall").min() - apart.getValue("Brim").max(), 0.5 + 0.1) shouldBe true
        }
    }

    "the purge tower's brim: its loops as far apart as an object's walls, its first no further from the tower's wall; control: with no overlap asked for, a line's width from it" {
        fun tower(vararg extra: Pair<String, Any>): Map<String, List<Double>> {
            val setup = testSetup("hardware.machine.tm.firmware.arcs" to false, "plan.mechanism.purge.tower.brim.enabled" to true, "plan.mechanism.purge.tower.x" to "20 mm", "plan.mechanism.purge.tower.y" to "20 mm",
                "plan.mechanism.purge.tower.brim.width" to "5 mm", *extra, slots = 2)
            val tops = LongArray(3) { 200L * (it + 1) }
            val t = plymeld.core.IncrementalSlicer(listOf(testBox(100f, 100f, 0f, 120f, 120f, 0.6f)), "test", "box").apply { slice(setup, java.io.StringWriter()) }.purgeTower(setup, IntArray(3) { 1 }, tops)
            val b = t.layer(0, 1).base
            fun x(p: plymeld.core.ToolPath) = (0 until p.xy.size / 2).minOf { p.xy[2 * it] } / 1000.0
            return mapOf("Brim" to b.filter { it.feature == plymeld.core.Feature.BRIM }.map(::x).sorted(), "wall" to b.filter { it.feature == plymeld.core.Feature.TOWER && it.closed }.map(::x))
        }
        val walls = box().let { it.getValue("Inner wall").min() - it.getValue("Outer wall").min() }
        val m = tower(); val brim = m.getValue("Brim"); val wall = m.getValue("wall").single()
        println("tower: brim's nearest %.3f mm from its wall, ${brim.size} loops".format(Locale.ROOT, wall - brim.max()))
        (wall - brim.max() <= walls + 0.0025) shouldBe true
        (brim.size >= 10) shouldBe true
        brim.zipWithNext { a, b -> b - a }.all { near(it, walls) } shouldBe true
        tower("plan.mechanism.purge.tower.brim.overlap" to "0 mm").let { near(it.getValue("wall").single() - it.getValue("Brim").max(), 0.5) shouldBe true }
    }
})
