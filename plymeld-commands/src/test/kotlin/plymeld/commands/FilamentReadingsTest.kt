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
 * The filament plate's readings and values (FilamentRecord: so far the wave shelves), on a plate of the wave shelves alone
 * made from a copy of the repo's sample config: the sheet lists every depth, reads back unfilled, and refuses itself
 * unfilled; the reach and droop share by the rules (worked out here per case from the readings, not from the plate's
 * figures); each refusal; the values written as the filament's, read back through the whole config, and undone.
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
    val depths = listOf(4.0, 8.0, 12.0, 16.0, 20.0)
    /** [sheet] with shelf k's readings (waved held, waved steps down, as-laid steps down) from [r]. */
    fun filled(sheet: String = blank, r: (Int) -> Triple<String, String, String>): String {
        var k = 0
        return sheet.lines().joinToString("\n") { l ->
            if (l.startsWith("[waves.shelf.")) k = l.removePrefix("[waves.shelf.").removeSuffix("]").toInt()
            when {
                l.startsWith("waved_held = ") -> "waved_held = \"${r(k).first}\""
                l.startsWith("waved_down = ") -> "waved_down = \"${r(k).second}\""
                l.startsWith("as_laid_down = ") -> "as_laid_down = \"${r(k).third}\""
                else -> l
            }
        }
    }

    "the sheet: every depth of the plate, its band and gauge, unread; it reads back, and is refused unfilled" {
        gcode shouldContain "; wave_shelves = depths 4, 8, 12, 16, 20 mm"
        for ((k, d) in depths.withIndex()) blank shouldContain "[waves.shelf.${k + 1}]\ndepth = \"${FilamentRecord.n(d)} mm\""
        blank shouldContain "band = \"1\""
        val back = FilamentRecord.parse(blank, "readings.toml", unreadAllowed = true)
        back.shelves.size shouldBe 5
        back.waves.steps shouldBe 5
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(blank, "readings.toml") }.message!! shouldContain "not read yet"
        // control: a plate without the wave shelves has no sheet
        shouldThrow<IllegalArgumentException> { FilamentRecord.blank(gcode.replace("; wave_shelves = ", "; not_waves = "), "x.gcode") }.message!! shouldContain "none of the tests that read back"
        // control: a cell the conditions list, missing from the g-code
        shouldThrow<IllegalArgumentException> { FilamentRecord.blank(gcode.replace("; CELL: as laid 3", "; CELL: as laid 9"), "x.gcode") }.message!! shouldContain "disagree"
    }

    "the plate's long conditions are continued within the cap (`;+`) and read as on single lines; control: continuations read as comments of their own are not" {
        val wave = gcode.lines().indexOfFirst { it.startsWith("; wave_shelves = ") }
        gcode.lines()[wave + 1] shouldStartWith plymeld.gcode.CommentLines.CONTINUATION
        plymeld.gcode.CommentLines.tooLong(gcode.lineSequence(), 160).isEmpty() shouldBe true
        FilamentRecord.blank(plymeld.gcode.CommentLines.join(gcode), "waves.gcode") shouldBe blank
        runCatching { FilamentRecord.blank(gcode.replace("\n;+", "\n; +"), "waves.gcode") }.getOrNull() shouldNotBe blank
    }

    "the sheet carries the conditions the shelves were printed at: the plate's layer height and bore, its band, the waves', the filament and tool" {
        // the sample config's: tool t1's bore 0.4 mm (01_TOOLS.toml), the layer height half of it (30_PLAN.toml), the bundled
        // waves' spacing and speed (00_defaults.toml), filament pla-white on tool 1 (the loadout)
        for (l in listOf("layer_height = \"0.2 mm\"", "bore = \"0.4 mm\"", "band = \"1\"", "temperature = \"205 C\"", "fan = \"100 %\"", "spacing = \"0.35 mm\"", "bead = \"0.4 mm\"",
            "speed = \"2 mm/s\"", "filament = \"pla-white\"", "tool = \"1\"")) blank shouldContain "\n$l\n"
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
        val r = FilamentRecord.values(filled(sheet) { k -> if (k <= 3) Triple("yes", "1", "4") else Triple("no", "past", "past") }, "readings.toml")
        r.conditions shouldContain "bore 0.4 mm (the beads' width"
        // control: the plate that names its bore says no such thing
        FilamentRecord.values(filled { k -> if (k <= 3) Triple("yes", "1", "4") else Triple("no", "past", "past") }, "readings.toml").conditions shouldNotContain "the beads' width"
    }

    "refused: a sheet whose conditions are missing, or edited to disagree with themselves" {
        val good = filled { k -> if (k <= 3) Triple("yes", "1", "4") else Triple("no", "past", "past") }
        FilamentRecord.values(good, "readings.toml").reachMm shouldBe (12.0 plusOrMinus 1e-9)
        // a field edited: it disagrees with the conditions it is read off
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("\nlayer_height = \"0.2 mm\"\n", "\nlayer_height = \"0.16 mm\"\n"), "readings.toml") }.message!! shouldContain "layer_height is '0.16 mm'"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("\nbore = \"0.4 mm\"\n", "\nbore = \"0.6 mm\"\n"), "readings.toml") }.message!! shouldContain "its conditions give 0.4 mm"
        // the conditions edited: the fields no longer what they give
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace(", bore 0.4 mm, waves spacing", ", bore 0.6 mm, waves spacing"), "readings.toml") }.message!! shouldContain "bore is '0.4 mm'"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("layer.height = 0.2 mm", "layer.height = 0.28 mm"), "readings.toml") }.message!! shouldContain "its conditions give 0.28 mm"
        // the filament or tool edited away from the plate line's
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("\ntool = \"1\"\n", "\ntool = \"2\"\n"), "readings.toml") }.message!! shouldContain "the plate line gives 1"
        // a shelf's depth edited away from the conditions'
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("depth = \"20 mm\"", "depth = \"24 mm\""), "readings.toml") }.message!! shouldContain "not the conditions'"
        // a condition removed
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(good.replace("\nbore = \"0.4 mm\"\n", "\n"), "readings.toml") }.message!! shouldContain "no bore line"
        // a sheet without the conditions at all (only the band and gauge): refused, written again from the plate's g-code
        val bare = good.lines().filterNot { l -> listOf("plate_conditions", "layer_height", "bore", "spacing", "bead", "speed").any { l.startsWith("$it = ") } }.joinToString("\n")
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(bare, "readings.toml") }.message!! shouldContain "write the sheet again from the plate's g-code"
    }

    "the reach: the deepest held within one step, every shallower one too; the droop share there: waved over as laid" {
        // shelves 1 to 3 held (steps 0, 1, 1), 4 and 5 not; at 12 mm the control hung 4 steps
        val r = FilamentRecord.values(filled { k -> when (k) { 1 -> Triple("yes", "0", "1"); 2 -> Triple("yes", "1", "2"); 3 -> Triple("yes", "1", "4"); 4 -> Triple("yes", "2", "past"); else -> Triple("no", "past", "past") } }, "readings.toml")
        r.reachMm shouldBe (12.0 plusOrMinus 1e-9)
        r.droopShare!! shouldBe (0.25 plusOrMinus 1e-9)
        r.reachWhy.first() shouldContain "the next, 16 mm, did not"
        // every shelf held: the deepest, a bound
        val all = FilamentRecord.values(filled { Triple("yes", "1", "3") }, "readings.toml")
        all.reachMm shouldBe (20.0 plusOrMinus 1e-9)
        all.reachWhy.first() shouldContain "at least"
        all.droopShare!! shouldBe (1.0 / 3 plusOrMinus 1e-9)
    }

    "the droop share: a control past the gauge counts its full range (an upper bound); a level control gives 1 or none" {
        val past = FilamentRecord.values(filled { k -> if (k <= 2) Triple("yes", "1", "past") else Triple("no", "past", "past") }, "readings.toml")
        past.reachMm shouldBe (8.0 plusOrMinus 1e-9)
        past.droopShare!! shouldBe (1.0 / 5 plusOrMinus 1e-9)
        past.droopWhy.first() shouldContain "upper bound"
        val level = FilamentRecord.values(filled { k -> if (k == 1) Triple("yes", "0", "0") else Triple("no", "past", "past") }, "readings.toml")
        level.droopShare shouldBe null
        level.droopWhy.first() shouldContain "not measured"
        // control: the waved shelf hung where the control did not: no better than as laid
        FilamentRecord.values(filled { k -> if (k == 1) Triple("yes", "1", "0") else Triple("no", "past", "past") }, "readings.toml").droopShare!! shouldBe (1.0 plusOrMinus 1e-9)
    }

    "refused: none held, out of order, a reading that is not one, a step past the gauge's" {
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("no", "past", "past") }, "readings.toml") }.message!! shouldContain "no waved shelf held"
        // the shallowest hanging two steps: held, but not within one step
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("yes", "2", "3") }, "readings.toml") }.message!! shouldContain "no waved shelf held"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { k -> if (k == 2) Triple("no", "past", "past") else Triple("yes", "0", "1") }, "readings.toml") }.message!! shouldContain "out of order"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("maybe", "0", "1") }, "readings.toml") }.message!! shouldContain "not yes or no"
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(filled { Triple("yes", "6", "1") }, "readings.toml") }.message!! shouldContain "not 0 to 5"
    }

    "the values written as the filament's, read back through the whole config, and undone" {
        val dir = copy(); val f = dir.resolve("01_FILAMENTS.toml"); val original = Files.readString(f)
        val sheet = dir.resolve("readings.toml")
        Files.writeString(sheet, filled { k -> when (k) { 1, 2, 3 -> Triple("yes", "1", "4"); else -> Triple("no", "past", "past") } })
        FilamentPlateValuesCommand().parse(listOf("-cf", dir.resolve("0*.toml").toString(), "--journal", dir.resolve("journal.json").toString(), "--plate-gcode", plate.toString(), sheet.toString()))
        val written = Files.readString(f)
        written shouldContain "# Measured: the wave overhangs' reach"
        written shouldContain "Readings (depth: waved shelf held"
        // the conditions beside each value: the layer height and bore first, then the wave shelves' own
        Regex("""# Conditions: layer\.height 0\.2 mm, bore 0\.4 mm; depths 4, 8""").findAll(written).count() shouldBe 2
        // control: the other plate's sheet says its own
        FilamentRecord.values(filled(otherBlank) { k -> if (k <= 3) Triple("yes", "1", "2") else Triple("no", "past", "past") }, "readings.toml").conditions shouldContain "layer.height 0.16 mm, bore 0.6 mm;"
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
    }

    "the sheet says how to read the shelves: from the front, W the waved left of each gauge, C the control right of it" {
        val head = blank.lines().filter { it.startsWith("# ") }.joinToString(" ") { it.removePrefix("# ") }
        head shouldContain "the shelf left of the gauge is the waved one (marked W)"
        head shouldContain "the one right of it the as-laid control (marked C)"
        head shouldContain "Look from the front (the gauges' side) with your eye at the shelves' height, not from above"
        // the conditions: the shelves' own, a slice's wave overhangs'
        gcode shouldContain "band 1, the shelves at 205 C, fan 100 %"
        FilamentRecord.values(filled { k -> if (k <= 3) Triple("yes", "1", "4") else Triple("no", "past", "past") }, "readings.toml").report.joinToString("\n") shouldContain "Measured at 205 C, fan 100 %, a slice's wave overhangs'"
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

    "a plate from before, its shelves printed at their band's temperature and fan, still gives a sheet that reads back" {
        // the conditions block of a plate made before the shelves printed at a slice's conditions, with its cells
        val old = (listOf(
            "; CALIBRATION_PLATE_START",
            "; plate = filament",
            "; filament = pla-white, tool 1, build plate textured-pei",
            "; first_layer_height = 0.2 mm (the plate's layers shifted up by 0 mm from its design), layer.height = 0.2 mm, line.width = 0.44 mm, first_layer_line_width = 0.5 mm (the bases and the post), flow_ratio = 1",
            "; wave_shelves = depths 4, 8, 12, 16, 20 mm (left to right, each a waved shelf, its gauge, its as-laid control), band 6 (205 C, fan 100 %), 3 layers from z 18.4 mm, " +
                "gauge 17 steps of 1 mm (every other one cut, the first under the shelves cut), bore 0.4 mm, waves spacing 0.35 mm, overlap 0.1 mm, neck.min 0.7 mm, bead 0.4 mm, " +
                "line.area 0.16 mm2, 2 mm/s; as laid 0.4 mm bridge lines at flow 1, 30 mm/s; 5000 mm/s2",
            "; CALIBRATION_PLATE_END") + (1..5).flatMap { listOf("; CELL: waves $it", "; CELL: as laid $it") }).joinToString("\n")
        // written before the comment cap: its conditions on single lines longer than 160 characters, read as they are
        old.lines().any { it.length > 160 } shouldBe true
        val sheet = FilamentRecord.blank(old, "old.gcode")
        for (l in listOf("band = \"6\"", "temperature = \"205 C\"", "fan = \"100 %\"", "steps = \"17\"")) sheet shouldContain "\n$l\n"
        val r = FilamentRecord.values(filled(sheet) { k -> if (k <= 3) Triple("yes", "1", "4") else Triple("no", "past", "past") }, "readings.toml")
        r.reachMm shouldBe (12.0 plusOrMinus 1e-9)
        r.report.joinToString("\n") shouldContain "a plate from before the shelves printed at a slice's conditions"
        // control: the plate of this form says the shelves' own conditions, not a plate from before
        FilamentRecord.values(filled { k -> if (k <= 3) Triple("yes", "1", "4") else Triple("no", "past", "past") }, "readings.toml").report.joinToString("\n") shouldNotContain "a plate from before"
        // control: a band in neither form is refused
        shouldThrow<IllegalArgumentException> { FilamentRecord.blank(old.replace("band 6 (205 C, fan 100 %)", "band 6"), "old.gcode") }.message!! shouldContain "give no band"
    }
})
