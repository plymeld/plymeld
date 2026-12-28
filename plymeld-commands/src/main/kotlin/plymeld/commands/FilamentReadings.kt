package plymeld.commands

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.path
import plymeld.config.ConfigFiles
import plymeld.config.Dimension
import plymeld.core.calibrate.Waves

/**
 * `plymeld calibrate filament readings PLATE.gcode [-o FILE]`: the sheet to fill in for a printed filament plate, from its
 * g-code's conditions block and cells. A table per test that reads back; so far the wave shelves: the conditions they were
 * printed at (read-only, from the conditions block: the layer height, the bore, the band and the nozzle temperature and fan the shelves printed at, the
 * waves' spacing, bead width, and speed, the gauge; the filament and tool above), and an entry per depth with its readings
 * "?" (whether the waved shelf held, how many gauge steps its free edge hangs, how many the as-laid control's does). The
 * plate's other tests are read from its page; their tables come here as they read back.
 */
class FilamentReadingsCommand : CliktCommand(name = "readings") {
    private val plate by argument("PLATE", help = "the filament plate's g-code, as `plymeld calibrate filament` wrote it").path(mustExist = true)
    private val output by option("-o", "--output", metavar = "FILE", help = "write the sheet to this TOML file (default: print it)").path()

    override fun help(context: com.github.ajalt.clikt.core.Context) =
        "Write the readings sheet for a printed filament plate: so far the wave shelves, an entry per depth with its readings '?' (whether the waved shelf held, how many of its gauge's steps the waved shelf's free edge hangs down, how many the as-laid control's does: a whole number, or past), under the conditions they were printed at, from the plate's g-code (the layer height, the bore, the band and the nozzle temperature and fan the shelves printed at, the waves' spacing, bead width, and speed, the gauge, the filament and tool: leave them as they are). Fill it in, then turn it into the wave overhangs' reach and droop share with `calibrate filament values`."

    override fun run() {
        val text = try { FilamentRecord.blank(java.nio.file.Files.readString(plate), plate.fileName.toString(), MadeBy.dateOf(plate)) }
            catch (e: IllegalArgumentException) { throw IllegalArgumentException(e.message ?: "not a filament plate") }
        output?.let { out ->
            out.parent?.let { java.nio.file.Files.createDirectories(it) }
            java.nio.file.Files.writeString(out, text)
            echo("filament plate readings to fill in -> $out: replace each \"?\", then `plymeld calibrate filament values $out`")
        } ?: echo(text, trailingNewline = false)
    }
}

/**
 * `plymeld calibrate filament values READINGS.toml [--dry-run]`: a filled-in filament plate sheet turned into values and
 * written into the config file that defines the filament: so far the wave overhangs' reach and droop share
 * (`hardware.filament.<key>.technique.wave_overhang.reach`, `.droop_share`), with the plate, its conditions (the layer
 * height, the bore, and the wave shelves' own, from the sheet), and the readings in the comment above them; recorded for
 * `plymeld journal --undo`. A sheet whose conditions are missing or disagree with themselves is refused, and so is a
 * --tool other than the plate's.
 */
class FilamentPlateValuesCommand : FilamentValuesCommand("filament plate") {
    private val sheet by argument("READINGS", help = "the filled-in readings sheet, as `plymeld calibrate filament readings` wrote it").path(mustExist = true)

    override fun help(context: com.github.ajalt.clikt.core.Context) =
        "Turn a filled-in filament plate sheet into values: so far the wave overhangs' reach (the deepest waved shelf that held with its free edge within ${Waves.HELD_STEPS} gauge step of its underside, every shallower one holding too; refused when none held or the readings are out of order) and droop share (the waved shelf's steps down over the as-laid control's at that depth, at most 1; a control past the gauge counted as the gauge's full range, an upper bound). Writes them as the filament's (hardware.filament.<key>.technique.wave_overhang.reach, .droop_share) into the config file that defines it, the plate, its conditions (the layer height, the bore, the band and the nozzle temperature and fan the shelves printed at, the waves' spacing, bead width, and speed, as the sheet carries them), and the readings in the comment above them; refused when the sheet's conditions are missing or disagree with themselves (write the sheet again from the plate's g-code), or --tool is not the plate's; prints the change, checks it, writes it, and records it for `plymeld journal --undo`."

    override fun run() {
        val r = try { FilamentRecord.values(java.nio.file.Files.readString(sheet), sheet.fileName.toString()) }
            catch (e: IllegalArgumentException) { throw IllegalArgumentException(e.message ?: "not a filled-in filament plate sheet") }
        r.report.flatMap(PrintedLines::of).forEach { echo(it) }
        val t = target(r.tool?.toIntOrNull(), r.filament)
        if (t.toolN.toString() != r.tool) throw IllegalArgumentException("the plate printed with tool ${r.tool} (its sheet's conditions); --tool says ${t.toolN}")
        fun path(k: String) = ConfigFiles.pathText(listOf("hardware", "filament", t.filament, "technique", "wave_overhang", k))
        fun head(what: String) = "Measured: the wave overhangs' $what, from a filament plate's wave shelves on '${t.machine}', tool ${t.toolN} (plymeld calibrate filament values, ${java.time.LocalDate.now()}): ${r.plate}."
        val common = listOf("Conditions: ${r.conditions}.", "Readings (depth: waved shelf held, its steps down; the as-laid control's steps down): ${r.readings}.")
        val reach = "${FilamentRecord.n(r.reachMm)} mm"
        val reachComment = listOf(head("reach")) + common + r.reachWhy
        val shareComment = listOf(head("droop share")) + common + r.droopWhy
        val before = java.nio.file.Files.readString(t.file)
        var after = TomlEdit.setWithComment(before, path("reach"), reach, reachComment)
        val share = r.droopShare?.let { FilamentRecord.n(it) }
        if (share != null) after = TomlEdit.setWithComment(after, path("droop_share"), share, shareComment)
        try { ConfigFiles.readToml(after, t.file.toString()) } catch (e: IllegalArgumentException) { error("the change would leave ${t.file} unreadable (${e.message}); nothing written") }
        val got = valueWith(t, path("reach"), reach, Dimension.LENGTH)
        check(Math.abs(got - r.reachMm) < 1e-9) { "the reach written gives $got mm, not ${r.reachMm} mm: nothing written" }
        if (share != null) {
            val gotShare = valueWith(t, path("droop_share"), share, Dimension.RATIO)
            check(Math.abs(gotShare - share.toDouble()) < 1e-9) { "the droop share written gives $gotShare, not $share: nothing written" }
        }
        val shown = TomlEdit.commentLines(reachComment) + "${path("reach")} = \"$reach\"" + listOfNotNull(TomlEdit.get(before, path("reach"))?.let { "(was \"$it\")" }) +
            (if (share == null) listOf("(droop_share not written: ${r.droopWhy.joinToString(" ")})")
            else TomlEdit.commentLines(shareComment) + "${path("droop_share")} = \"$share\"" + listOfNotNull(TomlEdit.get(before, path("droop_share"))?.let { "(was \"$it\")" }))
        commit(t, before, after, shown, "plymeld calibrate filament values ${sheet.fileName}")
    }
}

/**
 * Reading a filament plate's g-code back into the sheet to fill in, and a filled-in sheet into values. Built per test: a
 * test that reads back has a table in the sheet and its rules here; so far the wave shelves ([Waves]).
 */
object FilamentRecord {
    /** A reading of a gauge: whole steps down (0 = level with the gauge's top), or past the gauge (null). */
    const val PAST = Waves.PAST
    const val UNREAD = "?"
    val HELD = listOf("yes", "no")

    /**
     * The conditions the wave shelves were printed at, as the plate's conditions block gives them: [line] its wave_shelves
     * condition, [plateLine] its layers' (`first_layer_height = ..., layer.height = ..., ...`), and the fields the sheet
     * carries read off them ([fields], in the sheet's order: [CONDITIONS]). [boreFromBead]: the wave_shelves condition names
     * no bore, so the bore is the beads' width (the plate lays its waves the bore wide). [ownConditions]: the temperature and
     * fan are the shelves' own, a slice's wave overhangs' (the plate's form since it printed them so); false, a plate from
     * before, whose shelves printed at their band's, which the temperature and fan are.
     */
    class PlateWaves(val depthsMm: List<Double>, val line: String, val plateLine: String, val fields: Map<String, String>, val boreFromBead: Boolean, val ownConditions: Boolean = true) {
        val band: Int get() = fields.getValue("band").toInt()
        val steps: Int get() = fields.getValue("steps").toInt()
        fun f(k: String): String = fields.getValue(k)
        /** The conditions as the values' comment says them: the layer height and the bore, then the wave_shelves condition. */
        val said: String get() = "layer.height ${f("layer_height")}, bore ${f("bore")}" +
            (if (boreFromBead) " (the beads' width: the plate's conditions name no bore, and its waves were laid the bore wide)" else "") + "; $line"
    }

    /** The read-only fields of a sheet's [waves] table, the conditions the shelves were printed at, in the sheet's order. */
    val CONDITIONS = listOf("layer_height", "bore", "band", "temperature", "fan", "spacing", "bead", "speed", "steps", "step")

    /**
     * The wave shelves' conditions from the wave_shelves condition [line] and the layers' condition [plateLine] (each without
     * its leading "; "), of [where]. Refused when either does not give what the sheet carries.
     */
    fun plateWaves(line: String, plateLine: String, where: String): PlateWaves {
        fun need(re: String, what: String, form: String) = Regex(re).find(line) ?: throw IllegalArgumentException("$where: the wave shelves' conditions give no $what ('$form')")
        val d = need("""^depths ([0-9., ]+) mm""", "depths", "depths <d>, <d> mm ...")
        // the shelves' own conditions ("band <n>, the shelves at <t> C, fan <f> %"), or a plate from before, whose shelves
        // printed at their band's ("band <n> (<t> C, fan <f> %)")
        val own = Regex("""band (\d+), the shelves at (\d+) C, fan ([0-9.]+) %""").find(line)
        val b = own ?: need("""band (\d+) \((\d+) C, fan ([0-9.]+) %\)""", "band", "band <n>, the shelves at <t> C, fan <f> %")
        val g = need("""gauge (\d+) steps of ([0-9.]+) mm""", "gauge", "gauge <n> steps of <s> mm")
        val sp = need("""waves spacing ([0-9.]+) mm""", "waves' spacing", "waves spacing <s> mm")
        val bead = need("""(?:^|, )bead ([0-9.]+) mm""", "bead width", "bead <w> mm")
        val speed = need("""line\.area [0-9.]+ mm2, ([0-9.]+) mm/s""", "waves' speed", "line.area <a> mm2, <v> mm/s")
        val bore = Regex("""(?:^|, )bore ([0-9.]+) mm""").find(line)?.groupValues?.get(1)
        val layer = Regex("""(?:^|, )layer\.height = ([0-9.]+) mm""").find(plateLine)?.groupValues?.get(1)
            ?: throw IllegalArgumentException("$where: the plate's layers' conditions give no layer height ('first_layer_height = ..., layer.height = <h> mm, ...')")
        val depths = d.groupValues[1].split(',').map { it.trim().toDoubleOrNull() ?: throw IllegalArgumentException("$where: a wave shelf depth '${it.trim()}' is not a number") }
        val fields = linkedMapOf(
            "layer_height" to "$layer mm", "bore" to "${bore ?: bead.groupValues[1]} mm",
            "band" to b.groupValues[1], "temperature" to "${b.groupValues[2]} C", "fan" to "${b.groupValues[3]} %",
            "spacing" to "${sp.groupValues[1]} mm", "bead" to "${bead.groupValues[1]} mm", "speed" to "${speed.groupValues[1]} mm/s",
            "steps" to g.groupValues[1], "step" to "${g.groupValues[2]} mm")
        check(fields.keys.toList() == CONDITIONS)
        return PlateWaves(depths, line, plateLine, fields, boreFromBead = bore == null, ownConditions = own != null)
    }

    /** The wave shelves from the conditions block [cond] (its lines between the markers) of [fileName], or null (not on the plate). */
    private fun plateWaves(cond: List<String>, fileName: String): PlateWaves? {
        val line = cond.firstOrNull { it.startsWith("; wave_shelves = ") }?.removePrefix("; wave_shelves = ") ?: return null
        val layers = cond.firstOrNull { it.startsWith("; first_layer_height = ") }?.removePrefix("; ")
            ?: throw IllegalArgumentException("$fileName: its conditions give no layers ('; first_layer_height = ..., layer.height = <h> mm, ...')")
        return plateWaves(line, layers, fileName)
    }

    /**
     * The sheet for the plate in [gcode] (named [fileName], last written on [written] when known). Refused when it is not a
     * filament plate, has no test that reads back yet, or its conditions and its cells disagree.
     */
    fun blank(gcode: String, fileName: String, written: java.time.LocalDate? = null): String {
        // a long comment continued on the lines after it (`;+`, plymeld.gcode.CommentLines) read joined back; an older file as it is
        val lines = plymeld.gcode.CommentLines.lines(gcode)
        val start = lines.indexOf("; CALIBRATION_PLATE_START"); val end = lines.indexOf("; CALIBRATION_PLATE_END")
        require(start >= 0 && end > start) { "$fileName: no calibration conditions block (; CALIBRATION_PLATE_START ... _END): not a plate plymeld made" }
        val cond = lines.subList(start + 1, end)
        fun value(name: String) = cond.firstOrNull { it.startsWith("; $name = ") }?.removePrefix("; $name = ")
        require(value("plate")?.startsWith("filament") == true) { "$fileName: not a filament plate (its conditions say plate = ${value("plate")})" }
        val fil = value("filament")?.let { Regex("""^(\S+), tool (\d+), build plate (\S+)$""").find(it) }
            ?: throw IllegalArgumentException("$fileName: its conditions name no filament, tool, and build plate ('; filament = <key>, tool <n>, build plate <key>')")
        val wv = plateWaves(cond, fileName)
            ?: throw IllegalArgumentException("$fileName: the plate has none of the tests that read back yet (so far the wave shelves, --tests waves); read its other tests from its page")
        // the cells the g-code lays against the conditions: a waved shelf and its control per depth
        val cells = lines.mapNotNull { Regex("""^; CELL: (waves|as laid) (\d+)$""").find(it)?.groupValues?.let { g -> g[1] to g[2].toInt() } }.toSet()
        val problems = ArrayList<String>()
        for (k in 1..wv.depthsMm.size) for (c in listOf("waves", "as laid")) if ((c to k) !in cells) problems += "the conditions list shelf $k (${n(wv.depthsMm[k - 1])} mm), but the g-code has no '$c $k' cell"
        for ((c, k) in cells) if (k !in 1..wv.depthsMm.size) problems += "the g-code lays a '$c $k' cell; the conditions list shelves 1 to ${wv.depthsMm.size}"
        require(problems.isEmpty()) { "$fileName: the plate's conditions and its cells disagree; no sheet written:\n" + problems.joinToString("\n") { "  $it" } }
        val made = MadeBy.text(lines, written)
        val sb = StringBuilder()
        sb.append("# The filament plate's readings to fill in, from $fileName (`plymeld calibrate filament readings`).\n")
        sb.append("# So far the wave shelves read back (the plate's other tests: from its page). How to read them: each depth is a pair, shallowest at the left;\n")
        sb.append("# in each pair the shelf left of the gauge is the waved one (marked ${Waves.WAVED}), the one right of it the as-laid control (marked ${Waves.CONTROL}). Look from\n")
        sb.append("# the front (the gauges' side) with your eye at the shelves' height, not from above, and sight each shelf's free edge against the gauge beside\n")
        sb.append("# it. Count the gauge's steps down from its top: its top is level with a shelf's underside as laid, so an edge level with it is 0, one within\n")
        sb.append("# the first step 1, and so on (${wv.steps} steps of ${wv.f("step")}, every other one cut back, so each is told from the next); $PAST if the edge is below the\n")
        sb.append("# last step, or the shelf fell apart. Per depth, replace every \"?\": waved_held with yes or no (the waved shelf stands, joined to the spine, its\n")
        sb.append("# beads laid side by side); waved_down with the waved shelf's steps, as_laid_down with the control's. `plymeld calibrate filament values` refuses a sheet with a \"?\" left.\n")
        sb.append("# The [waves] table's lines before the shelves are the conditions the shelves were printed at, from the plate's g-code (its conditions, and\n")
        sb.append("# read off them: ${CONDITIONS.joinToString(", ")}" + (if (wv.boreFromBead) "; the bore is the beads' width, as the plate's conditions name no bore" else "") +
            "), and the filament and tool above: leave them as they are. `values` writes them beside the values, and refuses a sheet whose conditions disagree with themselves or are missing.\n")
        sb.append("plate = \"${q("$fileName, ${made?.let { "made by $it, " } ?: ""}filament ${fil.groupValues[1]}, tool ${fil.groupValues[2]}, build plate ${fil.groupValues[3]}")}\"\n")
        sb.append("filament = \"${fil.groupValues[1]}\"\ntool = \"${fil.groupValues[2]}\"\n")
        sb.append("printed = \"\"\nread = \"\"\n")
        sb.append("\n[waves]\n")
        sb.append("conditions = \"${q(wv.line)}\"\n")
        sb.append("plate_conditions = \"${q(wv.plateLine)}\"\n")
        for ((k, v) in wv.fields) sb.append("$k = \"${q(v)}\"\n")
        for ((k, d) in wv.depthsMm.withIndex()) {
            sb.append("\n[waves.shelf.${k + 1}]\n")
            sb.append("depth = \"${n(d)} mm\"\nwaved_held = \"$UNREAD\"\nwaved_down = \"$UNREAD\"\nas_laid_down = \"$UNREAD\"\nnotes = \"\"\n")
        }
        val text = TomlEdit.wrapComments(sb.toString().split("\n")).joinToString("\n")   // its notes wrapped as the config files' own are
        val back = parse(text, fileName, unreadAllowed = true)
        check(back.shelves.size == wv.depthsMm.size && back.shelves.all { it.held == null && it.wavedDown == null && it.asLaidDown == null } && back.waves.fields == wv.fields &&
            back.filament == fil.groupValues[1] && back.tool == fil.groupValues[2]) { "the sheet written does not read back" }
        return text
    }

    /** A gauge reading: whole steps down, [Int.MAX_VALUE] = past the gauge; null = not read ("?"). */
    class Shelf(val index: Int, val depthMm: Double, val held: Boolean?, val wavedDown: Int?, val asLaidDown: Int?, val notes: String)
    /** A sheet: its plate, the filament and tool it printed, the conditions the wave shelves were printed at, and the shelves' readings. */
    class Sheet(val plate: String, val filament: String, val tool: String, val waves: PlateWaves, val shelves: List<Shelf>)

    /**
     * Reads a sheet. Refused (IllegalArgumentException, every problem listed) when it is not one, its conditions are missing
     * or disagree with themselves (a field, a shelf's depth, the filament or the tool not what the conditions and the plate
     * line give), or a reading is missing (unless [unreadAllowed]) or not a reading.
     */
    fun parse(text: String, name: String, unreadAllowed: Boolean = false): Sheet {
        val entries = try { ConfigFiles.readToml(text, name) } catch (e: IllegalArgumentException) { throw IllegalArgumentException("$name: not TOML: ${e.message}") }
        fun top(vararg k: String) = entries.firstOrNull { it.path == k.toList() }?.value?.toString()?.trim()
        fun at(vararg k: String) = entries.firstOrNull { it.path == k.toList() }?.source ?: name
        val plate = top("plate") ?: throw IllegalArgumentException("$name: no 'plate = ...' line: not a filament plate readings sheet (`plymeld calibrate filament readings` writes one)")
        if (entries.none { it.path.firstOrNull() == "waves" }) throw IllegalArgumentException("$name: no [waves] table: not a filament plate readings sheet with the wave shelves")
        val again = "write the sheet again from the plate's g-code (`plymeld calibrate filament readings PLATE.gcode -o FILE`) and copy the readings over"
        // the conditions the shelves were printed at: all there, and each field what the conditions give
        val missing = (listOf("conditions", "plate_conditions") + CONDITIONS).filter { top("waves", it) == null }
        if (missing.isNotEmpty()) throw IllegalArgumentException("$name: its [waves] table does not carry the conditions the shelves were printed at " +
            "(no ${missing.joinToString()} line${if (missing.size > 1) "s" else ""}): $again")
        val wv = try { plateWaves(top("waves", "conditions")!!, top("waves", "plate_conditions")!!, name) }
            catch (e: IllegalArgumentException) { throw IllegalArgumentException("${e.message}: the conditions are the plate's; $again") }
        val problems = ArrayList<String>()
        for (k in CONDITIONS) top("waves", k)!!.let { got -> if (got != wv.f(k))
            problems += "[waves] $k is '$got' (${at("waves", k)}), but its conditions give ${wv.f(k)}: the conditions are the plate's, leave them as they are (or $again)" }
        val fil = Regex("""filament (\S+), tool (\d+)""").findAll(plate).lastOrNull()
        if (fil == null) problems += "the plate line names no filament and tool ('..., filament <key>, tool <n>, ...'): $again"
        else for ((k, want) in listOf("filament" to fil.groupValues[1], "tool" to fil.groupValues[2])) when (val got = top(k)) {
            null -> problems += "no $k line (the plate line's: $want)"
            want -> {}
            else -> problems += "$k is '$got' (${at(k)}), but the plate line gives $want: the plate printed with it, leave it as it is"
        }
        val steps = wv.steps
        val byShelf = entries.filter { it.path.size == 4 && it.path[0] == "waves" && it.path[1] == "shelf" }.groupBy { it.path[2].toIntOrNull() }
        if (byShelf.containsKey(null)) problems += "a [waves.shelf.<n>] table whose n is not a number"
        val shelves = byShelf.filterKeys { it != null }.toSortedMap(compareBy { it }).map { (k, es) ->
            val v = es.associate { it.path[3] to it.value.toString().trim().lowercase() }
            fun src(f: String) = es.firstOrNull { it.path[3] == f }?.source ?: name
            val depth = v["depth"]?.removeSuffix("mm")?.trim()?.toDoubleOrNull() ?: run { problems += "shelf $k has no depth (the sheet's depths are the plate's: write the sheet again with `plymeld calibrate filament readings`)"; 0.0 }
            val held = when (val h = v["waved_held"]) {
                null -> { problems += "shelf $k has no waved_held line"; null }
                UNREAD -> { if (!unreadAllowed) problems += "shelf $k's waved_held is not read yet ('?', ${src("waved_held")}): write yes or no"; null }
                "yes" -> true; "no" -> false
                else -> { problems += "shelf $k: waved_held '$h' is not yes or no (${src("waved_held")})"; null }
            }
            fun down(f: String): Int? = when (val d = v[f]) {
                null -> { problems += "shelf $k has no $f line"; null }
                UNREAD -> { if (!unreadAllowed) problems += "shelf $k's $f is not read yet ('?', ${src(f)}): write the steps down, 0 to $steps, or $PAST"; null }
                PAST -> Int.MAX_VALUE
                else -> d.toIntOrNull()?.takeIf { it in 0..steps } ?: run { problems += "shelf $k: $f '$d' is not 0 to $steps steps or $PAST (${src(f)})"; null }
            }
            Shelf(k!!, depth, held, down("waved_down"), down("as_laid_down"), v["notes"] ?: "")
        }
        if (shelves.isEmpty()) problems += "no [waves.shelf.<n>] tables"
        if (shelves.map { it.depthMm }.zipWithNext().any { (a, b) -> b <= a }) problems += "the shelves' depths do not rise with their numbers (${shelves.joinToString { n(it.depthMm) }} mm): the depths are the plate's, write the sheet again"
        else if (shelves.isNotEmpty() && (shelves.size != wv.depthsMm.size || shelves.zip(wv.depthsMm).any { (s, d) -> Math.abs(s.depthMm - d) > 1e-9 }))
            problems += "the shelves' depths (${shelves.joinToString { n(it.depthMm) }} mm) are not the conditions' (${wv.depthsMm.joinToString { n(it) }} mm): the depths are the plate's; $again"
        if (problems.isNotEmpty()) throw IllegalArgumentException("$name: " + (if (problems.size == 1) problems[0] else "${problems.size} problems:\n" + problems.joinToString("\n") { "  $it" }))
        return Sheet(plate, fil!!.groupValues[1], fil.groupValues[2], wv, shelves)
    }

    class Result(val plate: String, val filament: String?, val tool: String?, val conditions: String, val readings: String,
                 val reachMm: Double, val reachWhy: List<String>, val droopShare: Double?, val droopWhy: List<String>, val report: List<String>)

    /**
     * The filled-in sheet [text] (named [name]) as the wave overhangs' values. Reach: the deepest waved shelf that held with
     * its free edge within [Waves.HELD_STEPS] gauge step of its underside, every shallower one holding too (all held: the
     * deepest, a lower bound). Refused when the shallowest did not, or a deeper shelf holds where a shallower one did not
     * (out of order). Droop share at the reach's depth: the waved shelf's steps down over the as-laid control's, at most 1;
     * a control past the gauge counted as the gauge's full range (the share then an upper bound); a control level with
     * the gauge gives none (nothing to compare against) unless the waved shelf hung (then 1).
     */
    fun values(text: String, name: String): Result {
        val sh = parse(text, name)
        fun d(s: Shelf) = "${n(s.depthMm)} mm"
        fun steps(v: Int) = if (v == Int.MAX_VALUE) PAST else "$v"
        val readings = sh.shelves.joinToString("; ") { s -> "${d(s)}: ${if (s.held == true) "yes" else "no"}, ${steps(s.wavedDown!!)}; ${steps(s.asLaidDown!!)}" }
        fun ok(s: Shelf) = s.held == true && s.wavedDown!! <= Waves.HELD_STEPS
        val held = sh.shelves.map(::ok)
        val firstFail = held.indexOf(false)
        if (firstFail >= 0) held.withIndex().firstOrNull { it.index > firstFail && it.value }?.let { late ->
            throw IllegalArgumentException("$name: the readings are out of order: shelf ${late.index + 1} (${d(sh.shelves[late.index])}) held within ${Waves.HELD_STEPS} step, " +
                "but the shallower shelf ${firstFail + 1} (${d(sh.shelves[firstFail])}) did not; a shallower shelf holds at least as well. Look at both again (the depths run shallow to deep, left to right), or print the plate again")
        }
        if (firstFail == 0) throw IllegalArgumentException("$name: no waved shelf held within ${Waves.HELD_STEPS} step of its underside: even the shallowest, ${d(sh.shelves[0])}, " +
            "${if (sh.shelves[0].held != true) "did not hold" else "hung ${steps(sh.shelves[0].wavedDown!!)} steps"}. The waves' reach is under ${d(sh.shelves[0])} on this plate: a plate with shallower shelves (--wave-depths) measures it")
        val at = if (firstFail < 0) sh.shelves.last() else sh.shelves[firstFail - 1]
        val all = firstFail < 0
        val reachWhy = listOf("Reach: the deepest waved shelf held with its free edge within ${Waves.HELD_STEPS} gauge step (${sh.waves.f("step")}) of its underside, every shallower one too: ${d(at)}" +
            (if (all) " (at least: every shelf held; a plate with deeper shelves, --wave-depths, may read further)." else "; the next, ${d(sh.shelves[firstFail])}, did not."))
        val w = at.wavedDown!!; val c = at.asLaidDown!!
        val past = c == Int.MAX_VALUE
        val cSteps = if (past) sh.waves.steps else c
        val (share, droopWhy) = when {
            cSteps == 0 && w == 0 -> null to listOf("Droop share: not measured: at ${d(at)} neither the waved shelf nor its as-laid control hung below the gauge's top, so there is no droop to share.")
            cSteps == 0 -> 1.0 to listOf("Droop share: at ${d(at)} the waved shelf hung $w step(s), the as-laid control none: 1 (no better than as laid).")
            else -> Math.min(1.0, w.toDouble() / cSteps) to listOf("Droop share: at ${d(at)} the waved shelf hung $w step(s), the as-laid control " +
                (if (past) "past the gauge: its full range, ${sh.waves.steps} steps, stands in, so the share is an upper bound" else "$c") +
                ": ${n(Math.min(1.0, w.toDouble() / cSteps))}" + (if (w > cSteps) " (at most 1)" else "") + ".")
        }
        val wv = sh.waves
        val band = if (wv.ownConditions) "Measured at ${wv.f("temperature")}, fan ${wv.f("fan")}, a slice's wave overhangs' (the filament's print temperature and part fan), in band ${wv.band}; the plate's other bands carry no wave shelves."
            else "Measured at band ${wv.band}'s ${wv.f("temperature")}, fan ${wv.f("fan")} (a plate from before the shelves printed at a slice's conditions: the band nearest the filament's print temperature with room for the gauge); the plate's other bands carry no wave shelves."
        val report = listOf("filament plate values from ${sh.plate}:", "  ${reachWhy[0]}", "  ${droopWhy[0]}", "  $band",
            "  Printed at layer.height ${wv.f("layer_height")}, bore ${wv.f("bore")}${if (wv.boreFromBead) " (the beads' width)" else ""}, waves ${wv.f("spacing")} apart, ${wv.f("bead")} beads at ${wv.f("speed")}.")
        return Result(sh.plate, sh.filament, sh.tool, wv.said, readings, at.depthMm, reachWhy + band, share, droopWhy + band, report)
    }

    /** [s] with its backslashes and double quotes escaped for a TOML string. */
    private fun q(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

    fun n(v: Double): String = java.math.BigDecimal(v).setScale(3, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
}
