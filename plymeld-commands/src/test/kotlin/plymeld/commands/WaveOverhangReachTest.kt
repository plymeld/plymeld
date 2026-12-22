package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import plymeld.check.TechniqueRender
import plymeld.check.TechniqueRender.Coloring
import plymeld.check.TechniqueRender.Panel
import plymeld.check.TechniqueRender.View
import plymeld.check.TechniqueRender.Window
import plymeld.check.reviewRender
import plymeld.commands.TechniqueSamples.box
import plymeld.commands.TechniqueSamples.prism
import plymeld.commands.TechniqueSamples.slice
import plymeld.commands.TechniqueSamples.stl
import plymeld.commands.TechniqueSamples.tri
import java.nio.file.Files
import java.util.Locale

/**
 * Wave overhangs weighed against support, per overhang region (PoseDecision, WaveReach), end to end through `plymeld slice`
 * on the sample machine and locks (TechniqueSamples: the model as given, flat layers of 0.2 mm; the switch unset, the
 * layers left to the search, which with the pose and the layers locked decides nothing), with wave overhangs on
 * (the bundled plan.faces.under.technique) and the bundled reach (12 mm) unless a case sets its own:
 *
 * - a shelf 6 mm deep and 2 mm thick off the top of a 10 mm post, anchored on one side: within the waves' reach, so with
 *   the support switch on it is laid with waves and no support (support only where nothing else lays the face); unset, the
 *   search lays it with waves too (no support spot); off, waves, and no warning that nothing holds it up;
 * - the controls: the same shelf with the reach set to 3 mm, under its depth: support under it and no wave bead, switch
 *   on or unset (support then a requirement: a cantilever nothing else lays); off, waves still grown and the warning said;
 * - a ramp whose underside rises 20 deg from level: at 0.2 mm layers each layer steps out 0.55 mm over air, under the
 *   waves' narrowest area (neck.min, 0.7 mm for a 0.4 mm bore), so with the switch on it is supported, not given to waves
 *   the planner could not grow.
 *
 * Each region's wave and support plastic read from the g-code: "Wave overhang" moves, "Support" and "Support interface"
 * moves. The sample toolpath (docs/renders/technique_wave_overhang_over_support.png) draws the shelf, switch on, past the
 * waves' reach (supported) beside within it (waved).
 */
class WaveOverhangReachTest : StringSpec({
    val d = TechniqueSamples.dir()
    // the samples' locks but the layers: with the pose and the layers locked the search decides nothing, support either, so
    // the switch unset is read with the layers free
    Files.writeString(d.resolve("searched.toml"), TechniqueSamples.PLAN.lines().filter { !it.trim().startsWith("technique.flat.") }.joinToString("\n"))
    Files.writeString(d.resolve("shelf.stl"), stl(box(0.0, 0.0, 0.0, 10.0, 10.0, 12.0) + box(10.0, 0.0, 10.0, 16.0, 10.0, 12.0)))
    // the ramp: an x z outline extruded along y, its underside rising 20 deg from x 5 to x 20 (prism with y and z swapped, turned outward again)
    val t20 = Math.tan(Math.toRadians(20.0))
    val ramp = prism(listOf(0.0 to 0.0, 5.0 to 0.0, 20.0 to 15 * t20, 20.0 to 8.0, 0.0 to 8.0), 0.0, 10.0)
        .map { t -> tri(doubleArrayOf(t[0], t[2], t[1]), doubleArrayOf(t[6], t[8], t[7]), doubleArrayOf(t[3], t[5], t[4])) }
    Files.writeString(d.resolve("ramp.stl"), stl(ramp))
    fun switch(v: String?) = if (v == null) "" else "[plan.support]\nenabled = \"$v\"\n"
    fun reach(mm: Double?) = if (mm == null) "" else "[plan.technique.wave_overhang]\nreach = \"${"%.1f".format(Locale.ROOT, mm)} mm\"\n"
    fun support(p: TechniqueRender.Toolpath) = p.length("Support") + p.length("Support interface")
    fun waves(p: TechniqueRender.Toolpath) = p.length("Wave overhang")
    /** The slice's own words (its warnings), with the plan [plan] (the samples' locks, or [searched] ones). */
    fun said(model: String, toml: String, out: String, plan: String = "plan.toml"): String {
        Files.writeString(d.resolve("$out.toml"), toml)
        val lines = ArrayList<String>()
        val status = Commands.invoke(listOf("slice", "-cf", d.resolve("hw.toml").toString(), "-cf", d.resolve(plan).toString(),
            "-cf", d.resolve("$out.toml").toString(), "-m", d.resolve(model).toString(), "-o", d.resolve(out).toString()), lines::add)
        withClue(lines.joinToString("\n")) { status shouldBe 0 }
        return lines.joinToString("\n")
    }

    "the switch on: a shelf within the waves' reach gets waves and no support; past it (the control), support and no waves" {
        val waved = slice(d, listOf("shelf.stl"), switch("true"), "on.gcode")
        withClue("waves under the shelf") { waves(waved) shouldBeGreaterThan 50.0 }
        withClue("no support under the shelf") { support(waved) shouldBe 0.0 }
        val past = slice(d, listOf("shelf.stl"), switch("true") + reach(3.0), "on_past.gcode")
        withClue("support under the shelf past the reach") { support(past) shouldBeGreaterThan 50.0 }
        withClue("no waves where support is laid") { waves(past) shouldBe 0.0 }
    }

    "the switch unset: the search lays the shelf with waves; past their reach (the control) support is required" {
        said("shelf.stl", "", "unset.gcode", "searched.toml")
        val waved = TechniqueRender.read(Files.readString(d.resolve("unset.gcode")))
        withClue("waves under the shelf") { waves(waved) shouldBeGreaterThan 50.0 }
        withClue("no support spot") { support(waved) shouldBe 0.0 }
        said("shelf.stl", reach(3.0), "unset_past.gcode", "searched.toml")
        val past = TechniqueRender.read(Files.readString(d.resolve("unset_past.gcode")))
        withClue("support under the shelf past the reach") { support(past) shouldBeGreaterThan 50.0 }
        withClue("no waves where support is laid") { waves(past) shouldBe 0.0 }
    }

    "the switch off: waves and no support either way; the warning only past the waves' reach" {
        val within = said("shelf.stl", switch("false"), "off.gcode")
        within shouldNotContain "has nothing under it"
        val past = said("shelf.stl", switch("false") + reach(3.0), "off_past.gcode")
        past shouldContain "has nothing under it"
        past shouldContain "plan.technique.wave_overhang.reach"
        for (out in listOf("off.gcode", "off_past.gcode")) {
            val p = TechniqueRender.read(Files.readString(d.resolve(out)))
            withClue("$out: waves") { waves(p) shouldBeGreaterThan 50.0 }
            withClue("$out: no support") { support(p) shouldBe 0.0 }
        }
    }

    "the switch on: a 20 deg ramp at 0.2 mm layers steps out under the waves' narrowest area a layer, so it is supported" {
        val p = slice(d, listOf("ramp.stl"), switch("true"), "ramp_on.gcode")
        withClue("support under the ramp") { support(p) shouldBeGreaterThan 50.0 }
        withClue("no waves") { waves(p) shouldBe 0.0 }
    }

    "sample toolpath: the shelf, the switch on, supported past the waves' reach beside laid with waves within it" {
        val past = TechniqueRender.read(Files.readString(d.resolve("on_past.gcode")))
        val waved = TechniqueRender.read(Files.readString(d.resolve("on.gcode")))
        // the shelf's middle across y, from each slice's own post: its outer wall a layer below the shelf
        fun midY(p: TechniqueRender.Toolpath): Double { val w = p.layer(p.nearestLayer(5.0)).filter { it.feature == "Outer wall" }
            return (w.minOf { it.y0 } + w.maxOf { it.y0 }) / 2 }
        fun postX(p: TechniqueRender.Toolpath): Double = p.layer(p.nearestLayer(5.0)).filter { it.feature == "Outer wall" }.minOf { it.x0 }
        val x0 = postX(waved)
        val win = Window(x0 + 4.0..x0 + 18.0, 0.0..13.0)
        TechniqueRender.render("Wave overhangs or support, the support switch on: a 6 mm shelf off a 10 mm post, cut through its middle", View.SIDE, listOf(
            Panel(listOf("past the waves' reach", "plan.support.enabled = true, plan.technique.wave_overhang.reach = 3 mm",
                "support under the shelf (%.0f mm of support lines), no wave bead".format(Locale.ROOT, support(past))),
                past, { true }, Coloring.FEATURE, slab = midY(past) - 0.3..midY(past) + 0.3),
            Panel(listOf("within the waves' reach (bundled 12 mm)", "plan.support.enabled = true",
                "wave beads (%.0f mm) grown from the post's edge, no support".format(Locale.ROOT, waves(waved))),
                waved, { true }, Coloring.FEATURE, slab = midY(waved) - 0.3..midY(waved) + 0.3),
        ), reviewRender("technique_wave_overhang_over_support.png"), window = win)
    }
})
