package plymeld.commands

import com.github.ajalt.clikt.core.parse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import plymeld.config.Config
import plymeld.config.ConfigStack
import plymeld.config.Dimension
import plymeld.config.Site
import java.nio.file.Files
import java.nio.file.Path

/**
 * The filament plate's readings and values (FilamentRecord: so far the wave shelves), on plates of the wave shelves alone
 * made from a copy of the repo's sample config (by default without controls; with every control; with one): the sheet
 * lists every reach, reads back unfilled, and refuses itself unfilled; the reach and droop share by the rules (worked out
 * here per case from the readings, not from the plate's figures), a curl read either way; each refusal; an older sheet
 * (steps down only, "past") read as before; the values written as the filament's, read back through the whole config, and
 * undone; the next plate's command where every shelf held.
 */
class FilamentReadingsTest : StringSpec({
    val samples = Path.of("..", "test-models", "config").toAbsolutePath().normalize()
    fun copy(): Path {
        val d = Files.createTempDirectory("plymeld-filament-readings")
        Files.list(samples).use { s -> s.forEach { Files.copy(it, d.resolve(it.fileName)) } }
        return d
    }
    val made = copy()
    val plate = made.resolve("waves.gcode")
    // the wave shelves alone: one band at the filament's print temperature (the sample config's 205 C), as tall as the gauge needs
    run {
        val lines = ArrayList<String>()
        val status = Commands.invoke(listOf("calibrate", "filament", "-cf", made.resolve("0*.toml").toString(), "--tests", "waves",
            "-o", plate.toString()), { lines += it }, { lines += it })
        withClue(lines.joinToString("\n")) { status shouldBe 0 }
    }
    val gcode = Files.readString(plate)
    val blank = FilamentRecord.blank(gcode, "waves.gcode")
    // the control plate: made at another layer height and with another bore than the sample config's
    val other = made.resolve("waves-other.gcode")
    run {
        val lines = ArrayList<String>()
        val status = Commands.invoke(listOf("calibrate", "filament", "-cf", made.resolve("0*.toml").toString(), "--tests", "waves",
            "-cv", "plan.technique.flat.layer.height=0.16 mm", "-cv", "hardware.tool.t1.bore=0.6 mm", "-o", other.toString()), { lines += it }, { lines += it })
        withClue(lines.joinToString("\n")) { status shouldBe 0 }
    }
    val otherBlank = FilamentRecord.blank(Files.readString(other), "waves-other.gcode")
    /** A plate of the wave shelves alone made with [extra] options, and its sheet. */
    fun madeWith(file: String, vararg extra: String): Pair<Path, String> {
        val out = made.resolve(file)
        val lines = ArrayList<String>()
        val status = Commands.invoke(listOf("calibrate", "filament", "-cf", made.resolve("0*.toml").toString(), "--tests", "waves") + extra + listOf("-o", out.toString()), { lines += it }, { lines += it })
        withClue(lines.joinToString("\n")) { status shouldBe 0 }
        return out to FilamentRecord.blank(Files.readString(out), file)
    }
    // every shelf with its as-laid control, and one with a control at 8 mm only
    val (allPlate, allBlank) = madeWith("waves-all.gcode", "--wave-controls", "all")
    val (_, someBlank) = madeWith("waves-some.gcode", "--wave-controls", "8")
    val reaches = listOf(4.0, 8.0, 12.0, 16.0, 20.0)
    /** [sheet] with shelf k's readings (waved held, waved steps, as-laid steps; old sheets' steps down) from [r]: only the lines the sheet has. */
    fun filled(sheet: String = allBlank, r: (Int) -> Triple<String, String, String>): String {
        var k = 0
        return sheet.lines().joinToString("\n") { l ->
            if (l.startsWith("[waves.shelf.")) k = l.removePrefix("[waves.shelf.").removeSuffix("]").toInt()
            when {
                l.startsWith("waved_held = ") -> "waved_held = \"${r(k).first}\""
                l.startsWith("waved_steps = ") -> "waved_steps = \"${r(k).second}\""
                l.startsWith("as_laid_steps = ") -> "as_laid_steps = \"${r(k).third}\""
                l.startsWith("waved_down = ") -> "waved_down = \"${r(k).second}\""
                l.startsWith("as_laid_down = ") -> "as_laid_down = \"${r(k).third}\""
                else -> l
            }
        }
    }
    val F = plymeld.core.calibrate.Waves.FAILED
    // a plate from before: its reaches called depths, its shelves at their band's temperature and fan, its gauge reading down
    // only (its sheet's readings steps down, "past" its word for a shelf that failed); the conditions block and its cells
    val oldPlate = (listOf(
        "; CALIBRATION_PLATE_START",
        "; plate = filament",
        "; filament = pla-white, tool 1, build plate textured-pei",
        "; first_layer_height = 0.2 mm (the plate's layers shifted up by 0 mm from its design), layer.height = 0.2 mm, line.width = 0.44 mm, first_layer_line_width = 0.5 mm (the bases and the post), flow_ratio = 1",
        "; wave_shelves = depths 4, 8, 12, 16, 20 mm (left to right, each a waved shelf, its gauge, its as-laid control), band 6 (205 C, fan 100 %), 3 layers from z 18.4 mm, " +
            "gauge 17 steps of 1 mm (every other one cut, the first under the shelves cut), bore 0.4 mm, waves spacing 0.35 mm, overlap 0.1 mm, neck.min 0.7 mm, bead 0.4 mm, " +
            "line.area 0.16 mm2, 2 mm/s; as laid 0.4 mm bridge lines at flow 1, 30 mm/s; 5000 mm/s2",
        "; CALIBRATION_PLATE_END") + (1..5).flatMap { listOf("; CELL: waves $it", "; CELL: as laid $it") }).joinToString("\n")
    val oldSheet = FilamentRecord.blank(oldPlate, "old.gcode")


    "the sheet: every reach of the plate, its band, gauge and controls, unread; it reads back, and is refused unfilled" {
        gcode shouldContain "; wave_shelves = reaches 4, 8, 12, 16, 20 mm"
        for ((k, d) in reaches.withIndex()) blank shouldContain "[waves.shelf.${k + 1}]\nreach = \"${FilamentRecord.n(d)} mm\""
        blank shouldContain "band = \"1\""
        // the default plate has no controls: no control reading on its sheet; with every control, one per shelf; with one, there only
        blank shouldContain "\ncontrols = \"none\"\n"
        blank shouldNotContain "\nas_laid_steps = "
        allBlank shouldContain "\ncontrols = \"all\"\n"
        Regex("\nas_laid_steps = ").findAll(allBlank).count() shouldBe 5
        someBlank shouldContain "\ncontrols = \"8 mm\"\n"
        someBlank.substringAfter("[waves.shelf.2]").substringBefore("[waves.shelf.3]") shouldContain "as_laid_steps = "
        Regex("\nas_laid_steps = ").findAll(someBlank).count() shouldBe 1
        val back = FilamentRecord.parse(blank, "readings.toml", unreadAllowed = true)
        back.shelves.size shouldBe 5
        back.waves.steps shouldBe 5
        back.waves.upSteps shouldBe plymeld.core.calibrate.Waves.UP_STEPS
        back.shelves.none { it.control } shouldBe true
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(blank, "readings.toml") }.message!! shouldContain "not read yet"
        // control: a plate without the wave shelves has no sheet
        shouldThrow<IllegalArgumentException> { FilamentRecord.blank(gcode.replace("; wave_shelves = ", "; not_waves = "), "x.gcode") }.message!! shouldContain "none of the tests that read back"
        // control: a cell the conditions list, missing from the g-code
        val allGcode = Files.readString(allPlate)
        shouldThrow<IllegalArgumentException> { FilamentRecord.blank(allGcode.replace("; CELL: as laid 3", "; CELL: as laid 9"), "x.gcode") }.message!! shouldContain "disagree"
        // control: a control cell where the conditions give none
        shouldThrow<IllegalArgumentException> { FilamentRecord.blank(gcode.replace("; CELL: waves 3", "; CELL: as laid 3\n; CELL: waves 3"), "x.gcode") }.message!! shouldContain "no control, but the g-code lays an 'as laid 3' cell"
    }

    "the plate's long conditions are continued within the cap (`;+`) and read as on single lines; control: continuations read as comments of their own are not" {
        val wave = gcode.lines().indexOfFirst { it.startsWith("; wave_shelves = ") }
        gcode.lines()[wave + 1] shouldStartWith plymeld.gcode.CommentLines.CONTINUATION
        plymeld.gcode.CommentLines.tooLong(gcode.lineSequence(), 160).isEmpty() shouldBe true
        plymeld.gcode.CommentLines.tooLong(Files.readString(allPlate).lineSequence(), 160).isEmpty() shouldBe true
        FilamentRecord.blank(plymeld.gcode.CommentLines.join(gcode), "waves.gcode") shouldBe blank
        runCatching { FilamentRecord.blank(gcode.replace("\n;+", "\n; +"), "waves.gcode") }.getOrNull() shouldNotBe blank
    }

    "the sheet carries the conditions the shelves were printed at: the plate's layer height and bore, its band, the waves', the filament and tool" {
        // the sample config's: tool t1's bore 0.4 mm (01_TOOLS.toml), the layer height half of it (30_PLAN.toml), the bundled
        // waves' spacing and speed (00_defaults.toml), filament pla-white on tool 1 (the loadout)
        for (l in listOf("layer_height = \"0.2 mm\"", "bore = \"0.4 mm\"", "band = \"1\"", "temperature = \"205 C\"", "fan = \"100 %\"", "spacing = \"0.35 mm\"", "bead = \"0.4 mm\"",
            "speed = \"2 mm/s\"", "steps_down = \"5\"", "steps_up = \"2\"", "filament = \"pla-white\"", "tool = \"1\"")) blank shouldContain "\n$l\n"
        blank shouldContain "plate_conditions = \"first_layer_height = "
        gcode shouldContain ", bore 0.4 mm, waves spacing"
        // control: the plate made at another layer height and bore carries those
        otherBlank shouldContain "\nlayer_height = \"0.16 mm\"\n"
        otherBlank shouldContain "\nbore = \"0.6 mm\"\n"
        otherBlank shouldNotContain "\nlayer_height = \"0.2 mm\"\n"
        val back = FilamentRecord.parse(otherBlank, "readings.toml", unreadAllowed = true)
        back.waves.f("layer_height") shouldBe "0.16 mm"
        back.waves.f("bore") shouldBe "0.6 mm"
    }

    "a plate whose conditions name no bore gives the beads' width as the bore, and says so" {
        val older = gcode.replace(Regex(", bore [0-9.]+ mm, waves spacing"), ", waves spacing")
        older shouldNotContain ", bore 0.4 mm"
        val sheet = FilamentRecord.blank(older, "older.gcode")
        sheet shouldContain "\nbore = \"0.4 mm\"\n"
        sheet.replace("\n# ", " ") shouldContain "the bore is the beads' width"
        val r = FilamentRecord.values(filled(sheet) { k -> if (k <= 3) Triple("yes", "1 down", "") else Triple("no", F, "") }, "readings.toml")
        r.conditions shouldContain "bore 0.4 mm (the beads' width"
        // control: the plate that names its bore says no such thing
        FilamentRecord.values(filled(blank) { k -> if (k <= 3) Triple("yes", "1 down", "") else Triple("no", F, "") }, "readings.toml").conditions shouldNotContain "the beads' width"
    }

    "the sheet carries how the waves' fronts were laid and how far apart, where closer than the spacing; a plate from before reads as separate fronts laid one way" {
        blank shouldContain "\nfronts = \"joined\"\n"
        // 4 mm out from a first front 0.3 mm out, 3.7 mm over 11 steps of at most 0.35 mm: about 0.336 mm each
        val at = Regex("\nfront_spacing = \"([0-9.]+) mm apart at 4 mm[^\"]*\"\n").find(blank)
        withClue(blank.lines().filter { it.startsWith("front") }) { (at != null) shouldBe true }
        at!!.groupValues[1].toDouble() shouldBe (3.7 / 11 plusOrMinus 0.002)
        val read = { sheet: String -> FilamentRecord.values(filled(sheet) { k -> if (k <= 3) Triple("yes", "1 down", "") else Triple("no", F, "") }, "readings.toml") }
        read(blank).conditions shouldContain "fronts joined (laid ${at.groupValues[1]} mm apart at 4 mm"
        read(blank).conditions shouldNotContain "all laid one way"
        shouldThrow<IllegalArgumentException> { read(blank.replace("\nfronts = \"joined\"\n", "\nfronts = \"separate\"\n")) }.message!! shouldContain "fronts is 'separate'"
        // a plate from before: its conditions say nothing of the fronts, so neither does the sheet's table
        val before = plymeld.gcode.CommentLines.join(gcode).replace(Regex(", fronts joined(?: \\([^)]*\\))?"), "")
        before shouldNotContain "fronts joined"
        val sheet = FilamentRecord.blank(before, "before.gcode")
        sheet shouldNotContain "\nfronts = "
        sheet shouldNotContain "\nfront_spacing = "
        sheet.replace("\n# ", " ") shouldContain "the waves' fronts separate, all laid one way"
        read(sheet).conditions shouldContain "the waves' fronts separate, all laid one way"
        read(sheet).report.any { it.contains("separate, all laid one way") } shouldBe true
    }

    "refused: a sheet whose conditions are missing, or edited to disagree with themselves" {
        val good = filled { k -> if (k <= 3) Triple("yes", "1 down", "4 down") else Triple("no", F, F) }
        FilamentRecord.values(good, "readings.toml").reachMm shouldBe (12.0 plusOrMinus 1e-9)
        // a field edited: it disagrees with the conditions it is read off
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("\nlayer_height = \"0.2 mm\"\n", "\nlayer_height = \"0.16 mm\"\n"), "readings.toml") }.message!! shouldContain "layer_height is '0.16 mm'"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("\nbore = \"0.4 mm\"\n", "\nbore = \"0.6 mm\"\n"), "readings.toml") }.message!! shouldContain "its conditions give 0.4 mm"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("\ncontrols = \"all\"\n", "\ncontrols = \"none\"\n"), "readings.toml") }.message!! shouldContain "controls is 'none'"
        // the conditions edited: the fields no longer what they give
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace(", bore 0.4 mm, waves spacing", ", bore 0.6 mm, waves spacing"), "readings.toml") }.message!! shouldContain "bore is '0.4 mm'"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("layer.height = 0.2 mm", "layer.height = 0.28 mm"), "readings.toml") }.message!! shouldContain "its conditions give 0.28 mm"
        // the filament or tool edited away from the plate line's
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("\ntool = \"1\"\n", "\ntool = \"2\"\n"), "readings.toml") }.message!! shouldContain "the plate line gives 1"
        // a shelf's reach edited away from the conditions'
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("reach = \"20 mm\"", "reach = \"24 mm\""), "readings.toml") }.message!! shouldContain "not the conditions'"
        // a condition removed
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("\nbore = \"0.4 mm\"\n", "\n"), "readings.toml") }.message!! shouldContain "no bore line"
        // a sheet without the conditions at all (only the band and gauge): refused, written again from the plate's g-code
        val bare = good.lines().filterNot { l -> listOf("plate_conditions", "layer_height", "bore", "spacing", "bead", "speed").any { l.startsWith("$it = ") } }.joinToString("\n")
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(bare, "readings.toml") }.message!! shouldContain "write the sheet again from the plate's g-code"
        // a control reading on a shelf that has no control
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled(blank) { Triple("yes", "0", "") }.replace("waved_steps = \"0\"\n", "waved_steps = \"0\"\nas_laid_steps = \"1 down\"\n"), "readings.toml") }
            .message!! shouldContain "has no as-laid control on this plate"
    }

    "the reach: the longest held within one step either way, every shorter one too; the droop share there: waved over as laid" {
        // shelves 1 to 3 held (0, 1 down, 1 up), 4 and 5 not; at 12 mm the control hung 4 steps
        val r = FilamentRecord.values(filled { k -> when (k) { 1 -> Triple("yes", "0", "1 down"); 2 -> Triple("yes", "1 down", "2 down"); 3 -> Triple("yes", "1 down", "4 down"); 4 -> Triple("yes", "2 down", F); else -> Triple("no", F, F) } }, "readings.toml")
        r.reachMm shouldBe (12.0 plusOrMinus 1e-9)
        r.droopShare!! shouldBe (0.25 plusOrMinus 1e-9)
        r.reachWhy.first() shouldContain "the next, 16 mm, did not (it read 2 down)"
        r.nextReachesMm shouldBe null
        // every shelf held: the longest, a bound, and the next plate's reaches from it to three times it
        val all = FilamentRecord.values(filled { Triple("yes", "1 down", "3 down") }, "readings.toml")
        all.reachMm shouldBe (20.0 plusOrMinus 1e-9)
        all.reachWhy.first() shouldContain "at least"
        all.droopShare!! shouldBe (1.0 / 3 plusOrMinus 1e-9)
        all.nextReachesMm shouldBe listOf(20.0, 30.0, 40.0, 50.0, 60.0)
    }

    "a curl counts as a sag does: one more than a step up fails the reach where a gauge reading down only passed it (control: the same down); a step up is within, and recorded" {
        // shelf 3 curled two steps up: out of the reach; the same two steps down, the same
        fun at3(v: String) = filled(blank) { k -> when { k < 3 -> Triple("yes", "0", ""); k == 3 -> Triple("yes", v, ""); else -> Triple("no", F, "") } }
        FilamentRecord.values(at3("2 up"), "readings.toml").reachMm shouldBe (8.0 plusOrMinus 1e-9)
        FilamentRecord.values(at3("2 down"), "readings.toml").reachMm shouldBe (8.0 plusOrMinus 1e-9)
        FilamentRecord.values(at3("2 up"), "readings.toml").reachWhy.first() shouldContain "it read 2 up"
        // the same shelf on a gauge that read down only read 0 there, and its rule counted it held
        FilamentRecord.values(filled(oldSheet) { k -> when { k < 3 -> Triple("yes", "0", "0"); k == 3 -> Triple("yes", "0", "0"); else -> Triple("no", "past", "past") } }, "readings.toml").reachMm shouldBe (12.0 plusOrMinus 1e-9)
        // a step up is within; the largest curl within the reach is recorded
        val one = FilamentRecord.values(filled(blank) { k -> when { k == 2 -> Triple("yes", "1 up", ""); k == 3 -> Triple("yes", "1 up", ""); k < 3 -> Triple("yes", "0", ""); else -> Triple("no", F, "") } }, "readings.toml")
        one.reachMm shouldBe (12.0 plusOrMinus 1e-9)
        one.curl shouldContain "Curl: the largest within the reach 1 up, at 8 mm (also up: 12 mm 1 up)"
        (one.curl in one.reachWhy) shouldBe true
        // control: none curled
        FilamentRecord.values(at3("1 down"), "readings.toml").curl shouldContain "Curl: none within the reach"
        // past the gauge's last step up: above, out of the reach
        FilamentRecord.values(at3(plymeld.core.calibrate.Waves.ABOVE), "readings.toml").reachMm shouldBe (8.0 plusOrMinus 1e-9)
    }

    "the droop share: a failed control counts its full range (an upper bound); a level control gives 1 or none" {
        val failed = FilamentRecord.values(filled { k -> if (k <= 2) Triple("yes", "1 down", F) else Triple("no", F, F) }, "readings.toml")
        failed.reachMm shouldBe (8.0 plusOrMinus 1e-9)
        failed.droopShare!! shouldBe (1.0 / 5 plusOrMinus 1e-9)
        failed.droopWhy.first() shouldContain "upper bound"
        val level = FilamentRecord.values(filled { k -> if (k == 1) Triple("yes", "0", "0") else Triple("no", F, F) }, "readings.toml")
        level.droopShare shouldBe null
        level.droopWhy.first() shouldContain "not measured"
        // control: the waved shelf hung where the control did not: no better than as laid
        FilamentRecord.values(filled { k -> if (k == 1) Triple("yes", "1 down", "0") else Triple("no", F, F) }, "readings.toml").droopShare!! shouldBe (1.0 plusOrMinus 1e-9)
        // a control that curled up counts as no droop
        FilamentRecord.values(filled { k -> if (k == 1) Triple("yes", "1 down", "1 up") else Triple("no", F, F) }, "readings.toml").droopShare!! shouldBe (1.0 plusOrMinus 1e-9)
    }

    "the droop share without a control at the reach: from the longest shorter one (an upper bound), or none written" {
        // a control at 8 mm only: the reach 12 mm, its waved shelf 1 down against the 8 mm control's 2 down
        val shorter = FilamentRecord.values(filled(someBlank) { k -> when { k <= 3 -> Triple("yes", "1 down", if (k == 2) "2 down" else ""); else -> Triple("no", F, "") } }, "readings.toml")
        shorter.reachMm shouldBe (12.0 plusOrMinus 1e-9)
        shorter.droopShare!! shouldBe (0.5 plusOrMinus 1e-9)
        shorter.droopWhy.first() shouldContain "the as-laid control at 8 mm (the shelf at the reach has none; a shorter control sags less, so the share is an upper bound)"
        // control: the reach at 8 mm itself reads against its own control, no bound said
        val own = FilamentRecord.values(filled(someBlank) { k -> when { k <= 2 -> Triple("yes", "1 down", if (k == 2) "2 down" else ""); else -> Triple("no", F, "") } }, "readings.toml")
        own.droopShare!! shouldBe (0.5 plusOrMinus 1e-9)
        own.droopWhy.first() shouldNotContain "upper bound"
        // the reach below the only control: none written, said
        val below = FilamentRecord.values(filled(someBlank) { k -> if (k == 1) Triple("yes", "1 down", "") else Triple("no", F, if (k == 2) F else "") }, "readings.toml")
        below.reachMm shouldBe (4.0 plusOrMinus 1e-9)
        below.droopShare shouldBe null
        below.droopWhy.first() shouldContain "no shelf at or below the reach (4 mm) has an as-laid control"
        // the default plate, no controls: the reach, and no droop share, naming the option that gives one
        val none = FilamentRecord.values(filled(blank) { k -> if (k <= 3) Triple("yes", "1 down", "") else Triple("no", F, "") }, "readings.toml")
        none.reachMm shouldBe (12.0 plusOrMinus 1e-9)
        none.droopShare shouldBe null
        none.droopWhy.first() shouldContain "--wave-controls"
        none.readings shouldContain "12 mm: yes, 1 down; no control"
    }

    "refused: none held, out of order, a reading that is not one, a count with no way, a step beyond the gauge's" {
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("no", F, F) }, "readings.toml") }.message!! shouldContain "no waved shelf held"
        // the shortest hanging two steps: held, but not within one step
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("yes", "2 down", "3 down") }, "readings.toml") }.message!! shouldContain "no waved shelf held"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { k -> if (k == 2) Triple("no", F, F) else Triple("yes", "0", "1 down") }, "readings.toml") }.message!! shouldContain "out of order"
        // out of order with a curl: shelf 2 curled two up, 3 held
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { k -> if (k == 2) Triple("yes", "2 up", "0") else Triple("yes", "0", "1 down") }, "readings.toml") }.message!! shouldContain "it read 2 up"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("maybe", "0", "1 down") }, "readings.toml") }.message!! shouldContain "not yes or no"
        // a count with no way: refused, never read either way
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("yes", "1", "1 down") }, "readings.toml") }.message!! shouldContain "says no way: write '1 down' (a sag) or '1 up' (a curl)"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("yes", "6 down", "1 down") }, "readings.toml") }.message!! shouldContain "more than the gauge's 5 steps down"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("yes", "3 up", "1 down") }, "readings.toml") }.message!! shouldContain "more than the gauge's 2 steps up"
        // the old word is not a reading on a sheet of this form
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("yes", "0", "past") }, "readings.toml") }.message!! shouldContain "is not a reading"
    }

    "the values written as the filament's, read back through the whole config, and undone; without a control, the reach alone" {
        val dir = copy(); val f = dir.resolve("01_FILAMENTS.toml"); val original = Files.readString(f)
        val sheet = dir.resolve("readings.toml")
        Files.writeString(sheet, filled { k -> when (k) { 1, 2, 3 -> Triple("yes", "1 down", "4 down"); else -> Triple("no", F, F) } })
        FilamentPlateValuesCommand().parse(listOf("-cf", dir.resolve("0*.toml").toString(), "--journal", dir.resolve("journal.json").toString(), "--plate-gcode", allPlate.toString(), sheet.toString()))
        val written = Files.readString(f)
        written shouldContain "# Measured: the wave overhangs' reach"
        written shouldContain "Readings (reach: waved shelf held"
        written.replace("\n# ", " ") shouldContain "Curl: none within the reach"
        // the conditions beside each value: the layer height and bore first, then the wave shelves' own
        Regex("""# Conditions: layer\.height 0\.2 mm, bore 0\.4 mm; reaches 4, 8""").findAll(written).count() shouldBe 2
        // control: the other plate's sheet says its own
        FilamentRecord.values(filled(otherBlank) { k -> if (k <= 3) Triple("yes", "1 down", "") else Triple("no", F, "") }, "readings.toml").conditions shouldContain "layer.height 0.16 mm, bore 0.6 mm;"
        // a --tool other than the plate's is refused (a second tool on the machine to name)
        val withT2 = dir.resolve("05_T2.toml")
        Files.writeString(withT2, "[hardware.tool.t2]\nmachine = \"example-corexy\"\nindex = \"2\"\nbore = \"0.4 mm\"\n")
        shouldThrow<IllegalArgumentException> { FilamentPlateValuesCommand().parse(listOf("-cf", dir.resolve("0*.toml").toString(), "--journal", dir.resolve("journal3.json").toString(), "--tool", "2", "--dry-run", sheet.toString())) }
            .message!! shouldContain "the plate printed with tool 1"
        Files.delete(withT2)
        val c = Config(ConfigStack.load(listOf(dir.resolve("0*.toml").toString()), emptyList()), emptyList())
        val site = Site(machine = "example-corexy", tool = "t1", filament = "pla-white")
        fun at(k: String) = c.quantity(c.entry(listOf("hardware", "filament", "pla-white", "technique", "wave_overhang", k))!!, if (k == "reach") Dimension.LENGTH else Dimension.RATIO, site)
        at("reach") shouldBe (12.0 plusOrMinus 1e-9)
        at("droop_share") shouldBe (0.25 plusOrMinus 1e-9)
        // --dry-run writes nothing
        Files.writeString(f, original)
        FilamentPlateValuesCommand().parse(listOf("-cf", dir.resolve("0*.toml").toString(), "--journal", dir.resolve("journal2.json").toString(), "--dry-run", sheet.toString()))
        Files.readString(f) shouldNotContain "wave_overhang"
        // undo restores the file exactly
        Files.writeString(f, written)
        Journal.read(dir.resolve("journal.json")).undo()
        Files.readString(f) shouldBe original
        // the default plate's sheet: the reach written, no droop share, and it says why
        Files.writeString(sheet, filled(blank) { k -> if (k <= 3) Triple("yes", "1 down", "") else Triple("no", F, "") })
        val lines = ArrayList<String>()
        val status = Commands.invoke(listOf("calibrate", "filament", "values", "-cf", dir.resolve("0*.toml").toString(), "--journal", dir.resolve("journal4.json").toString(), sheet.toString()), { lines += it }, { lines += it })
        withClue(lines.joinToString("\n")) { status shouldBe 0 }
        val reachOnly = Files.readString(f)
        reachOnly shouldContain "wave_overhang"
        reachOnly shouldNotContain "droop_share"
        lines.joinToString(" ") shouldContain "droop_share not written"
    }

    "every shelf held: values prints the next plate, its reaches from the longest held to three times it, or the longest that fit the bed" {
        val dir = copy(); val sheet = dir.resolve("readings.toml")
        Files.writeString(sheet, filled(blank) { Triple("yes", "1 down", "") })
        fun run(vararg extra: String): String {
            val lines = ArrayList<String>()
            val status = Commands.invoke(listOf("calibrate", "filament", "values", "-cf", dir.resolve("0*.toml").toString(), "--journal", dir.resolve("journal.json").toString(), "--dry-run") + extra + sheet.toString(), { lines += it }, { lines += it })
            withClue(lines.joinToString("\n")) { status shouldBe 0 }
            return lines.joinToString("\n")
        }
        val out = run()
        out shouldContain "next, longer shelves: every waved shelf held, so the reach is at least 20 mm"
        out shouldContain "--tests waves --wave-reaches 20,30,40,50,60 -o"
        out shouldContain "waves-longer.gcode"
        // control: on a shallower bed the longest that fit, said
        val small = run("-cv", "hardware.machine.example-corexy.build.y=120 mm")
        small shouldContain "would not fit this bed"
        small shouldNotContain "--wave-reaches 20,30,40,50,60 "
        // control: a shelf that did not hold gives no next plate
        Files.writeString(sheet, filled(blank) { k -> if (k <= 3) Triple("yes", "1 down", "") else Triple("no", F, "") })
        run() shouldNotContain "next, longer shelves"
    }

    "the sheet says how to read the shelves: from the front, W the waved left of each gauge, C the control right of it" {
        val head = allBlank.lines().filter { it.startsWith("# ") }.joinToString(" ") { it.removePrefix("# ") }
        head shouldContain "the shelf left of the gauge is the waved one (marked W)"
        head shouldContain "the one right of it the as-laid control (marked C)"
        head shouldContain "Look from the front (the gauges' side) with your eye at the shelves' height, not from above"
        head shouldContain "\"${F}\" for a shelf that fell apart"
        head shouldNotContain "past"
        // control: the default plate's says it has no controls
        blank.lines().filter { it.startsWith("# ") }.joinToString(" ") { it.removePrefix("# ") } shouldContain "this plate has no as-laid controls"
        // the conditions: the shelves' own, a slice's wave overhangs'
        gcode shouldContain "band 1, the shelves at 205 C, fan 100 %"
        FilamentRecord.values(filled { k -> if (k <= 3) Triple("yes", "1 down", "4 down") else Triple("no", F, F) }, "readings.toml").report.joinToString("\n") shouldContain "Measured at 205 C, fan 100 %, a slice's wave overhangs'"
    }

    "--wave-controls: a reach that is not one of the plate's is refused, naming them" {
        val lines = ArrayList<String>()
        val status = Commands.invoke(listOf("calibrate", "filament", "-cf", made.resolve("0*.toml").toString(), "--tests", "waves", "--wave-controls", "8,10",
            "-o", made.resolve("refused.gcode").toString()), { lines += it }, { lines += it })
        status shouldNotBe 0
        lines.joinToString("\n") shouldContain "--wave-controls: 10 mm is not one of the shelves' reaches, 4, 8, 12, 16, 20 mm"
    }

    "the wave shelves alone print at the filament's print temperature: --temps, --step and --fans are refused" {
        for (extra in listOf(listOf("--temps", "200-210"), listOf("--step", "10"), listOf("--fans", "50,100"))) {
            val lines = ArrayList<String>()
            val status = Commands.invoke(listOf("calibrate", "filament", "-cf", made.resolve("0*.toml").toString(), "--tests", "waves") + extra +
                listOf("-o", made.resolve("refused.gcode").toString()), { lines += it }, { lines += it })
            withClue(lines.joinToString("\n")) { status shouldNotBe 0 }
            lines.joinToString("\n") shouldContain "the wave shelves alone"
        }
        // control: with another test beside them, the bands are the plate's to choose again
        val lines = ArrayList<String>()
        val status = Commands.invoke(listOf("calibrate", "filament", "-cf", made.resolve("0*.toml").toString(), "--tests", "waves,overhangs", "--temps", "200-210", "--step", "10",
            "-o", made.resolve("both.gcode").toString()), { lines += it }, { lines += it })
        withClue(lines.joinToString("\n")) { status shouldBe 0 }
    }

    "a plate from before (its reaches called depths, its shelves at their band's temperature and fan, its gauge reading down only, 'past' its word for failed) still gives a sheet, read as before" {
        // written before the comment cap: its conditions on single lines longer than 160 characters, read as they are
        oldPlate.lines().any { it.length > 160 } shouldBe true
        for (l in listOf("band = \"6\"", "temperature = \"205 C\"", "fan = \"100 %\"", "steps = \"17\"")) oldSheet shouldContain "\n$l\n"
        oldSheet shouldContain "waved_down = \"?\""
        oldSheet shouldNotContain "\ncontrols = "
        val r = FilamentRecord.values(filled(oldSheet) { k -> if (k <= 3) Triple("yes", "1", "4") else Triple("no", "past", "past") }, "readings.toml")
        r.reachMm shouldBe (12.0 plusOrMinus 1e-9)
        r.droopShare!! shouldBe (0.25 plusOrMinus 1e-9)
        r.report.joinToString("\n") shouldContain "a plate from before the shelves printed at a slice's conditions"
        r.curl shouldContain "Curl: not read: this plate's gauge reads down only"
        r.readingsForm shouldContain "its steps down"
        // "past", the old word, read as failed (the share's control at its full range, an upper bound)
        val p = FilamentRecord.values(filled(oldSheet) { k -> if (k <= 2) Triple("yes", "1", "past") else Triple("no", "past", "past") }, "readings.toml")
        p.droopShare!! shouldBe (1.0 / 17 plusOrMinus 1e-9)
        p.readings shouldContain "8 mm: yes, 1; ${F}"
        // an older sheet's field: the shelf's depth, read as its reach
        val withDepth = filled(oldSheet) { k -> if (k <= 3) Triple("yes", "1", "4") else Triple("no", "past", "past") }.replace("\nreach = ", "\ndepth = ")
        FilamentRecord.values(withDepth, "readings.toml").reachMm shouldBe (12.0 plusOrMinus 1e-9)
        // control: the plate of this form says the shelves' own conditions, not a plate from before
        FilamentRecord.values(filled { k -> if (k <= 3) Triple("yes", "1 down", "4 down") else Triple("no", F, F) }, "readings.toml").report.joinToString("\n") shouldNotContain "a plate from before"
        // control: a band in neither form is refused
        shouldThrow<IllegalArgumentException> { FilamentRecord.blank(oldPlate.replace("band 6 (205 C, fan 100 %)", "band 6"), "old.gcode") }.message!! shouldContain "give no band"
        // control: the old sheet's readings on a sheet of this form are refused, the sheet to be written again
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled(allBlank) { Triple("yes", "0", "0") }.replace("waved_steps", "waved_down"), "readings.toml") }.message!! shouldContain "write the sheet again"
    }
})
