package plymeld.check

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import plymeld.check.catalog.Slicing
import plymeld.config.ConfigError
import plymeld.config.ModelObject
import plymeld.core.IncrementalSlicer
import plymeld.model.Context
import plymeld.model.Resolver
import plymeld.model.Setup
import java.io.StringWriter

/**
 * A filament's support values per filament its support's roof is laid in (hardware.filament.<key>.support.<roof>.gap.top.min,
 * .interface.spacing): what a slice takes from them, read from its g-code (the air over the roof, the distance between the
 * roof's lines), rounded to whole layers of its own; which roof filament decides; what wins over them; and that a change to
 * one lays the paths again. Control: without the pair's values the same slice lays the bundled gap and touching lines.
 */
class SupportPairTest : StringSpec({
    val own = "hardware.filament.test-pla.support.test-pla"
    val on = "plan.support.enabled" to true
    // a slab on a post: supported all round the post
    val model = listOf(testBox(8f, 8f, 0f, 12f, 12f, 6f), testBox(0f, 0f, 6f, 20f, 20f, 8f))
    val soup = plymeld.mesh.TriangleSoup(model.map { it.coords }.reduce { a, b -> a + b }, model.sumOf { it.count })
    val still = "plan.mechanism.motion.no_retract_in_island" to true   // locked, so its decision does not re-measure the slice
    fun setup(vararg extra: Pair<String, Any>) = testSetup(on, still, *extra)
    fun sliced(st: Setup): String = StringWriter().also { IncrementalSlicer(listOf(soup), "test").slice(st, it) }.toString()

    /** Read from the g-code: the air between the roof's top and the lowest line over it (mm), and the distance between the top roof layer's neighboring long lines. */
    fun read(g: String, layerMm: Double = 0.2): Pair<Double, Double> {
        class L(val feature: String, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val z: Double)
        val ls = ArrayList<L>(); var x = Double.NaN; var y = Double.NaN; var z = 0.0; var f = ""
        for (l in g.lines()) {
            if (l.startsWith("; FEATURE: ")) { f = l.removePrefix("; FEATURE: ").trim(); continue }
            if (!Regex("^G[123] ").containsMatchIn(l)) continue
            fun num(c: Char) = Regex(" $c(-?[0-9.]+)").find(l.substringBefore(';'))?.groupValues?.get(1)?.toDouble()
            val nx = num('X') ?: x; val ny = num('Y') ?: y; num('Z')?.let { z = it }
            if ((num('E') ?: 0.0) > 0 && !x.isNaN() && (nx != x || ny != y)) ls += L(f, x, y, nx, ny, z)
            x = nx; y = ny
        }
        val roof = ls.filter { it.feature == "Support interface" }; val top = roof.maxOf { it.z }
        val over = ls.filter { !it.feature.startsWith("Support") && it.z > top && Math.hypot(it.x1 - it.x0, it.y1 - it.y0) > 15 }.minOf { it.z }
        val long = roof.filter { it.z == top && Math.hypot(it.x1 - it.x0, it.y1 - it.y0) > 15 }
        val upright = Math.abs(long[0].x1 - long[0].x0) < 0.01
        val at = long.map { if (upright) it.x0 else it.y0 }.sorted().zipWithNext { a, b -> b - a }.filter { it > 0.05 }.sorted()
        return (over - layerMm - top) to at[at.size / 2]
    }
    fun gapOf(st: Setup) = Resolver.resolve(st, "plan.support.gap.top.min", Context(0))
    fun spacingOf(st: Setup) = Resolver.resolveOrNull(st, "plan.support.interface.spacing", Context(0))

    "a slice lays the pair's gap and roof spacing; control: without them the bundled gap, the lines touching" {
        val (g0, p0) = read(sliced(setup()))
        g0 shouldBe (0.2 plusOrMinus 1e-6); (p0 < 0.4) shouldBe true
        val (g1, p1) = read(sliced(setup("$own.gap.top.min" to "0.6 mm", "$own.interface.spacing" to "0.4 mm")))
        g1 shouldBe (0.6 plusOrMinus 1e-6); p1 shouldBe (0.8 plusOrMinus 0.01)
    }

    "the gap is a length: a slice at another layer height rounds it up to whole layers of its own" {
        val (g, _) = read(sliced(setup("$own.gap.top.min" to "0.4 mm", "plan.technique.flat.layer.height" to "0.15 mm")), 0.15)
        g shouldBe (0.45 plusOrMinus 1e-6)
    }

    for ((what, value) in listOf("gap.top.min" to "0.6 mm", "interface.spacing" to "0.8 mm")) {
        "changing the pair's $what runs the paths and the g-code again, and matches a from-scratch slice" {
            val inc = IncrementalSlicer(listOf(soup), "test"); val first = StringWriter(); val out = StringWriter()
            inc.slice(setup(), first) shouldBe listOf("slice", "walls", "regions", "paths", "gcode")
            inc.slice(setup("$own.$what" to value), out) shouldBe listOf("paths", "gcode")
            (out.toString() == sliced(setup("$own.$what" to value))) shouldBe true
            (out.toString() == first.toString()) shouldBe false   // control: the change had an effect
        }
    }

    "a value set under plan.support wins over the pair's, and gap.top.value over both; each names its source" {
        val st = setup("$own.gap.top.min" to "0.6 mm", "plan.support.gap.top.min" to "0.3 mm", "$own.interface.spacing" to "0.8 mm", "plan.support.interface.spacing" to "0.1 mm")
        gapOf(st).value shouldBe 0.3; spacingOf(st)!!.value shouldBe 0.1
        gapOf(setup("$own.gap.top.min" to "0.6 mm")).value shouldBe 0.6
        gapOf(setup("$own.gap.top.min" to "0.6 mm")).from shouldBe "test"
        gapOf(setup()).from shouldNotContain "test"
        read(sliced(setup("$own.gap.top.min" to "0.6 mm", "plan.support.gap.top.value" to "0.4 mm"))).first shouldBe (0.4 plusOrMinus 1e-6)
    }

    // the object's filament on tool 1, a second on tool 2, each roof filament with a gap of its own
    fun two(vararg extra: Pair<String, Any>) = testSetup(*(Slicing.C5_TWO_TOOLS + listOf<Pair<String, Any>>(on, "$own.gap.top.min" to "0.6 mm",
        "hardware.filament.test-pla.support.test-pla-2.gap.top.min" to "0.05 mm") + extra).toTypedArray())

    "the roof's filament decides which pair: its own, the interface's pair, the support's pair, the interface slot's" {
        gapOf(two()).value shouldBe 0.6
        gapOf(two("plan.support.interface.filament.test-pla" to "test-pla-2")).value shouldBe 0.05
        gapOf(two("plan.support.filament.test-pla" to "test-pla-2")).value shouldBe 0.05
        gapOf(two("plan.support.filament.test-pla" to "test-pla-2", "plan.support.interface.filament.test-pla" to "test-pla")).value shouldBe 0.6
        gapOf(two("plan.support.interface.slot" to 2L)).value shouldBe 0.05
    }

    "like carries it on both sides: a filament takes its base's value, for its own roof as the base's, and for a roof like the one named" {
        val base = listOf<Pair<String, Any>>("hardware.filament.pla-generic.support.pla-generic.gap.top.min" to "0.5 mm")
        gapOf(testSetup(*(base + on).toTypedArray())).value shouldBe 0.5
        gapOf(testSetup(*(base + on + ("$own.gap.top.min" to "0.6 mm")).toTypedArray())).value shouldBe 0.6
    }

    "an object of several filaments takes its first part's pair, its parts no value of their own from another's" {
        val st = testSetup(*(Slicing.C5_TWO_TOOLS + listOf<Pair<String, Any>>(on, "$own.gap.top.min" to "0.6 mm", "hardware.filament.test-pla-2.support.test-pla-2.gap.top.min" to "0.8 mm")).toTypedArray(),
            models = listOf(ModelObject("o", listOf("A", "B"), listOf(1, 2), "o.3mf")))
        gapOf(st).value shouldBe 0.6
        for (p in st.objects[0].parts) withClue(p.name) { p.overrides["plan.support.gap.top.min"] shouldBe null }
    }

    "a roof filament the config does not have is refused, naming it; control: one it has is not" {
        shouldThrow<ConfigError> { testSetup("hardware.filament.test-pla.support.tset-pla.gap.top.min" to "0.3 mm") }.message!! shouldContain "there is no filament 'tset-pla'"
        testSetup("hardware.filament.test-pla.support.petg-generic.gap.top.min" to "0.3 mm")
    }
})
