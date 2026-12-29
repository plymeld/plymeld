package plymeld.config

/**
 * Whether a filament's first-layer settings are for the build plate a job names. A filament holds first-layer settings per
 * build plate: a first-layer window (`hardware.filament.<key>.first_layer.window.<plate>`, [FirstLayerWindow]) and its own
 * bed temperatures and first-layer speed there (`hardware.filament.<key>.bed.<plate>.*`). plymeld cannot see which plate is
 * on the printer; it takes the one the machine's loadout names (`hardware.machine.<key>.loadout.plate`). A filament with
 * settings for some plates and none for that one says another plate may have been meant ([mismatch]), and a print is refused
 * ([refusal]) unless the plate is stated for this run ([stated]): then the values the plate gives are used, with a warning.
 * A filament with no first-layer settings on any plate says nothing about plates, and is not a mismatch.
 */
object FirstLayerPlates {
    /** The filament's first-layer settings on one plate: the first setting that holds one, and where it was set. */
    class Held(val plate: String, val key: String, val source: String)

    /**
     * Filament [filament] (its key), with first-layer settings for the plates of [held] and none for [plate], which [from]
     * names (a setting or an option, in words) on machine [machine]; [tool]: the tool it is loaded on (its index, from 1).
     */
    class Mismatch(val filament: String, val plate: String, val held: List<Held>, val machine: String, val tool: Int, val from: String)

    /** The plates [filament] holds first-layer settings for (its own, or taken over through `like`), in the config's order. */
    fun held(c: Config, filament: String): List<Held> = c.values.values.filter { e ->
        val p = e.path
        p.size > 5 && p[0] == "hardware" && p[1] == "filament" && p[2] == filament && (p[3] == "bed" || (p[3] == "first_layer" && p[4] == "window"))
    }.map { e ->
        // bed.<plate>.<setting>, first_layer.window.<plate>.<reading>: a window is named by its table, not by one of its readings
        if (e.path[3] == "bed") Held(e.path[4], e.key, e.source) else Held(e.path[5], ConfigFiles.pathText(e.path.take(6)), e.source)
    }.distinctBy { it.plate }

    /** Whether the plate is stated for this run (`-cv hardware.machine.<key>.loadout.plate=...`), rather than read from a config file, which says what the printer had when the file was written. */
    fun stated(c: Config): Boolean = c.reading { c.loadout("plate") }.first?.thisRun == true

    /** [filament]'s mismatch with the plate the machine's loadout names in [c]; null when it has settings for that plate, or for none. [from]: what names the plate, where that is not the loadout. */
    fun mismatch(c: Config, filament: String, tool: Int, from: String? = null): Mismatch? {
        val e = c.reading { c.loadout("plate") }.first ?: return null
        val plate = e.value as? String ?: return null
        val held = held(c, filament)
        if (held.isEmpty() || held.any { it.plate == plate }) return null
        return Mismatch(filament, plate, held, c.machine!!, tool, from ?: "${e.key}, ${e.source}")
    }

    /** What a print on a stated plate says for a filament with bed temperatures or a speed for another plate alone (one with a window says so where the window is read, [ConfigSetup.windowAt]). */
    fun warning(m: Mismatch): String = "filament '${m.filament}' has first-layer settings for build plate ${plates(m)}, not for '${m.plate}' (${m.from}): " +
        "not used; the plate's values for its kind are (adhesion depends on the surface)"

    private fun plates(m: Mismatch) = m.held.joinToString { "'${it.plate}' (${it.key}, ${it.source})" }

    /**
     * The refusal of a print whose filaments [ms] have first-layer settings for other plates only: each filament, its plates,
     * and the plate named; then the ways on, [state] the words that name a plate for this run (an option, a value), [also] where else it can be named.
     */
    fun refusal(ms: List<Mismatch>, also: String = "", state: (Mismatch, String) -> String): String {
        val m = ms.first()
        val setting = ConfigFiles.pathText(listOf("hardware", "machine", m.machine, "loadout", "plate"))
        return "nothing was sliced: the build plate named is not one the filament's first-layer settings are for\n" +
            ms.joinToString("") { "  filament '${it.filament}' has first-layer settings for build plate ${plates(it)}, and none for '${it.plate}', the plate this print names (${it.from})\n" } +
            "  plymeld cannot see which plate is on the printer; the first layer's bed temperature, height, and speed depend on it, and the wrong ones may leave the print loose or damage the plate\n" +
            "  either name the plate that is on the printer: set $setting to it, or give it for this run with ${state(m, m.held.first().plate)}. " +
            "If '${m.plate}' is on it, saying so for this run (${state(m, m.plate)}) prints with that plate's values and a warning$also\n" +
            ms.joinToString("\n") { x ->
                val bed = ConfigFiles.pathText(listOf("hardware", "filament", x.filament, "bed", x.plate))
                "  or give filament '${x.filament}' first-layer settings for '${x.plate}': print a first-layer plate (`plymeld calibrate first-layer --filament ${x.filament} --tool ${x.tool} --plate ${x.plate} -o first-layer.gcode`) " +
                    "and write what it reads with `plymeld calibrate first-layer values`, or set $bed.temperature.first_layer yourself"
            }
    }

    /** A plate named for this run as a config value: `-cv hardware.machine.<key>.loadout.plate=<plate>`. */
    fun asValue(m: Mismatch, plate: String): String = "-cv ${ConfigFiles.pathText(listOf("hardware", "machine", m.machine, "loadout", "plate"))}=$plate"
}
