package plymeld.gcode

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.machine.NozzleHeat

/**
 * A parked tool's target (ToolHeat.park) follows the park's length: a park too short to cool keeps the tool at its printing
 * temperature, a long one sets the floor, one between lands between. Each is judged by the test's own search over every
 * whole drop: the deepest drop whose cooling, heat and hold (with the margin) fit in the park, never past the floor.
 */
class ToolHeatTest : StringSpec({
    // the test's own heater and plan: 2 C/s after 5 s, cooling 1 C/s; a 30 s hold, a 10 % margin; 220 C printing, 120 C floor
    val h = NozzleHeat(2.0, 5.0, 1.0)
    val plan = ToolHeat(mapOf(0 to h), 30.0, 0.1)
    /** The deepest whole drop that fits a park of [parkS], by trying each: cool, then heat and hold with the margin. */
    fun deepest(parkS: Double): Int = (100 downTo 1).firstOrNull { d -> d / 1.0 + (30.0 + 5.0 + d / 2.0) * 1.1 <= parkS } ?: 0

    "a short park keeps printing temperature (no drop), a long one goes to the floor, a medium one between" {
        for (p in listOf(10.0, 38.0, 60.0, 100.0, 150.0, 193.0, 194.0, 1000.0)) {
            val got = plan.park(h, 220, 120, p).targetC
            println("  park ${p} s: ${got ?: "kept at 220"} C (the search: ${220 - deepest(p)} C)")
            (got?.let { 220 - it } ?: 0) shouldBe deepest(p)
        }
        plan.park(h, 220, 120, 30.0).targetC shouldBe null                       // short: kept
        plan.park(h, 220, 120, 1000.0).targetC shouldBe 120                      // long: the floor
        val mid = plan.park(h, 220, 120, 100.0).targetC!!
        (mid in 121..219) shouldBe true                                          // medium: between
    }

    "the reheat's lead is the hold and the heat with the margin; control: no margin, a shorter lead" {
        val p = plan.park(h, 220, 120, 1000.0)
        p.leadS shouldBe (30.0 + 5.0 + 100 / 2.0) * 1.1
        p.heatS shouldBe 55.0
        (ToolHeat(mapOf(0 to h), 30.0, 0.0).leadS(h, 100.0) < p.leadS) shouldBe true
    }

    "a tool with no room below its printing temperature (floor at or above it) keeps it" {
        plan.park(h, 220, 220, 1000.0).targetC shouldBe null
        plan.park(h, 220, 230, 1000.0).targetC shouldBe null
    }
})
