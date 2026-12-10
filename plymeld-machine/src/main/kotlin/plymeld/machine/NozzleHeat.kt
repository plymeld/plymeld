package plymeld.machine

/**
 * How one nozzle heats and cools, as its heater gives it: once heating it rises at [riseCps] (C/s), and a reheat takes
 * [lagS] beyond that rise (the heater's start from rest and its settling at the target). A straight line through a measured
 * reheat (`plymeld printer heat` fits one): a heater at full power raises a nozzle at a nearly steady rate until it nears its
 * target, and the lag takes the rest, so the time from any temperature between the two it was measured over is read off
 * one line.
 *
 * With its heater off it cools by Newton's law, losing [lossPerS] of its temperature above its surroundings each second
 * (null: not known). That is an estimate for choosing a parked tool's temperature only: a reheat is always planned from the
 * temperature the nozzle was set to, which its heater holds it at or above, so a reheat is never late however fast or slowly
 * the nozzle really cooled. [source] says where the values come from.
 */
data class NozzleHeat(val riseCps: Double, val lagS: Double, val lossPerS: Double? = null, val source: String = "") {
    init {
        require(riseCps.isFinite() && riseCps > 0) { "a heating rate is a number above 0 C/s (got $riseCps)" }
        require(lagS.isFinite() && lagS >= 0) { "a heating lag is a number of seconds, 0 or more (got $lagS)" }
        require(lossPerS == null || (lossPerS.isFinite() && lossPerS > 0)) { "a nozzle's heat loss is a share above 0 a second (got $lossPerS)" }
    }

    /** Seconds to heat the nozzle by [riseC] C, from rest at the lower temperature; none for 0 or less. */
    fun heatS(riseC: Double): Double = if (riseC <= 0) 0.0 else lagS + riseC / riseCps

    /**
     * The nozzle's temperature [s] seconds after its heater stopped at [fromC], cooling toward [ambientC] with no heater
     * holding it; null where its loss is not known.
     */
    fun cooledC(fromC: Double, ambientC: Double, s: Double): Double? =
        lossPerS?.let { ambientC + (fromC - ambientC) * Math.exp(-it * maxOf(0.0, s)) }
}
