package plymeld.program

/**
 * The speed of a scarf seam's ramp ([Extrude.scarfRamp]) at constant flow (plan.technique.scarf_seam.ramp =
 * "constant_flow"): the ramp's bead is thin where the loop starts, so at one speed its flow (mm³/s) starts at the thin
 * bead's share of the full line's and rises with it, and the plastic the nozzle still pushes at the flow of the line before
 * is left at the ramp's start. Each step laid faster by as much as its bead is thinner carries the full line's flow from
 * the first point on.
 *
 * Used by the writer (KlipperWriter) and the seam plate, which lays its ramps as a slice does.
 */
object RampSpeed {
    /** Segment [k]'s bead (its cross-section by the bead model) as a share of the full-height line's of its width there, as [ramp]'s heights and widths have them. */
    fun share(ramp: Extrude, k: Int): Double {
        val h = ramp.heightUm / 1000.0
        val w = ramp.widths?.let { (it[k] + it[k + 1]) / 2000.0 } ?: (ramp.widthUm / 1000.0)
        val t = ramp.heights?.let { (it[k] + it[k + 1]) / 2000.0 } ?: h
        return t * (w - t * (1 - Math.PI / 4)) / (h * (w - h * (1 - Math.PI / 4)))
    }

    /**
     * Each of [ramp]'s segments' speed (mm/s): [full], the full-height line's speed, over the segment's share of that line's
     * cross-section ([share]), so its flow is the full-height line's; no faster than [most] (never under [full], which is
     * held to the same limits), where the flow is lower.
     */
    fun speeds(ramp: Extrude, full: Double, most: Double): DoubleArray =
        DoubleArray(ramp.xy.size / 2 - 1) { k -> minOf(full / share(ramp, k), maxOf(most, full)) }
}
