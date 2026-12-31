package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.core.LayerSupport
import plymeld.core.Supports
import plymeld.geom.Booleans
import plymeld.geom.Polygon

/**
 * The gap under support standing on the model (plan.support.gap.bottom: Supports.Gap, Supports.generated): a slab
 * carried by a pillar on a 20 x 20 block, support standing on the block's top (layer 39's top, 8.0 mm). With a 0.6 mm gap (three 0.2 mm layers) no support lies over the block on layers 40-42, the
 * next two layers there are bottom interface, then plain support; beside the block (on the bed) nothing changes.
 * Controls: without the gap, support lies on the block from layer 40.
 */
class SupportBottomGapTest : StringSpec({
    fun sq(x0: Double, y0: Double, x1: Double, y1: Double): Polygon {
        fun u(v: Double) = Math.round(v * 1000)
        return Polygon(longArrayOf(u(x0), u(y0), u(x1), u(y0), u(x1), u(y1), u(x0), u(y1)))
    }
    fun area(set: List<Polygon>) = if (set.isEmpty()) 0.0 else Booleans.unionPositive(set).sumOf { it.signedAreaMm2() }
    val h = 200L
    val n = 100
    val tops = LongArray(n) { (it + 1) * h }
    val block = sq(-10.0, -10.0, 10.0, 10.0)
    val model = List(n) { j -> if (j < 40) listOf(block) else if (j < 80) listOf(sq(-2.0, -2.0, 2.0, 2.0)) else listOf(sq(-15.0, -15.0, 15.0, 15.0)) }
    fun p(bottomGapUm: Long) = Supports.Params(overhangStepUm = h, xyGapUm = 300, topGapUm = h, interfaceTopLayers = 2, interfaceBottomLayers = 2,
        onPlateOnly = false, lineWidthUm = 420, grid = Supports.Grid(0.0, 2000 + 420), bottomGapUm = bottomGapUm)
    fun all(ls: LayerSupport) = ls.base + ls.interfaceTop + ls.interfaceBottom + ls.walls
    fun over(set: List<Polygon>) = if (set.isEmpty()) 0.0 else area(Booleans.intersection(Booleans.unionPositive(set), listOf(block)))
    fun beside(set: List<Polygon>) = if (set.isEmpty()) 0.0 else area(Booleans.difference(Booleans.unionPositive(set), listOf(block)))

    // the bundled defaults through the planner: at 0.08 mm layers the gap above support and the gap under support on the
    // model are each one layer but at least their min (0.2 mm: 3 layers)
    "defaults at 0.08 mm layers: 3 layers under the slab, 3 above the block; controls: gap.top.value 0.08 mm, gap.bottom.value 0" {
        val machine = listOf(
            "hardware.machine.m.model" to "flashforge-c5", "hardware.machine.m.build.x" to "250 mm", "hardware.machine.m.build.y" to "250 mm",
            "hardware.machine.m.build.z" to "250 mm", "hardware.machine.m.motion.travel.speed" to "300 mm/s", "hardware.machine.m.motion.print.speed" to "300 mm/s",
            "hardware.machine.m.motion.print.acceleration" to "5000 mm/s2", "hardware.machine.m.motion.travel.acceleration" to "= machine.motion.print.acceleration",
            "hardware.machine.m.firmware.flavor" to "klipper", "hardware.machine.m.firmware.arcs" to false, "hardware.machine.m.firmware.exclude_object" to false,
            "hardware.machine.m.gcode.start" to "M83", "hardware.machine.m.gcode.end" to "M104 S0",
            "hardware.tool.t1.machine" to "m", "hardware.tool.t1.index" to 1L, "hardware.tool.t1.bore" to "0.4 mm",
            "hardware.tool.t1.layer.height.min" to "= tool.bore / 5", "hardware.tool.t1.layer.height.max" to "= tool.bore * 0.75",
            "hardware.machine.m.loadout.plate" to "pei", "hardware.machine.m.loadout.tool.t1.filament" to "pla-generic",
            "plan.support.enabled" to true, "plan.technique.flat.layer.height" to "0.08 mm")
        val o = plymeld.config.ModelObject("o", listOf("o"), listOf(1), "o.3mf")
        val h8 = 80L
        val tops8 = LongArray(n) { (it + 1) * h8 }
        fun plan(vararg extra: Pair<String, Any>): List<plymeld.core.LayerPlanOut> {
            val all = plymeld.config.ConfigFiles.bundled() + seamLockedForTests + (machine + extra).map { (k, v) -> plymeld.config.ConfigFiles.Entry(k.split('.'), v, "test") }
            val setup = plymeld.config.ConfigSetup.setup(plymeld.config.Config(plymeld.config.ConfigStack(all), listOf(o))).setup
            return plymeld.core.Planner.plan(plymeld.model.SliceSettings.of(setup, plymeld.model.Context(0)), model, tops8)
        }
        val slabOnly = Booleans.difference(listOf(sq(-15.0, -15.0, 15.0, 15.0)), listOf(block))
        // "over the block": 0.5 mm inside its edge (support beside it is clipped at the edge, its line ends on it)
        val inBlock = listOf(sq(-9.5, -9.5, 9.5, 9.5))
        fun supportIn(l: plymeld.core.LayerPlanOut, region: List<Polygon>): Int = l.paths.filter { it.feature == plymeld.core.Feature.SUPPORT || it.feature == plymeld.core.Feature.SUPPORT_INTERFACE }
            .count { p -> (0 until p.xy.size / 2).any { k -> region.any { r -> plymeld.geom.Polygons.contains(r, p.xy[2 * k], p.xy[2 * k + 1]) } } }
        val def = plan()
        println("support paths beside the block under the slab, layers 74-79: " + (74..79).map { supportIn(def[it], slabOnly) } +
            "; over the block, layers 40-43: " + (40..43).map { supportIn(def[it], inBlock) })
        (77..79).all { supportIn(def[it], slabOnly) == 0 } shouldBe true
        (supportIn(def[76], slabOnly) > 0) shouldBe true
        (40..42).all { supportIn(def[it], inBlock) == 0 } shouldBe true
        (supportIn(def[43], inBlock) > 0) shouldBe true
        // controls
        val oneTop = plan("plan.support.gap.top.value" to "0.08 mm")
        (supportIn(oneTop[78], slabOnly) > 0) shouldBe true
        supportIn(oneTop[79], slabOnly) shouldBe 0
        (supportIn(plan("plan.support.gap.bottom.value" to "0 mm")[40], inBlock) > 0) shouldBe true
    }

    // by hand: unset, the fewest whole layers, one at least, that reach the least; set, the nearest whole layers; and as a
    // height, what the generator leaves out of a stack of such layers is that many of them
    "one rule for both gaps: one layer but at least the least, or as set in whole layers" {
        val cases = listOf(Triple(null, 80L, 3), Triple(null, 100L, 2), Triple(null, 200L, 1), Triple(null, 280L, 1),
            Triple(80L, 80L, 1), Triple(200L, 80L, 3), Triple(100L, 80L, 1), Triple(400L, 200L, 2), Triple(0L, 80L, 0))
        for ((set, layer, want) in cases) {
            val g = Supports.Gap(set, 200)
            g.layers(layer) shouldBe want
            (0..5).first { it * layer >= g.heightUm(layer) } shouldBe want
        }
        // with no least, one layer all the same
        Supports.Gap(null, 0).layers(80) shouldBe 1
        Supports.Gap(null, 0).heightUm(80) shouldBe 1L
        // unset, on layers of unlike thickness: the least is reached whatever the layers are
        Supports.Gap(null, 200).heightUm(200) shouldBe 200L
    }

    "the generator: the same clearance over the block; control: the body rests on it without the gap" {
        val gen = Supports.generate(model, LongArray(n) { h }, p(0), tops)
        val gap = Supports.generate(model, LongArray(n) { h }, p(600), tops)
        val restsOn = (40..60).sumOf { over(all(gen[it])) }
        println("support over the block, layers 40-60: without %.0f mm2, with %.0f mm2 (layers 40-42 with: %.0f)".format(restsOn, (40..60).sumOf { over(all(gap[it])) }, (40..42).sumOf { over(all(gap[it])) }))
        (restsOn > 1.0) shouldBe true                                 // control: the body rests on the block
        for (j in 40..42) over(all(gap[j])) shouldBe 0.0
    }
})
