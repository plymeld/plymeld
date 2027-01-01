package plymeld.check

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import plymeld.check.catalog.Models
import plymeld.check.catalog.Slicing
import plymeld.config.ConfigError
import plymeld.config.ConfigSetup
import plymeld.config.LoadoutTools
import plymeld.config.ModelObject
import plymeld.core.Feature
import plymeld.core.Job
import plymeld.core.SupportFilaments
import plymeld.core.ToolPath
import plymeld.core.check.Expectations
import plymeld.core.check.GcodeCheck
import plymeld.core.check.ModelCheck
import plymeld.core.decide.FlatLayers
import plymeld.core.decide.ObjectOrder
import plymeld.core.decide.Plan
import plymeld.core.decide.Pose
import plymeld.geom.Polygon
import plymeld.model.SliceSettings
import plymeld.model.withObjectOn

/**
 * Support in another filament than the material it holds up (plan.support.filament.<key>, interface.filament.<key>): the
 * catalog's two shelves on posts (part A in test-pla on T0, part B in test-pla-2 on T1) on a machine with a third tool (T2)
 * holding test-pla-3, a filament with its own temperature and flow (TEST VALUES). Support under A mapped to test-pla-3 is
 * laid by T2 with that filament's temperature and flow; B's, with no pair, stays where it is laid with nothing set; an interface pair alone moves only that interface; a column
 * takes the mapping of the filament it holds up most; a filament not loaded and an unknown key are refused; the pre-print
 * check refuses support in the wrong filament.
 */
class SupportFilamentMappingTest : StringSpec({
    // a third tool and filament beside the two-tool machine: its temperature and flow differ from the parts' filaments' so a
    // line laid with them is told apart (TEST VALUES, not for printing)
    val third = listOf<Pair<String, Any>>(
        "hardware.tool.t3.machine" to "tm", "hardware.tool.t3.index" to 3L, "hardware.tool.t3.bore" to "0.4 mm",
        "hardware.tool.t3.layer.height.min" to "0.08 mm", "hardware.tool.t3.layer.height.max" to "0.28 mm",
        "hardware.filament.test-pla-3.like" to "pla-generic", "hardware.filament.test-pla-3.color" to "#2060C0",
        "hardware.filament.test-pla-3.temperature.print" to "231 C", "hardware.filament.test-pla-3.temperature.first_layer" to "233 C",
        "hardware.filament.test-pla-3.flow" to "90%",
        "hardware.machine.tm.loadout.tool.t3.filament" to "test-pla-3",
        "plan.support.enabled" to true, "plan.support.from_bed_only" to false)
    val model = listOf(ModelObject("o", listOf("A", "B"), listOf(1, 2), "o.3mf"))
    val parts = Models.twoShelvesOnPosts
    fun config(vararg extra: Pair<String, Any>) = testConfig(*(Slicing.C5_TWO_TOOLS + third + extra).toTypedArray(), models = model)

    class Sliced(val g: String, val setup: plymeld.model.Setup, val plan: Plan)
    fun slice(vararg extra: Pair<String, Any>): Sliced {
        val setup = ConfigSetup.setup(config(*extra)).setup
        val plan = Plan.makeFor(listOf("o" to parts), setup, Plan.Companion.Overrides(pose = Pose.asGiven(), order = ObjectOrder.TOGETHER,
            flatHeights = FlatLayers.Heights.ONE, objects = listOf(Plan.Companion.ObjectLocks(layerHeightMm = 0.2))))
        val g = java.io.StringWriter().also { Job(plan.layout, setup, "test").write(it) }.toString()
        return Sliced(g, setup, plan)
    }

    /**
     * One printed move of the file: its tool, feature, x of its middle, filament pushed per mm against the bead model at flow 1,
     * width, whether on the first layer, its layer, and its length (mm).
     */
    class Line(val tool: Int, val feature: String, val x: Double, val flowShare: Double, val width: Double, val firstLayer: Boolean, val layer: Int, val len: Double)
    /** The file's printing moves (G2 / G3 arcs read by their end points; none here, the rig writes lines). */
    fun lines(g: String): List<Line> {
        val out = ArrayList<Line>()
        var tool = 0; var feature = ""; var w = 0.4; var h = 0.2; var x = Double.NaN; var y = Double.NaN; var layers = 0
        val area = Math.PI * 1.75 * 1.75 / 4
        for (raw in g.lineSequence()) {
            val l = raw.trim()
            when {
                // the file's markers in either dialect's words (the Creator 5's: ;LAYER_CHANGE, ;TYPE:, ;WIDTH:, ;HEIGHT:)
                l.startsWith("; CHANGE_LAYER") || l.startsWith(";LAYER_CHANGE") -> layers++
                l.startsWith("; FEATURE:") || l.startsWith(";TYPE:") -> feature = l.substringAfter(':').trim()
                l.startsWith("; LINE_WIDTH:") || l.startsWith(";WIDTH:") -> w = l.substringAfter(':').trim().toDouble()
                l.startsWith("; LAYER_HEIGHT:") || l.startsWith(";HEIGHT:") -> h = l.substringAfter(':').trim().toDouble()
                Regex("^T\\d+$").matches(l.substringBefore(';').trim()) -> tool = l.substringBefore(';').trim().substring(1).toInt()
                l.startsWith("G0 ") || l.startsWith("G1 ") || l.startsWith("G2 ") || l.startsWith("G3 ") -> {
                    val ws = l.substringBefore(';').trim().split(Regex("\\s+"))
                    fun num(c: Char) = ws.drop(1).firstOrNull { it.startsWith(c) }?.substring(1)?.toDoubleOrNull()
                    val nx = num('X') ?: x; val ny = num('Y') ?: y; val e = num('E') ?: 0.0
                    val len = Math.hypot(nx - x, ny - y)
                    if (e > 0 && len > 0 && !x.isNaN() && ws[0] == "G1")
                        out += Line(tool, feature, (x + nx) / 2, e * area / len / (h * (w - h * (1 - Math.PI / 4))), w, layers <= 1, layers, len)
                    x = nx; y = ny
                }
            }
        }
        return out
    }
    fun support(ls: List<Line>) = ls.filter { it.feature == Feature.SUPPORT.label || it.feature == Feature.SUPPORT_INTERFACE.label }
    fun median(xs: List<Double>) = xs.sorted()[xs.size / 2]
    // the middle between the two parts: A's support at the left, B's at the right
    val mid = Models.CX
    /**
     * Support length (mm) by layer, side (A, B), feature and tool, for the lines [keep] accepts: where each kind of support is
     * laid, the same in two files laying the same support by the same tools whatever their order.
     */
    fun laid(ls: List<Line>, keep: (Line) -> Boolean = { true }): Map<String, Double> = support(ls).filter(keep)
        .groupBy { "${it.layer} ${if (it.x < mid) "A" else "B"} ${it.feature} T${it.tool}" }.mapValues { (_, l) -> l.sumOf { it.len } }
    /** [a] and [b] lay the same lengths by the same keys, within the file's rounding. */
    fun sameLaid(a: Map<String, Double>, b: Map<String, Double>) {
        a.keys shouldBe b.keys
        for (k in a.keys) a.getValue(k) shouldBe (b.getValue(k) plusOrMinus 0.01 + 1e-3 * b.getValue(k))
    }

    "support under A mapped to the third filament is laid by its tool with its temperature and flow; B's stays where it is laid without the setting" {
        val unset = slice()
        val mapped = slice("plan.support.filament.test-pla" to "test-pla-3")
        // control: with nothing set, every support line is in a filament of the model (T0 or T1), none on T2
        val s0 = support(lines(unset.g))
        s0.shouldNotBeEmpty()
        s0.filter { it.tool == 2 }.shouldBeEmpty()
        val s1 = support(lines(mapped.g))
        val underA = s1.filter { it.x < mid }; val underB = s1.filter { it.x > mid }
        underA.size shouldBeGreaterThan 0; underB.size shouldBeGreaterThan 0
        underA.filter { it.tool != 2 }.shouldBeEmpty()
        // B has no pair: its support on the tools that lay it with nothing set
        sameLaid(laid(lines(mapped.g)) { it.x > mid }, laid(lines(unset.g)) { it.x > mid })
        // the third filament's temperature set for T2 (231 C after the first layer), and its flow (90%) on its lines
        mapped.g.lines().any { Regex("^M10[49] S231 T2\\b").containsMatchIn(it) || Regex("^M10[49] T2 S231\\b").containsMatchIn(it) } shouldBe true
        unset.g.contains("S231") shouldBe false
        val flow3 = SliceSettings.of(mapped.setup.withObjectOn(0, "spool 3")).flowRatio
        // the model's filaments' flow (both like the bundled PLA: one value)
        val flowB = SliceSettings.of(mapped.setup, plymeld.model.Context(0, 1)).flowRatio
        SliceSettings.of(mapped.setup, plymeld.model.Context(0, 0)).flowRatio shouldBe flowB
        flow3 shouldNotBe flowB
        median(underA.map { it.flowShare }) shouldBe (flow3 plusOrMinus 0.02)
        median(underB.map { it.flowShare }) shouldBe (flowB plusOrMinus 0.02)
        // their widths above the first layer: the support line's as the job sets it (= tool.bore, every tool's 0.4 mm here)
        val supportW = SliceSettings.of(mapped.setup).supportWidthUm / 1000.0
        underA.filter { !it.firstLayer }.map { it.width }.toSet() shouldBe setOf(supportW)
    }

    "an object of one filament lays all its support in that filament's support filament" {
        val one = listOf(ModelObject("o", listOf("A"), listOf(1), "o.3mf"))
        fun sliceOne(vararg extra: Pair<String, Any>): String {
            val setup = ConfigSetup.setup(testConfig(*(Slicing.C5_TWO_TOOLS + third + extra).toTypedArray(), models = one)).setup
            val plan = Plan.makeFor(listOf("o" to listOf(Models.shelfOnPost(Models.CX))), setup, Plan.Companion.Overrides(pose = Pose.asGiven(),
                order = ObjectOrder.TOGETHER, flatHeights = FlatLayers.Heights.ONE, objects = listOf(Plan.Companion.ObjectLocks(layerHeightMm = 0.2))))
            return java.io.StringWriter().also { Job(plan.layout, setup, "test").write(it) }.toString()
        }
        val ls = lines(sliceOne("plan.support.filament.test-pla" to "test-pla-3"))
        support(ls).let { it.size shouldBeGreaterThan 0; it.filter { l -> l.tool != 2 }.shouldBeEmpty() }
        ls.filter { it.feature == "Outer wall" }.let { it.size shouldBeGreaterThan 0; it.filter { l -> l.tool != 0 }.shouldBeEmpty() }
        // control: unset, the support is the object's own (T0)
        support(lines(sliceOne())).let { it.size shouldBeGreaterThan 0; it.filter { l -> l.tool != 0 }.shouldBeEmpty() }
    }

    "an interface-only pair moves only that filament's interface: every other support line is on the tool it is on with nothing set" {
        val unset = lines(slice().g)
        val g = slice("plan.support.interface.filament.test-pla" to "test-pla-3").g
        val s = support(lines(g))
        val itfA = s.filter { it.x < mid && it.feature == Feature.SUPPORT_INTERFACE.label }
        itfA.size shouldBeGreaterThan 0
        itfA.filter { it.tool != 2 }.shouldBeEmpty()
        // every other support line (A's body, all of B's) laid by the tool that lays it with nothing set
        val other = { l: Line -> !(l.x < mid && l.feature == Feature.SUPPORT_INTERFACE.label) }
        laid(lines(g), other).isEmpty() shouldBe false
        sameLaid(laid(lines(g), other), laid(unset, other))
        // control: the rule it replaced, each body in the filament it holds up (A's on T0), does not hold here: with nothing set,
        // some of A's body is laid by T1, the first filament on its layer
        support(unset).filter { it.x < mid && it.feature == Feature.SUPPORT.label }.any { it.tool != 0 } shouldBe true
    }

    "a column holding up two filaments takes the mapping of the one it holds up most (rule B)" {
        // one column: a square of support 10 mm across on layers 0..4, under a slab on layer 6 (a one-layer gap) split into
        // filament A over 8 mm of it and B over 2 mm; then the areas swapped
        fun sq(x0: Long, x1: Long) = Polygon(longArrayOf(x0, 0, x1, 0, x1, 10_000, x0, 10_000))
        fun line(y: Long) = ToolPath(Feature.SUPPORT, longArrayOf(0, y, 10_000, y), false, 400, 200)
        val support = List(5) { (0..10).map { k -> line(k * 1000L) } } + List(3) { emptyList() }
        val iface = List(8) { emptyList<ToolPath>() }
        fun areas(split: Long) = listOf("spool 1" to List(8) { i -> if (i >= 6) listOf(sq(0, split)) else emptyList() },
            "spool 2" to List(8) { i -> if (i >= 6) listOf(sq(split, 10_000)) else emptyList() })
        val assign = SupportFilaments.Assign(mapOf("spool 1" to "spool 3", "spool 2" to "spool 2"), mapOf("spool 1" to "spool 3", "spool 2" to "spool 2"))
        val order = listOf("spool 1", "spool 2", "spool 3")
        val mostlyA = SupportFilaments.split(support, iface, areas(8_000), { it + 2 }, assign, "spool 1", order)
        mostlyA.by.keys shouldBe setOf("spool 3")
        // control: the areas swapped, the column holds up B most and stays in B's filament
        val mostlyB = SupportFilaments.split(support, iface, areas(2_000), { it + 2 }, assign, "spool 1", order)
        mostlyB.by.keys shouldBe setOf("spool 2")
        // and two columns apart, each under one filament, go their own ways (the column, not the object, decides)
        val apart = List(5) { (0..10).map { k -> line(k * 1000L) } + listOf(ToolPath(Feature.SUPPORT, longArrayOf(30_000, 5000, 40_000, 5000), false, 400, 200)) } + List(3) { emptyList() }
        val split2 = listOf("spool 1" to List(8) { i -> if (i >= 6) listOf(sq(0, 10_000)) else emptyList() },
            "spool 2" to List(8) { i -> if (i >= 6) listOf(sq(29_000, 41_000)) else emptyList() })
        SupportFilaments.split(apart, iface, split2, { it + 2 }, assign, "spool 1", order).by.keys shouldBe setOf("spool 3", "spool 2")
    }

    "a support filament not loaded, or a filament key the config lacks, is refused" {
        // control: the loaded third filament is taken
        ConfigSetup.setup(config("plan.support.filament.test-pla" to "test-pla-3")).supportFilament.size shouldBe 1
        val notLoaded = shouldThrow<ConfigError> { ConfigSetup.setup(config("plan.support.filament.test-pla" to "pla-generic")) }.problems.joinToString()
        notLoaded shouldContain "plan.support.filament.test-pla"
        notLoaded shouldContain "'pla-generic'"
        notLoaded shouldContain "not loaded on a tool"
        val unknownHeld = shouldThrow<ConfigError> { ConfigSetup.setup(config("plan.support.filament.nosuch" to "test-pla-3")) }.problems.joinToString()
        unknownHeld shouldContain "no filament 'nosuch'"
        unknownHeld shouldContain "'test-pla-3'"
        val unknownSupport = shouldThrow<ConfigError> { ConfigSetup.setup(config("plan.support.filament.test-pla" to "nosuch")) }.problems.joinToString()
        unknownSupport shouldContain "plan.support.filament.test-pla"
        unknownSupport shouldContain "no filament 'nosuch'"
        // beside the slot that prints support: refused, one decides
        shouldThrow<ConfigError> { ConfigSetup.setup(config("plan.support.filament.test-pla" to "test-pla-3", "plan.support.slot" to "2")) }
            .problems.joinToString() shouldContain "plan.support.slot"
        // a part's scope is refused: the support's filaments are the object's
        shouldThrow<ConfigError> { config("plan.object.o.part.A.support.filament.test-pla" to "test-pla-3") }.problems.joinToString() shouldContain "cannot be set for a part"
    }

    "the pre-print check refuses support in another filament than the config names" {
        // a pair for each filament the object prints (A's to the third, B's to itself): where every support line goes is named
        val pairs = arrayOf<Pair<String, Any>>("plan.support.filament.test-pla" to "test-pla-3", "plan.support.filament.test-pla-2" to "test-pla-2")
        val c = config(*pairs)
        val mapped = slice(*pairs)
        val unset = slice()
        val tools = LoadoutTools.supportFilamentTools(c)!!
        tools.first shouldBe setOf(1, 2)
        // a pair for A alone: B's support is laid as without the setting, by any tool, so the support's tools are not judged
        LoadoutTools.supportFilamentTools(config("plan.support.filament.test-pla" to "test-pla-3"))!!.first shouldBe null
        val zBase = mapped.plan.parts.minOf { it.bounds()[2] }
        val allowed = setOf(0, 1) + LoadoutTools.supportTools(c, mapped.setup)
        fun check(g: String) = GcodeCheck.check(g, Expectations.forSetup(mapped.setup, ModelCheck.Surface(mapped.plan.parts, zBase, g)::at, setOf(0, 1), allowed,
            supportTools = tools.first, interfaceTools = tools.second))
        // the file sliced with the mapping passes the whole pre-print check (and ModelCheck with each part's tool)
        check(mapped.g).shouldBeEmpty()
        ModelCheck.checkAll(mapped.g, mapped.plan.parts, zBase, surface = ModelCheck.Surface(mapped.plan.parts, zBase, mapped.g), partTools = listOf(0, 1)).problems.shouldBeEmpty()
        // control: the file sliced without it (A's support on T0) is refused
        check(unset.g).joinToString() shouldContain "a support line printed by T0"
        // and with nothing named, the rule does not judge
        LoadoutTools.supportFilamentTools(config()) shouldBe null
    }

    "determinism: two slices with a mapping are byte-identical" {
        val a = slice("plan.support.filament.test-pla" to "test-pla-3", "plan.support.interface.filament.test-pla-2" to "test-pla-3").g
        val b = slice("plan.support.filament.test-pla" to "test-pla-3", "plan.support.interface.filament.test-pla-2" to "test-pla-3").g
        (a == b) shouldBe true
    }
})
