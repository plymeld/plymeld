package plymeld.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * Path order vs where the layer starts. Greedy nearest-first commits early, so the
 * start point shapes the whole order. The 2-opt pass after it must (a) never lengthen travel and
 * (b) leave travel less dependent on the start: a smaller spread over start points.
 */
class OrderingTest : StringSpec({
    // 60 open lines, 3-10 mm long, scattered over 50 x 50 mm (fixed seed)
    val rnd = java.util.Random(20260929)
    val paths = List(60) {
        val x = rnd.nextInt(50_000).toLong(); val y = rnd.nextInt(50_000).toLong()
        val a = rnd.nextDouble() * Math.PI; val l = 3_000 + rnd.nextInt(7_000)
        ToolPath(Feature.SPARSE, longArrayOf(x, y, x + Math.round(l * Math.cos(a)), y + Math.round(l * Math.sin(a))), false, 450, 200)
    }
    val starts = listOf(0L to 0L, 50_000L to 0L, 0L to 50_000L, 50_000L to 50_000L, 25_000L to 25_000L, 25_000L to 0L, 0L to 25_000L, 60_000L to 30_000L)
    fun travel(seq: List<ToolPath>, sx: Long, sy: Long): Double {
        var x = sx; var y = sy; var t = 0.0
        for (p in seq) { t += Math.hypot((p.xy[0] - x).toDouble(), (p.xy[1] - y).toDouble()); x = p.xy[p.xy.size - 2]; y = p.xy[p.xy.size - 1] }
        return t / 1000
    }
    fun spread(v: List<Double>) = (v.max() - v.min()) / v.average()

    "2-opt never lengthens travel, and travel depends less on the start point" {
        val greedy = starts.map { (x, y) -> travel(Ordering.order(paths, x, y, improvePass = false), x, y) }
        val improved = starts.map { (x, y) -> travel(Ordering.order(paths, x, y), x, y) }
        println("  greedy travel per start (mm): ${greedy.map { "%.0f".format(java.util.Locale.ROOT, it) }}, spread %.1f %%".format(java.util.Locale.ROOT, 100 * spread(greedy)))
        println("  2-opt  travel per start (mm): ${improved.map { "%.0f".format(java.util.Locale.ROOT, it) }}, spread %.1f %%".format(java.util.Locale.ROOT, 100 * spread(improved)))
        for (k in starts.indices) (improved[k] <= greedy[k] + 1e-6) shouldBe true
        (spread(improved) < spread(greedy)) shouldBe true
        // every path printed exactly once (a reversal must not lose or duplicate one)
        Ordering.order(paths, 0, 0).map { p -> paths.indexOfFirst { q -> q.xy.contentEquals(p.xy) || q.xy.contentEquals(longArrayOf(p.xy[2], p.xy[3], p.xy[0], p.xy[1])) } }.sorted() shouldBe paths.indices.toList()
    }

    // a reversed variable-width line lost its widths and printed at its widest throughout
    "a reversed variable-width path keeps its widths, reversed with it (order, 2-opt, sweep)" {
        val a = ToolPath(Feature.INNER_WALL, longArrayOf(0, 0, 5_000, 0, 10_000, 0), false, 800, 200, widths = longArrayOf(300, 500, 800))
        val b = ToolPath(Feature.INNER_WALL, longArrayOf(10_000, 1_000, 0, 1_000), false, 450, 200, widths = longArrayOf(450, 450))
        // starting at the far end of a: greedy enters a reversed
        for (seq in listOf(Ordering.order(listOf(a, b), 10_500, 0, improvePass = false), Ordering.order(listOf(a, b), 10_500, 0), Ordering.sweep(listOf(a), 0, 0), Ordering.sweep(listOf(a.reversed()), 0, 0))) {
            val ra = seq.first { it.xy.size == 6 }
            val expect = if (ra.xy[0] == 0L) longArrayOf(300, 500, 800) else longArrayOf(800, 500, 300)
            ra.widths!!.toList() shouldBe expect.toList()
        }
        // control: the start at a's far end really did reverse it
        Ordering.order(listOf(a, b), 10_500, 0, improvePass = false).first().xy[0] shouldBe 10_000L
    }

    // a short line beside the end of a long one: greedy took the next long line (nearer) first and reached the short line
    // last, from 20 mm away, by a retracted travel; it belongs between the two, each travel under the retraction's minimum
    "a path whose travel would retract is moved beside a path ending within the free travel" {
        val l = ToolPath(Feature.INNER_WALL, longArrayOf(0, 0, 10_000, 0), false, 450, 200)
        val p = ToolPath(Feature.INNER_WALL, longArrayOf(10_200, 0, 30_000, 0), false, 450, 200)
        val s = ToolPath(Feature.INNER_WALL, longArrayOf(10_000, 500, 10_100, 500), false, 450, 200)
        val retract: (Long, Long, Long, Long) -> Double = { _, _, _, _ -> 26_700.0 }
        fun retracted(seq: List<ToolPath>): Int {
            var x = 0L; var y = 0L; var n = 0
            for (q in seq) { if (Math.hypot((q.xy[0] - x).toDouble(), (q.xy[1] - y).toDouble()) > 1_000) n++; x = q.xy[q.xy.size - 2]; y = q.xy[q.xy.size - 1] }
            return n
        }
        val fixed = Ordering.order(listOf(l, p, s), 0, 0, retract, freeUm = 1_000.0)
        retracted(fixed) shouldBe 0
        fixed.map { q -> listOf(l, p, s).indexOfFirst { it.xy[0] == q.xy[0] || it.xy[0] == q.xy[q.xy.size - 2] } } shouldBe listOf(0, 2, 1)
        // control: without the free travel every move costs a retraction and the short line is left for last
        retracted(Ordering.order(listOf(l, p, s), 0, 0, retract)) shouldBe 1
    }

    // a narrow island's middle line, its near end beside the outer loop's start, the head arriving there (where the layer
    // below ended): by travel alone it was laid away from the start and the step back to it, 3.5 mm along the island,
    // retracted onto the outer wall's start
    "the walls before an outer wall end where a step onto its start needs no retraction" {
        val sx = 0L; val sy = 400L                                   // the outer loop's start
        val line = ToolPath(Feature.INNER_WALL, longArrayOf(0, 0, 3_500, 0), false, 450, 80, wall = 1)
        val forward = Ordering.order(listOf(line), 0, 350)           // entered at its end nearer the head: laid away from the start
        val backward = Ordering.order(listOf(line), sx, sy).asReversed().map { it.reversed() }
        fun step(seq: List<ToolPath>) = seq.last().let { Math.hypot((sx - it.xy[it.xy.size - 2]).toDouble(), (sy - it.xy[it.xy.size - 1]).toDouble()) }
        val free = 2.0 * 440                                          // a seam step: two outer widths
        val chosen = Planner.wallsBeforeOuter(forward, backward, 0, 350, sx, sy, free)
        (step(chosen) <= free) shouldBe true
        chosen.single().xy[0] shouldBe 3_500L
        // control: by travel alone the line is laid away from the start (its last end 3.5 mm off it, a retracted step)
        val control = Planner.wallsBeforeOuter(forward, backward, 0, 350, sx, sy, free, freeStepFirst = false)
        (step(control) > free) shouldBe true
        // where both steps are free (a loop laid last), travel decides as before
        val loop = ToolPath(Feature.INNER_WALL, longArrayOf(0, 0, 3_000, 0, 3_000, 300, 0, 300), true, 450, 80, wall = 1)
        Planner.wallsBeforeOuter(listOf(loop), listOf(loop), 0, 350, sx, sy, free) shouldBe listOf(loop)
    }
})
