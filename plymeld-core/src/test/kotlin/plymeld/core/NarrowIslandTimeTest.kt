package plymeld.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.geom.Polygon

/**
 * The time a narrow island's walls take: Walls.arachne on a long strip like a thin blade's cut (55 mm long, 0.3 to 1.5 mm
 * wide along it: one to three lines across, the count changing along it; about 1500 outline samples), as the thread's CPU
 * time per island once warm, each island shifted a micron from the last (the cache by outline would answer a repeat).
 *
 * Read against the same call answered by the cache, which still lays the walls of steps 1 to 3 for the whole outline (what
 * every island costs, narrow or not): the beads and their self-check may take no more than two and a half times that again
 * (the whole call no more than 3.5 times it). A ratio, so a slower machine reads the same. The limit is plymeld's choice.
 *
 * Once warm: islands are laid until the virtual machine has all but stopped compiling ([QUIET_SHARE], [QUIET_STRETCHES]), not
 * a set number of them. Where its compiler has few processors, or shares them, that takes several times as many islands,
 * and until then the beads' code, compiled last, reads slower against the walls' than it is. Nothing of the readings decides
 * when to stop.
 *
 * Each reading is the least of [ROUNDS], and the calls compared take turns. What disturbs a warm call (another process on the
 * core or in its caches, a collection) only adds to its time, so the least of many is the nearest to the call's own cost;
 * taking turns, a slow stretch of the machine falls on both. Code that is slow in itself is slow in every round, and so in
 * the least. Time, not a count of the work: a method too large for the virtual machine to compile does the same work,
 * interpreted, and is what this test is there to find as much as work done twice.
 *
 * The control, read in the same rounds the same way: two islands laid where one is, as slow as beads and a self-check that
 * take over twice their time. It must break the limit.
 */
class NarrowIslandTimeTest : StringSpec({
    fun strip(shiftUm: Long): Polygon {
        val n = 750; val len = 55_000.0
        val xy = LongArray(4 * (n + 1))
        for (i in 0..n) {
            val x = len * i / n
            // half-width 0.15 to 0.75 mm: a slow swell with a ripple, so the count rises and falls along it
            val h = 150 + 600 * Math.sin(Math.PI * x / len) * (0.75 + 0.25 * Math.sin(x / 2_500.0))
            xy[2 * i] = Math.round(x) + shiftUm; xy[2 * i + 1] = Math.round(-h)
            xy[4 * (n + 1) - 2 * i - 2] = Math.round(x) + shiftUm; xy[4 * (n + 1) - 2 * i - 1] = Math.round(h)
        }
        return Polygon(xy).let { if (it.isCcw()) it else it.reversed() }
    }
    fun walls(p: Polygon) = Walls.arachne(listOf(p), 3, 440, 440, 100, 300, 150, 2.0, 300, 30.0, 60.0, toleranceUm = 10, endOverlap = 0.25)
    val cpu = java.lang.management.ManagementFactory.getThreadMXBean()
    fun timed(f: () -> Unit): Double { val t0 = cpu.currentThreadCpuTime; f(); return (cpu.currentThreadCpuTime - t0) / 1e6 }

    "a long narrow strip's beads and their self-check take no more than 2.5 times its ordinary walls again, once warm" {
        val compiler = java.lang.management.ManagementFactory.getCompilationMXBean()
        var next = 1000L; var stretches = 0; var quiet = 0
        while (quiet < QUIET_STRETCHES && stretches < MAX_STRETCHES) {
            val c0 = compiler.totalCompilationTime
            val ms = timed { for (i in 0 until STRETCH) walls(strip(next++)).walls.isNotEmpty() shouldBe true }
            if (compiler.totalCompilationTime - c0 <= QUIET_SHARE * ms) quiet++ else quiet = 0
            stretches++
        }
        val laid = DoubleArray(ROUNDS); val cached = DoubleArray(ROUNDS); val slowed = DoubleArray(ROUNDS)
        for (i in 0 until ROUNDS) {
            val island = strip(next++); val other = strip(next++); val another = strip(next++)
            laid[i] = timed { walls(island) }
            // the same island again, answered by the cache (its ordinary walls laid, its beads not)
            cached[i] = timed { walls(island) }
            slowed[i] = timed { walls(other); walls(another) }
        }
        val l = laid.min(); val c = cached.min(); val s = slowed.min()
        println(String.format(java.util.Locale.ROOT, "narrow strip: warm after %d islands; least %.1f ms an island; cached %.1f ms; %.2f times; the control %.1f ms, %.2f times",
            stretches * STRETCH, l, c, l / c, s, s / c))
        fun within(ms: Double) = ms <= 3.5 * c
        (c < l) shouldBe true
        within(l) shouldBe true
        within(s) shouldBe false
    }
}) {
    // how the time is read (plymeld's choices)
    private companion object {
        /** Islands laid between two looks at how long the virtual machine has compiled: about half a second of them. */
        const val STRETCH = 30
        /** It has all but stopped where it compiled for no more than this share of a stretch's own time, ... */
        const val QUIET_SHARE = 0.1
        /** ... so many stretches in a row (a long compilation is counted only when it ends). */
        const val QUIET_STRETCHES = 2
        /** The warm-up's end where it never does: about twice what it takes on four busy processors. */
        const val MAX_STRETCHES = 40
        const val ROUNDS = 60
    }
}
