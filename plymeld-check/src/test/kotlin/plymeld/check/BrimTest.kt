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

    /** A file's brim loops in the order they are laid: each one's points (mm), the first where it starts. */
    fun loops(text: String): List<List<DoubleArray>> {
        val out = ArrayList<ArrayList<DoubleArray>>(); var x = 0.0; var y = 0.0; var on = false; var going = false
        for (l in text.lineSequence()) {
            if (l.startsWith("; FEATURE:") || l.startsWith(";TYPE:")) { on = l.substringAfter(':').trim() == "Brim"; going = false; continue }
            if (!l.startsWith("G1 ") && !l.startsWith("G0 ")) continue
            val w = l.substringBefore(';').trim().split(' ').drop(1).associate { it[0] to it.substring(1).toDouble() }
            val nx = w['X'] ?: x; val ny = w['Y'] ?: y
            if (nx != x || ny != y) {
                if (on && (w['E'] ?: 0.0) > 0) { if (!going) out += arrayListOf(doubleArrayOf(x, y)); out.last() += doubleArrayOf(nx, ny); going = true } else going = false
            }
            x = nx; y = ny
        }
        return out
    }
    /** What is wrong with where [starts] lie, each loop's in turn, round the box from [x0], [y0] to [x1], [y1]: a neighbor's start near it, a corner near it, or a side of the box with more or fewer than its share of them. */
    fun inARow(starts: List<DoubleArray>, x0: Double, y0: Double, x1: Double, y1: Double): List<String> {
        val share = 2 * (x1 - x0 + y1 - y0) / starts.size
        fun beside(p: DoubleArray): Int? = (if (p[1] < y0 && p[0] in x0 + 0.5..x1 - 0.5) 0 else if (p[0] > x1 && p[1] in y0 + 0.5..y1 - 0.5) 1 else if (p[1] > y1 && p[0] in x0 + 0.5..x1 - 0.5) 2 else if (p[0] < x0 && p[1] in y0 + 0.5..y1 - 0.5) 3 else null)
        return starts.zipWithNext().filter { (a, b) -> Math.hypot(a[0] - b[0], a[1] - b[1]) < 0.45 * share }.map { (a, b) -> "starts at ${a.toList()} and ${b.toList()}" } +
            starts.filter { beside(it) == null }.map { "a start at a corner, ${it.toList()}" } +
            (0..3).filter { s -> starts.count { beside(it) == s } !in starts.size / 4 - 1..starts.size / 4 + 2 }.map { "side $it" }
    }
    "a brim's loops start spread round it, none beside the next one's nor at a corner; control: each at its back, as a loop starts unless told otherwise, is a row at a corner" {
        val whole = testSetup("hardware.machine.tm.firmware.arcs" to false, "plan.mechanism.adhesion.prime.enabled" to false, "plan.mechanism.adhesion.brim.enabled" to true, gap to "0 mm")
        val out = java.io.StringWriter()
        plymeld.core.IncrementalSlicer(listOf(testBox(100f, 100f, 0f, 120f, 120f, 1f)), "test", "box").slice(whole, out)
        val object1 = loops(out.toString())
        for ((name, ls, box) in listOf(Triple("object", object1, listOf(100.0, 100.0, 120.0, 120.0)))) {
            val starts = ls.map { it[0] }
            println("$name: ${ls.size} loops, starts " + starts.joinToString { "%.1f %.1f".format(Locale.ROOT, it[0], it[1]) })
            (ls.size >= 10) shouldBe true
            inARow(starts, box[0], box[1], box[2], box[3]) shouldBe emptyList()
            // control
            val row = ls.map { l -> l.maxWith(compareBy<DoubleArray> { it[1] }.thenByDescending { it[0] }) }
            (inARow(row, box[0], box[1], box[2], box[3]).size >= ls.size - 1) shouldBe true
        }
    }
    "the loops' starts stay apart round an outline with an inside corner, where the brims of two pieces join, and round a circle; the loops are as they were, each from another point" {
        fun rect(x0: Long, y0: Long, x1: Long, y1: Long) = plymeld.geom.Polygon(longArrayOf(x0, y0, x1, y0, x1, y1, x0, y1))
        val shapes = mapOf(
            "an L" to listOf(plymeld.geom.Polygon(longArrayOf(0, 0, 30_000, 0, 30_000, 8_000, 8_000, 8_000, 8_000, 30_000, 0, 30_000))),
            "two pieces" to listOf(rect(0, 0, 10_000, 10_000), rect(14_000, 0, 24_000, 10_000)),
            "a circle" to listOf(plymeld.geom.Polygon(LongArray(400) { val a = Math.PI * (it / 2) / 100; Math.round(10_000 * (if (it % 2 == 0) Math.cos(a) else Math.sin(a))) })),
            "a 2 mm square" to listOf(rect(0, 0, 2_000, 2_000)))
        for ((name, outline) in shapes) {
            val first = plymeld.core.Brim.firstUm(0, 500, 200); val sp = plymeld.core.Walls.spacing(500, 200)
            val ls = plymeld.core.Brim.loops(outline, first, 8_000, 500, 200, 40.0)
            val rings = generateSequence(first) { it + sp }.takeWhile { it <= 8_000 - 250 }.map { plymeld.geom.Offset.offset(outline, it, plymeld.geom.Offset.Join.ROUND).filter { p -> p.isCcw() } }.toList()
            ls.size shouldBe rings.sumOf { it.size }
            var at = 0; var least = Double.MAX_VALUE; var before = emptyList<plymeld.geom.Polygon>()
            for (ring in rings) {
                val here = ls.subList(at, at + ring.size); at += ring.size
                for ((a, b) in here.zip(ring)) {
                    (Math.abs(a.signedAreaMm2() - b.signedAreaMm2()) < 0.02) shouldBe true
                    before.minOfOrNull { Math.hypot((it.x(0) - a.x(0)).toDouble(), (it.y(0) - a.y(0)).toDouble()) }?.let { least = minOf(least, it / (b.perimeter() / rings.size)) }
                }
                before = here
            }
            println("$name: ${rings.size} rings, a start at least %.2f of an even share from any of the ring before".format(Locale.ROOT, least))
            (least > 0.4) shouldBe true
        }
    }
})
