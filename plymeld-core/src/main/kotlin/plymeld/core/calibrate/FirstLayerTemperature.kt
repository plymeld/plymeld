package plymeld.core.calibrate

import plymeld.program.LiftTo
import plymeld.program.Park
import plymeld.program.SetFan
import plymeld.program.SetTemp
import plymeld.program.Step

/**
 * The rule every calibration plate printed exactly lays its first layer by (DECISIONS 112): the first layer at the
 * filament's first-layer temperature, whatever the temperatures its read part prints at; the layers above it, structure
 * that is not read, heating toward the read part's temperature as they print; and that temperature waited for, with the head
 * parked clear of the print, before the read part's first line. Each step of it is here once, for every plate to take.
 */
object FirstLayerTemperature {
    /**
     * The plate's opening: the first layer's temperature [firstC], waited for (the machine's start template heats to it: the
     * wait is a guard), and the part fan off for the first layer.
     */
    fun start(tool: Int, firstC: Int): List<Step> = listOf(SetTemp(tool, firstC, wait = true), SetFan(0.0))

    /**
     * On the first layer above the first: heating (or cooling) toward [readC], the read part's temperature, without a wait,
     * so the structure between prints while the nozzle gets there. Nothing where [firstC] is [readC].
     */
    fun heatToward(tool: Int, firstC: Int, readC: Int): List<Step> = if (firstC == readC) emptyList() else listOf(SetTemp(tool, readC, wait = false))

    /**
     * Before the read part's first line, where the first layer was at another temperature: the nozzle lifted to [liftToUm],
     * the head parked at ([parkXUm], [parkYUm]) clear of the print, and [readC] waited for there.
     */
    fun waitParked(tool: Int, readC: Int, liftToUm: Long, parkXUm: Long, parkYUm: Long): List<Step> =
        listOf(LiftTo(liftToUm), Park(parkXUm, parkYUm, 0.0), SetTemp(tool, readC, wait = true))
}
