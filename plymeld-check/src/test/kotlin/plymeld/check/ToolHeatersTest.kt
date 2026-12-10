package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.core.ToolHeats

/**
 * Each tool's heater for the writer (ToolHeats): a tool that sets no heat values of its own takes its machine model's
 * toolhead's (the bundled Creator 5's placeholders: 2 C/s after 5 s, losing 0.5 %/s), each value on its own (a tool's own
 * heat.rate wins, the lag still the toolhead's); the hold and margin are the plate's (30 s, 10 % unset), the room the
 * machine's (23 C unset). Control: a machine of a model whose
 * toolhead has none (the bundled QIDI Q2) has no heater for its tool until the tool sets both.
 */
class ToolHeatersTest : StringSpec({
    fun setup(model: String, vararg extra: Pair<String, Any>) = testSetup("hardware.machine.tm.model" to model, "hardware.machine.tm.build.x" to "256 mm",
        "hardware.machine.tm.build.y" to "256 mm", "hardware.machine.tm.build.z" to "256 mm", "hardware.machine.tm.gcode.start" to "G90",
        "hardware.machine.tm.firmware.exclude_object" to false, *extra)

    "a Creator 5's tool with no heat values of its own: its toolhead's placeholders; a tool's own value wins, value by value" {
        val s = setup("flashforge-c5")
        val h = ToolHeats.heaterOf(s, 0)!!
        listOf(h.riseCps, h.lagS, h.lossPerS) shouldBe listOf(2.0, 5.0, 0.005)
        h.source shouldContain "via the machine's model flashforge-c5, toolhead 0"
        h.source shouldContain "heat.loss: "
        val own = setup("flashforge-c5", "hardware.tool.t1.heat.rate" to "3 C/s", "hardware.tool.t1.heat.loss" to "1 %/s")
        val o = ToolHeats.heaterOf(own, 0)!!
        listOf(o.riseCps, o.lagS, o.lossPerS) shouldBe listOf(3.0, 5.0, 0.01)
        val plan = ToolHeats.of(s)
        plan.holdS shouldBe 30.0; plan.margin shouldBe 0.1
        plan.ambientC shouldBe 23.0                                             // the room, unset: plymeld's default
        val held = setup("flashforge-c5", "plan.mechanism.tool_change.heat.hold" to "45 s", "hardware.machine.tm.room.temperature" to "30 C")
        ToolHeats.of(held).holdS shouldBe 45.0
        ToolHeats.of(held).ambientC shouldBe 30.0                               // the machine's room
    }
    "a tool with no heat.loss anywhere has no cooling estimate, and the room is not read" {
        val s = setup("qidi-q2", "hardware.tool.t1.heat.rate" to "2.5 C/s", "hardware.tool.t1.heat.lag" to "4 s")
        ToolHeats.heaterOf(s, 0)!!.lossPerS shouldBe null
        ToolHeats.of(s).ambientC shouldBe null
    }
    "control: a model whose toolhead has no heat values: no heater, until the tool sets both" {
        val q = setup("qidi-q2")
        ToolHeats.heaterOf(q, 0) shouldBe null
        val part = setup("qidi-q2", "hardware.tool.t1.heat.rate" to "2.5 C/s")
        ToolHeats.heaterOf(part, 0) shouldBe null
        val both = setup("qidi-q2", "hardware.tool.t1.heat.rate" to "2.5 C/s", "hardware.tool.t1.heat.lag" to "4 s")
        val h = ToolHeats.heaterOf(both, 0)!!
        listOf(h.riseCps, h.lagS) shouldBe listOf(2.5, 4.0)
    }
})
