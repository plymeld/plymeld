package plymeld.core

import plymeld.gcode.ToolHeat
import plymeld.machine.NozzleHeat
import plymeld.model.Resolver
import plymeld.model.Setup

/**
 * The writer's [ToolHeat] for a print of [Setup]: each tool's heater, its hardware.tool.<key>.heat.rate, heat.lag, and
 * cool.rate (a config's tool takes its machine model's toolhead's where it sets none, plymeld-config's Config), each value on
 * its own; a tool with any of the three unknown has no heater (it parks at its floor, and its pickup waits for it). The hold
 * and the margin are the plate's (plan.mechanism.tool_change.heat.*).
 */
object ToolHeats {
    fun of(setup: Setup): ToolHeat {
        val hold = (Resolver.resolvePlate(setup, "plan.mechanism.tool_change.heat.hold").value as Number).toDouble()
        val margin = (Resolver.resolvePlate(setup, "plan.mechanism.tool_change.heat.margin").value as Number).toDouble()
        return ToolHeat(setup.tools.indices.mapNotNull { i -> heaterOf(setup, i)?.let { i to it } }.toMap(), hold, margin)
    }

    /** Tool [index]'s (0-based) heater, or null where one of its three values is not known. */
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
        val cool = value("hardware.tool.cool.rate", "cool.rate") ?: return null
        return NozzleHeat(rise, lag, cool, from.joinToString("; "))
    }
}
