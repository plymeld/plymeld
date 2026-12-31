package plymeld.commands

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.path
import plymeld.config.ConfigFiles
import plymeld.config.ConfigSetup
import plymeld.config.Dimension
import plymeld.config.Site
import plymeld.core.calibrate.SupportInstructions
import plymeld.core.calibrate.SupportReading

/**
 * `plymeld calibrate support readings PLATE.gcode [-o FILE]`: the sheet to grade for a printed support plate (SupportPlate):
 * an entry per pad with its gap and its roof from the plate's g-code (its conditions block and its cells), its two grades
 * "?": how its support came off, and how its underside looks. `calibrate support values` refuses a sheet with a "?" left.
 */
class SupportReadingsCommand : CliktCommand(name = "readings") {
    private val plate by argument("PLATE", help = "the support plate's g-code, as `plymeld calibrate support` wrote it").path(mustExist = true)
    private val output by option("-o", "--output", metavar = "FILE", help = "write the sheet to this TOML file (default: print it)").path()

    override fun help(context: com.github.ajalt.clikt.core.Context) =
        "Write the readings sheet to grade for a printed support plate: an entry per pad with its gap and its roof, its release and its underside '?'. Replace each '?' with good, marginal, or bad (release: how the support came off the pad; underside: how the face that lay over it looks), then turn the sheet into the least gap and the roof spacing for the two filaments with `calibrate support values`."

    override fun run() {
        val text = try { SupportRecord.blank(java.nio.file.Files.readString(plate), plate.fileName.toString(), MadeBy.dateOf(plate)) }
            catch (e: IllegalArgumentException) { throw IllegalArgumentException(e.message ?: "not a support plate") }
        output?.let { out ->
            out.parent?.let { java.nio.file.Files.createDirectories(it) }
            java.nio.file.Files.writeString(out, text)
            echo("support readings to grade -> $out: replace each \"?\" with ${SupportInstructions.GRADES.joinToString(", ")}, then `plymeld calibrate support values $out`")
        } ?: echo(text, trailingNewline = false)
    }
}

/**
 * `plymeld calibrate support values READINGS.toml [--dry-run]`: a graded support plate sheet turned into the pair's values by
 * the one rule ([SupportReading.choose]) and written into the config file that defines the part's filament:
 * `hardware.filament.<part>.support.<roof>.gap.top.min` and, for an open roof, `.interface.spacing` (for a touching one, a
 * spacing the file had for the pair is taken out), with the plate, its conditions, and the readings in the comment above
 * them; recorded for `plymeld journal --undo`. Refused where no pad's support came off clean, and where another line of the
 * config would still give the pair a roof spacing the plate did not choose.
 */
class SupportValuesCommand : FilamentValuesCommand("support plate") {
    private val sheet by argument("READINGS", help = "the graded readings sheet, as `plymeld calibrate support readings` wrote it and you graded it").path(mustExist = true)

    override fun help(context: com.github.ajalt.clikt.core.Context) =
        "Turn a graded support plate sheet into the least gap and the roof spacing for the plate's two filaments: of the pads whose release is good, those with the best underside; of those the smallest gap; at that gap the closest roof. Refused, nothing written, where no release is good. Writes them with the part's filament, for the filament the roof was laid in (hardware.filament.<key>.support.<key>.gap.top.min, .interface.spacing; the lines touching: no spacing, and one the file had for the pair taken out) into the config file that defines the filament, the plate, its conditions, and the readings in the comment above them; every slice of the filament with a roof in that one then takes them in place of the bundled plan.support.gap.top.min and an unset plan.support.interface.spacing, and a value your config sets under plan.support stays in force over them (said). Prints the change, checks it, writes it, and records it for `plymeld journal --undo`."

    override fun run() {
        val r = try { SupportRecord.values(java.nio.file.Files.readString(sheet), sheet.fileName.toString()) }
            catch (e: IllegalArgumentException) { throw IllegalArgumentException(e.message ?: "not a graded support sheet") }
        r.report.flatMap(PrintedLines::of).forEach { echo(it) }
        val t = target(r.sheet.tool.toIntOrNull(), r.sheet.filament)
        if (t.toolN.toString() != r.sheet.tool) throw IllegalArgumentException("the plate printed with tool ${r.sheet.tool} (its sheet); --tool says ${t.toolN}")
        if (t.filament != r.sheet.filament) throw IllegalArgumentException("the plate printed '${r.sheet.filament}' (its sheet); --filament says '${t.filament}'")
        val roof = r.sheet.roof
        if (roof !in t.config.keysOf("filament")) throw IllegalArgumentException("the plate's roof was laid in '$roof', which the config does not have (hardware.filament.$roof)")
        fun rest(id: String) = ConfigSetup.SUPPORT_PAIR.getValue(id)
        fun path(id: String) = ConfigFiles.pathText(listOf("hardware", "filament", t.filament, "support", roof) + rest(id))
        val gapPath = path("plan.support.gap.top.min"); val spacingPath = path("plan.support.interface.spacing")
        fun head(what: String) = "Measured: $what under '${t.filament}' roofed in '$roof', from a support plate on '${t.machine}', tool ${t.toolN} (plymeld calibrate support values, ${java.time.LocalDate.now()}): ${r.sheet.plate}."
        val common = listOf("Conditions: ${r.sheet.conditions}.", "Readings (gap, roof: release, underside): ${r.readings}.", r.why)
        val gap = "${n(r.gapMm)} mm"; val spacing = r.spacingMm?.let { "${n(it)} mm" }
        val before = java.nio.file.Files.readString(t.file)
        val gapComment = listOf(head("the least gap over support")) + common
        val spacingComment = listOf(head("the space between the roof's lines")) + common
        var after = TomlEdit.setWithComment(before, gapPath, gap, gapComment)
        after = if (spacing != null) TomlEdit.setWithComment(after, spacingPath, spacing, spacingComment) else TomlEdit.unset(after, spacingPath).first
        try { ConfigFiles.readToml(after, t.file.toString()) } catch (e: IllegalArgumentException) { error("the change would leave ${t.file} unreadable (${e.message}); nothing written") }
        // what a slice of the pair takes from the whole config once written
        val at = configAfter(t, after)
        val site = Site(machine = t.machine, tool = t.tool, filament = t.filament)
        fun taken(id: String) = ConfigSetup.supportPairEntry(at, t.filament, roof, rest(id))
        val gotGap = taken("plan.support.gap.top.min")?.let { at.quantity(it, Dimension.LENGTH, site) }
        check(gotGap != null && Math.abs(gotGap - r.gapMm) < 1e-9) { "the gap written gives $gotGap mm, not ${r.gapMm} mm: nothing written" }
        val left = taken("plan.support.interface.spacing")
        if (spacing == null) left?.let { e ->
            throw IllegalArgumentException("the readings choose a roof of touching lines, which is no interface.spacing for the pair, but the config still gives it one: ${at.origins(e).joinToString()} = \"${e.value}\". Take that line out first; nothing written") }
        else check(left != null && Math.abs(at.quantity(left, Dimension.LENGTH, site) - r.spacingMm) < 1e-9) { "the roof spacing written gives ${left?.value}, not $spacing: nothing written" }
        val shown = TomlEdit.commentLines(gapComment) + "$gapPath = \"$gap\"" + listOfNotNull(TomlEdit.get(before, gapPath)?.let { "(was \"$it\")" }) +
            (if (spacing != null) TomlEdit.commentLines(spacingComment) + "$spacingPath = \"$spacing\"" + listOfNotNull(TomlEdit.get(before, spacingPath)?.let { "(was \"$it\")" })
            else TomlEdit.get(before, spacingPath)?.let { listOf("$spacingPath taken out: the lines touching (was \"$it\")") } ?: listOf("(no interface.spacing: the roof's lines touching)"))
        commit(t, before, after, shown, "plymeld calibrate support values ${sheet.fileName}")
        // what keeps a slice from taking them
        for (id in listOf("gap.top.value", "gap.top.min", "interface.spacing")) at.entry(listOf("plan", "support") + id.split('.'))?.takeUnless { it.source.startsWith(ConfigFiles.BUNDLED_SOURCE) }?.let {
            note("plan.support.$id = \"${it.value}\" (${it.source}) is set in your config and stays in force over the plate's: take it out for a slice to use them") }
        val laid = ConfigSetup.roofFilament(at, t.filament, site, ConfigSetup.slots(at, t.machine, ArrayList()))
        if (laid != roof) note("the config lays the roof under '${t.filament}' in '$laid', not in '$roof': a slice takes these values once plan.support.interface.filament.${ConfigFiles.pathText(listOf(t.filament))} = \"$roof\"")
    }

    private fun note(s: String) = PrintedLines.of("note: $s").forEach { echo(it) }
}

/** Reading a support plate's g-code back into the sheet to grade, and a graded sheet into the pair's gap and roof spacing. */
object SupportRecord {
    /**
     * The sheet to grade for the plate in [gcode] (named [fileName], last written on [written] when known). Refused
     * (IllegalArgumentException, every problem listed) when the g-code is not a support plate, or its conditions and its
     * cells disagree (a pad listed with no roof laid under it, a cell of a pad the conditions do not list).
     */
    fun blank(gcode: String, fileName: String, written: java.time.LocalDate? = null): String {
        val lines = plymeld.gcode.CommentLines.lines(gcode)
        val start = lines.indexOf("; CALIBRATION_PLATE_START"); val end = lines.indexOf("; CALIBRATION_PLATE_END")
        require(start >= 0 && end > start) { "$fileName: no calibration conditions block (; CALIBRATION_PLATE_START ... _END): not a plate plymeld made" }
        val cond = lines.subList(start + 1, end)
        fun value(name: String) = cond.firstOrNull { it.startsWith("; $name = ") }?.removePrefix("; $name = ")
        require(value("plate")?.startsWith("support") == true) { "$fileName: not a support plate (its conditions say plate = ${value("plate")})" }
        fun need(name: String, re: String) = value(name)?.let { Regex(re).find(it) }?.groupValues ?: throw IllegalArgumentException("$fileName: its conditions have no usable '; $name = ...' line")
        val fil = need("filament", """^(\S+), tool (\d+), build plate (\S+)$""")
        val body = need("support_body", """^(\S+), tool (\d+), (\d+) C$"""); val roof = need("support_roof", """^(\S+), tool (\d+), (\d+) C$""")
        val height = need("layer_height", """^([0-9.]+) mm$"""); val temp = need("temperature", """^(\d+) C for the pads""")
        val pads = cond.mapNotNull { Regex("""^; pad (\d+) = gap ([0-9.]+ mm), roof (touching|[0-9.]+ mm)$""").find(it) }.map { Triple(it.groupValues[1].toInt(), it.groupValues[2], it.groupValues[3]) }
        require(pads.isNotEmpty()) { "$fileName: its conditions list no pads ('; pad <k> = gap <g> mm, roof <r>')" }
        require(pads.map { it.first } == (1..pads.size).toList()) { "$fileName: its pads are numbered ${pads.joinToString { "${it.first}" }}, not 1 to ${pads.size}" }
        val roofs = lines.mapNotNull { Regex("""^; CELL: pad (\d+) support interface$""").find(it)?.groupValues?.get(1)?.toInt() }.toSet()
        val problems = pads.filter { it.first !in roofs }.map { "pad ${it.first} is listed by the conditions, but the g-code lays no roof under it" } +
            roofs.filter { it !in 1..pads.size }.map { "the g-code prints a pad $it; the conditions list pads 1 to ${pads.size}" }
        require(problems.isEmpty()) { "$fileName: the plate's conditions and its cells disagree; no sheet written:\n" + problems.joinToString("\n") { "  $it" } }
        val made = MadeBy.text(lines, written)
        val sb = StringBuilder()
        sb.append("# The support readings to grade, from $fileName (`plymeld calibrate support readings`).\n")
        sb.append("# Replace every \"?\" with ${SupportInstructions.GRADES.joinToString(", ")}:\n")
        sb.append("# release, how the support came off the pad:\n")
        for ((k, v) in SupportInstructions.RELEASE) sb.append("#   $k: $v.\n")
        sb.append("# underside, how the pad's face over the support looks:\n")
        for ((k, v) in SupportInstructions.UNDERSIDE) sb.append("#   $k: $v.\n")
        sb.append("# Write what you saw in notes. `plymeld calibrate support values` refuses a sheet with a \"?\" left.\n")
        sb.append("# The rest is the plate's: leave it as it is. Fill in printed and graded (dates) for the record.\n")
        sb.append("plate = \"$fileName, ${made?.let { "made by $it, " } ?: ""}filament ${fil[1]}, tool ${fil[2]}, build plate ${fil[3]}\"\n")
        sb.append("filament = \"${fil[1]}\"\ntool = \"${fil[2]}\"\nroof_filament = \"${roof[1]}\"\n")
        sb.append("conditions = \"layers of ${height[1]} mm; the pads at ${temp[1]} C; the support's body in ${body[1]} (tool ${body[2]}, ${body[3]} C), its roof in ${roof[1]} (tool ${roof[2]}, ${roof[3]} C)\"\n")
        sb.append("printed = \"\"\ngraded = \"\"\n")
        for ((k, g, r) in pads) sb.append("\n[pad.$k]\ngap = \"$g\"\nroof = \"$r\"\nrelease = \"?\"\nunderside = \"?\"\nnotes = \"\"\n")
        val text = TomlEdit.wrapComments(sb.toString().split("\n")).joinToString("\n")
        check(parse(text, fileName, ungradedAllowed = true).pads.size == pads.size) { "the sheet written does not read back" }
        return text
    }

    /** A graded sheet: the plate, the part's filament and tool, the filament its roofs were laid in, the conditions, and the pads. */
    class Sheet(val plate: String, val filament: String, val tool: String, val roof: String, val conditions: String, val pads: List<SupportReading>)

    /** Reads a sheet. Refused (IllegalArgumentException) when it is not one, or a grade is missing (unless [ungradedAllowed]) or not a grade. */
    fun parse(text: String, name: String, ungradedAllowed: Boolean = false): Sheet {
        val entries = try { ConfigFiles.readToml(text, name) } catch (e: IllegalArgumentException) { throw IllegalArgumentException("$name: not TOML: ${e.message}") }
        val problems = ArrayList<String>()
        fun top(k: String) = entries.firstOrNull { it.path == listOf(k) }?.value?.toString()?.takeIf { it.isNotBlank() }
        val again = "write the sheet again with `plymeld calibrate support readings`"
        fun needed(k: String) = top(k) ?: throw IllegalArgumentException("$name: no '$k = ...' line: not a support readings sheet, or not a whole one ($again)")
        val plate = needed("plate"); val filament = needed("filament"); val tool = needed("tool"); val roof = needed("roof_filament"); val conditions = needed("conditions")
        val byPad = entries.filter { it.path.size == 3 && it.path[0] == "pad" }.groupBy { it.path[1].toIntOrNull() }
        if (byPad.containsKey(null)) problems += "a [pad.<n>] table whose n is not a number"
        fun um(v: String?) = v?.let { Regex("""^([0-9.]+) mm$""").find(it.trim()) }?.groupValues?.get(1)?.toDoubleOrNull()?.let { Math.round(it * 1000) }?.takeIf { it > 0 }
        val pads = byPad.filterKeys { it != null }.toSortedMap(compareBy { it }).map { (k, es) ->
            val v = es.associate { it.path[2] to it.value.toString() }
            fun grade(what: String): String {
                val g = v[what]?.trim()?.lowercase(); val src = es.firstOrNull { it.path[2] == what }?.source ?: name
                when {
                    g == null -> problems += "pad $k has no $what line"
                    g == "?" -> if (!ungradedAllowed) problems += "pad $k's $what is not graded yet ('?', $src): write ${SupportInstructions.GRADES.joinToString(", ")}"
                    g !in SupportInstructions.GRADES -> problems += "pad $k's $what: '$g' is not a grade (${SupportInstructions.GRADES.joinToString(", ")}; $src)"
                }
                return g ?: "?"
            }
            val gap = um(v["gap"]) ?: run { problems += "pad $k has no gap in mm ($again)"; 0L }
            val spacing = if (v["roof"]?.trim() == "touching") null else um(v["roof"]) ?: run { problems += "pad $k's roof is neither \"touching\" nor a space in mm ($again)"; null }
            SupportReading(k!! - 1, gap, spacing, grade("release"), grade("underside"))
        }
        if (pads.isEmpty()) problems += "no [pad.<n>] tables"
        if (problems.isNotEmpty()) throw IllegalArgumentException("$name: " + (if (problems.size == 1) problems[0] else "${problems.size} problems:\n" + problems.joinToString("\n") { "  $it" }))
        return Sheet(plate, filament, tool, roof, conditions, pads)
    }

    /** What a graded sheet chooses: the gap and the space between the roof's lines (null = touching), the readings in one line, why, and the lines to print. */
    class Result(val sheet: Sheet, val gapMm: Double, val spacingMm: Double?, val readings: String, val why: String, val report: List<String>)

    /** The graded sheet [text] (named [name]) by the one rule ([SupportReading.choose]). Refused where no pad's support came off clean. */
    fun values(text: String, name: String): Result {
        val sheet = parse(text, name)
        fun n(um: Long) = FilamentValuesCommand.n(um / 1000.0)
        fun words(p: SupportReading) = "${n(p.gapUm)} mm, ${SupportInstructions.spacing(p.spacingUm)}"
        val readings = sheet.pads.joinToString("; ") { "${words(it)}: ${it.release}, ${it.underside}" }
        val best = SupportReading.choose(sheet.pads) ?: throw IllegalArgumentException("no pad's support came off clean (no release graded ${SupportInstructions.GRADES.first()}), so no gap on this plate is enough: nothing written. " +
            "Print the plate again with wider gaps (`--gaps`; the widest here was ${n(sheet.pads.maxOf { it.gapUm })} mm), or with its roof in a filament that does not stick to '${sheet.filament}' (`--interface-filament`)")
        val clean = sheet.pads.count { it.release == best.release }
        val why = "Pad ${best.pad + 1} chosen: of the $clean of ${sheet.pads.size} pad(s) whose release is ${best.release}, the best underside (${best.underside}), then the smallest gap, then the closest roof."
        val report = listOfNotNull("support readings from ${sheet.plate}:", "  $readings",
            "pad ${best.pad + 1}: a gap of ${n(best.gapUm)} mm, the roof's lines ${SupportInstructions.spacing(best.spacingUm)}. $why",
            if (best.underside == SupportInstructions.GRADES.last()) "note: every underside that released clean is graded ${best.underside}, the chosen one too: the gap is saved for its release; look at the filament's temperature and fan, or lay the roof in a filament that may lie closer (`--interface-filament`)" else null,
            if (best.gapUm == sheet.pads.minOf { it.gapUm }) "note: the smallest gap on the plate released clean: a plate at a thinner --layer-height may find a smaller one that does" else null)
        return Result(sheet, best.gapUm / 1000.0, best.spacingUm?.let { it / 1000.0 }, readings, why, report)
    }
}
