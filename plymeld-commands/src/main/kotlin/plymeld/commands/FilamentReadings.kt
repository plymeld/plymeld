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
 * waves' spacing, fronts, bead width, and speed, the gauge, which shelves have a control; the filament and tool above), and an
 * entry per shelf's reach with its readings "?" (whether the waved shelf held, where its free edge stands on the gauge,
 * steps down or up from its 0, and, where the shelf has one, where the as-laid control's does; on a plate from before the
 * gauge read up, steps down only). The plate's other tests are read
 * from its page; their tables come here as they read back.
 */
class FilamentReadingsCommand : CliktCommand(name = "readings") {
    private val plate by argument("PLATE", help = "the filament plate's g-code, as `plymeld calibrate filament` wrote it").path(mustExist = true)
    private val output by option("-o", "--output", metavar = "FILE", help = "write the sheet to this TOML file (default: print it)").path()

    override fun help(context: com.github.ajalt.clikt.core.Context) =
        "Write the readings sheet for a printed filament plate: so far the wave shelves, an entry per shelf's reach with its readings '?' (whether the waved shelf held; where the waved shelf's free edge stands on its gauge, and, where the shelf has an as-laid control, where the control's does: 0, steps down or up from the gauge's 0 such as '2 down' or '1 up', '${Waves.FAILED}' for a shelf that fell apart or hangs below the last step down, or '${Waves.ABOVE}' for one curled above the last step up), under the conditions they were printed at, from the plate's g-code (the layer height, the bore, the band and the nozzle temperature and fan the shelves printed at, the waves' spacing, fronts, bead width, and speed, the gauge, which shelves have a control, the filament and tool: leave them as they are). Fill it in, then turn it into the filament's wave overhang reach (and, with a control, droop share) with `calibrate filament values`."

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
 * written into the config file that defines the filament: so far the wave overhangs' reach and, where a shelf at or below
 * it has an as-laid control, the droop share (`hardware.filament.<key>.technique.wave_overhang.reach`, `.droop_share`);
 * where every waved shelf held, the next plate of longer shelves to make, with the plate, its conditions (the layer
 * height, the bore, and the wave shelves' own, from the sheet), the readings, and the largest curl within the reach in the
 * comment above them; recorded for
 * `plymeld journal --undo`. A sheet whose conditions are missing or disagree with themselves is refused, and so is a
 * --tool other than the plate's.
 */
class FilamentPlateValuesCommand : FilamentValuesCommand("filament plate") {
    private val sheet by argument("READINGS", help = "the filled-in readings sheet, as `plymeld calibrate filament readings` wrote it").path(mustExist = true)

    override fun help(context: com.github.ajalt.clikt.core.Context) =
        "Turn a filled-in filament plate sheet into values: so far the wave overhangs' reach (the longest-reaching waved shelf that held with its free edge within ${Waves.HELD_STEPS} gauge step of its underside either way, a sag or a curl, every shorter one holding too; refused when none held or the readings are out of order) and droop share (the waved shelf's steps down at the reach over the as-laid control's, at most 1, a curl no droop: the control at the reach, else the longest at a shorter reach, an upper bound; not written where no shelf at or below the reach has a control, as on a plate made without --wave-controls; a control that failed counted as the gauge's full range down, an upper bound). Where every waved shelf held, it prints the next plate's command: the wave shelves alone from the longest that held to three times it (--wave-reaches), or the longest of those that fit the bed. Writes them as the filament's (hardware.filament.<key>.technique.wave_overhang.reach, .droop_share) into the config file that defines it, the plate, its conditions (the layer height, the bore, the band and the nozzle temperature and fan the shelves printed at, the waves' spacing, fronts, bead width, and speed, as the sheet carries them), the readings, and the largest curl within the reach in the comment above them (a sheet of a plate whose gauge reads down only is read as steps down, the comment saying a curl was not read); refused when the sheet's conditions are missing or disagree with themselves (write the sheet again from the plate's g-code), or --tool is not the plate's; prints the change, checks it, writes it, and records it for `plymeld journal --undo`."

    override fun run() {
        val r = try { FilamentRecord.values(java.nio.file.Files.readString(sheet), sheet.fileName.toString()) }
            catch (e: IllegalArgumentException) { throw IllegalArgumentException(e.message ?: "not a filled-in filament plate sheet") }
        r.report.flatMap(PrintedLines::of).forEach { echo(it) }
        val t = target(r.tool?.toIntOrNull(), r.filament)
        if (t.toolN.toString() != r.tool) throw IllegalArgumentException("the plate printed with tool ${r.tool} (its sheet's conditions); --tool says ${t.toolN}")
        r.nextReachesMm?.let { nextPlate(r, t, it).forEach { l -> echo(l) } }
        fun path(k: String) = ConfigFiles.pathText(listOf("hardware", "filament", t.filament, "technique", "wave_overhang", k))
        fun head(what: String) = "Measured: the wave overhangs' $what, from a filament plate's wave shelves on '${t.machine}', tool ${t.toolN} (plymeld calibrate filament values, ${java.time.LocalDate.now()}): ${r.plate}."
        val common = listOf("Conditions: ${r.conditions}.", "Readings (${r.readingsForm}): ${r.readings}.")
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

    /**
     * Where every waved shelf held: the next plate, the wave shelves alone at [reaches] (from the longest that held to three
     * times it), as a command to run as printed: this command's config (-cf, -cv as given), the machine, tool, filament, and
     * build plate the sheet's plate printed with, its g-code beside the sheet's plate, named for it (waves.gcode's
     * waves-longer.gcode). Each set is made here (to a scratch folder, then removed) to see it fits the bed: where the five
     * do not, the longest that do, said; where none longer than the longest that held fits, said; a plate refused for any
     * other reason, the refusal said beside the command.
     */
    private fun nextPlate(r: FilamentRecord.Result, t: Target, reaches: List<Double>): List<String> {
        val buildPlate = Regex("""build plate (\S+)""").findAll(r.plate).lastOrNull()?.groupValues?.get(1)
        val stem = r.plate.substringBefore(',').trim().substringBeforeLast('.').ifEmpty { "filament" }
        val out = sheet.toAbsolutePath().parent.resolve("$stem-longer.gcode")
        fun args(ds: List<Double>, o: String) = buildList {
            for (f in configFiles) { add("-cf"); add(f) }
            for (v in configValues) { add("-cv"); add(v) }
            add("--machine"); add(t.machine); add("--tool"); add(t.toolN.toString()); add("--filament"); add(t.filament)
            buildPlate?.let { add("--plate"); add(it) }
            add("--tests"); add("waves"); add("--wave-reaches"); add(ds.joinToString(",") { FilamentRecord.n(it) }); add("-o"); add(o)
        }
        fun command(ds: List<Double>) = "`plymeld calibrate filament ${args(ds, out.toString()).joinToString(" ") { PressureAdvanceRecord.shell(it) }}`"
        val scratch = java.nio.file.Files.createTempDirectory("plymeld-next-waves")
        try {
            // the longest set that fits: the five, then fewer, the longest dropped each time
            var refused: String? = null
            for (k in reaches.size downTo 2) {
                val lines = ArrayList<String>()
                val status = Commands.invoke(listOf("calibrate", "filament") + args(reaches.take(k), scratch.resolve("next.gcode").toString()), { lines += it }, { lines += it })
                if (status == 0) {
                    val ds = reaches.take(k)
                    val said = "  next, longer shelves: every waved shelf held, so the reach is at least ${FilamentRecord.n(r.reachMm)} mm; a plate of the wave shelves alone from it to three times it"
                    return if (k == reaches.size) listOf("$said, ${ds.joinToString(", ") { FilamentRecord.n(it) }} mm:", "    ${command(ds)}")
                        else listOf("$said would not fit this bed (${reaches.drop(k).joinToString(", ") { FilamentRecord.n(it) }} mm do not): the longest that do, ${ds.joinToString(", ") { FilamentRecord.n(it) }} mm:",
                            "    ${command(ds)}")
                }
                val text = lines.joinToString(" ")
                if ("does not fit this machine" !in text) { refused = lines.lastOrNull { it.isNotBlank() }?.removePrefix("plymeld: ") ?: "status $status"; break }
            }
            return if (refused != null) listOf("  next, longer shelves: every waved shelf held, so the reach is at least ${FilamentRecord.n(r.reachMm)} mm; a plate of the wave shelves alone from it to three times it, " +
                "${reaches.joinToString(", ") { FilamentRecord.n(it) }} mm (refused here as it stands: $refused):", "    ${command(reaches)}")
            else listOf("  next: every waved shelf held, so the reach is at least ${FilamentRecord.n(r.reachMm)} mm; no plate of shelves longer than ${FilamentRecord.n(r.reachMm)} mm fits this bed, so this plate cannot read further on it")
        } finally {
            java.nio.file.Files.walk(scratch).use { w -> w.sorted(Comparator.reverseOrder()).forEach { java.nio.file.Files.deleteIfExists(it) } }
        }
    }
}

/**
 * Reading a filament plate's g-code back into the sheet to fill in, and a filled-in sheet into values. Built per test: a
 * test that reads back has a table in the sheet and its rules here; so far the wave shelves ([Waves]).
 */
object FilamentRecord {
    const val UNREAD = "?"
    val HELD = listOf("yes", "no")
    /**
     * A reading (steps from the gauge's 0, signed: below it negative, a sag; above it positive, a curl) of a shelf that
     * failed: it fell apart, or hangs below the gauge's last step down ([Waves.FAILED]).
     */
    const val FAILED = Int.MIN_VALUE
    /** A reading above the gauge's last step up ([Waves.ABOVE]). */
    const val ABOVE = Int.MAX_VALUE

    /**
     * The conditions the wave shelves were printed at, as the plate's conditions block gives them: [line] its wave_shelves
     * condition, [plateLine] its layers' (`first_layer_height = ..., layer.height = ..., ...`), and the fields the sheet
     * carries read off them ([fields], in the sheet's order: [CONDITIONS], or [CONDITIONS_DOWN_ONLY]). [boreFromBead]: the
     * wave_shelves condition names no bore, so the bore is the beads' width (the plate lays its waves the bore wide).
     * [ownConditions]: the temperature and fan are the shelves' own, a slice's wave overhangs' (the plate's form since it
     * printed them so); false, a plate from before, whose shelves printed at their band's, which the temperature and fan are.
     * [upSteps]: the gauge's steps up from the shelves' underside; null, a plate from before its gauge read up (its readings
     * down only, a curl read 0). [controls]: per shelf, whether it has an as-laid control (a plate from before the controls
     * could be left out: every one).
     */
    class PlateWaves(val reachesMm: List<Double>, val line: String, val plateLine: String, val fields: Map<String, String>, val boreFromBead: Boolean, val ownConditions: Boolean = true,
                     val upSteps: Int? = null, val controls: List<Boolean> = reachesMm.map { true }) {
        val band: Int get() = fields.getValue("band").toInt()
        /** The gauge's steps down from the shelves' underside. */
        val steps: Int get() = (fields["steps_down"] ?: fields.getValue("steps")).toInt()
        /** Whether the gauge reads down only (a plate from before its steps up): the sheet's readings are then steps down. */
        val downOnly: Boolean get() = upSteps == null
        fun f(k: String): String = fields.getValue(k)
        /** Whether the plate's conditions do not say how the fronts were laid (a plate from before they did): each a path of its own, all one way. */
        val frontsBefore: Boolean get() = "fronts" !in fields
        /** How the fronts were laid, said. */
        val fronts: String get() = if (frontsBefore) FRONTS_BEFORE else f("fronts") + (if (f("front_spacing") == AT_SPACING) "" else ", ${f("front_spacing")}")
        /** The conditions as the values' comment says them: the layer height and the bore, then the wave_shelves condition. */
        val said: String get() = "layer.height ${f("layer_height")}, bore ${f("bore")}" +
            (if (boreFromBead) " (the beads' width: the plate's conditions name no bore, and its waves were laid the bore wide)" else "") +
            (if (frontsBefore) "; the waves' fronts $FRONTS_BEFORE" else "") + "; $line"
    }

    /** How a plate whose conditions do not say so laid its waves' fronts. */
    const val FRONTS_BEFORE = "separate, all laid one way (the plate's conditions do not say: a plate from before they did)"

    /** The read-only fields of a sheet's [waves] table, the conditions the shelves were printed at, in the sheet's order. */
    val CONDITIONS = listOf("layer_height", "bore", "band", "temperature", "fan", "spacing", "fronts", "front_spacing", "bead", "speed", "steps_down", "steps_up", "step", "controls")
    /**
     * The fields of how the waves' fronts were laid: joined or separate, and the shelves whose fronts lie closer than the
     * spacing with how far apart (or [AT_SPACING]: none). A plate from before its conditions said so has neither
     * ([PlateWaves.frontsBefore]).
     */
    val FRONTS = listOf("fronts", "front_spacing")
    const val AT_SPACING = "the spacing"
    /** The same of a plate from before its gauge read up: its steps down only (and every shelf with a control). */
    val CONDITIONS_DOWN_ONLY = listOf("layer_height", "bore", "band", "temperature", "fan", "spacing", "bead", "speed", "steps", "step")
    /** A shelf's readings in the sheet: where the waved shelf's free edge stands, and the control's (down or up from the gauge's 0; a shelf without a control has none). */
    val READINGS = listOf("waved_steps", "as_laid_steps")
    /** The same of a plate from before its gauge read up: steps down only. */
    val READINGS_DOWN_ONLY = listOf("waved_down", "as_laid_down")

    /**
     * The wave shelves' conditions from the wave_shelves condition [line] and the layers' condition [plateLine] (each without
     * its leading "; "), of [where]. Refused when either does not give what the sheet carries.
     */
    fun plateWaves(line: String, plateLine: String, where: String): PlateWaves {
        fun need(re: String, what: String, form: String) = Regex(re).find(line) ?: throw IllegalArgumentException("$where: the wave shelves' conditions give no $what ('$form')")
        // the shelves' reaches ("reaches <r>, <r> mm"; a plate from before called them depths)
        val d = need("""^(?:reaches|depths) ([0-9., ]+) mm""", "reaches", "reaches <r>, <r> mm ...")
        // the shelves' own conditions ("band <n>, the shelves at <t> C, fan <f> %"), or a plate from before, whose shelves
        // printed at their band's ("band <n> (<t> C, fan <f> %)")
        val own = Regex("""band (\d+), the shelves at (\d+) C, fan ([0-9.]+) %""").find(line)
        val b = own ?: need("""band (\d+) \((\d+) C, fan ([0-9.]+) %\)""", "band", "band <n>, the shelves at <t> C, fan <f> %")
        val g = need("""gauge (\d+) steps of ([0-9.]+) mm""", "gauge", "gauge <n> steps of <s> mm")
        // its steps up ("gauge <n> steps of <s> mm down (...) and <u> up"); a plate from before its gauge read up has none
        val up = Regex("""gauge \d+ steps of [0-9.]+ mm down \([^)]*\) and (\d+) up""").find(line)?.groupValues?.get(1)
        val sp = need("""waves spacing ([0-9.]+) mm""", "waves' spacing", "waves spacing <s> mm")
        // how the fronts were laid ("waves spacing <s> mm, fronts joined (laid <s> mm apart at <r> mm, ...)"); a plate from before gives none
        val fr = Regex("""waves spacing [0-9.]+ mm, fronts (joined|separate)(?: \(laid ([^)]+)\))?""").find(line)
        val bead = need("""(?:^|, )bead ([0-9.]+) mm""", "bead width", "bead <w> mm")
        val speed = need("""line\.area [0-9.]+ mm2, ([0-9.]+) mm/s""", "waves' speed", "line.area <a> mm2, <v> mm/s")
        val bore = Regex("""(?:^|, )bore ([0-9.]+) mm""").find(line)?.groupValues?.get(1)
        val layer = Regex("""(?:^|, )layer\.height = ([0-9.]+) mm""").find(plateLine)?.groupValues?.get(1)
            ?: throw IllegalArgumentException("$where: the plate's layers' conditions give no layer height ('first_layer_height = ..., layer.height = <h> mm, ...')")
        val reaches = d.groupValues[1].split(',').map { it.trim().toDoubleOrNull() ?: throw IllegalArgumentException("$where: a wave shelf's reach '${it.trim()}' is not a number") }
        // which shelves have an as-laid control: "; no as-laid controls", "; an as-laid control marked C at <r>, <r> mm only", or
        // (every one, and a plate from before the controls could be left out) neither
        val some = Regex("""; an as-laid control marked \w+ at ([0-9., ]+) mm only""").find(line)?.groupValues?.get(1)
            ?.split(',')?.map { it.trim().toDoubleOrNull() ?: throw IllegalArgumentException("$where: a wave shelf control's reach '${it.trim()}' is not a number") }
        some?.firstOrNull { c -> reaches.none { Math.abs(it - c) < 1e-9 } }?.let { throw IllegalArgumentException("$where: the wave shelves' conditions give a control at ${n(it)} mm, not one of their reaches") }
        val controls = when {
            "; no as-laid controls" in line -> reaches.map { false }
            some != null -> reaches.map { r -> some.any { Math.abs(it - r) < 1e-9 } }
            else -> reaches.map { true }
        }
        val fields = LinkedHashMap(linkedMapOf(
            "layer_height" to "$layer mm", "bore" to "${bore ?: bead.groupValues[1]} mm",
            "band" to b.groupValues[1], "temperature" to "${b.groupValues[2]} C", "fan" to "${b.groupValues[3]} %",
            "spacing" to "${sp.groupValues[1]} mm") + (if (fr == null) emptyMap() else mapOf("fronts" to fr.groupValues[1], "front_spacing" to fr.groupValues[2].ifEmpty { AT_SPACING })) + linkedMapOf(
            "bead" to "${bead.groupValues[1]} mm", "speed" to "${speed.groupValues[1]} mm/s"))
        // (a gauge that reads down only is from before the fronts were said)
        if (up == null && fr != null) throw IllegalArgumentException("$where: the wave shelves' conditions say how the fronts were laid on a gauge that reads down only: not a plate plymeld made")
        if (up != null) { fields["steps_down"] = g.groupValues[1]; fields["steps_up"] = up } else fields["steps"] = g.groupValues[1]
        fields["step"] = "${g.groupValues[2]} mm"
        if (up != null) fields["controls"] = controlsSaid(reaches, controls)
        else if (controls.any { !it }) throw IllegalArgumentException("$where: the wave shelves' conditions leave controls out on a gauge that reads down only: not a plate plymeld made")
        check(fields.keys.toList() == (if (up == null) CONDITIONS_DOWN_ONLY else if (fr == null) CONDITIONS - FRONTS else CONDITIONS))
        return PlateWaves(reaches, line, plateLine, fields, boreFromBead = bore == null, ownConditions = own != null, upSteps = up?.toInt(), controls = controls)
    }

    /** The shelves with a control, as the sheet's controls field says it: none, all, or their reaches ("4, 8 mm"). */
    fun controlsSaid(reachesMm: List<Double>, controls: List<Boolean>): String = when {
        controls.none { it } -> Waves.CONTROLS_NONE
        controls.all { it } -> Waves.CONTROLS_ALL
        else -> reachesMm.filterIndexed { k, _ -> controls[k] }.joinToString(", ") { n(it) } + " mm"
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
        // the cells the g-code lays against the conditions: a waved shelf per reach, and its control where it has one
        val cells = lines.mapNotNull { Regex("""^; CELL: (waves|as laid) (\d+)$""").find(it)?.groupValues?.let { g -> g[1] to g[2].toInt() } }.toSet()
        val problems = ArrayList<String>()
        for (k in 1..wv.reachesMm.size) for (c in listOf("waves", "as laid")) {
            val want = c == "waves" || wv.controls[k - 1]
            if (want && (c to k) !in cells) problems += "the conditions list shelf $k (${n(wv.reachesMm[k - 1])} mm)${if (c == "as laid") " with a control" else ""}, but the g-code has no '$c $k' cell"
            if (!want && (c to k) in cells) problems += "the conditions give shelf $k (${n(wv.reachesMm[k - 1])} mm) no control, but the g-code lays an '$c $k' cell"
        }
        for ((c, k) in cells) if (k !in 1..wv.reachesMm.size) problems += "the g-code lays a '$c $k' cell; the conditions list shelves 1 to ${wv.reachesMm.size}"
        require(problems.isEmpty()) { "$fileName: the plate's conditions and its cells disagree; no sheet written:\n" + problems.joinToString("\n") { "  $it" } }
        val made = MadeBy.text(lines, written)
        val sb = StringBuilder()
        sb.append("# The filament plate's readings to fill in, from $fileName (`plymeld calibrate filament readings`).\n")
        sb.append("# So far the wave shelves read back (the plate's other tests: from its page). How to read them: each reach is a pair, the shortest at the left;\n")
        sb.append("# in each pair the shelf left of the gauge is the waved one (marked ${Waves.WAVED})" + when {
            wv.controls.all { it } -> ", the one right of it the as-laid control (marked ${Waves.CONTROL})"
            wv.controls.none { it } -> " (this plate has no as-laid controls: no droop share is read from it)"
            else -> ", the one right of it the as-laid control (marked ${Waves.CONTROL}) where the pair has one (at ${wv.f("controls")})"
        } + ". Look from\n")
        sb.append("# the front (the gauges' side) with your eye at the shelves' height, not from above, and sight the underside of each shelf's free edge against\n")
        if (wv.downOnly) {
            // a plate from before its gauge read up: the gauge's top is its 0, and its readings are steps down
            sb.append("# the gauge beside it. Count the gauge's steps down from its top: its top is level with a shelf's underside as laid, so an edge level with it is 0,\n")
            sb.append("# one within the first step 1, and so on (${wv.steps} steps of ${wv.f("step")}, every other one cut back, so each is told from the next); ${Waves.FAILED} if the edge is\n")
            sb.append("# below the last step, or the shelf fell apart. This plate's gauge reads down only (a plate from before the gauge read up): an edge that curled up reads 0.\n")
            sb.append("# Per reach, replace every \"?\": waved_held with yes or no (the waved shelf stands, joined to the spine, its beads laid side by side);\n")
            sb.append("# waved_down with the waved shelf's steps, as_laid_down with the control's. `plymeld calibrate filament values` refuses a sheet with a \"?\" left.\n")
        } else {
            sb.append("# the gauge beside it. The gauge's 0 is its shoulder, where the post narrows: level with a shelf's underside as laid. Count its steps from the\n")
            sb.append("# shoulder and say which way: an edge level with it is 0; one that sags, \"1 ${Waves.DOWN}\" within the first step below it, \"2 ${Waves.DOWN}\" within the second, and so\n")
            sb.append("# on (${wv.steps} steps down); one that curls up, \"1 ${Waves.UP}\" within the first step above it (${wv.upSteps} steps up, where the post is narrower). Every step\n")
            sb.append("# is ${wv.f("step")}, every other one cut back, the first each way cut, so each is told from the next. \"${Waves.FAILED}\" for a shelf that fell apart or hangs below\n")
            sb.append("# the last step down; \"${Waves.ABOVE}\" for one that curled above the last step up. Per reach, replace every \"?\": waved_held with yes or no (the waved shelf stands, joined to the\n")
            sb.append("# spine, its beads laid side by side); waved_steps with where the waved shelf's free edge stands, as_laid_steps with the control's, where it has one (a count with\n")
            sb.append("# no way, such as \"2\", is refused: say \"2 ${Waves.DOWN}\" or \"2 ${Waves.UP}\"). `plymeld calibrate filament values` refuses a sheet with a \"?\" left.\n")
        }
        sb.append("# The [waves] table's lines before the shelves are the conditions the shelves were printed at, from the plate's g-code (its conditions, and\n")
        sb.append("# read off them: ${wv.fields.keys.joinToString(", ")}" + (if (wv.boreFromBead) "; the bore is the beads' width, as the plate's conditions name no bore" else "") +
            (if (wv.frontsBefore) "; the waves' fronts $FRONTS_BEFORE" else "") +
            "), and the filament and tool above: leave them as they are. `values` writes them beside the values, and refuses a sheet whose conditions disagree with themselves or are missing.\n")
        sb.append("plate = \"${q("$fileName, ${made?.let { "made by $it, " } ?: ""}filament ${fil.groupValues[1]}, tool ${fil.groupValues[2]}, build plate ${fil.groupValues[3]}")}\"\n")
        sb.append("filament = \"${fil.groupValues[1]}\"\ntool = \"${fil.groupValues[2]}\"\n")
        sb.append("printed = \"\"\nread = \"\"\n")
        sb.append("\n[waves]\n")
        sb.append("conditions = \"${q(wv.line)}\"\n")
        sb.append("plate_conditions = \"${q(wv.plateLine)}\"\n")
        for ((k, v) in wv.fields) sb.append("$k = \"${q(v)}\"\n")
        for ((k, d) in wv.reachesMm.withIndex()) {
            sb.append("\n[waves.shelf.${k + 1}]\n")
            sb.append("reach = \"${n(d)} mm\"\nwaved_held = \"$UNREAD\"\n")
            for (r in if (wv.downOnly) READINGS_DOWN_ONLY else READINGS) if (r == READINGS[0] || r == READINGS_DOWN_ONLY[0] || wv.controls[k]) sb.append("$r = \"$UNREAD\"\n")
            sb.append("notes = \"\"\n")
        }
        val text = TomlEdit.wrapComments(sb.toString().split("\n")).joinToString("\n")   // its notes wrapped as the config files' own are
        val back = parse(text, fileName, unreadAllowed = true)
        check(back.shelves.size == wv.reachesMm.size && back.shelves.all { it.held == null && it.waved == null && it.asLaid == null } && back.waves.fields == wv.fields &&
            back.filament == fil.groupValues[1] && back.tool == fil.groupValues[2]) { "the sheet written does not read back" }
        return text
    }

    /**
     * A shelf's readings: whether the waved shelf held, and where each free edge stands on its gauge, in whole steps from the
     * gauge's 0 (negative down, a sag; positive up, a curl; [FAILED] below the last step down or fallen apart, [ABOVE] above the last step up; a sheet of a
     * gauge that reads down only gives 0 or below); null = not read ("?"), and the control's null where the shelf has none
     * ([control] false). [reachMm]: the shelf's reach.
     */
    class Shelf(val index: Int, val reachMm: Double, val held: Boolean?, val waved: Int?, val asLaid: Int?, val notes: String, val control: Boolean = true)
    /** A sheet: its plate, the filament and tool it printed, the conditions the wave shelves were printed at, and the shelves' readings. */
    class Sheet(val plate: String, val filament: String, val tool: String, val waves: PlateWaves, val shelves: List<Shelf>)

    /**
     * Reads a sheet. Refused (IllegalArgumentException, every problem listed) when it is not one, its conditions are missing
     * or disagree with themselves (a field, a shelf's reach, the filament or the tool not what the conditions and the plate
     * line give), or a reading is missing (unless [unreadAllowed]) or not a reading.
     */
    fun parse(text: String, name: String, unreadAllowed: Boolean = false): Sheet {
        val entries = try { ConfigFiles.readToml(text, name) } catch (e: IllegalArgumentException) { throw IllegalArgumentException("$name: not TOML: ${e.message}") }
        fun top(vararg k: String) = entries.firstOrNull { it.path == k.toList() }?.value?.toString()?.trim()
        fun at(vararg k: String) = entries.firstOrNull { it.path == k.toList() }?.source ?: name
        val plate = top("plate") ?: throw IllegalArgumentException("$name: no 'plate = ...' line: not a filament plate readings sheet (`plymeld calibrate filament readings` writes one)")
        if (entries.none { it.path.firstOrNull() == "waves" }) throw IllegalArgumentException("$name: no [waves] table: not a filament plate readings sheet with the wave shelves")
        val again = "write the sheet again from the plate's g-code (`plymeld calibrate filament readings PLATE.gcode -o FILE`) and copy the readings over"
        // the conditions the shelves were printed at: all there, and each field what the conditions give (a gauge that reads
        // both ways, or a plate from before its steps up, whose sheet has its steps down only)
        val cond = top("waves", "conditions"); val plateCond = top("waves", "plate_conditions")
        val parsed = if (cond != null && plateCond != null) try { plateWaves(cond, plateCond, name) }
            catch (e: IllegalArgumentException) { throw IllegalArgumentException("${e.message}: the conditions are the plate's; $again") } else null
        val missing = (listOf("conditions", "plate_conditions") + (parsed?.fields?.keys ?: CONDITIONS)).filter { top("waves", it) == null }
        if (missing.isNotEmpty()) throw IllegalArgumentException("$name: its [waves] table does not carry the conditions the shelves were printed at " +
            "(no ${missing.joinToString()} line${if (missing.size > 1) "s" else ""}): $again")
        val wv = parsed!!
        val problems = ArrayList<String>()
        for (k in wv.fields.keys) top("waves", k)!!.let { got -> if (got != wv.f(k))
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
            // its reach (a sheet from before called it the depth)
            val reach = (v["reach"] ?: v["depth"])?.removeSuffix("mm")?.trim()?.toDoubleOrNull() ?: run { problems += "shelf $k has no reach (the sheet's reaches are the plate's: write the sheet again with `plymeld calibrate filament readings`)"; 0.0 }
            val control = wv.controls.getOrElse(k!! - 1) { true }
            val held = when (val h = v["waved_held"]) {
                null -> { problems += "shelf $k has no waved_held line"; null }
                UNREAD -> { if (!unreadAllowed) problems += "shelf $k's waved_held is not read yet ('?', ${src("waved_held")}): write yes or no"; null }
                "yes" -> true; "no" -> false
                else -> { problems += "shelf $k: waved_held '$h' is not yes or no (${src("waved_held")})"; null }
            }
            // a sheet of a gauge that reads down only: steps down, 0 to the gauge's, or failed (such a sheet wrote it
            // Waves.OLD_FAILED, read the same)
            fun down(f: String, d: String): Int? = when (d) {
                Waves.FAILED, Waves.OLD_FAILED -> FAILED
                else -> d.toIntOrNull()?.takeIf { it in 0..steps }?.let { -it } ?: run { problems += "shelf $k: $f '$d' is not 0 to $steps steps or ${Waves.FAILED} (${src(f)})"; null }
            }
            // a sheet of a gauge that reads both ways: 0, "<n> down" (1 to its steps down), "<n> up" (1 to its steps up),
            // failed, or above; a count with no way is refused, never taken for either
            val ups = wv.upSteps ?: 0
            val form = "0, 1 to $steps ${Waves.DOWN}, 1 to $ups ${Waves.UP}, ${Waves.FAILED}, or ${Waves.ABOVE}"
            fun signed(f: String, d: String): Int? {
                val m = Regex("""^(\d{1,6})(?:\s+(${Waves.DOWN}|${Waves.UP}))?$""").find(d)
                val count = m?.groupValues?.get(1).orEmpty(); val way = m?.groupValues?.get(2).orEmpty()
                return when {
                    d == Waves.FAILED -> FAILED
                    d == Waves.ABOVE -> ABOVE
                    m == null -> { problems += "shelf $k: $f '$d' is not a reading: $form (${src(f)})"; null }
                    count.toInt() == 0 -> 0
                    way.isEmpty() -> { problems += "shelf $k: $f '$d' says no way: write '$d ${Waves.DOWN}' (a sag) or '$d ${Waves.UP}' (a curl) (${src(f)})"; null }
                    way == Waves.DOWN -> count.toInt().takeIf { it in 1..steps }?.let { -it } ?: run { problems += "shelf $k: $f '$d' is more than the gauge's $steps steps down " +
                        "(below its last step: ${Waves.FAILED}): $form (${src(f)})"; null }
                    else -> count.toInt().takeIf { it in 1..ups }
                        ?: run { problems += "shelf $k: $f '$d' is more than the gauge's $ups steps up (above its last step: ${Waves.ABOVE}): $form (${src(f)})"; null }
                }
            }
            fun reading(f: String): Int? = when (val d = v[f]) {
                null -> { problems += "shelf $k has no $f line" + (if (f in READINGS && READINGS_DOWN_ONLY.any { it in v }) " (its readings are steps down only, a sheet of a gauge that reads down; " +
                    "this plate's gauge reads up too: $again)" else if (f in READINGS_DOWN_ONLY && READINGS.any { it in v }) " (its readings are steps down or up; this plate's gauge reads down only: $again)" else ""); null }
                UNREAD -> { if (!unreadAllowed) problems += "shelf $k's $f is not read yet ('?', ${src(f)}): write " + (if (wv.downOnly) "the steps down, 0 to $steps, or ${Waves.FAILED}" else form); null }
                else -> if (wv.downOnly) down(f, d) else signed(f, d)
            }
            val (wf, cf) = if (wv.downOnly) READINGS_DOWN_ONLY else READINGS
            // a shelf without a control has no control reading: one written there is refused, never read
            if (!control && cf in v) problems += "shelf $k has no as-laid control on this plate (its conditions: controls ${wv.f("controls")}), but the sheet has a $cf line (${src(cf)}): take it out, or $again"
            Shelf(k, reach, held, reading(wf), if (control) reading(cf) else null, v["notes"] ?: "", control)
        }
        if (shelves.isEmpty()) problems += "no [waves.shelf.<n>] tables"
        if (shelves.map { it.reachMm }.zipWithNext().any { (a, b) -> b <= a }) problems += "the shelves' reaches do not rise with their numbers (${shelves.joinToString { n(it.reachMm) }} mm): the reaches are the plate's, write the sheet again"
        else if (shelves.isNotEmpty() && (shelves.size != wv.reachesMm.size || shelves.zip(wv.reachesMm).any { (s, d) -> Math.abs(s.reachMm - d) > 1e-9 }))
            problems += "the shelves' reaches (${shelves.joinToString { n(it.reachMm) }} mm) are not the conditions' (${wv.reachesMm.joinToString { n(it) }} mm): the reaches are the plate's; $again"
        if (problems.isNotEmpty()) throw IllegalArgumentException("$name: " + (if (problems.size == 1) problems[0] else "${problems.size} problems:\n" + problems.joinToString("\n") { "  $it" }))
        return Sheet(plate, fil!!.groupValues[1], fil.groupValues[2], wv, shelves)
    }

    /**
     * [readingsForm]: what the comment's readings are, in its order. [curl]: the largest curl among the waved shelves within
     * the reach, said, for the comment (or, on a sheet of a gauge that reads down only, that it was not read).
     * [nextReachesMm]: where every waved shelf held (the reach a lower bound), the next plate's shelves' reaches, from the
     * longest to three times it; null where a shelf did not hold.
     */
    class Result(val plate: String, val filament: String?, val tool: String?, val conditions: String, val readings: String, val readingsForm: String,
                 val reachMm: Double, val reachWhy: List<String>, val droopShare: Double?, val droopWhy: List<String>, val curl: String, val report: List<String>,
                 val nextReachesMm: List<Double>? = null)

    /** A reading said: "0", "2 down", "1 up", "failed", "above"; on a sheet of a gauge that reads down only, its steps down ("2", "failed"). */
    fun said(v: Int, downOnly: Boolean): String = when {
        v == FAILED -> Waves.FAILED; v == ABOVE -> Waves.ABOVE
        downOnly -> "${-v}"
        v == 0 -> "0"; v < 0 -> "${-v} ${Waves.DOWN}"; else -> "$v ${Waves.UP}"
    }
    /** Whether a reading is within [Waves.HELD_STEPS] of the gauge's 0, either way (a sag or a curl). */
    fun within(v: Int): Boolean = v != FAILED && v != ABOVE && Math.abs(v) <= Waves.HELD_STEPS

    /**
     * The filled-in sheet [text] (named [name]) as the wave overhangs' values. Reach: the longest-reaching waved shelf that
     * held with its free edge within [Waves.HELD_STEPS] gauge step of its underside either way (a sag or a curl), every
     * shorter one holding too (all held: the longest, a lower bound). Refused when the shortest did not, or a longer shelf
     * holds where a shorter one did not (out of order). Droop share: the waved shelf's steps down at the reach over an
     * as-laid control's, at most 1 (a curl is no droop: 0 down): the control at the reach where that shelf has one, else
     * the longest control at a shorter reach (it sags less, so the share is then an upper bound); none written where no
     * shelf at or below the reach has a control. A control that failed (below the gauge's last step down, or fallen apart)
     * counts as the gauge's full range down (the share then an upper bound); a control that does not hang gives none
     * (nothing to compare against) unless the waved shelf hung (then 1). The curl: the largest among the waved shelves
     * within the reach. A sheet of a gauge that reads down only (a plate from before its steps up) is read as before, its
     * readings steps down, and the values say a curl was not read (it read 0 there). [Result.nextReachesMm]: where every
     * waved shelf held, the next plate's reaches ([Waves.nextReaches] of the longest).
     */
    fun values(text: String, name: String): Result {
        val sh = parse(text, name)
        val downOnly = sh.waves.downOnly
        fun d(s: Shelf) = "${n(s.reachMm)} mm"
        fun steps(v: Int) = said(v, downOnly)
        val readings = sh.shelves.joinToString("; ") { s -> "${d(s)}: ${if (s.held == true) "yes" else "no"}, ${steps(s.waved!!)}; ${if (s.control) steps(s.asLaid!!) else "no control"}" }
        val readingsForm = if (downOnly) "reach: waved shelf held, its steps down; the as-laid control's steps down" else "reach: waved shelf held, its free edge's steps down or up; the as-laid control's"
        val either = if (downOnly) "" else " either way"
        fun ok(s: Shelf) = s.held == true && within(s.waved!!)
        val held = sh.shelves.map(::ok)
        val firstFail = held.indexOf(false)
        fun failedSaid(s: Shelf) = if (s.held != true) "did not hold" else "read ${steps(s.waved!!)}${if (downOnly && s.waved != FAILED) " steps down" else ""}"
        if (firstFail >= 0) held.withIndex().firstOrNull { it.index > firstFail && it.value }?.let { late ->
            throw IllegalArgumentException("$name: the readings are out of order: shelf ${late.index + 1} (${d(sh.shelves[late.index])}) held within ${Waves.HELD_STEPS} step$either, " +
                "but the shorter shelf ${firstFail + 1} (${d(sh.shelves[firstFail])}) did not (it ${failedSaid(sh.shelves[firstFail])}); " +
                "a shorter shelf holds at least as well. Look at both again (the reaches run short to long, left to right), or print the plate again")
        }
        if (firstFail == 0) throw IllegalArgumentException("$name: no waved shelf held within ${Waves.HELD_STEPS} step of its underside$either: even the shortest, ${d(sh.shelves[0])}, " +
            "${failedSaid(sh.shelves[0])}. The filament's reach is under ${d(sh.shelves[0])} on this plate: a plate of shorter shelves (--wave-reaches) measures it")
        val at = if (firstFail < 0) sh.shelves.last() else sh.shelves[firstFail - 1]
        val all = firstFail < 0
        val reachWhy = listOf("Reach: the longest-reaching waved shelf held with its free edge within ${Waves.HELD_STEPS} gauge step (${sh.waves.f("step")}) of its underside$either" +
            (if (downOnly) "" else " (a sag or a curl)") + ", every shorter one too: ${d(at)}" +
            (if (all) " (at least: every shelf held; a plate of longer shelves, --wave-reaches, may read further)." else "; the next, ${d(sh.shelves[firstFail])}, did not (it ${failedSaid(sh.shelves[firstFail])}).")
        )
        // the largest curl among the waved shelves within the reach (each within a step, so 1 up at most)
        val inReach = sh.shelves.take(sh.shelves.indexOf(at) + 1)
        val curled = inReach.filter { it.waved!! > 0 }.maxByOrNull { it.waved!! }
        val curl = when {
            downOnly -> "Curl: not read: this plate's gauge reads down only (a plate from before the gauge read up), so a free edge that curled up read 0 there, and this reach may count a curled shelf as held."
            curled == null -> "Curl: none within the reach (no waved shelf to ${d(at)} read up)."
            else -> "Curl: the largest within the reach ${steps(curled.waved!!)}, at ${d(curled)}" +
                inReach.filter { it.waved!! > 0 && it !== curled }.let { o -> if (o.isEmpty()) "." else " (also up: ${o.joinToString { "${d(it)} ${steps(it.waved!!)}" }})." }
        }
        fun downOf(v: Int) = when { v == FAILED -> sh.waves.steps; v == ABOVE -> 0; v < 0 -> -v; else -> 0 }
        // the control to read the droop share against: the reach's own, else the longest at a shorter reach
        val ctl = inReach.lastOrNull { it.control }
        val w = downOf(at.waved!!)
        // a curl is no droop (0 down): said beside the count where a shelf read up
        fun upNote(v: Int) = if (v > 0) " (it read ${steps(v)}: no droop)" else ""
        val (share, droopWhy) = if (ctl == null) null to listOf("Droop share: not measured: no shelf at or below the reach (${d(at)}) has an as-laid control on this plate " +
            "(controls ${sh.waves.fields["controls"] ?: Waves.CONTROLS_ALL}); a plate with one there (--wave-controls) measures it.") else {
            val c = ctl.asLaid!!
            val failed = c == FAILED
            val cSteps = downOf(c)
            val shorter = ctl !== at
            val against = if (shorter) "the as-laid control at ${d(ctl)} (the shelf at the reach has none; a shorter control sags less, so the share is an upper bound)" else "the as-laid control"
            when {
                cSteps == 0 && w == 0 -> null to listOf("Droop share: not measured: at ${d(at)} the waved shelf did not hang below the gauge's 0, nor $against at its, so there is no droop to share.")
                cSteps == 0 -> 1.0 to listOf("Droop share: at ${d(at)} the waved shelf hung $w step(s), $against none${upNote(c)}: 1 (no better than as laid).")
                else -> Math.min(1.0, w.toDouble() / cSteps) to listOf("Droop share: at ${d(at)} the waved shelf hung $w step(s)${upNote(at.waved)}, $against " +
                    (if (failed) "failed (below the gauge's last step down, or fallen apart): its full range, ${sh.waves.steps} steps, stands in, so the share is an upper bound" else "$cSteps") +
                    ": ${n(Math.min(1.0, w.toDouble() / cSteps))}" + (if (w > cSteps) " (at most 1)" else "") + ".")
            }
        }
        val wv = sh.waves
        val band = if (wv.ownConditions) "Measured at ${wv.f("temperature")}, fan ${wv.f("fan")}, a slice's wave overhangs' (the filament's print temperature and part fan), in band ${wv.band}; the plate's other bands carry no wave shelves."
            else "Measured at band ${wv.band}'s ${wv.f("temperature")}, fan ${wv.f("fan")} (a plate from before the shelves printed at a slice's conditions: the band nearest the filament's print temperature with room for the gauge); the plate's other bands carry no wave shelves."
        val report = listOf("filament plate values from ${sh.plate}:", "  ${reachWhy[0]}", "  $curl", "  ${droopWhy[0]}", "  $band",
            "  Printed at layer.height ${wv.f("layer_height")}, bore ${wv.f("bore")}${if (wv.boreFromBead) " (the beads' width)" else ""}, waves ${wv.f("spacing")} apart, their fronts ${wv.fronts}, ${wv.f("bead")} beads at ${wv.f("speed")}.")
        val next = if (all) Waves.nextReaches(Math.round(at.reachMm * 1000)).map { it / 1000.0 } else null
        return Result(sh.plate, sh.filament, sh.tool, wv.said, readings, readingsForm, at.reachMm, reachWhy + curl + band, share, droopWhy + band, curl, report, next)
    }

    /** [s] with its backslashes and double quotes escaped for a TOML string. */
    private fun q(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

    fun n(v: Double): String = java.math.BigDecimal(v).setScale(3, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
}
