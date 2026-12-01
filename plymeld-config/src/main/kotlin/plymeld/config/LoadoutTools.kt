package plymeld.config

import plymeld.model.Context
import plymeld.model.Resolver
import plymeld.model.Setup

/**
 * Which tool prints each part, read from the config as written: the pre-print check's reference for "every line printed
 * by the tool its part was assigned" (GcodeCheck, ModelCheck). A part's slot ([ConfigSetup.partSlot]: its own lock, else the
 * model file's number through `model.slots`), the machine's loadout slot with that number ([ConfigSetup.slots]),
 * and that slot's tool's `index`; as the g-code's T number, index - 1 (T0 is the tool of index 1). It reads the config, not
 * the pipeline's Setup or its program, so a tool lost on the way from one to the g-code shows.
 */
object LoadoutTools {
    /** Each plate object's part tools (0-based, in the model's part order), by the object's key. */
    fun byObject(c: Config): Map<String, List<Int>> {
        val (machine, slots) = loaded(c)
        return c.objects.associate { o ->
            o.key to o.partKeys.indices.map { k ->
                toolOf(slots, ConfigSetup.partSlot(c, o, k, Site(machine = machine)), machine, "part '${o.model.partNames[k]}' of '${o.key}'")
            }
        }
    }

    /**
     * The tools that print support or its interface where it is on (plan.support.slot / plan.support.interface.slot, a filament
     * number; 0 = whichever is loaded, which adds none), for any object of [setup].
     */
    fun supportTools(c: Config, setup: Setup): Set<Int> {
        val (machine, slots) = loaded(c)
        return setup.objects.indices.flatMap { o ->
            val ctx = Context(o)
            // the switch locked on names the slots; unset (decided per overhang) or off, the loadout adds none here
            if (Resolver.resolveOrNull(setup, "plan.support.enabled", ctx)?.value != true) emptyList()
            else listOf("plan.support.slot", "plan.support.interface.slot").mapNotNull { id ->
                (Resolver.resolve(setup, id, ctx).value as Number).toInt().takeIf { it > 0 }?.let { toolOf(slots, it, machine, id) }
            }
        }.toSet() + byObjectFilament(c).values.flatMap { (s, i) -> s.named + i.named }
    }

    /**
     * The tools support and support interface lines may be laid by, where the config names the support's filaments for
     * every filament an object prints (plan.support.filament.<key> / plan.support.interface.filament.<key>, keyed by
     * the filament's key in the config, hardware.filament.<key>; read here from the config as written): each such filament's support
     * filament, and its interface's (the support's where none is named), and every tool holding it. Each null where some
     * object has a filament with no pair for it (that support is laid as without the setting, by whichever filament is
     * loaded or the slot), or no object names any.
     */
    fun supportFilamentTools(c: Config): Pair<Set<Int>?, Set<Int>?>? {
        val by = byObjectFilament(c)
        if (by.isEmpty() || c.objects.any { it.key !in by }) return null
        fun all(f: (Pair<Named, Named>) -> Named) = if (by.values.all { f(it).every }) by.values.flatMap { f(it).named }.toSet() else null
        return all { it.first } to all { it.second }
    }

    /** The tools the pairs name ([named]), and whether every filament the object prints has a pair ([every]). */
    private class Named(val named: Set<Int>, val every: Boolean)

    /** By object key (those that name the support's filaments and do not lock support off): the tools its support and its interface may be laid by. */
    private fun byObjectFilament(c: Config): Map<String, Pair<Named, Named>> {
        val (machine, slots) = loaded(c)
        fun toolsOf(f: String) = slots.filter { it.filament == f }.map { it.toolIndex - 1 }.toSet()
        return c.objects.mapNotNull { o ->
            val site = Site(machine = machine, obj = o)
            if (c.scoped("plan", listOf("support", "enabled"), site)?.let { !c.boolean(it, site) } == true) return@mapNotNull null
            val held = o.partKeys.indices.map { k -> ConfigSetup.partSlot(c, o, k, Site(machine = machine)) }
                .mapNotNull { n -> slots.firstOrNull { it.number == n }?.filament }.distinct()
            val sup = held.associateWith { f -> c.scoped("plan", listOf("support", "filament", f), site)?.value as String? }
            val itf = held.associateWith { f -> c.scoped("plan", listOf("support", "interface", "filament", f), site)?.value as String? }
            if (sup.values.all { it == null } && itf.values.all { it == null }) return@mapNotNull null
            val i = held.associateWith { f -> itf[f] ?: sup[f] }
            o.key to (Named(held.mapNotNull { sup[it] }.flatMap(::toolsOf).toSet(), held.all { sup[it] != null }) to
                Named(held.mapNotNull { i[it] }.flatMap(::toolsOf).toSet(), held.all { i[it] != null }))
        }.toMap()
    }

    private fun loaded(c: Config): Pair<String, List<ConfigSetup.Slot>> {
        val machine = c.machine ?: throw ConfigError(listOf(c.machineProblem ?: "no machine"))
        val problems = ArrayList<String>()
        val slots = ConfigSetup.slots(c, machine, problems)
        if (problems.isNotEmpty()) throw ConfigError(problems)
        return machine to slots
    }

    private fun toolOf(slots: List<ConfigSetup.Slot>, n: Int, machine: String, what: String): Int =
        (slots.firstOrNull { it.number == n } ?: throw ConfigError(listOf(ConfigSetup.notLoaded(what, n, slots, machine)))).toolIndex - 1
}
