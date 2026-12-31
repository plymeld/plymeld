package plymeld.commands

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path

/**
 * The support plate end to end on the repo's sample config (test-models/config): `plymeld calibrate support` writes the plate
 * only when it prints as specified and its own controls are caught, so a written plate is the test; its options, and what it
 * refuses; a second filament's roof; then `support readings` writes the sheet to grade from the plate's g-code, and `support
 * values` turns a graded sheet into the pair's gap and roof spacing in the filament's config file. Controls: another plate's
 * g-code, a plate whose conditions and cells disagree, a sheet with a "?" left or a word that is no grade, and one with no
 * clean release are each refused, nothing written.
 */
class SupportReadingsTest : StringSpec({
    val samples = Path.of("..", "test-models", "config").toAbsolutePath().normalize()
    fun copy(): Path = Files.createTempDirectory("plymeld-support").also { d -> Files.list(samples).use { s -> s.forEach { Files.copy(it, d.resolve(it.fileName)) } } }
    val d = copy()
    class Said(val status: Int, val text: String)
    fun run(vararg args: String): Said { val lines = ArrayList<String>(); val s = Commands.invoke(args.toList(), { lines += it }, { lines += it }); return Said(s, lines.joinToString("\n")) }
    fun cf(dir: Path = d) = arrayOf("-cf", dir.resolve("0*.toml").toString())
    fun plate(out: String, vararg more: String, dir: Path = d) = run("calibrate", "support", *cf(dir), *more, "-o", d.resolve(out).toString())
    fun ok(s: Said) = s.also { withClue(it.text) { it.status shouldBe 0 } }
    fun refused(s: Said, words: String) = withClue(s.text) { (s.status != 0) shouldBe true; s.text.replace(Regex("\\s+"), " ") shouldContain words }

    val made = ok(plate("support.gcode"))
    val gcode = Files.readString(d.resolve("support.gcode"))

    "the plate on the samples: nine pads, three gaps by three roof spacings, its conditions and its page" {
        gcode shouldContain "; plate = support"
        gcode shouldContain "; filament = pla-white, tool 1, build plate textured-pei"
        for (l in listOf("pad 1 = gap 0.2 mm, roof touching", "pad 3 = gap 0.6 mm, roof touching", "pad 4 = gap 0.2 mm, roof 0.4 mm", "pad 9 = gap 0.6 mm, roof 0.8 mm")) gcode shouldContain "; $l\n"
        gcode shouldNotContain "; pad 10 = "
        val page = Files.readString(d.resolve("support.md"))
        page shouldContain "## How to grade the pads"
        page shouldContain "hardware.filament.pla-white.support.pla-white.gap.top.min"
        Files.exists(d.resolve("support.png")) shouldBe true
        println(made.text)
    }

    "its options: the layer height, the gaps in its layers, the roof spacings; what they cannot be is refused, nothing written" {
        ok(plate("thin.gcode", "--layer-height", "0.12", "--gaps", "0.12,0.24", "--spacings", "touching,0.5"))
        val g = Files.readString(d.resolve("thin.gcode"))
        g shouldContain "; layer_height = 0.12 mm"
        g shouldContain "; pad 4 = gap 0.24 mm, roof 0.5 mm\n"
        g shouldNotContain "; pad 5 = "
        refused(plate("no.gcode", "--gaps", "0.2,0.3"), "0.3 mm is not; the nearest is 0.4 mm")
        refused(plate("no.gcode", "--gaps", "0.4,0.2"), "smallest first")
        refused(plate("no.gcode", "--spacings", "0.4,touching"), "closest first")
        refused(plate("no.gcode", "--spacings", "loose"), "--spacings")
        refused(plate("no.gcode", "--layer-height", "0.4"), "over the tool's thickest layer")
        refused(plate("no.gcode", "--gaps", (1..8).joinToString(",") { "${it * 2 / 10.0}" }), "give fewer --gaps or --spacings")
        refused(plate("no.gcode", "--interface-filament", "petg-generic"), "'petg-generic' (--interface-filament, or the config's plan.support) is not loaded")
        Files.exists(d.resolve("no.gcode")) shouldBe false
    }

    // a second tool holding PETG (placeholder values): the sample machine is one tool, so the tools' own details are the first's
    val d2 = copy()
    Files.writeString(d2.resolve("05_T2.toml"), """
        [hardware.machine.example-corexy]
        model = "flashforge-c5"
        firmware.exclude_object = "false"
        gcode.start = "M83\nT{initial_tool}\nM109 S{first_layer_nozzle_temperature} T{initial_tool}"
        gcode.end = "M104 S0"
        tool_change.kind = "swap_tool"
        tool_change.time = "10 s"
        loadout.tool.t2.filament = "petg-generic"
        [hardware.tool.t2]
        machine = "example-corexy"
        index = "2"
        bore = "0.4 mm"
        layer.height.min = "0.08 mm"
        layer.height.max = "0.3 mm"
    """.trimIndent())
    fun changer(out: String, vararg more: String) = plate(out, "--gaps", "0.2,0.4", "--spacings", "touching", *more, dir = d2)

    "the roof in a second filament: laid by the tool it is loaded on, by the option or as the config names it, alike" {
        ok(changer("pair.gcode", "--interface-filament", "petg-generic"))
        val g = Files.readString(d.resolve("pair.gcode"))
        g shouldContain "; support_body = pla-white, tool 1, "
        g shouldContain "; support_roof = petg-generic, tool 2, "
        g.lines().any { it.trim() == "T1" || it.startsWith("T1 ") } shouldBe true
        ok(changer("named.gcode", "-cv", "plan.support.interface.filament.pla-white=petg-generic"))
        fun moves(f: String) = Files.readString(d.resolve(f)).lines().filter { it.startsWith("G1 ") }
        (moves("named.gcode") == moves("pair.gcode")) shouldBe true
        // the option over the config's name: one filament, no change
        ok(changer("own.gcode", "-cv", "plan.support.interface.filament.pla-white=petg-generic", "--interface-filament", "pla-white"))
        Files.readString(d.resolve("own.gcode")) shouldContain "; support_roof = pla-white, tool 1, "
        SupportRecord.parse(SupportRecord.blank(g, "pair.gcode"), "s", ungradedAllowed = true).roof shouldBe "petg-generic"
    }

    "the sheet to grade: an entry per pad, two '?' each; another plate and a plate whose conditions and cells disagree are refused" {
        val sheet = SupportRecord.blank(gcode, "support.gcode")
        sheet.lines().count { it.startsWith("[pad.") } shouldBe 9
        sheet.lines().count { it.endsWith(" = \"?\"") } shouldBe 18
        sheet shouldContain "[pad.5]\ngap = \"0.4 mm\"\nroof = \"0.4 mm\"\nrelease = \"?\"\nunderside = \"?\""
        ok(run("calibrate", "flow", *cf(), "-o", d.resolve("flow.gcode").toString()))
        shouldThrow<IllegalArgumentException> { SupportRecord.blank(Files.readString(d.resolve("flow.gcode")), "flow.gcode") }
        shouldThrow<IllegalArgumentException> { SupportRecord.blank(gcode.replace("; plate = support", "; plate = seams"), "x.gcode") }.message!! shouldContain "not a support plate"
        shouldThrow<IllegalArgumentException> { SupportRecord.blank(gcode.replace("; pad 9 = gap 0.6 mm, roof 0.8 mm\n", ""), "x.gcode") }.message!! shouldContain "the g-code prints a pad 9"
        shouldThrow<IllegalArgumentException> { SupportRecord.blank(gcode.replace("; CELL: pad 2 support interface", "; CELL: pad 2 support"), "x.gcode") }.message!! shouldContain "lays no roof under it"
    }

    /** The sheet with pad k (1-based) graded by [grade]: release, underside. */
    fun graded(sheet: String = SupportRecord.blank(gcode, "support.gcode"), grade: (Int) -> Pair<String, String>): String {
        var k = 0
        return sheet.lines().joinToString("\n") { l ->
            Regex("\\[pad\\.(\\d+)]").matchEntire(l)?.let { k = it.groupValues[1].toInt() }
            when (l) { "release = \"?\"" -> "release = \"${grade(k).first}\""; "underside = \"?\"" -> "underside = \"${grade(k).second}\""; else -> l } }
    }
    // the closed roof holds at 0.2 and 0.4 mm; the open one lets go at 0.4 mm, its underside as good
    val openWins = graded { k -> when (k) { 1, 2 -> "bad" to "bad"; 3 -> "good" to "marginal"; 4 -> "marginal" to "good"; 5 -> "good" to "good"; else -> "good" to "bad" } }
    val closedWins = graded { k -> if (k % 3 == 1) "marginal" to "good" else "good" to "good" }

    "a sheet not graded, a word that is no grade, and no clean release are refused" {
        fun v(t: String) = shouldThrow<IllegalArgumentException> { SupportRecord.values(t, "readings.toml") }.message!!
        v(SupportRecord.blank(gcode, "support.gcode")) shouldContain "not graded yet"
        v(graded { "good" to "fine" }) shouldContain "'fine' is not a grade"
        v(graded { "marginal" to "good" }) shouldContain "wider gaps (`--gaps`; the widest here was 0.6 mm)"
        SupportRecord.values(openWins, "readings.toml").let { it.gapMm shouldBe 0.4; it.spacingMm shouldBe 0.4 }
    }

    "the values written with the filament for its roof's, read back by the config, taken by a slice, and undone; a touching roof takes the spacing out" {
        val dir = copy(); val f = dir.resolve("01_FILAMENTS.toml"); val original = Files.readString(f)
        val sheet = dir.resolve("readings.toml"); val journal = arrayOf("--journal", dir.resolve("journal.json").toString())
        fun values(vararg more: String) = run("calibrate", "support", "values", *cf(dir), *journal, *more, sheet.toString())
        fun setting(id: String): Any? = plymeld.config.ConfigSetup.setup(plymeld.config.Config(plymeld.config.ConfigStack.load(listOf(dir.resolve("0*.toml").toString()), emptyList()),
            listOf(plymeld.config.ModelObject("o", listOf("o"), listOf(1), "o.stl")))).setup.let { plymeld.model.Resolver.resolveOrNull(it, id, plymeld.model.Context(0))?.value }
        setting("plan.support.gap.top.min") shouldBe 0.2
        Files.writeString(sheet, openWins)
        ok(values("--dry-run")); Files.readString(f) shouldBe original
        val said = ok(values()).text
        val written = Files.readString(f)
        written shouldContain "# Measured: the least gap over support under 'pla-white' roofed in 'pla-white'"
        written.replace("\n# ", " ") shouldContain "0.2 mm, touching: bad, bad; 0.4 mm, touching: bad, bad; 0.6 mm, touching: good, marginal"
        said shouldContain "support.pla-white.interface.spacing = \"0.4 mm\""
        setting("plan.support.gap.top.min") shouldBe 0.4; setting("plan.support.interface.spacing") shouldBe 0.4
        // a second reading that chooses touching lines: the spacing goes
        Files.writeString(sheet, closedWins)
        ok(values()).text shouldContain "taken out: the lines touching"
        Files.readString(f) shouldNotContain "interface.spacing"
        setting("plan.support.gap.top.min") shouldBe 0.4; setting("plan.support.interface.spacing") shouldBe null
        // undone one by one, the file is as it was
        val j = dir.resolve("journal.json")
        ok(run("journal", j.toString(), "--undo")); Files.readString(f) shouldBe written
        ok(run("journal", j.toString(), "--undo")); Files.readString(f) shouldBe original
    }

    "a spacing another line still gives refuses a touching roof; a value under plan.support is said to win; another tool or filament than the plate's is refused" {
        val dir = copy(); val sheet = dir.resolve("readings.toml"); Files.writeString(sheet, closedWins)
        val f = dir.resolve("01_FILAMENTS.toml"); val original = Files.readString(f)
        fun values(vararg more: String) = run("calibrate", "support", "values", *cf(dir), "--journal", dir.resolve("journal.json").toString(), *more, sheet.toString())
        refused(values("-cv", "hardware.filament.pla-generic.support.pla-generic.interface.spacing=0.3 mm"), "Take that line out first; nothing written")
        Files.readString(f) shouldBe original
        refused(values("--filament", "petg-generic"), "'petg-generic'")
        ok(values("--dry-run", "-cv", "plan.support.gap.top.value=0.2 mm")).text.replace(Regex("\\s+"), " ") shouldContain "note: plan.support.gap.top.value = \"0.2 mm\""
        ok(values("--dry-run")).text shouldNotContain "stays in force"
    }
})
