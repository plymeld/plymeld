package plymeld.core

import plymeld.model.Context
import plymeld.model.Resolver
import plymeld.model.Setup

/**
 * The inner walls' speed and acceleration over a whole print (plan.mechanism.motion.inner_walls.*, each object's and part's
 * own). They may be above the machine's print speed and acceleration, which bound every other printing line, so what is
 * worked out for the whole file (the time prediction's limits, the pre-print check's) asks here for the most of them.
 */
object InnerWallMotion {
    /** The highest speed (mm/s) and acceleration (mm/s²) set for any inner wall of a print; 0 = none set. */
    class Most(val speed: Double, val accel: Double)

    fun most(setup: Setup): Most {
        // the plate's own, for a print of no objects (a calibration plate); looked at, not read for a line: a part's value no
        // stage reads is still reported
        val contexts = listOf(Context(record = false)) + setup.objects.indices.flatMap { o ->
            listOf(Context(o, record = false)) + setup.objects[o].parts.indices.map { Context(o, it, record = false) } }
        fun most(of: String) = contexts.mapNotNull { (Resolver.resolveOrNull(setup, "plan.mechanism.motion.inner_walls.$of", it)?.value as Number?)?.toDouble() }.maxOrNull() ?: 0.0
        return Most(most("speed"), most("acceleration"))
    }
}
