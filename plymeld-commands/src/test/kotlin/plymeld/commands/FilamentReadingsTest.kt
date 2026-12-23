package plymeld.commands

import com.github.ajalt.clikt.core.parse
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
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
    // two bands (210 and 200 C): band 1 has no room under its shelves for the gauge's two steps, so band 2's carries them
    run {
        val lines = ArrayList<String>()
        val status = Commands.invoke(listOf("calibrate", "filament", "-cf", made.resolve("0*.toml").toString(), "--tests", "waves", "--temps", "200-210", "--step", "10",
            "-o", plate.toString()), { lines += it }, { lines += it })
        withClue(lines.joinToString("\n")) { status shouldBe 0 }
    }
    val gcode = Files.readString(plate)
    val blank = FilamentRecord.blank(gcode, "waves.gcode")
    val depths = listOf(4.0, 8.0, 12.0, 16.0, 20.0)
    /** The sheet with shelf k's readings (waved held, waved steps down, as-laid steps down) from [r]. */
    fun filled(r: (Int) -> Triple<String, String, String>): String {
        var k = 0
        return blank.lines().joinToString("\n") { l ->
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
        blank shouldContain "band = \"2\""
        val back = FilamentRecord.parse(blank, "readings.toml", unreadAllowed = true)
        back.shelves.size shouldBe 5
        back.steps shouldBe 5
        shouldThrow<IllegalArgumentException> { FilamentRecord.values(blank, "readings.toml") }.message!! shouldContain "not read yet"
        // control: a plate without the wave shelves has no sheet
        shouldThrow<IllegalArgumentException> { FilamentRecord.blank(gcode.replace("; wave_shelves = ", "; not_waves = "), "x.gcode") }.message!! shouldContain "none of the tests that read back"
        // control: a cell the conditions list, missing from the g-code
        shouldThrow<IllegalArgumentException> { FilamentRecord.blank(gcode.replace("; CELL: as laid 3", "; CELL: as laid 9"), "x.gcode") }.message!! shouldContain "disagree"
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
})
