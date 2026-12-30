package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A filament with first-layer settings for other build plates than the one the loadout names (FirstLayerPlates): `plan`,
 * `slice`, and the calibration plates refuse before anything is decided or written, and go on with a warning where the
 * plate is stated for the run. Controls: a matching plate, a filament with no first-layer settings, and a filament that
 * never prints on the bed go on with nothing said.
 */
class OtherPlateTest : StringSpec({
    val dir = Files.createTempDirectory("plymeld-other-plate")
    fun box(x0: Double, x1: Double, z0: Double, z1: Double): String {
        val v = listOf(doubleArrayOf(x0, 0.0, z0), doubleArrayOf(x1, 0.0, z0), doubleArrayOf(x1, 10.0, z0), doubleArrayOf(x0, 10.0, z0),
            doubleArrayOf(x0, 0.0, z1), doubleArrayOf(x1, 0.0, z1), doubleArrayOf(x1, 10.0, z1), doubleArrayOf(x0, 10.0, z1))
        val f = listOf(listOf(0, 2, 1), listOf(0, 3, 2), listOf(4, 5, 6), listOf(4, 6, 7), listOf(0, 1, 5), listOf(0, 5, 4),
            listOf(1, 2, 6), listOf(1, 6, 5), listOf(2, 3, 7), listOf(2, 7, 6), listOf(3, 0, 4), listOf(3, 4, 7))
        return "<mesh><vertices>" + v.joinToString("") { "<vertex x=\"${it[0]}\" y=\"${it[1]}\" z=\"${it[2]}\"/>" } + "</vertices><triangles>" +
            f.joinToString("") { "<triangle v1=\"${it[0]}\" v2=\"${it[1]}\" v3=\"${it[2]}\"/>" } + "</triangles></mesh>"
    }
    /** One object of two parts, the first on filament 1, the second on filament 2: beside each other on the bed, or the second on top of the first. */
    fun pair(name: String, second: String): Path = dir.resolve("$name.3mf").also { file ->
        ZipOutputStream(Files.newOutputStream(file)).use { z ->
            z.putNextEntry(ZipEntry("3D/3dmodel.model"))
            z.write(("""<?xml version="1.0" encoding="utf-8"?><model unit="millimeter" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02"><resources>""" +
                """<object id="1" type="model">${box(0.0, 10.0, 0.0, 2.0)}</object><object id="2" type="model">$second</object>""" +
                """<object id="3" type="model"><components><component objectid="1"/><component objectid="2"/></components></object>""" +
                """</resources><build><item objectid="3" transform="1 0 0 0 1 0 0 0 1 100 100 0"/></build></model>""").toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("Metadata/model_settings.config"))
            z.write(("""<?xml version="1.0" encoding="UTF-8"?><config><object id="3"><metadata key="name" value="$name"/>""" +
                """<part id="1" subtype="normal_part"><metadata key="name" value="a"/><metadata key="extruder" value="1"/></part>""" +
                """<part id="2" subtype="normal_part"><metadata key="name" value="b"/><metadata key="extruder" value="2"/></part>""" +
                """</object></config>""").toByteArray())
            z.closeEntry()
        }
    }
    val beside = pair("beside", box(10.0, 20.0, 0.0, 2.0))
    val onTop = pair("ontop", box(0.0, 10.0, 2.0, 4.0))
    val hw = """
        [hardware.machine.m]
        model = "qidi-q2"
        build.x = "250 mm"
        build.y = "250 mm"
        build.z = "250 mm"
        motion.travel.speed = "300 mm/s"
        motion.print.speed = "300 mm/s"
        motion.print.acceleration = "5000 mm/s2"
        motion.travel.acceleration = "= machine.motion.print.acceleration"
        firmware.flavor = "klipper"
        firmware.arcs = "false"
        firmware.exclude_object = "false"
        gcode.start = "M83\nM140 S{first_layer_bed_temperature}\nM109 S{first_layer_nozzle_temperature}"
        gcode.end = "M104 S0"
        [hardware.tool.t1]
        machine = "m"
        index = "1"
        bore = "0.4 mm"
        layer.height.min = "= tool.bore / 5"
        layer.height.max = "= tool.bore * 0.75"
        [hardware.filament.first]
        like = "pla-generic"
        [hardware.filament.second]
        like = "pla-generic"
        [plan]
        pose = "as-given"
        placement = "center"
    """.trimIndent()
    /** A window for [filament] on [plate], as `calibrate first-layer values` writes one. */
    fun window(filament: String, plate: String) = "\n[hardware.filament.$filament.first_layer.window.$plate]\nbore = \"0.4 mm\"\n\"220 C\" = { height.min = \"0.2 mm\", speed.max = \"60 mm/s\" }\n" +
        "\"230 C\" = { height.min = \"0.2 mm\", speed.max = \"60 mm/s\" }\n\"200 C\" = { height.min = \"0.2 mm\", speed.max = \"60 mm/s\" }\n"
    var n = 0
    /** A config file: the hardware, [more], and a loadout of both filaments on build plate [plate]. */
    fun config(plate: String, more: String = ""): Path = dir.resolve("c${n++}.toml").also {
        Files.writeString(it, "$hw\n$more\n[hardware.machine.m.loadout]\nplate = \"$plate\"\nslot.1.filament = \"first\"\nslot.2.filament = \"second\"\n") }
    class Ran(val status: Int, val text: String)
    fun run(vararg words: String): Ran { val out = StringBuilder(); val st = Commands.invoke(words.toList(), { out.appendLine(it) }); return Ran(st, out.toString()) }
    fun plan(cfg: Path, model: Path = beside, vararg more: String) = run("plan", "-cf", cfg.toString(), "-m", model.toString(), *more)
    val stated = arrayOf("-cv", "hardware.machine.m.loadout.plate=cool")
    val refused = "nothing was sliced"
    /** The plate and the plates in the warning a print on the wrong plate's settings gives. */
    val warned = "filament 'first' has a first-layer window for build plate 'pei', not for 'cool'"

    "a plate the filament has no first-layer settings for refuses the plan and the slice, before anything is decided or written, with both ways on" {
        val cfg = config("cool", window("first", "pei"))
        val out = dir.resolve("refused.gcode")
        val slice = run("slice", "-cf", cfg.toString(), "-m", beside.toString(), "-o", out.toString())
        for (r in listOf(slice, plan(cfg))) withClue(r.text) {
            r.status shouldNotBe 0
            r.text shouldContain refused
            // the filament, its plate, and the plate named, each with where it was set
            r.text shouldContain "filament 'first' has first-layer settings for build plate 'pei' (hardware.filament.first.first_layer.window.pei, $cfg:"
            r.text shouldContain "none for 'cool', the plate this print names (hardware.machine.m.loadout.plate, $cfg:"
            r.text shouldContain "plymeld cannot see which plate is on the printer"
            r.text shouldContain "-cv hardware.machine.m.loadout.plate=pei"
            r.text shouldContain "-cv hardware.machine.m.loadout.plate=cool"
            r.text shouldContain "plymeld calibrate first-layer --filament first --tool 1 --plate cool -o first-layer.gcode"
            r.text shouldContain "hardware.filament.first.bed.cool.temperature.first_layer"
            // the other filament has no first-layer settings on any plate: it is not named
            r.text shouldNotContain "filament 'second'"
            // before anything is decided
            r.text shouldNotContain "object order"
        }
        Files.exists(out) shouldBe false
    }

    "the plate stated for the run goes on with the warning, in plan, slice, and a slice from the g-code that recorded it" {
        val cfg = config("cool", window("first", "pei"))
        withClue("plan") { plan(cfg, beside, *stated).let { withClue(it.text) { it.status shouldBe 0; it.text shouldContain warned; it.text shouldNotContain refused } } }
        val a = dir.resolve("stated.gcode"); val b = dir.resolve("again.gcode")
        run("slice", "-cf", cfg.toString(), "-m", onTop.toString(), "--slot", "1", "-o", a.toString(), *stated).let { withClue(it.text) { it.status shouldBe 0; it.text shouldContain warned } }
        run("slice", "--from", a.toString(), "-m", onTop.toString(), "--slot", "1", "-o", b.toString()).let { withClue(it.text) { it.status shouldBe 0 } }
        // the plate's bed temperature, as stated: 35 C for PLA on the bundled cool plate
        Files.readString(a).lines() shouldContain "M140 S35"
        // control: the same value in a config file is what the loadout says, not a statement for this run
        val file = dir.resolve("loadout.toml").also { Files.writeString(it, "[hardware.machine.m.loadout]\nplate = \"cool\"\n") }
        plan(cfg, beside, "-cf", file.toString()).let { withClue(it.text) { it.status shouldNotBe 0; it.text shouldContain refused; it.text shouldContain "$file:2" } }
    }

    "controls: the filament's own plate, settings on both plates, and a filament with none go on with nothing said" {
        for ((what, cfg) in listOf("its own plate" to config("pei", window("first", "pei")),
            "a window on each plate" to config("cool", window("first", "pei") + window("first", "cool")),
            "no first-layer settings" to config("cool"))) withClue(what) {
            plan(cfg).let { withClue(it.text) { it.status shouldBe 0; it.text shouldNotContain refused; it.text shouldNotContain "not for 'cool'" } }
        }
        // a value set by hand for the plate named is first-layer settings for it: not refused
        plan(config("cool", window("first", "pei") + "\n[hardware.filament.first.bed.cool]\ntemperature.first_layer = \"40 C\"\n")).let { withClue(it.text) { it.status shouldBe 0; it.text shouldNotContain refused } }
    }

    "a bed temperature or a speed of the filament's own on another plate alone refuses too, and stated warns" {
        for (own in listOf("temperature.print = \"65 C\"", "first_layer.speed = \"30 mm/s\"")) withClue(own) {
            val cfg = config("cool", "[hardware.filament.first.bed.pei]\n$own\n")
            plan(cfg).let { withClue(it.text) { it.status shouldNotBe 0; it.text shouldContain refused; it.text shouldContain "hardware.filament.first.bed.pei." } }
            plan(cfg, beside, *stated).let { withClue(it.text) { it.status shouldBe 0; it.text shouldContain "filament 'first' has first-layer settings for build plate 'pei'"; it.text shouldContain "not for 'cool'" } }
        }
    }

    "two filaments: one on the bed with settings for another plate refuses, naming it alone; both off are both named" {
        plan(config("cool", window("second", "pei") + window("first", "cool"))).let { withClue(it.text) {
            it.status shouldNotBe 0; it.text shouldContain "filament 'second' has first-layer settings"; it.text shouldNotContain "filament 'first' has first-layer settings" } }
        plan(config("cool", window("second", "pei") + window("first", "pei"))).let { withClue(it.text) {
            it.status shouldNotBe 0; it.text shouldContain "filament 'second' has first-layer settings"; it.text shouldContain "filament 'first' has first-layer settings" } }
    }

    "a filament that never prints on the bed does not refuse where the pose is locked; it does where the pose is still to be decided" {
        val cfg = config("cool", window("second", "pei"))
        plan(cfg, onTop).let { withClue(it.text) { it.status shouldBe 0; it.text shouldNotContain refused } }
        // control: the filament under it, on the bed
        plan(config("cool", window("first", "pei")), onTop).let { withClue(it.text) { it.status shouldNotBe 0; it.text shouldContain refused } }
        // control: with the pose to decide, the part may come to stand on the bed
        val free = dir.resolve("free.toml").also { Files.writeString(it, Files.readString(cfg).replace("pose = \"as-given\"\n", "").replace("placement = \"center\"\n", "")) }
        plan(free, onTop).let { withClue(it.text) { it.status shouldNotBe 0; it.text shouldContain "filament 'second' has first-layer settings" } }
    }

    "a support filament counts where support is locked on: it stands on the bed" {
        val support = "\n[plan.support]\nenabled = \"true\"\nslot = \"2\"\n"
        val one = dir.resolve("one.toml")
        fun cfg(more: String) = Files.writeString(one, Files.readString(config("cool", window("second", "pei") + more)))
        // every part printed from slot 1, so filament 2 prints nothing but the support
        cfg(support)
        plan(one, onTop, "--slot", "1").let { withClue(it.text) { it.status shouldNotBe 0; it.text shouldContain "filament 'second' has first-layer settings" } }
        // control: no support, and filament 2 prints nothing
        cfg("")
        plan(one, onTop, "--slot", "1").let { withClue(it.text) { it.status shouldBe 0; it.text shouldNotContain refused } }
    }

    "a calibration plate refuses the loadout's plate as a slice does; --plate states it; the first-layer plate, which measures it, never refuses" {
        val cfg = config("cool", window("first", "pei"))
        val out = dir.resolve("plate.gcode")
        fun calibrate(kind: String, vararg more: String) = run("calibrate", kind, "-cf", cfg.toString(), "--filament", "first", "-o", out.toString(), *more)
        calibrate("motion").let { withClue(it.text) { it.status shouldNotBe 0; it.text shouldContain refused; it.text shouldContain "--plate pei"; it.text shouldContain "(--plate cool)" } }
        Files.exists(out) shouldBe false
        calibrate("motion", "--plate", "cool").let { withClue(it.text) { it.text shouldNotContain refused; it.text shouldContain "not for 'cool'" } }
        calibrate("motion", *stated).let { withClue(it.text) { it.text shouldNotContain refused } }
        calibrate("first-layer", "--temps", "215").let { withClue(it.text) { it.status shouldBe 0; it.text shouldNotContain refused } }
    }
})
