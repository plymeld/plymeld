package plymeld.core

import io.kotest.assertions.withClue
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

    /*
     * A fill forking round a hole, laid by a sweep: a chain C up the trunk (three lines 10 mm long) and on into the left side
     * (three lines 4 mm long), the right side R (three lines beside them), and the merge M above both (two lines). Swept
     * downward from M (the head starts above it), C's start is the nearer once M is laid, and neither C nor R lies wholly
     * behind the other; C first would lay the trunk's top line before R, whose bottom line then goes down beside it: the
     * sweep lays R before C, since R holds a line right behind (above) one of C's. Control: C's start is the nearer from
     * where M ends, so the order by nearness and far edge alone takes C first.
     */
    "a sweep lays a fork's other side before the chain running on into one side, when that chain's line is ahead of it" {
        val sp = 450L
        fun y(k: Int) = k * sp
        val c = ToolPath(Feature.TOP, longArrayOf(0, y(0), 10_000, y(0), 10_000, y(1), 0, y(1), 0, y(2), 10_000, y(2),
            4_000, y(3), 0, y(3), 0, y(4), 4_000, y(4), 4_000, y(5), 0, y(5)), false, 450, 200)
        val r = ToolPath(Feature.TOP, longArrayOf(6_000, y(3), 10_000, y(3), 10_000, y(4), 6_000, y(4), 6_000, y(5), 10_000, y(5)), false, 450, 200)
        val m = ToolPath(Feature.TOP, longArrayOf(0, y(6), 10_000, y(6), 10_000, y(7), 0, y(7)), false, 450, 200)
        val seq = Ordering.sweep(listOf(c, r, m), 0, y(8))
        fun which(p: ToolPath) = listOf(c, r, m).indexOfFirst { q -> q.xy.contentEquals(p.xy) || q.reversed().xy.contentEquals(p.xy) }
        seq.map { which(it) } shouldBe listOf(2, 1, 0)
        // control: from where M ends (laid downward, it ends on its lower line), C's start (its top, turned downward) is nearer
        val mEnd = seq[0].xy.let { longArrayOf(it[it.size - 2], it[it.size - 1]) }
        val cStart = c.reversed().xy; val rStart = seq[1].xy
        (Math.hypot((cStart[0] - mEnd[0]).toDouble(), (cStart[1] - mEnd[1]).toDouble()) < Math.hypot((rStart[0] - mEnd[0]).toDouble(), (rStart[1] - mEnd[1]).toDouble())) shouldBe true
    }

    /*
     * One long chain A up a fill (five lines 10 mm long, then five on the left, 4 mm long) and a block B of three lines on the
     * right above A's fifth line, with nothing above B (a hole): B holds a line right above one of A's. Swept downward from
     * above, where the head starts, A holds the start of the sweep and B must go before it; swept upward, A then B. B
     * hatched on A's grid, and on a grid 30 microns off it (a piece hatched apart, its lines between the rows of A's
     * scanlines): found beside A's line either way. The order that fails: A first and downward, which lays B's bottom line
     * after A's line below it (the far-edge rule with the start of the sweep alone gives it).
     */
    "a sweep lays a block above one long chain's line before the chain when it sweeps down, on the chain's grid or one a little off" {
        for (off in listOf(0L, 30L)) {
            val sp = 450L
            fun y(k: Int) = k * sp
            val a = ToolPath(Feature.TOP, longArrayOf(0, y(0), 10_000, y(0), 10_000, y(1), 0, y(1), 0, y(2), 10_000, y(2), 10_000, y(3), 0, y(3),
                0, y(4), 10_000, y(4), 4_000, y(5), 0, y(5), 0, y(6), 4_000, y(6), 4_000, y(7), 0, y(7), 0, y(8), 4_000, y(8), 4_000, y(9), 0, y(9)),
                false, 450, 200)
            val b = ToolPath(Feature.TOP, longArrayOf(10_000, y(5) + off, 6_000, y(5) + off, 6_000, y(6) + off, 10_000, y(6) + off,
                10_000, y(7) + off, 6_000, y(7) + off), false, 450, 200)
            val seq = Ordering.sweep(listOf(a, b), 0, y(12))
            fun isA(p: ToolPath) = p.xy.size == a.xy.size
            val aFirst = isA(seq[0]); val aDown = seq.first { isA(it) }.let { it.xy[1] > it.xy[it.xy.size - 1] }
            withClue("offset $off: A first $aFirst, A downward $aDown") { (aFirst && aDown) shouldBe false }
        }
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
