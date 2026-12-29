package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import plymeld.check.TechniqueRender.Coloring
import plymeld.check.TechniqueRender.Mark
import plymeld.check.TechniqueRender.Panel
import plymeld.check.TechniqueRender.View
import plymeld.check.TechniqueRender.Window
import plymeld.core.Feature
import plymeld.core.LayerPlanOut
import plymeld.core.Planner
import plymeld.core.Scarf
import plymeld.core.ToolPath
import plymeld.core.WaveRamp
import plymeld.gcode.KlipperWriter
import plymeld.geom.Booleans
import plymeld.geom.Polygon
import plymeld.geom.Polygons
import plymeld.model.Context
import plymeld.model.SliceSettings
import plymeld.program.LayerStart
import plymeld.program.PrintObject
import plymeld.program.PrintProgram
import plymeld.program.Step
import java.io.StringWriter

/**
 * A wave overhang's cover (WaveCover): the fill of the layer right over the beads runs straight across the fronts, each line
 * from what is supported out toward the free edge, at the cover's own speed and acceleration, and before the walls of its
 * island; the control (the same layers planned without a cover) lays the ordinary solid fill at the job's infill angle, after
 * the walls. Shelves whose fronts bend, or grow from two sides, start every line on something held; where the layer over the
 * waves is also the top, the top is the cover's; a model with no waves plans the same with and without covers. The sample
 * toolpath (docs/renders/technique_wave_overhang_cover.png) draws a shelf's cover beside the ordinary fill.
 */
class WaveCoverTest : StringSpec({
    val h = 200L
    fun settings(vararg v: Pair<String, Any>) = SliceSettings.of(testSetup("plan.mechanism.adhesion.prime.enabled" to false, "plan.faces.under.technique" to "wave_overhang",
        "hardware.machine.tm.firmware.arcs" to false, "hardware.filament.test-pla.cooling.slowdown.enabled" to false, *v), Context(0))
    val s = settings()
    /** A rectangle, mm from the model's corner, placed 100 mm in on the bed. */
    fun rect(x0: Double, y0: Double, x1: Double, y1: Double) = Polygon(listOf(x0, y0, x1, y0, x1, y1, x0, y1).map { Math.round((it + 100) * 1000) }.toLongArray())
    fun circle(x: Double, y: Double, r: Double) = Polygon(LongArray(240) { k -> val a = 2 * Math.PI * (k / 2) / 120; Math.round(((if (k % 2 == 0) x + r * Math.cos(a) else y + r * Math.sin(a)) + 100) * 1000) })
    /** [under] for 15 layers, then [under] and [over] together for [shelf] layers. */
    fun model(under: List<Polygon>, over: List<Polygon>, shelf: Int = 6): List<List<Polygon>> { val both = Booleans.unionPositive(under + over); return List(15 + shelf) { if (it < 15) under else both } }
    fun plan(m: List<List<Polygon>>, st: SliceSettings = s, cover: Boolean = true): List<LayerPlanOut> {
        val tops = LongArray(m.size) { (it + 1) * h }; val w = Planner.walls(st, m, tops)
        return Planner.paths(st, m, w, Planner.regions(st, w), tops, waveCover = cover)
    }
    /** The g-code of [layers], slowed over the waves as the slicer slows them. */
    fun gcode(layers: List<LayerPlanOut>, st: SliceSettings = s): String {
        val ramp = WaveRamp(layers); val steps = ArrayList<Step>()
        for (l in layers) { steps += LayerStart(l.index, l.topZUm, h); val out = ArrayList<Step>(); for (p in l.paths) out += Scarf.extrudes(p, l.topZUm, 0); ramp.lay(l.index, st, out); steps += out }
        return StringWriter().also { KlipperWriter(st, emptyMap(), "test").write(PrintProgram(steps, listOf(PrintObject("t", doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0), 0.5, 0.5))), it) }.toString()
    }
    /** A path's direction (degrees, 0 to 179), first point to last. */
    fun deg(p: ToolPath): Double { val n = p.xy.size; return (Math.toDegrees(Math.atan2((p.xy[n - 1] - p.xy[1]).toDouble(), (p.xy[n - 2] - p.xy[0]).toDouble())) + 360) % 180 }
    fun fill(l: LayerPlanOut) = l.paths.filter { it.feature == Feature.COVER || it.feature == Feature.SOLID }

    val wall = listOf(rect(0.0, 0.0, 20.0, 8.0))
    val shelf = model(wall, listOf(rect(2.0, 8.0, 18.0, 18.0)))      // 10 mm out along y, 16 mm wide
    val covered = plan(shelf); val ordinary = plan(shelf, cover = false)

    "over a shelf's waves the fill runs straight out from the wall, before the walls; the control's runs at the infill angle, after them" {
        covered[15].paths.filter { it.feature == Feature.WAVE }.shouldNotBeEmpty()
        val l = covered[16]
        val cover = l.paths.filter { it.feature == Feature.COVER }
        cover.size shouldBeGreaterThan 25
        for (p in cover) { p.xy.size shouldBe 4; p.xy[0] shouldBe p.xy[2]; withClue("from the wall's plastic") { (p.xy[1] < 108_000) shouldBe true }; (p.xy[3] > 116_500) shouldBe true }
        // side by side, each a spacing from the last
        cover.zipWithNext().map { (a, b) -> Math.abs(a.xy[0] - b.xy[0]) }.distinct().let { withClue(it) { (it.max() < 450) shouldBe true } }
        l.paths.indexOfLast { it.feature == Feature.COVER } shouldBe cover.size - 1
        // none of the solid fill lies over the waves
        l.paths.filter { it.feature == Feature.SOLID }.all { p -> (1 until p.xy.size step 2).all { p.xy[it] < 108_500 } } shouldBe true
        // the layer after it is as without a cover
        covered[17].paths.none { it.feature == Feature.COVER } shouldBe true
        // the control
        val o = ordinary[16]
        o.paths.none { it.feature == Feature.COVER } shouldBe true
        fill(o).maxBy { it.xy.size }.let { p -> val a = Math.toDegrees(Math.atan2((p.xy[3] - p.xy[1]).toDouble(), (p.xy[2] - p.xy[0]).toDouble())); withClue(a) { (Math.abs(((a + 360) % 90) - 45) < 1) shouldBe true } }
        (o.paths.indexOfFirst { it.feature == Feature.INNER_WALL } < o.paths.indexOfFirst { it.feature == Feature.SOLID }) shouldBe true
    }

    "a shelf out along x is covered along x" {
        val m = model(listOf(rect(0.0, 0.0, 8.0, 20.0)), listOf(rect(8.0, 2.0, 18.0, 18.0)))
        val c = plan(m)[16].paths.filter { it.feature == Feature.COVER }
        c.size shouldBeGreaterThan 25
        c.all { it.xy[1] == it.xy[3] && it.xy[2] > it.xy[0] + 8_000 } shouldBe true
    }

    "the cover is laid at its own speed and acceleration, a bridge print's and the visible lines' unless set; the control's fill, slowed the same, keeps its features' acceleration unless capped" {
        /** Speeds (mm/s) and accelerations of [feature]'s lines in [g]. */
        fun motion(g: String, feature: String): Set<Pair<Double, String>> {
            var f = ""; var a = ""; var on = false; val out = HashSet<Pair<Double, String>>()
            for (l in g.lines()) {
                if (l.startsWith(";TYPE:") || l.startsWith("; FEATURE:")) on = l.substringAfter(':').trim() == feature
                Regex("ACCEL=(\\S+)|^M204 S(\\S+)").find(l)?.let { a = it.groupValues[1] + it.groupValues[2] }
                Regex("^G1 .*F([0-9.]+)").find(l)?.let { f = it.groupValues[1] }
                if (on && l.startsWith("G1 ") && l.contains(Regex(" [XY]")) && l.contains(Regex(" E[0-9.]"))) out += f.toDouble() / 60 to a
            }
            return out
        }
        s.waveCoverSpeed shouldBe s.bridgePrintSpeed
        s.waveCoverAccel shouldBe s.visibleAccel
        motion(gcode(covered), "Wave overhang, cover") shouldBe setOf(4.0 to "3000")
        val own = settings("plan.technique.wave_overhang.cover.speed" to "9 mm/s", "plan.technique.wave_overhang.cover.acceleration" to "700 mm/s2")
        motion(gcode(plan(shelf, own), own), "Wave overhang, cover") shouldBe setOf(9.0 to "700")
        // the walls over the beads with it, and back to their own off them
        motion(gcode(plan(shelf, own), own), "Inner wall").let { ms -> withClue(ms) { (9.0 to "700" in ms) shouldBe true; ms.any { it.second == "10000" } shouldBe true } }
        withClue("the control has no cover") { motion(gcode(ordinary), "Wave overhang, cover").shouldBeEmpty() }
    }

    "where the fronts bend round a corner, or run all round a post, or grow from two sides, every line starts on what is supported or on the cover already laid" {
        val cases = linkedMapOf(
            "round a corner" to model(listOf(rect(0.0, 0.0, 10.0, 10.0)), listOf(rect(0.0, 0.0, 17.0, 17.0))),
            "round a post" to model(listOf(circle(10.0, 10.0, 5.0)), listOf(circle(10.0, 10.0, 11.0))),
            "from two sides" to model(listOf(rect(0.0, 0.0, 6.0, 20.0), rect(0.0, 0.0, 20.0, 6.0)), listOf(rect(0.0, 0.0, 16.0, 16.0))))
        for ((what, m) in cases) withClue(what) {
            val ls = plan(m)
            ls[15].paths.filter { it.feature == Feature.WAVE }.shouldNotBeEmpty()
            val cover = ls[16].paths.filter { it.feature == Feature.COVER }
            cover.size shouldBeGreaterThan 20
            val under = Polygons.group(m[14])
            /** How many of [lines] start neither on what is supported nor beside a line before them, as near as line ends come to a line. */
            fun loose(lines: List<LongArray>) = lines.withIndex().count { (k, l) ->
                val x = l[0]; val y = l[1]
                under.none { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } } && (0 until k).none { j -> val q = lines[j]
                    val dx = (q[2] - q[0]).toDouble(); val dy = (q[3] - q[1]).toDouble()
                    val t = (((x - q[0]) * dx + (y - q[1]) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
                    Math.hypot(q[0] + t * dx - x, q[1] + t * dy - y) < 700 }
            }
            println("cover $what: ${cover.size} lines, ${cover.map { Math.round(deg(it)) }.distinct().size} direction(s), ${loose(cover.map { it.xy })} starting on nothing")
            loose(cover.map { it.xy }) shouldBe 0
            // control: the same lines, each the other way round
            loose(cover.map { longArrayOf(it.xy[2], it.xy[3], it.xy[0], it.xy[1]) }) shouldBeGreaterThan 0
        }
    }

    "a band of solid round the whole layer that runs over the waves on one side keeps its loop on the others" {
        // a shelf 5 mm out along one whole side of a block; from layer 18 on the block steps in by 0.5 mm all round, so the
        // layers under the step have a band of solid along the walls, about a line wide, round sparse infill
        val under = listOf(rect(0.0, 0.0, 30.0, 25.0)); val out = listOf(rect(0.0, 0.0, 30.0, 30.0)); val stepped = listOf(rect(0.5, 0.5, 29.5, 29.5))
        val m = List(26) { if (it < 15) under else if (it < 18) out else stepped }
        /** The solid's length (mm) away from the waves' side. */
        fun solid(l: LayerPlanOut) = l.paths.filter { it.feature == Feature.SOLID }.sumOf { p -> val n = p.xy.size / 2
            (0 until (if (p.closed) n else n - 1)).sumOf { k -> val j = (k + 1) % n
                if (maxOf(p.xy[2 * k + 1], p.xy[2 * j + 1]) > 124_000 && minOf(p.xy[2 * k + 1], p.xy[2 * j + 1]) > 124_000) 0.0
                else Math.hypot((p.xy[2 * j] - p.xy[2 * k]).toDouble(), (minOf(p.xy[2 * j + 1], 124_000) - minOf(p.xy[2 * k + 1], 124_000)).toDouble()) / 1000 } }
        val with = plan(m)[16]; val without = plan(m, cover = false)[16]
        with.paths.filter { it.feature == Feature.COVER }.shouldNotBeEmpty()
        println("the band away from the waves: ${solid(with)} mm of solid, ${solid(without)} without the cover")
        solid(without) shouldBe (70.0 plusOrMinus 10.0)
        solid(with) shouldBe (solid(without) plusOrMinus 3.0)
    }

    "a shelf two layers thick has its top over the waves laid by the cover, once; ironing still runs over it" {
        val thin = model(wall, listOf(rect(2.0, 8.0, 18.0, 18.0)), shelf = 2)
        val l = plan(thin)[16]
        l.paths.filter { it.feature == Feature.COVER }.size shouldBeGreaterThan 25
        fun overWaves(p: ToolPath) = (1 until p.xy.size step 2).any { p.xy[it] > 110_000 }
        l.paths.none { it.feature == Feature.TOP && overWaves(it) } shouldBe true
        // the control: the top there
        plan(thin, cover = false)[16].paths.any { it.feature == Feature.TOP && overWaves(it) } shouldBe true
        val ironed = settings("plan.faces.flat_top.technique" to "ironing")
        plan(thin, ironed)[16].paths.any { it.feature == Feature.IRONING && overWaves(it) } shouldBe true
    }

    "fitted to arcs, the lines over the waves keep their speeds and accelerations; control: laid at their features' own, they do not" {
        /** The filament (mm) laid by layer, feature, speed (mm/s), and acceleration in [g], and how many arcs lay it. */
        fun plastic(g: String): Pair<Map<String, Double>, Int> {
            var z = ""; var feature = ""; var f = ""; var a = ""; var arcs = 0; val out = java.util.TreeMap<String, Double>()
            for (l in g.lines()) {
                Regex("^(?:;Z:|; Z_HEIGHT: ?)(.*)").find(l)?.let { z = it.groupValues[1].trim() }
                Regex("^(?:;TYPE:|; FEATURE: ?)(.*)").find(l)?.let { feature = it.groupValues[1].trim() }
                Regex("ACCEL=(\\S+)|^M204 S(\\S+)").find(l)?.let { a = it.groupValues[1] + it.groupValues[2] }
                val c = l.substringBefore(';'); if (!Regex("^G[123] ").containsMatchIn(c)) continue
                Regex(" F([0-9.]+)").find(c)?.let { f = it.groupValues[1] }
                val e = Regex(" E([0-9.]+)").find(c)?.groupValues?.get(1)?.toDouble() ?: continue
                if (!Regex(" [XY]").containsMatchIn(c)) continue
                if (!c.startsWith("G1 ")) arcs++
                // the layers over the beads whose lines have a speed of their own there
                if (z in setOf("3.4", "3.6", "3.8")) out.merge("$z $feature ${f.toDouble() / 60} $a", e, Double::plus)
            }
            return out to arcs
        }
        /** The filament of [p] laid at the cover's and the ramp's speeds over the waves. */
        fun slow(p: Map<String, Double>) = p.filterKeys { k -> k.startsWith("3.4") && " 4.0 " in k || k.startsWith("3.6") && " 6.0 " in k || k.startsWith("3.8") && " 8.0 " in k }
        // a round shelf on a post: every loop an arc
        val m = model(listOf(circle(10.0, 10.0, 5.0)), listOf(circle(10.0, 10.0, 11.0)))
        val arcs = settings("hardware.machine.tm.firmware.arcs" to true)
        val (lines, none) = plastic(gcode(plan(m))); val (fitted, some) = plastic(gcode(plan(m, arcs), arcs))
        none shouldBe 0; some shouldBeGreaterThan 20
        val want = slow(lines); val have = slow(fitted)
        println("over the waves: ${want.map { (k, v) -> "$k %.2f".format(java.util.Locale.ROOT, v) }}")
        // each feature the layer lays over the beads, its fill too
        listOf("3.4 Wave overhang, cover", "3.4 Inner wall", "3.4 Outer wall", "3.6 Inner wall", "3.6 Internal solid infill").forEach { f -> withClue(f) { want.keys.any { it.startsWith(f) } shouldBe true } }
        have.keys shouldBe want.keys
        for ((k, v) in want) withClue("$k: ${have[k]}, not $v") { (Math.abs(have.getValue(k) - v) < 0.02 * v + 0.01) shouldBe true }
        // control: the layers written without the slow speeds
        val steps = ArrayList<Step>(); for (l in plan(m, arcs)) { steps += LayerStart(l.index, l.topZUm, h); for (p in l.paths) steps += Scarf.extrudes(p, l.topZUm, 0) }
        val usual = StringWriter().also { KlipperWriter(arcs, emptyMap(), "test").write(PrintProgram(steps, listOf(PrintObject("t", doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0), 0.5, 0.5))), it) }.toString()
        slow(plastic(usual).first).keys shouldNotBe want.keys
    }

    "a wave bead over an earlier layer's beads keeps the waves' own speed; a line slower than the layers over the waves is not sped up" {
        // each shelf layer 1 mm further out than the last: beads over air on every one, some over the beads below
        val steps = List(20) { i -> if (i < 15) wall else Booleans.unionPositive(wall + rect(2.0, 8.0, 18.0, 10.0 + (i - 15))) }
        val g = gcode(plan(steps))
        val speeds = TechniqueRender.read(g).moves.filter { it.feature == "Wave overhang" }.let { ms -> ms.map { it.layer }.distinct().size to ms.map { Math.round(it.speed * 10) / 10.0 }.toSet() }
        speeds.first shouldBeGreaterThan 3
        speeds.second shouldBe setOf(2.0)
        val slowIron = settings("plan.faces.flat_top.technique" to "ironing", "plan.technique.ironing.speed" to "5 mm/s")
        val thick = model(wall, listOf(rect(2.0, 8.0, 18.0, 18.0)), shelf = 3)
        TechniqueRender.read(gcode(plan(thick, slowIron), slowIron)).moves.filter { it.feature == "Ironing" }.map { Math.round(it.speed * 10) / 10.0 }.toSet() shouldBe setOf(5.0)
    }

    "a model with no waves is laid the same with and without covers, whatever their settings; the control, the shelf, is not" {
        val asLaid = settings("plan.faces.under.technique" to "as_laid")
        val fast = settings("plan.faces.under.technique" to "as_laid", "plan.technique.wave_overhang.cover.speed" to "9 mm/s", "plan.technique.wave_overhang.cover.acceleration" to "700 mm/s2")
        fun commands(g: String) = g.lines().filter { !it.startsWith(";") }
        val plain = commands(gcode(plan(shelf, asLaid), asLaid))
        commands(gcode(plan(shelf, asLaid, cover = false), asLaid)) shouldBe plain
        commands(gcode(plan(shelf, fast), fast)) shouldBe plain
        val block = List(20) { wall }
        commands(gcode(plan(block, cover = false))) shouldBe commands(gcode(plan(block)))
        commands(gcode(ordinary)) shouldNotBe commands(gcode(covered))
    }

    "sample toolpath: the layer over a shelf's waves, its cover beside the ordinary solid fill" {
        fun panel(ls: List<LayerPlanOut>, highlight: String, vararg words: String): Panel {
            val p = TechniqueRender.read(gcode(ls)); val z = p.nearestLayer(17 * 0.2)
            val ps = p.layer(z).filter { it.feature == highlight }
            val starts = ps.filterIndexed { k, m -> k == 0 || ps[k - 1].index != m.index - 1 }
            return Panel(words.toList() + "colored in the order laid; a ring where each path starts", p, { it.layer == z }, Coloring.ORDER,
                marks = starts.map { Mark(it.x0, it.y0, it.z0) }, highlight = { it.feature == highlight })
        }
        TechniqueRender.render("The layer right over a wave overhang: a shelf 10 mm out from a wall (at the bottom)", View.TOP, listOf(
            panel(covered, "Wave overhang, cover", "the waves' cover, laid first", "across the fronts, each line from the wall out"),
            panel(ordinary, "Internal solid infill", "the ordinary solid fill, for comparison", "at the job's infill angle, after the walls"),
        ), reviewRender("technique_wave_overhang_cover.png"), window = Window(99.0..121.0, 105.0..119.0))
    }
})
