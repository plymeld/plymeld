package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.config.Config
import plymeld.config.ConfigFiles
import plymeld.config.ConfigSetup
import plymeld.config.ConfigStack
import plymeld.config.ModelObject
import plymeld.core.Feature
import plymeld.core.LayerPlanOut
import plymeld.core.Planner
import plymeld.geom.Polygon
import plymeld.model.SliceSettings

/**
 * The hidden core in thicker layers (layer heights per region in their simplest case; plan.technique.flat.core.layers): a 30 x 30 x 10 mm block
 * in 0.1 mm layers on a tool whose thickest layer is 0.3 mm. With core.layers = 3, the sparse infill of each group of
 * three layers is laid once, on the group's last layer, 0.3 mm thick; the two layers before it lay no sparse infill
 * (the block's sparse region is the same on every layer, so the group shares all of it), and the plastic laid as sparse
 * infill over the block is the same as without the core (to a tenth). Controls: core.layers = 1 lays sparse infill on
 * every layer at the layer height; the bundled value is as many layers as fit the thickest layer (3 here).
 * A travel the in-island rule leaves unretracted across the core, on a layer that skips it, retracts (over open air there);
 * control: the in-island rule alone leaves it unretracted. On the layers that lay the core, travels across it stay unretracted.
 */
class CoreLayersTest : StringSpec({
    val machine = listOf(
        "hardware.machine.m.model" to "flashforge-c5", "hardware.machine.m.build.x" to "250 mm", "hardware.machine.m.build.y" to "250 mm",
        "hardware.machine.m.build.z" to "250 mm", "hardware.machine.m.motion.travel.speed" to "300 mm/s", "hardware.machine.m.motion.print.speed" to "300 mm/s",
        "hardware.machine.m.motion.print.acceleration" to "5000 mm/s2", "hardware.machine.m.motion.travel.acceleration" to "= machine.motion.print.acceleration",
        "hardware.machine.m.firmware.flavor" to "klipper", "hardware.machine.m.firmware.arcs" to false, "hardware.machine.m.firmware.exclude_object" to false,
        "hardware.machine.m.gcode.start" to "M83", "hardware.machine.m.gcode.end" to "M104 S0",
        "hardware.tool.t1.machine" to "m", "hardware.tool.t1.index" to 1L, "hardware.tool.t1.bore" to "0.4 mm",
        "hardware.tool.t1.layer.height.min" to "0.05 mm", "hardware.tool.t1.layer.height.max" to "0.3 mm",
        "hardware.machine.m.loadout.plate" to "pei", "hardware.machine.m.loadout.tool.t1.filament" to "pla-generic",
        "plan.technique.flat.layer.height" to "0.1 mm", "plan.layer.infill.pattern" to "rectilinear", "plan.layer.infill.density" to "20%")
    val n = 100
    val tops = LongArray(n) { 100L * (it + 1) }
    val outline = List(n) { listOf(Polygon(longArrayOf(0, 0, 30_000, 0, 30_000, 30_000, 0, 30_000))) }
    fun settings(extra: List<Pair<String, Any>>): SliceSettings {
        val all = ConfigFiles.bundled() + seamLockedForTests + (machine + extra).map { (k, v) -> ConfigFiles.Entry(k.split('.'), v, "test") }
        return SliceSettings.of(ConfigSetup.setup(Config(ConfigStack(all), listOf(ModelObject("a", listOf("a"), listOf(1), "a.3mf")))).setup)
    }
    fun plan(extra: List<Pair<String, Any>>) = Planner.plan(settings(extra), outline, tops)
    fun sparse(l: LayerPlanOut) = l.paths.filter { it.feature == Feature.SPARSE }
    fun lengthMm(ps: List<plymeld.core.ToolPath>) = ps.sumOf { p -> (0 until p.xy.size / 2 - 1).sumOf { k -> Math.hypot((p.xy[2 * k + 2] - p.xy[2 * k]).toDouble(), (p.xy[2 * k + 3] - p.xy[2 * k + 1]).toDouble()) } } / 1000.0
    /** Plastic laid as sparse infill (mm3: each bead's cross-section, as the writer extrudes it, times its length). */
    fun plastic(layers: List<LayerPlanOut>) = layers.sumOf { l -> sparse(l).sumOf { p -> val h = p.heightUm / 1000.0; val w = p.widthUm / 1000.0; lengthMm(listOf(p)) * h * (w - h * (1 - Math.PI / 4)) } }
    /**
     * The string measure's open air (StringRisk, mm) over [layers]: each its paths in order, laid at its layer's top, under a
     * layer start that carries the layer's open region ([withOpen]) or not (the reading before the region was known).
     */
    fun stringOpenMm(layers: List<Pair<List<plymeld.core.ToolPath>, LayerPlanOut>>, withOpen: Boolean): Double {
        val steps = ArrayList<plymeld.program.Step>()
        for ((k, e) in layers.withIndex()) {
            val (paths, l) = e
            steps += plymeld.program.LayerStart(k, l.topZUm, l.heightUm, open = if (withOpen) l.open.map { it.xy } else emptyList())
            for (p in paths) steps += plymeld.program.Extrude(p.feature.label, p.xy, p.closed, l.topZUm, p.widthUm, p.heightUm, retractBefore = p.retractBefore, widths = p.widths, hopOnly = p.hopOnly)
        }
        return plymeld.gcode.StringRisk.measure(plymeld.program.PrintProgram(steps, emptyList()), 1.0, 5.0, 1000).openMm
    }

    "core.layers = 3: a group's two first layers lay no sparse infill, the third lays it 0.3 mm thick; the plastic is the same as without the core" {
        val core = plan(listOf("plan.technique.flat.core.layers" to "3"))
        val plain = plan(listOf("plan.technique.flat.core.layers" to "1"))
        val thick = core.indices.filter { i -> sparse(core[i]).any { it.heightUm == 300L } }
        (thick.size > 20) shouldBe true
        for (i in thick) {
            sparse(core[i]).all { it.heightUm == 300L } shouldBe true
            lengthMm(sparse(core[i - 1])) shouldBe 0.0
            lengthMm(sparse(core[i - 2])) shouldBe 0.0
        }
        // the core's groups are the layers 1-3, 4-6, ...: every third layer from the first sparse one
        thick.zipWithNext().all { (a, b) -> b - a == 3 } shouldBe true
        val mid = 20 until 80
        val p = plastic(mid.map { core[it] }); val q = plastic(mid.map { plain[it] })
        (Math.abs(p - q) / q < 0.1) shouldBe true
        // control: without the core every layer lays sparse infill at the layer height
        for (i in mid) { (lengthMm(sparse(plain[i])) > 0) shouldBe true; sparse(plain[i]).all { it.heightUm == 100L } shouldBe true }
    }
    // a 20 x 20 mm block and, beside it, eight 4 x 4 mm posts 6.7 mm apart (each at another phase of the pattern's lines):
    // inside a post's walls a sparse region under 2 mm across, narrower than one of the pattern's cells
    val posts = (0 until 8).map { k -> val x0 = 30_000L + 6_700L * k; Polygon(longArrayOf(x0, 0, x0 + 4_000, 0, x0 + 4_000, 4_000, x0, 4_000)) }
    val block = Polygon(longArrayOf(0, 0, 20_000, 0, 20_000, 20_000, 0, 20_000))
    val withPosts = List(n) { listOf(block) + posts }

    "a post's core narrower than the pattern's cell is left to its layers, each laying it by the narrow rule: every group of layers has infill in every post; control: the block's core is still laid once per group" {
        val extra = listOf("plan.technique.flat.core.layers" to "3", "plan.layer.infill.density" to "10%")
        val plan = Planner.plan(settings(extra), withPosts, tops)
        fun inside(p: plymeld.core.ToolPath, sq: Polygon): Boolean {
            val b = sq.bounds()
            return (0 until p.xy.size / 2).all { k -> p.xy[2 * k] in b[0] + 1_000..b[2] - 1_000 && p.xy[2 * k + 1] in b[1] + 1_000..b[3] - 1_000 }
        }
        val groups = (12 until 87 step 3).map { it until it + 3 }
        for ((k, post) in posts.withIndex()) for (g in groups)
            withClue("post $k, layers ${g.first}..${g.last}") { lengthMm(g.flatMap { i -> sparse(plan[i]).filter { inside(it, post) } }) shouldBeGreaterThan 0.0 }
        // control: the block's sparse infill is still the core's, laid 0.3 mm thick once per group of three
        val thick = (12 until 87).filter { i -> sparse(plan[i]).any { it.heightUm == 300L && inside(it, block) } }
        (thick.size > 20) shouldBe true
        thick.zipWithNext().all { (a, b) -> b - a == 3 } shouldBe true
    }
    "a travel over the core on a layer that skips it retracts: no unretracted travel lies over open air" {
        // a 40 x 40 mm block with a 10 x 10 mm hole in its middle: every layer travels between the outer contour's walls and
        // the hole's, across the ring of sparse infill; on the layers of a core group before its last, that ring is empty
        val ring = listOf(Polygon(longArrayOf(0, 0, 40_000, 0, 40_000, 40_000, 0, 40_000)), Polygon(longArrayOf(15_000, 15_000, 15_000, 25_000, 25_000, 25_000, 25_000, 15_000)))
        val rings = List(n) { ring }
        val s = settings(listOf("plan.technique.flat.core.layers" to "3", "plan.mechanism.motion.no_retract_in_island" to true,
            // one wall: the travel from the outer contour's wall to the hole's crosses no wall line, so the in-island rule clears it
            "plan.layer.walls.thickness" to "0.44 mm"))
        val core = Planner.plan(s, rings, tops)
        // the core, as the test sees it: the ring inset 2 mm from both edges (inside the walls)
        val inner = plymeld.geom.Offset.offset(ring, -2_000)
        fun overCore(ax: Long, ay: Long, bx: Long, by: Long): Boolean {
            val steps = 50
            return (1 until steps).any { k -> val x = ax + (bx - ax) * k / steps; val y = ay + (by - ay) * k / steps
                plymeld.geom.Polygons.group(inner).any { (o, hs) -> plymeld.geom.Polygons.contains(o, x, y) && hs.none { plymeld.geom.Polygons.contains(it, x, y) } } }
        }
        fun end(p: plymeld.core.ToolPath) = if (p.closed) longArrayOf(p.xy[0], p.xy[1]) else longArrayOf(p.xy[p.xy.size - 2], p.xy[p.xy.size - 1])
        /** The travels into a path left unretracted on [paths] that cross the core. */
        fun openTravels(paths: List<plymeld.core.ToolPath>) = (1 until paths.size).count { k ->
            val b = paths[k]; val a = end(paths[k - 1])
            (!b.retractBefore || b.hopOnly) && overCore(a[0], a[1], b.xy[0], b.xy[1])
        }
        val skipped = (20 until 80).filter { i -> lengthMm(sparse(core[i])) == 0.0 }
        (skipped.size > 30) shouldBe true
        val crossing = skipped.filter { i -> (1 until core[i].paths.size).any { k -> val a = end(core[i].paths[k - 1]); val b = core[i].paths[k]; overCore(a[0], a[1], b.xy[0], b.xy[1]) } }
        (crossing.size > 30) shouldBe true
        for (i in skipped) openTravels(core[i].paths) shouldBe 0
        // control: the in-island rule alone (the decision before this one) leaves those travels unretracted
        val old = crossing.sumOf { i ->
            val again = core[i].paths.map { it.withRetract(true) }.toMutableList()
            Planner.keepInIsland(again, rings[i])
            openTravels(again)
        }
        (old >= crossing.size) shouldBe true
        // a layer that lays the core keeps travels across it unretracted (over the sparse infill laid there)
        val laid = (20 until 80).filter { i -> lengthMm(sparse(core[i])) > 0 }
        (laid.sumOf { openTravels(core[it].paths) } > 0) shouldBe true
        // the string measure sees those travels: on the in-island rule's layers (the decision before this one), over the core
        // the layer skips, it reads open air; control: read without the layer's open region (the reading before it), nothing
        for (i in skipped) core[i].open.isNotEmpty() shouldBe true
        val before = crossing.map { i -> core[i].paths.map { it.withRetract(true) }.toMutableList().also { Planner.keepInIsland(it, rings[i]) } to core[i] }
        val seen = stringOpenMm(before, withOpen = true); val blind = stringOpenMm(before, withOpen = false)
        (seen - blind > 5.0 * crossing.size) shouldBe true
        blind shouldBe (0.0 plusOrMinus 1e-6)
        // and the planner's own layers, their travels over the core retracted, leave the measure nothing there
        stringOpenMm(crossing.map { core[it].paths to core[it] }, withOpen = true) shouldBe (blind plusOrMinus 1e-6)
    }
    "a travel between short open inner-wall runs of varying width, across the core a layer skips, retracts; control: the in-island rule alone leaves it unretracted" {
        // a 30 mm square island: its outer wall, then four open inner-wall runs along its sides, each wider at one end (a
        // band of walls of varying width laid as lines, not loops); the open region (the core the layer skips) a 24 mm
        // square in the middle. Between the runs the head crosses the middle
        val outline = listOf(Polygon(longArrayOf(0, 0, 30_000, 0, 30_000, 30_000, 0, 30_000)))
        val open = listOf(Polygon(longArrayOf(3_000, 3_000, 27_000, 3_000, 27_000, 27_000, 3_000, 27_000)))
        fun run(x0: Long, y0: Long, x1: Long, y1: Long, w0: Long, w1: Long) =
            plymeld.core.ToolPath(Feature.INNER_WALL, longArrayOf(x0, y0, x1, y1), false, (w0 + w1) / 2, 100, widths = longArrayOf(w0, w1))
        val paths = listOf(plymeld.core.ToolPath(Feature.OUTER_WALL, longArrayOf(200, 200, 29_800, 200, 29_800, 29_800, 200, 29_800), true, 440, 100),
            run(1_000, 5_000, 1_000, 12_000, 400, 560), run(29_000, 12_000, 29_000, 18_000, 450, 620), run(1_000, 18_000, 1_000, 25_000, 380, 500),
            // and one along the top, reached by a travel that keeps beside the core
            run(1_500, 28_000, 10_000, 28_000, 420, 540))
        val old = paths.toMutableList().also { Planner.keepInIsland(it, outline) }
        // control: the in-island rule clears the travels between the runs, the two across the middle among them
        old.drop(2).all { !it.retractBefore } shouldBe true
        val now = old.toMutableList().also { Planner.overPlastic(it, open) }
        // the two across the core retract; the one beside it stays unretracted
        now[4].retractBefore shouldBe false
        now[2].retractBefore shouldBe true
        now[3].retractBefore shouldBe true
        // the string measure: the old decision's travels read 2 x 24 mm over the core; control: without the region, nothing
        val layer = LayerPlanOut(0, 100, 100, old, open)
        stringOpenMm(listOf(old to layer), withOpen = true) shouldBe (48.0 plusOrMinus 0.01)
        stringOpenMm(listOf(old to layer), withOpen = false) shouldBe (0.0 plusOrMinus 1e-6)
        stringOpenMm(listOf(now to layer), withOpen = true) shouldBe (0.0 plusOrMinus 1e-6)
    }
    "the bundled value: as many layers as fit the tool's thickest layer (3 at 0.1 mm under 0.3 mm)" {
        settings(emptyList()).coreLayers shouldBe 3
        settings(listOf("hardware.tool.t1.layer.height.max" to "0.15 mm")).coreLayers shouldBe 1
    }
})
