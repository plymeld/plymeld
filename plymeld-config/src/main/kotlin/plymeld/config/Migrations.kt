package plymeld.config

import plymeld.config.ConfigFiles.Entry

/**
 * Settings renamed or removed in a release, so a config file, a plan file, or a g-code's source block written before
 * reads as it did: each old path is read as its new one (or its new ones, where one setting became several), its value
 * converted, with a note naming both (a warning of the config); a removed one is left out, with a note saying why. `plymeld migrate` rewrites a user's files to the new
 * names. A setting's scoped forms follow it: `plan.object.<key>.…` and `plan.object.<key>.part.<part>.…` for a `plan.`
 * or `job.` path; `<key>` in a path stands for any key (a filament's, a machine's).
 *
 * Each change names the last release that knew the old path. An entry stays at least until the next release whose
 * version starts a new year (0.2028… after a 0.2027… change), so a file is read for a year after its setting changed.
 *
 * A setting that gained a bundled value is no change of name: [unrecordedGap] reads a plan written before it as it was made.
 */
object Migrations {
    /** One change: [old] (a path, `<key>` for any key), the last release that read it ([lastIn]), and why it changed. */
    sealed class Change(val old: String, val lastIn: String, val why: String) {
        val oldSegments: List<String> = old.split('.')
    }

    /** [old] is now [new]; its value as [convert] gives it (the value as written: its text, or a typed value). */
    class Renamed(old: String, val new: String, lastIn: String, why: String, val convert: (Any) -> Any = { it }) : Change(old, lastIn, why)

    /** [old] is now several settings, [new]: the value of each, in their order, as [convert] gives them from the value as written. */
    class Split(old: String, val new: List<String>, lastIn: String, why: String, val convert: (Any) -> List<Any>) : Change(old, lastIn, why)

    /** [old] is gone: its value is left out. */
    class Removed(old: String, lastIn: String, why: String) : Change(old, lastIn, why)

    /** Every change, oldest first. */
    val CHANGES: List<Change> = listOf(
        Renamed("plan.layer.walls.inner_first", "plan.layer.walls.order", "0.20261109.1",
            "the walls' order became a choice of three: inner_outer_inner, inner_first, outer_first") { v ->
            if (v.toString().trim().toBoolean()) "inner_first" else "outer_first"
        },
        Removed("hardware.tool.<key>.heat.time", "0.20261207.0",
            "a fixed time ahead of each change became a reheat worked out per park from how the nozzle heats (heat.rate and heat.lag: `plymeld printer heat` measures them)"),
        Removed("hardware.model.<key>.toolhead.<key>.heat.time", "0.20261207.0",
            "a fixed time ahead of each change became a reheat worked out per park from how the nozzle heats (toolhead.<key>.heat.rate and heat.lag)"),
        Removed("plan.mechanism.purge.tower.layout", "0.20261207.0",
            "a sparse tower is laid on every layer at the layer's own height, so there is no choice left of laying its ribs on some of them alone, in thicker lines"),
        Removed("plan.mechanism.purge.tower.brim.overlap", "0.20261207.0",
            "the purge tower's brim became its own first layer laid wider, one sheet with it, so there are no loops left to reach into the tower"),
    ) + listOf("tip_spacing", "tip_diameter", "branch_diameter", "widening", "branch_angle").map {
        Removed("plan.support.tree.$it", "0.20261207.0",
            "tree support became a sparse body straight down under each face, which has no tips or branches to shape " +
                "(its lines' spacing is plan.support.spacing, its narrowest column plan.support.column.width)")
    } + listOf(
        Split("plan.mechanism.motion.inner_walls.as_visible", listOf("plan.mechanism.motion.inner_walls.speed", "plan.mechanism.motion.inner_walls.acceleration"), "0.20261207.0",
            "inner walls have a speed and an acceleration of their own, where the switch chose between two other settings'") { v -> innerWalls(v) },
        Renamed("plan.support.gap.bottom", "plan.support.gap.bottom.value", "0.20261207.0",
            "the gap under support standing on the model has a least of its own beside it (plan.support.gap.bottom.min), as the gap on top of support does"),
    )

    /**
     * inner_walls.as_visible's value as the inner walls' speed and acceleration: on, formulas of the visible lines'; off, of
     * the machine's print speed and acceleration; a formula, one that picks between them. Anything else (never a switch's
     * value) is handed on as written, for the config to refuse as it refused it for the switch.
     */
    private fun innerWalls(v: Any): List<Any> = listOf("speed", "acceleration").map { of ->
        val visible = "plan.mechanism.motion.visible.$of"; val hidden = "machine.motion.print.$of"
        when {
            Formula.isFormula(v) -> "= if(${v.toString().trim().removePrefix("=").trim()}, $visible, $hidden)"
            v.toString().trim() == "true" -> "= $visible"
            v.toString().trim() == "false" -> "= $hidden"
            else -> v
        }
    }

    private val GAP = listOf("plan", "objects", "gap")
    private const val NO_GAP = " (records no gap)"

    /**
     * The gap between objects a plan was made with where it records none; null where nothing is missing. Up to plymeld
     * 0.20261207.0 `plan.objects.gap` had no bundled value: a plan of several objects made with none set laid them one outer wall
     * width apart, and a plan file, or the plan a g-code records, says no gap. Read with the bundled value those objects would lie
     * elsewhere than planned, so it is read as 0, which gives that width. A gap set anywhere else than in plymeld's bundled files
     * (by the plan, by a config file, on the command line) stands. [entries]: every entry of the run, in order.
     */
    fun unrecordedGap(entries: List<Entry>): Entry? {
        if (entries.any { it.path == GAP && !it.source.startsWith(ConfigFiles.BUNDLED_SOURCE) }) return null
        fun file(e: Entry) = FILE_LINE.matchEntire(e.source)?.groupValues?.get(1) ?: e.source
        // what `plymeld plan -o` writes carries plan.source_fingerprint, and a table per object
        val plans = entries.filter { it.path.size > 1 && it.path[0] == "plan" && it.path[1] == "source_fingerprint" }.mapTo(LinkedHashSet(), ::file)
        val several = plans.firstOrNull { f -> entries.filter { it.path.size > 2 && it.path[0] == "plan" && it.path[1] == "object" && file(it) == f }.distinctBy { it.path[2] }.size > 1 }
        return several?.let { Entry(GAP, "0 mm", it + NO_GAP) }
    }

    /** Whether [e] is a gap no plan wrote, read for one ([unrecordedGap]): a re-plan decides the layout again without it. */
    fun isUnrecordedGap(e: Entry): Boolean = e.path == GAP && e.source.endsWith(NO_GAP)

    /** A source that is a file's line ("file:line"), its file the first group. */
    private val FILE_LINE = Regex("(.*):[0-9]+")

    /**
     * What each of [given] reads as after the changes, in their order. A file's keys have no order of their own (TOML), so what
     * an old name gives stands aside where the same file sets the new name itself.
     */
    fun all(given: List<Entry>): List<Result> {
        fun file(e: Entry) = FILE_LINE.matchEntire(e.source)?.groupValues?.get(1)
        val set by lazy { given.mapNotNullTo(HashSet()) { e -> file(e)?.let { it to e.key } } }
        return given.map { e ->
            val r = migrate(e)
            if (r.note == null) return@map r
            val (aside, stands) = r.entries.partition { n -> file(n)?.let { it to n.key in set } == true }
            if (aside.isEmpty()) r else Result(stands, r.note + "; ${aside.joinToString(" and ") { it.key }} as the file itself sets it")
        }
    }

    /**
     * What an entry reads as after the changes: [entries] (itself when none applies; none when removed; several when its
     * setting was split) and the note to show (null: none).
     */
    class Result(val entries: List<Entry>, val note: String?) {
        /** The one entry it reads as; null when removed or split. */
        val entry: Entry? get() = entries.singleOrNull()
    }

    fun migrate(e: Entry): Result {
        for (c in CHANGES) {
            val at = match(e.path, c.oldSegments) ?: continue
            // under a scope, a new path after its root (plan.object.<key>. + layer.walls.order)
            fun moved(new: String, value: Any) =
                Entry(at.fill(new.split('.')).let { if (at.scope.isEmpty()) it else at.scope + it.drop(1) }, value, e.source, e.keep)
            fun now(what: String, entries: List<Entry>): Result {
                // `plymeld migrate` rewrites a file of the user's: not plymeld's own values, nor a g-code's source block
                val yours = !e.source.startsWith(ConfigFiles.BUNDLED_SOURCE) && !e.source.contains(" (in ")
                return Result(entries, "${e.key} (${e.source}): $what after plymeld ${c.lastIn}, ${c.why}; read as " +
                    entries.joinToString(" and ") { "${it.key} = \"${it.value}\"" } + (if (yours) " (`plymeld migrate` rewrites the file)" else ""))
            }
            return when (c) {
                is Renamed -> now("renamed", listOf(moved(c.new, c.convert(e.value))))
                is Split -> now("split", c.new.zip(c.convert(e.value)).map { (path, value) -> moved(path, value) })
                is Removed -> Result(emptyList(), "${e.key} (${e.source}): removed after plymeld ${c.lastIn}, ${c.why}; left out")
            }
        }
        return Result(listOf(e), null)
    }

    /** Where a path matched a change: the scope it was set under (put back before the new path), and the keys `<key>` stood for. */
    class Match(val scope: List<String>, private val keys: List<String>) {
        /** [segments] with each `<key>` the key it matched, in order. */
        fun fill(segments: List<String>): List<String> { var k = 0; return segments.map { s -> if (s == KEY) keys.getOrNull(k++) ?: s else s } }
    }

    private const val KEY = "<key>"

    /** Whether [path] is [old] (each `<key>` any key), as written or under an object's or a part's scope (for `plan.` and `job.`). */
    fun match(path: List<String>, old: List<String>): Match? {
        fun same(at: List<String>): List<String>? {
            if (at.size != old.size) return null
            val keys = ArrayList<String>()
            for (i in old.indices) if (old[i] == KEY) keys += at[i] else if (old[i] != at[i]) return null
            return keys
        }
        same(path)?.let { return Match(emptyList(), it) }
        val root = old.first()
        if (root != "plan" && root != "job" || path.size < 3 || path[0] != root || path[1] != "object") return null
        // plan.object.<key>.rest, or plan.object.<key>.part.<part>.rest: the rest is the old path after its root
        for (scopeLen in listOf(3, 5)) {
            if (path.size <= scopeLen || (scopeLen == 5 && path[3] != "part")) continue
            val rest = listOf(root) + path.drop(scopeLen)
            same(rest)?.let { return Match(path.take(scopeLen), it) }
        }
        return null
    }
}
