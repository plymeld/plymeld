package plymeld.gcode

import plymeld.machine.NozzleHeat
import java.util.Locale

/**
 * A parked tool's temperature on a machine with several nozzles, and when it is heated again (KlipperWriter, at each tool
 * change). A tool put down is set as low as it can heat back from before it is picked up again, and is at its printing
 * temperature at least [holdS] seconds before that pickup, by the print's own time estimate between the two changes:
 *
 *  - the heater ([NozzleHeat]): a reheat by R degrees takes `lag + R / rise`;
 *  - the reheat's lead, the print time from its M104 to the pickup: `(hold + heat time) x (1 + margin)`, [margin] standing for
 *    the estimate running short;
 *  - a park of P seconds of print is set to the lowest temperature, whole degrees and never below the tool's floor (its
 *    filament's idle temperature), whose lead fits the park, `lead(R) <= P`: a long park sets the floor, a shorter one less,
 *    and one too short for any drop keeps the tool at its printing temperature (no M104 when it is put down);
 *  - the reheat's M104 is written where the print time left before the pickup first reaches the lead; the pickup's own M109
 *    stays, a safety wait the reheat leaves nothing to.
 *
 * How the nozzle cools is not planned: its heater holds the target it was set to, so when the reheat starts the nozzle is
 * wherever its cooling got it, never below the target, and a reheat from there is no longer than from the target. A nozzle
 * that cooled slowly is hotter and arrives early; one that cooled fast waits at the target. A park whose lead fills it
 * starts its reheat about when the tool is put down, so the tool hardly cools: no gain, and no wait. A tool's first pickup
 * has no park before it: its temperature then is not known (the start template's, the printer's own), and it is heated as
 * from its floor; its M109 waits for what that leaves.
 *
 * [heaters]: each tool's (0-based) heater where known; a tool not listed parks at its floor and its pickup waits for it, as
 * with no reheat at all.
 */
class ToolHeat(val heaters: Map<Int, NozzleHeat>, val holdS: Double, val margin: Double) {
    init {
        require(holdS.isFinite() && holdS >= 0) { "the hold before a pickup is a number of seconds, 0 or more (got $holdS)" }
        require(margin.isFinite() && margin >= 0) { "the reheat's margin is a share, 0 or more (got $margin)" }
    }

    /**
     * One park: the temperature the tool is set to when put down ([targetC]; null = kept as it is, the park too short to
     * cool), the reheat's lead before the pickup (print seconds, the margin included) and the heater's time for the rise.
     */
    class Park(val targetC: Int?, val leadS: Double, val heatS: Double)

    /** The print time before its pickup a tool heated by [h] starts its reheat by [riseC] degrees: the hold and the heat, with the margin. */
    fun leadS(h: NozzleHeat, riseC: Double): Double = (holdS + h.heatS(riseC)) * (1 + margin)

    /**
     * A tool heated by [h], put down for [parkS] seconds of print (the estimate between its park and its next pickup), picked
     * up to print at [printC], never set below [floorC].
     */
    fun park(h: NozzleHeat, printC: Int, floorC: Int, parkS: Double): Park {
        val most = printC - floorC
        if (most < 1 || !parkS.isFinite()) return Park(null, 0.0, 0.0)
        // (hold + lag + R / rise)(1 + m) <= P, for R > 0
        val k = 1 + margin
        val room = (parkS / k - holdS - h.lagS) * h.riseCps
        val drop = Math.min(most.toDouble(), Math.floor(room)).toInt()
        if (drop < 1) return Park(null, 0.0, 0.0)
        return Park(printC - drop, leadS(h, drop.toDouble()), h.heatS(drop.toDouble()))
    }

    /**
     * One pickup as written: the tool (0-based), the park before it in print seconds (null: its first pickup), the temperature
     * it was parked at (null: kept as it was), its printing temperature, the reheat's lead as written (the print seconds
     * from the reheat's M104 to the pickup, by the estimate; null: no reheat), and the heater's time for the rise; [holdS] the
     * time it is expected at temperature before the pickup (the lead less the heat).
     */
    class Pickup(val tool: Int, val parkS: Double?, val parkedC: Int?, val printC: Int, val leadS: Double?, val heatS: Double, val known: Boolean) {
        val holdS: Double? get() = leadS?.let { it - heatS }
    }

    /** What the writer did at every pickup of a tool with a known heater, and the pickups of tools with none ([unknownHeater]). */
    class Report(val pickups: List<Pickup>, val unknownHeater: Set<Int>, val holdS: Double) {
        /** One line for `slice`: how the parked tools were set and the least hold before a pickup; null with no tool change. */
        fun words(): String? {
            val parks = pickups.filter { it.parkS != null }
            if (pickups.isEmpty() && unknownHeater.isEmpty()) return null
            val kept = parks.count { it.parkedC == null }
            val cooled = parks.filter { it.parkedC != null }
            val parts = ArrayList<String>()
            parts += "${parks.size} park(s) before a pickup: $kept kept at printing temperature (too short for any drop)" +
                (if (cooled.isEmpty()) "" else ", ${cooled.size} set lower (${cooled.minOf { it.parkedC!! }} to ${cooled.maxOf { it.parkedC!! }} C), each reheated ahead of its pickup")
            val held = pickups.filter { it.known }.mapNotNull { it.holdS }
            if (held.isNotEmpty()) parts += "least hold at temperature before a pickup ${n(held.min())} s by the estimate (plan.mechanism.tool_change.heat.hold ${n(holdS)} s)"
            val first = pickups.count { !it.known }
            if (first > 0) parts += "$first first pickup(s) heated as from the floor (the tool's temperature before is not known; its M109 waits for the rest)"
            if (unknownHeater.isNotEmpty()) parts += "no heater values for ${unknownHeater.sorted().joinToString { "T$it" }} (hardware.tool.<key>.heat.rate, heat.lag): parked at the floor, the pickup waits"
            return "tool heat: " + parts.joinToString("; ")
        }
        private fun n(v: Double) = "%.0f".format(Locale.ROOT, v)
    }
}
