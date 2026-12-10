package plymeld.gcode

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.machine.NozzleHeat

/**
 * A parked tool's target (ToolHeat.park). With the nozzle's cooling not known: a park too short for any drop keeps the tool
 * at its printing temperature, a long one sets the floor, one between lands between, each judged by the test's own search
 * over every whole drop (the deepest whose heat and hold, with the margin, fit in the park). With its cooling known: the
 * target that leaves the nozzle coolest when its reheat starts, judged by the test's own search over every target with
 * the nozzle stepped through Newton's cooling. And a wrong cooling estimate, faster or slower, never makes a pickup late:
 * a simulated nozzle, cooling at another rate and held at its target by its heater, is at temperature a hold before
 * every pickup; control: the same nozzle with no heater holding it is late.
 */
class ToolHeatTest : StringSpec({
    // the test's own heater and plan: 2 C/s after 5 s; a 30 s hold, a 10 % margin; 220 C printing, 120 C floor; with
    // cooling, 0.5 % of the difference a second toward a 23 C room
    val h = NozzleHeat(2.0, 5.0)
    val plan = ToolHeat(mapOf(0 to h), 30.0, 0.1)
    val loss = 0.005; val room = 23.0
    val hc = NozzleHeat(2.0, 5.0, loss)
    val cooling = ToolHeat(mapOf(0 to hc), 30.0, 0.1, room)
    /** The deepest whole drop that fits a park of [parkS], by trying each: the heat and the hold with the margin. */
    fun deepest(parkS: Double): Int = (100 downTo 1).firstOrNull { d -> (30.0 + 5.0 + d / 2.0) * 1.1 <= parkS } ?: 0
    fun lead(target: Int) = (30.0 + 5.0 + (220 - target) / 2.0) * 1.1

    /** A nozzle left at [fromC] for [s] seconds, cooling by [k] a second toward the room, held at [holdC] or above (null: not held), in 0.01 s steps. */
    fun stepped(fromC: Double, s: Double, k: Double, holdC: Double?): Double {
        var c = fromC; var t = 0.0; val dt = 0.01
        while (t + 1e-9 < s) { val step = minOf(dt, s - t); c -= k * (c - room) * step; if (holdC != null && c < holdC) c = holdC; t += step }
        return c
    }
    /** The test's search: every whole target from the floor up whose lead fits, the nozzle stepped to its reheat start; the coolest (the higher target of two alike), or null for none below 219 C. */
    fun coolest(parkS: Double): Pair<Int, Double>? = (120..219).filter { lead(it) <= parkS }
        .map { it to stepped(220.0, parkS - lead(it), loss, it.toDouble()) }
        .minWithOrNull(compareBy<Pair<Int, Double>> { it.second }.thenByDescending { it.first })
        ?.takeIf { it.second <= 219.0 }

    "no cooling known: a short park keeps printing temperature (no drop), a long one goes to the floor, a medium one between" {
        for (p in listOf(10.0, 38.0, 39.0, 45.0, 60.0, 80.0, 93.0, 94.0, 1000.0)) {
            val got = plan.park(h, 220, 120, p).targetC
            println("  park ${p} s: ${got ?: "kept at 220"} C (the search: ${220 - deepest(p)} C)")
            (got?.let { 220 - it } ?: 0) shouldBe deepest(p)
        }
        plan.park(h, 220, 120, 30.0).targetC shouldBe null                       // short: kept
        plan.park(h, 220, 120, 1000.0).targetC shouldBe 120                      // long: the floor
        val mid = plan.park(h, 220, 120, 60.0).targetC!!
        (mid in 121..219) shouldBe true                                          // medium: between
    }

    "cooling known: the target that leaves the nozzle coolest at its reheat, as the stepped search finds; a medium park drops part of the way" {
        for (p in listOf(10.0, 38.0, 39.0, 40.0, 45.0, 50.0, 60.0, 70.0, 80.0, 93.0, 120.0, 200.0, 1000.0)) {
            val got = cooling.park(hc, 220, 120, p)
            val want = coolest(p)
            val gotStart = got.targetC?.let { stepped(220.0, p - lead(it), loss, it.toDouble()) }
            println("  park ${p} s: ${got.targetC?.let { "set $it C, reheat ${"%.1f".format(got.leadS)} s before the pickup, the nozzle then ${"%.1f".format(gotStart)} C (estimate ${"%.1f".format(got.startC)} C)" } ?: "kept at 220"}" +
                " (the search: ${want?.let { "${it.first} C, ${"%.1f".format(it.second)} C" } ?: "kept"}; with no cooling known: ${220 - deepest(p)} C)")
            (got.targetC == null) shouldBe (want == null)
            if (want != null) {
                // the same coolest start as the search's, to the stepping's error
                (Math.abs(gotStart!! - want.second) < 0.05) shouldBe true
                (Math.abs(got.startC!! - gotStart) < 0.05) shouldBe true
            }
        }
        cooling.park(hc, 220, 120, 1000.0).targetC shouldBe 120                   // long: still the floor
        // medium: part of the way, the nozzle cooler at its reheat than the no-cooling target leaves it
        for (p in listOf(45.0, 50.0, 60.0, 70.0, 80.0)) {
            val t = cooling.park(hc, 220, 120, p).targetC!!
            (t in 121..219) shouldBe true
            val deep = 220 - deepest(p)
            (stepped(220.0, p - lead(t), loss, t.toDouble()) < stepped(220.0, p - lead(deep), loss, deep.toDouble())) shouldBe true
        }
        // control: a nozzle that cools ten times as fast is set lower for the same park
        val fast = NozzleHeat(2.0, 5.0, loss * 10)
        (ToolHeat(mapOf(0 to fast), 30.0, 0.1, room).park(fast, 220, 120, 60.0).targetC!! < cooling.park(hc, 220, 120, 60.0).targetC!!) shouldBe true
    }

    "a wrong cooling estimate, faster or slower, never makes a pickup late; control: a nozzle not held at its target is" {
        /** When the nozzle, cooling at [trueK] (held at the target unless [held] is false), reaches printing temperature: its reheat at the lead before the pickup, heated by the heater. */
        fun atTemperature(p: Double, plan: ToolHeat, heater: NozzleHeat, trueK: Double, held: Boolean): Double? {
            val park = plan.park(heater, 220, 120, p)
            val target = park.targetC ?: return null
            val reheatAt = p - park.leadS
            val c = stepped(220.0, reheatAt, trueK, if (held) target.toDouble() else null)
            return reheatAt + heater.heatS(220.0 - c)
        }
        var judged = 0
        for (planned in listOf(loss / 10, loss, loss * 10)) {
            val heater = NozzleHeat(2.0, 5.0, planned)
            val p0 = ToolHeat(mapOf(0 to heater), 30.0, 0.1, room)
            for (trueK in listOf(0.0, loss / 10, loss, loss * 10, loss * 100)) for (p in listOf(40.0, 45.0, 55.0, 60.0, 70.0, 80.0, 100.0, 150.0, 300.0)) {
                val at = atTemperature(p, p0, heater, trueK, held = true) ?: continue
                judged++
                // at temperature the hold (30 s) before the pickup, or sooner
                (at <= p - 30.0 + 1e-6) shouldBe true
            }
        }
        (judged > 50) shouldBe true
        // control: held nowhere, a nozzle cooling faster than its target lets falls below it and is late
        val late = listOf(60.0, 80.0, 150.0, 300.0).count { p -> atTemperature(p, cooling, hc, loss * 100, held = false)!! > p - 30.0 }
        (late > 0) shouldBe true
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
        cooling.park(hc, 220, 220, 1000.0).targetC shouldBe null
    }
})
