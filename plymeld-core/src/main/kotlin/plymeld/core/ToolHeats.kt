package plymeld.core

import plymeld.gcode.ToolHeat
import plymeld.machine.NozzleHeat
import plymeld.model.Resolver
import plymeld.model.Setup
import plymeld.model.SliceSettings

/**
 * The writer's [ToolHeat] for a print of [Setup]: each tool's heater, its own values (hardware.tool.<key>.heat.rate,
 * heat.lag, cool.rate) over its machine model's toolhead's (the toolhead of its index, or the model's only one), each
 * value on its own; a tool with any of the three unknown has no heater (it parks at its floor, and its pickup waits for
 * it). The hold and the margin are the plate's (plan.mechanism.tool_change.heat.*).
 */
object ToolHeats {
    fun of(setup: Setup, s: SliceSettings): ToolHeat {
        val hold = (Resolver.resolvePlate(setup, "plan.mechanism.tool_change.heat.hold").value as Number).toDouble()
        val margin = (Resolver.resolvePlate(setup, "plan.mechanism.tool_change.heat.margin").value as Number).toDouble()
        return ToolHeat(setup.tools.indices.mapNotNull { i -> heaterOf(setup, s, i)?.let { i to it } }.toMap(), hold, margin)
    }

    /** Tool [index]'s (0-based) heater, or null where one of its three values is not known. */
    fun heaterOf(setup: Setup, s: SliceSettings, index: Int): NozzleHeat? {
        val tool = setup.tools.getOrNull(index)
        val md = s.machineDescription
        val head = md.toolhead(index) ?: md.toolheads.singleOrNull()
        val from = ArrayList<String>()
        fun value(id: String, key: String, ofHead: Double?): Double? {
            tool?.get(id)?.let { v -> if (setup.counting.get()) setup.used.addAll(v.keys); from += "$key: ${v.from}"; return (v.value as Number).toDouble() }
            return ofHead?.also { from += "$key: hardware.model.${md.id}.toolhead.${head!!.index}" }
        }
        val rise = value("hardware.tool.heat.rate", "heat.rate", head?.heatRate) ?: return null
        val lag = value("hardware.tool.heat.lag", "heat.lag", head?.heatLag) ?: return null
        val cool = value("hardware.tool.cool.rate", "cool.rate", head?.coolRate) ?: return null
        return NozzleHeat(rise, lag, cool, from.joinToString("; ") + (head?.heatEvidence?.let { " ($it)" } ?: ""))
    }
}
