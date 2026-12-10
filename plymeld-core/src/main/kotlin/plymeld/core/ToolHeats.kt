package plymeld.core

import plymeld.gcode.ToolHeat
import plymeld.machine.NozzleHeat
import plymeld.model.Resolver
import plymeld.model.Setup

/**
 * The writer's [ToolHeat] for a print of [Setup]: each tool's heater, its hardware.tool.<key>.heat.rate, heat.lag and
 * heat.loss (a config's tool takes its machine model's toolhead's where it sets none, plymeld-config's Config), each value
 * on its own; a tool with its rate or lag unknown has no heater (it parks at its floor, and its pickup waits for it), one
 * with its loss unknown has no cooling estimate. The hold and the margin are the plate's (plan.mechanism.tool_change.heat.*),
 * the room the machine's (hardware.machine.room.temperature), what a parked nozzle cools toward.
 */
object ToolHeats {
    fun of(setup: Setup): ToolHeat {
        val hold = (Resolver.resolvePlate(setup, "plan.mechanism.tool_change.heat.hold").value as Number).toDouble()
        val margin = (Resolver.resolvePlate(setup, "plan.mechanism.tool_change.heat.margin").value as Number).toDouble()
        val heaters = setup.tools.indices.mapNotNull { i -> heaterOf(setup, i)?.let { i to it } }.toMap()
        // the room is read only where a heater's cooling is known: it is used for nothing else
        val room = if (heaters.values.none { it.lossPerS != null }) null
            else (Resolver.resolve(setup, "hardware.machine.room.temperature").value as Number).toDouble()
        return ToolHeat(heaters, hold, margin, room)
    }

    /** Tool [index]'s (0-based) heater, or null where its rate or lag is not known. */
    fun heaterOf(setup: Setup, index: Int): NozzleHeat? {
        val tool = setup.tools.getOrNull(index) ?: return null
        val from = ArrayList<String>()
        fun value(id: String, key: String): Double? {
            val v = tool[id] ?: return null
            if (setup.counting.get()) setup.used.addAll(v.keys)
            from += "$key: ${v.from}"
            return (v.value as Number).toDouble()
        }
        val rise = value("hardware.tool.heat.rate", "heat.rate") ?: return null
        val lag = value("hardware.tool.heat.lag", "heat.lag") ?: return null
        val loss = value("hardware.tool.heat.loss", "heat.loss")
        return NozzleHeat(rise, lag, loss, from.joinToString("; "))
    }
}
