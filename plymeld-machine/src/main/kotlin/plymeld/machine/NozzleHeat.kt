package plymeld.machine

/**
 * How one nozzle's temperature moves, as its heater gives it: once heating it rises at [riseCps] (C/s), and a reheat takes
 * [lagS] beyond that rise (the heater's start from rest and its settling at the target); with its heater set lower it cools
 * at [coolCps]. A straight line through a measured reheat (`plymeld printer heat` fits one): a heater at full power raises a
 * nozzle at a nearly steady rate until it nears its target, and the lag takes the rest, so the time from any temperature
 * between the two it was measured over is read off one line. [source] says where the three values come from.
 */
data class NozzleHeat(val riseCps: Double, val lagS: Double, val coolCps: Double, val source: String = "") {
    init {
        require(riseCps.isFinite() && riseCps > 0) { "a heating rate is a number above 0 C/s (got $riseCps)" }
        require(coolCps.isFinite() && coolCps > 0) { "a cooling rate is a number above 0 C/s (got $coolCps)" }
        require(lagS.isFinite() && lagS >= 0) { "a heating lag is a number of seconds, 0 or more (got $lagS)" }
    }

    /** Seconds to heat the nozzle by [riseC] C, from rest at the lower temperature; none for 0 or less. */
    fun heatS(riseC: Double): Double = if (riseC <= 0) 0.0 else lagS + riseC / riseCps

    /** Seconds to cool it by [dropC] C, its heater set that much lower; none for 0 or less. */
    fun coolS(dropC: Double): Double = if (dropC <= 0) 0.0 else dropC / coolCps
}
