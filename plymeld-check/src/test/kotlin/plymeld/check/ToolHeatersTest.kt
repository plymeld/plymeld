package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.core.ToolHeats
import plymeld.model.SliceSettings

/**
 * Each tool's heater for the writer (ToolHeats): a tool that sets no heat values of its own takes its machine model's
 * toolhead's (the bundled Creator 5's placeholders: 2 C/s after 5 s, cooling 1 C/s), each value on its own (a tool's own
 * heat.rate wins, the rest still the toolhead's); the hold and margin are the plate's (30 s, 10 % unset). Control: a
 * machine of a model whose toolhead has none (the bundled QIDI Q2) has no heater for its tool until the tool sets all three.
 */
class ToolHeatersTest : StringSpec({
    fun setup(model: String, vararg extra: Pair<String, Any>) = testSetup("hardware.machine.tm.model" to model, "hardware.machine.tm.build.x" to "256 mm",
        "hardware.machine.tm.build.y" to "256 mm", "hardware.machine.tm.build.z" to "256 mm", "hardware.machine.tm.gcode.start" to "G90",
        "hardware.machine.tm.firmware.exclude_object" to false, *extra)

    "a Creator 5's tool with no heat values of its own: its toolhead's placeholders; a tool's own value wins, value by value" {
        val s = setup("flashforge-c5")
        val h = ToolHeats.heaterOf(s, SliceSettings.of(s), 0)!!
        listOf(h.riseCps, h.lagS, h.coolCps) shouldBe listOf(2.0, 5.0, 1.0)
        h.source shouldContain "placeholders"
        val own = setup("flashforge-c5", "hardware.tool.t1.heat.rate" to "3 C/s")
        val o = ToolHeats.heaterOf(own, SliceSettings.of(own), 0)!!
        listOf(o.riseCps, o.lagS, o.coolCps) shouldBe listOf(3.0, 5.0, 1.0)
        val plan = ToolHeats.of(s, SliceSettings.of(s))
        plan.holdS shouldBe 30.0; plan.margin shouldBe 0.1
        val held = setup("flashforge-c5", "plan.mechanism.tool_change.heat.hold" to "45 s")
        ToolHeats.of(held, SliceSettings.of(held)).holdS shouldBe 45.0
    }
    "control: a model whose toolhead has no heat values: no heater, until the tool sets all three" {
        val q = setup("qidi-q2")
        ToolHeats.heaterOf(q, SliceSettings.of(q), 0) shouldBe null
        val part = setup("qidi-q2", "hardware.tool.t1.heat.rate" to "2.5 C/s", "hardware.tool.t1.heat.lag" to "4 s")
        ToolHeats.heaterOf(part, SliceSettings.of(part), 0) shouldBe null
        val all = setup("qidi-q2", "hardware.tool.t1.heat.rate" to "2.5 C/s", "hardware.tool.t1.heat.lag" to "4 s", "hardware.tool.t1.cool.rate" to "0.8 C/s")
        val h = ToolHeats.heaterOf(all, SliceSettings.of(all), 0)!!
        listOf(h.riseCps, h.lagS, h.coolCps) shouldBe listOf(2.5, 4.0, 0.8)
    }
})
