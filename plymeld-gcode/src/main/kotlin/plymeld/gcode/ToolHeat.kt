package plymeld.gcode

import plymeld.machine.NozzleHeat
import java.util.Locale

/**
 * A parked tool's temperature on a machine with several nozzles, and when it is heated again (KlipperWriter, at each tool
 * change). A tool put down is set to the temperature that leaves its nozzle coolest when its reheat starts, and is at its
 * printing temperature at least [holdS] seconds before its pickup, by the print's own time estimate between the two changes:
 *
 *  - the heater ([NozzleHeat]): a reheat by R degrees takes `lag + R / rise`;
 *  - the reheat's lead, the print time from its M104 to the pickup: `lead(T) = (hold + heat time from T) x (1 + margin)`,
 *    [margin] standing for the estimate running short;
 *  - a park of P seconds of print, from a tool printing at `print`: each target T in whole degrees, from the tool's floor
 *    (its filament's idle temperature) up to one below `print`, whose lead fits the park (`lead(T) <= P`), leaves the nozzle
 *    at `max(T, cool(print, P - lead(T)))` when its reheat starts, `cool` the heater's Newton cooling toward [ambientC]
 *    ([NozzleHeat.cooledC]); the T for which that is lowest is set (the higher of two alike). A lower T cools the nozzle
 *    only if the park leaves it time to get there: its longer reheat starts sooner. With the nozzle's cooling not known, it
 *    is taken to reach any target at once, so the lowest T that fits is set. A park where no T leaves the nozzle a degree
 *    or more below `print` keeps the tool at its printing temperature (no M104 when it is put down);
 *  - the reheat's M104 is written where the print time left before the pickup first reaches `lead(T)`; the pickup's own
 *    M109 stays, a safety wait the reheat leaves nothing to.
 *
 * The cooling estimate only picks T. The reheat always starts `lead(T)` before the pickup, planned from T itself: the
 * heater holds the nozzle at T or above, so whatever the cooling really did, the nozzle is no colder than T when the reheat
 * starts, and its reheat is no longer than from T. A nozzle that cooled more slowly than estimated is hotter and arrives
 * early; one that cooled faster waits at T. A wrong cooling estimate costs heat, never a late pickup. A tool's first pickup
 * has no park before it: its temperature then is not known (the start template's, the printer's own), and it is heated as
 * from its floor; its M109 waits for what that leaves.
 *
 * [heaters]: each tool's (0-based) heater where known; a tool not listed parks at its floor and its pickup waits for it, as
 * with no reheat at all. [ambientC]: what a parked nozzle cools toward (the machine's room, hardware.machine.<key>.room.temperature);
 * needed where a heater's cooling is known.
 */
class ToolHeat(val heaters: Map<Int, NozzleHeat>, val holdS: Double, val margin: Double, val ambientC: Double? = null) {
    init {
        require(holdS.isFinite() && holdS >= 0) { "the hold before a pickup is a number of seconds, 0 or more (got $holdS)" }
        require(margin.isFinite() && margin >= 0) { "the reheat's margin is a share, 0 or more (got $margin)" }
        require(ambientC == null || ambientC.isFinite()) { "the room's temperature is a number (got $ambientC)" }
        require(ambientC != null || heaters.values.none { it.lossPerS != null }) { "a heater's cooling is known, so the room's temperature is needed" }
    }

    /**
     * One park: the temperature the tool is set to when put down ([targetC]; null = kept as it is, the park too short to
     * cool), the reheat's lead before the pickup (print seconds, the margin included), the heater's time for the rise, and
     * the nozzle's estimated temperature when the reheat starts ([startC]; null where its cooling is not known or it is kept).
     */
    class Park(val targetC: Int?, val leadS: Double, val heatS: Double, val startC: Double? = null)

    /** The print time before its pickup a tool heated by [h] starts its reheat by [riseC] degrees: the hold and the heat, with the margin. */
    fun leadS(h: NozzleHeat, riseC: Double): Double = (holdS + h.heatS(riseC)) * (1 + margin)

    /**
     * A tool heated by [h], put down for [parkS] seconds of print (the estimate between its park and its next pickup) from
     * printing at [printC], picked up to print at [printC] again, never set below [floorC].
     */
    fun park(h: NozzleHeat, printC: Int, floorC: Int, parkS: Double): Park {
        val most = printC - floorC
        if (most < 1 || !parkS.isFinite()) return KEPT
        var best: Park? = null
        var bestC = Double.POSITIVE_INFINITY
        for (drop in 1..most) {
            val lead = leadS(h, drop.toDouble())
            if (lead > parkS) break   // the lead grows with the drop
            val target = printC - drop
            // the nozzle when the reheat starts, by the estimate: cooled toward the room for what the lead leaves of the
            // park, held at the target by its heater; not known = taken to reach the target at once
            val cooled = ambientC?.let { h.cooledC(printC.toDouble(), it, parkS - lead) }
            val start = maxOf(target.toDouble(), cooled ?: target.toDouble())
            if (start < bestC) { bestC = start; best = Park(target, lead, h.heatS(drop.toDouble()), cooled?.let { start }) }
        }
        return if (best == null || bestC > printC - 1) KEPT else best
    }

    /**
     * One pickup as written: the tool (0-based), the park before it in print seconds (null: its first pickup), the temperature
     * it was parked at (null: kept as it was), its printing temperature, the reheat's lead as written (the print seconds
     * from the reheat's M104 to the pickup, by the estimate; null: no reheat), and the heater's time for the rise; [holdS] the
     * time it is expected at temperature before the pickup (the lead less the heat); [startC] the nozzle's estimated
     * temperature when the reheat starts ([Park.startC]).
     */
    class Pickup(val tool: Int, val parkS: Double?, val parkedC: Int?, val printC: Int, val leadS: Double?, val heatS: Double, val known: Boolean,
                 val startC: Double? = null) {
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
            val starts = cooled.mapNotNull { it.startC }
            val parts = ArrayList<String>()
            parts += "${parks.size} park(s) before a pickup: $kept kept at printing temperature (too short for any drop)" +
                (if (cooled.isEmpty()) "" else ", ${cooled.size} set lower (${cooled.minOf { it.parkedC!! }} to ${cooled.maxOf { it.parkedC!! }} C), each reheated ahead of its pickup") +
                (if (starts.isEmpty()) "" else " (the nozzle estimated at ${n(starts.min())} to ${n(starts.max())} C when its reheat starts, hardware.tool.<key>.heat.loss)")
            val held = pickups.filter { it.known }.mapNotNull { it.holdS }
            if (held.isNotEmpty()) parts += "least hold at temperature before a pickup ${n(held.min())} s by the estimate (plan.mechanism.tool_change.heat.hold ${n(holdS)} s)"
            val first = pickups.count { !it.known }
            if (first > 0) parts += "$first first pickup(s) heated as from the floor (the tool's temperature before is not known; its M109 waits for the rest)"
            if (unknownHeater.isNotEmpty()) parts += "no heater values for ${unknownHeater.sorted().joinToString { "T$it" }} (hardware.tool.<key>.heat.rate, heat.lag): parked at the floor, the pickup waits"
            return "tool heat: " + parts.joinToString("; ")
        }
        private fun n(v: Double) = "%.0f".format(Locale.ROOT, v)
    }

    private companion object {
        val KEPT = Park(null, 0.0, 0.0)
    }
}
