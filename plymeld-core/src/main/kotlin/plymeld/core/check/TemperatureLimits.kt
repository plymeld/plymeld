package plymeld.core.check

import plymeld.model.Setup

/**
 * Nozzle temperatures against the filament's range (the spool's label: hardware.filament.temperature.min / _max) and the
 * tool's limit (hardware.tool.temperature.max): warnings, not refusals.
 */
object TemperatureLimits {
    private fun num(v: plymeld.model.Sourced?) = (v?.value as Number?)?.toDouble()

    /** Warnings for temperatures [temps] (C) printed with [spool]'s filament in its tool. */
    fun warnings(setup: Setup, spool: String, temps: Collection<Int>, what: String): List<String> {
        val sp = setup.spool(spool)
        val mt = setup.materialTool[sp.material to sp.tool]
        val lo = num(mt?.get("hardware.filament.temperature.min")); val hi = num(mt?.get("hardware.filament.temperature.max"))
        val max = num(setup.tools.getOrNull(sp.tool)?.get("hardware.tool.temperature.max"))
        val out = ArrayList<String>()
        val below = temps.filter { lo != null && it < lo }; val above = temps.filter { hi != null && it > hi }
        if (below.isNotEmpty()) out += "$what: ${below.sorted().joinToString { "$it C" }} below ${sp.material}'s range (${lo!!.toInt()}-${hi?.toInt() ?: "?"} C, hardware.filament.<key>.temperature.min): it may not melt or bond well"
        if (above.isNotEmpty()) out += "$what: ${above.sorted().joinToString { "$it C" }} above ${sp.material}'s range (${lo?.toInt() ?: "?"}-${hi!!.toInt()} C, hardware.filament.<key>.temperature.max): it may degrade, ooze, or string"
        val over = temps.filter { max != null && it > max }
        if (over.isNotEmpty()) out += "$what: ${over.sorted().joinToString { "$it C" }} above tool ${sp.tool + 1}'s limit of ${max!!.toInt()} C (hardware.tool.<key>.temperature.max): check the hotend can take it before printing"
        if (lo == null || hi == null) out += "$what: ${sp.material} has no temperature range (temperature.min / temperature.max), so its temperatures are not checked against one"
        return out
    }

    /**
     * A warning when the filaments the print's objects and parts are laid in disagree on the bed's temperature: the bed is one
     * per file, heated to [usedC] (the first layer's, then the rest's: the first printed line's filament's, KlipperWriter.bedC).
     * It names each filament, its values, and the ones used; null when they agree.
     */
    fun bedWarning(setup: Setup, usedC: Pair<Int, Int>): String? {
        // each spool the print uses, read where it is used (a part of its own, else an object on it); a check: not counted as used
        val where = LinkedHashMap<String, plymeld.model.Context>()
        setup.objects.forEachIndexed { oi, o ->
            o.parts.forEachIndexed { pi, p -> where.putIfAbsent(p.spool, plymeld.model.Context(oi, pi, record = false)) }
            if (o.parts.isEmpty()) where.putIfAbsent(o.spool, plymeld.model.Context(oi, record = false))
        }
        fun bed(id: String, ctx: plymeld.model.Context) =
            (plymeld.model.Resolver.resolveOrNull(setup, "hardware.filament.bed.temperature.$id", ctx)?.value as Number?)?.toInt()
        val byFilament = where.entries.map { (sp, ctx) ->
            val s = setup.spool(sp)
            "${s.material} in tool ${s.tool + 1}" to (bed("first_layer", ctx) to bed("print", ctx))
        }.distinct()
        if (byFilament.map { it.second }.distinct().size < 2) return null
        fun c(v: Pair<Int?, Int?>) = "${v.first ?: "?"} C on the first layer, ${v.second ?: "?"} C after"
        return "the plate's filaments disagree on the bed temperature (hardware.filament.<key>.bed.temperature.first_layer, .print): " +
            byFilament.joinToString("; ") { (f, v) -> "$f ${c(v)}" } +
            "; the bed is one per file, heated to ${c(usedC.first to usedC.second)}, the first printed line's filament's: check the others print on it"
    }

    /** Warnings for every spool the print uses (its objects' and parts'), at its own print and first-layer temperatures. */
    fun warnings(setup: Setup): List<String> {
        val used = setup.objects.flatMap { o -> listOf(o.spool) + o.parts.map { it.spool } }.toSet()
        return setup.spools.filter { it.id in used }.flatMap { sp ->
            val mt = setup.materialTool[sp.material to sp.tool]
            val temps = listOfNotNull(num(mt?.get("hardware.filament.temperature.print")), num(mt?.get("hardware.filament.temperature.first_layer"))).map { it.toInt() }
            if (temps.isEmpty()) emptyList() else warnings(setup, sp.id, temps, "${sp.material} in tool ${sp.tool + 1}")
        }
    }
}
