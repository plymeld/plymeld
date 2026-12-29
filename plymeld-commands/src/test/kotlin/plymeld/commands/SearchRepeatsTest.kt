package plymeld.commands

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import plymeld.config.ConfigStack
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong

/**
 * The search is capped by the work it does, so the same job gives the same plan file however fast it runs: planned twice, and
 * planned on a clock that jumps an hour each time it is read (every stage taking an hour, as a much slower machine's would).
 * Control: with a time limit (method.search.time.max) that slow clock does cut the search, the plan file differs, and the plan
 * says it was cut short, what was not reached, and that another run or machine may choose otherwise.
 */
class SearchRepeatsTest : StringSpec({
    val machine = """
        [hardware.machine.m]
        model = "qidi-q2"
        build.x = "250 mm"
        build.y = "250 mm"
        build.z = "250 mm"
        motion.travel.speed = "300 mm/s"
        motion.print.speed = "300 mm/s"
        motion.print.acceleration = "5000 mm/s2"
        motion.travel.acceleration = "= machine.motion.print.acceleration"
        firmware.flavor = "klipper"
        firmware.arcs = "false"
        firmware.exclude_object = "false"
        gcode.start = "M109 S{first_layer_nozzle_temperature}"
        gcode.end = "M104 S0"
        [hardware.tool.t1]
        machine = "m"
        bore = "0.4 mm"
        layer.height.min = "= tool.bore / 5"
        layer.height.max = "= tool.bore * 0.75"
        [hardware.machine.m.loadout]
        plate = "pei"
        tool.t1.filament = "pla-generic"
        [method.search]
        log.enabled = "false"
        layer.heights = "4"
    """.trimIndent()
    /** A slab 24 x 16 x 6 mm as ASCII STL, outward-facing triangles. */
    fun slab(): String {
        val v = listOf(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(24.0, 0.0, 0.0), doubleArrayOf(24.0, 16.0, 0.0), doubleArrayOf(0.0, 16.0, 0.0),
            doubleArrayOf(0.0, 0.0, 6.0), doubleArrayOf(24.0, 0.0, 6.0), doubleArrayOf(24.0, 16.0, 6.0), doubleArrayOf(0.0, 16.0, 6.0))
        val faces = listOf(listOf(0, 2, 1), listOf(0, 3, 2), listOf(4, 5, 6), listOf(4, 6, 7), listOf(0, 1, 5), listOf(0, 5, 4),
            listOf(1, 2, 6), listOf(1, 6, 5), listOf(2, 3, 7), listOf(2, 7, 6), listOf(3, 0, 4), listOf(3, 4, 7))
        return buildString {
            append("solid slab\n")
            for (f in faces) { append("facet normal 0 0 0\nouter loop\n"); for (i in f) append("vertex ${v[i][0]} ${v[i][1]} ${v[i][2]}\n"); append("endloop\nendfacet\n") }
            append("endsolid slab\n")
        }
    }
    val d: Path = Files.createTempDirectory("plymeld-search-repeats")
    Files.writeString(d.resolve("m.toml"), machine)
    Files.writeString(d.resolve("slab.stl"), slab())

    /** A clock that has moved on by an hour each time it is read, and how often it was. */
    class SlowClock { val reads = AtomicLong(); fun now(): Long = reads.incrementAndGet() * 3_600_000_000_000L }
    class Planned(val file: String, val cutShort: List<String>, val warnings: List<String>, val described: String)
    fun planned(clock: () -> Long = System::nanoTime, vararg values: String): Planned {
        val pr = Product(ConfigStack.load(listOf(d.resolve("m.toml").toString()), values.toList(), d), listOf(d.resolve("slab.stl")), null) { }
        val p = pr.decide(pr.overrides(clock))
        return Planned(pr.planFile(p), p.cutShort, p.warnings, p.describe())
    }

    "the same job writes the same plan file, planned again and planned on a clock an hour later at each reading; control: under a time limit the slow clock cuts the search, and the plan says so" {
        val once = planned()
        once.cutShort.shouldBeEmpty()
        once.file shouldNotContain "CUT SHORT"
        planned().file shouldBe once.file
        val slow = SlowClock()
        planned(slow::now).file shouldBe once.file
        // the clock was in use: the search reports its times on it
        (slow.reads.get() > 0) shouldBe true
        // control: a limit of one minute on the same slow clock
        val limited = SlowClock()
        val cut = planned(limited::now, "method.search.time.max=60 s")
        cut.cutShort.shouldNotBeEmpty()
        cut.warnings.first() shouldContain "cut short by the time limit (method.search.time.max, 60 s)"
        cut.described shouldContain "another machine may choose a different plan"
        cut.file shouldContain "CUT SHORT"
        cut.file shouldNotBe once.file
        // a limit out of reach changes nothing but the config it is written in
        planned(System::nanoTime, "method.search.time.max=100000 s").cutShort.shouldBeEmpty()
    }
})
