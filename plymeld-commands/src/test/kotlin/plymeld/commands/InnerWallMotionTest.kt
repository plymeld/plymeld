package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import plymeld.config.Config
import plymeld.config.ConfigFiles
import plymeld.config.ConfigSetup
import plymeld.config.ConfigStack
import java.nio.file.Files
import java.nio.file.Path

/**
 * Inner walls' own speed and acceleration (plan.mechanism.motion.inner_walls.speed, .acceleration), read from the g-code of the
 * repo's hole block: outer walls, inner walls, and infill each at the speed and acceleration set for them. Control: unset, the
 * inner walls at the infill's (the machine's print speed and acceleration). An inner wall may be faster than the machine's
 * print speed up to its top speed, past which the pre-print check refuses the file; control: an outer wall past the print
 * speed is refused. The switch these settings replaced (inner_walls.as_visible), read from an old config, slices to the same
 * commands as the speeds it stood for written out, and so does the config `plymeld migrate` makes of it.
 * (Per object and per part: PartMotionTest.)
 */
class InnerWallMotionTest : StringSpec({
    val block = Path.of("..").toAbsolutePath().normalize().resolve("test-models/holeblock.stl")
    val d: Path = Files.createTempDirectory("plymeld-inner")
    // speeds the melt rate and the minimum layer time leave alone: a high maximum flow, the cooling slow-down off
    fun config(motion: String, machine: String = "") = """
        [hardware.machine.m]
        model = "qidi-q2"
        build.x = "250 mm"
        build.y = "250 mm"
        build.z = "250 mm"
        motion.speed.max = "600 mm/s"
        motion.acceleration.max = "8000 mm/s2"
        motion.travel.speed = "400 mm/s"
        motion.print.speed = "300 mm/s"
        motion.print.acceleration = "5000 mm/s2"
        motion.travel.acceleration = "5000 mm/s2"
        firmware.flavor = "klipper"
        firmware.arcs = "false"
        firmware.exclude_object = "false"
        gcode.start = "M109 S{first_layer_nozzle_temperature}"
        gcode.end = "M104 S0"
        $machine
        [hardware.tool.t1]
        machine = "m"
        bore = "0.4 mm"
        layer.height.min = "0.08 mm"
        layer.height.max = "0.3 mm"
        [hardware.machine.m.loadout]
        plate = "pei"
        tool.t1.filament = "pla-generic"
        [hardware.filament.pla-generic]
        cooling.slowdown.enabled = "false"
        melt.flow.max = "100 mm3/s"
        [plan]
        pose = "as-given"
        placement = "center"
        technique.flat.heights = "one"
        technique.flat.layer.height = "0.2 mm"
        technique.scarf_seam.enabled = "false"
        [plan.mechanism.motion]
        $motion
    """.trimIndent()
    val visible = "visible.speed = \"75 mm/s\"\nvisible.acceleration = \"1500 mm/s2\""

    class Sliced(val code: Int, val said: String, val gcode: String) {
        /** What the printer runs: the lines without their comments, so not the source block either. */
        val commands: List<String> = gcode.lines().map { it.substringBefore(';').trim() }.filter { it.isNotEmpty() }
        /** The fastest feed (mm/s) and the accelerations of [feature]'s printing moves above the first layer. */
        fun motion(feature: String): Pair<Double, Set<Double>> {
            var at = ""; var f = 0.0; var a = Double.NaN; var layer = -1
            val feeds = ArrayList<Double>(); val accels = HashSet<Double>()
            for (l in gcode.lines()) {
                if (l.startsWith("; PLYMELD_SOURCE_BLOCK_START")) break
                when {
                    l.startsWith("; CHANGE_LAYER") -> layer++
                    l.startsWith("; FEATURE: ") -> at = l.removePrefix("; FEATURE: ")
                    l.startsWith("M204 S") -> a = l.removePrefix("M204 S").trim().toDouble()
                    l.startsWith("SET_VELOCITY_LIMIT") && "ACCEL=" in l -> a = Regex("ACCEL=([0-9.]+)").find(l)!!.groupValues[1].toDouble()
                    l.startsWith("G1 ") -> {
                        Regex(" F([0-9.]+)").find(l)?.let { f = it.groupValues[1].toDouble() / 60 }
                        if (layer >= 1 && at == feature && Regex(" E[0-9.]").containsMatchIn(l) && Regex(" [XY]").containsMatchIn(l)) { feeds += f; accels += a }
                    }
                }
            }
            withClue("$feature has printing moves") { feeds.isNotEmpty() shouldBe true }
            return feeds.max() to accels
        }
    }
    var n = 0
    fun slice(text: String): Sliced {
        val cfg = d.resolve("c${n++}.toml").also { Files.writeString(it, text) }
        val out = d.resolve("c$n.gcode")
        val said = StringBuilder()
        val code = Commands.invoke(listOf("slice", "-cf", cfg.toString(), "-m", block.toString(), "-o", out.toString()), { said.appendLine(it) })
        return Sliced(code, said.toString(), if (Files.exists(out)) Files.readString(out) else "")
    }

    "outer walls, inner walls, and infill each at their own speed and acceleration; control: with none of their own, inner walls at the infill's" {
        val own = slice(config("$visible\ninner_walls.speed = \"150 mm/s\"\ninner_walls.acceleration = \"2500 mm/s2\""))
        withClue(own.said) { own.code shouldBe 0 }
        own.motion("Outer wall") shouldBe (75.0 to setOf(1500.0))
        own.motion("Inner wall") shouldBe (150.0 to setOf(2500.0))
        own.motion("Sparse infill") shouldBe (300.0 to setOf(5000.0))
        own.motion("Internal solid infill") shouldBe (300.0 to setOf(5000.0))
        val unset = slice(config(visible))
        unset.motion("Outer wall") shouldBe (75.0 to setOf(1500.0))
        unset.motion("Inner wall") shouldBe (300.0 to setOf(5000.0))
        unset.motion("Sparse infill") shouldBe (300.0 to setOf(5000.0))
    }

    "an inner wall past the machine's print speed prints, one past its top speed is refused; control: an outer wall past the print speed is refused" {
        val faster = slice(config("$visible\ninner_walls.speed = \"500 mm/s\"\ninner_walls.acceleration = \"7000 mm/s2\""))
        withClue(faster.said) { faster.code shouldBe 0 }
        faster.motion("Inner wall") shouldBe (500.0 to setOf(7000.0))
        faster.motion("Sparse infill") shouldBe (300.0 to setOf(5000.0))
        val over = slice(config("$visible\ninner_walls.speed = \"700 mm/s\""))
        (over.code != 0) shouldBe true
        over.said shouldContain "an inner wall at 700"
        over.said shouldContain "over the machine's top speed 600"
        val hard = slice(config("$visible\ninner_walls.acceleration = \"9000 mm/s2\""))
        (hard.code != 0) shouldBe true
        hard.said shouldContain "acceleration 9000 over the machine's 8000"
        val outer = slice(config("visible.speed = \"500 mm/s\"\nvisible.acceleration = \"1500 mm/s2\"\ninner_walls.speed = \"500 mm/s\""))
        (outer.code != 0) shouldBe true
        outer.said shouldContain "printing at 500.0 mm/s, over the machine's 300"
    }

    "the time prediction lets an inner wall go at its own speed past the print and travel speeds; control: at the machine's, those are the limits" {
        fun limits(vararg values: Pair<String, String>): Map<String, Double> {
            val cfg = d.resolve("limits.toml").also { Files.writeString(it, config(visible)) }
            val entries = ConfigFiles.bundled() + ConfigFiles.readFiles(listOf(cfg.toString()), d) + values.map { (k, v) -> ConfigFiles.value("$k=$v") }
            val setup = ConfigSetup.setup(Config(ConfigStack(entries), listOf(plymeld.config.ModelObject("box", listOf("box"), listOf(1), "box.stl")))).setup
            return plymeld.core.Predict.limits(plymeld.model.SliceSettings.of(setup), setup)
        }
        limits().let { it["max_velocity"] to it["max_accel"] } shouldBe (400.0 to 5000.0)
        // an object's own counts as the plate's
        limits("plan.object.box.mechanism.motion.inner_walls.speed" to "500 mm/s", "plan.object.box.mechanism.motion.inner_walls.acceleration" to "7000 mm/s2")
            .let { it["max_velocity"] to it["max_accel"] } shouldBe (500.0 to 7000.0)
    }

    // What the switch meant, written out in numbers: on, the visible lines' 75 mm/s and 1500 mm/s2; off, the machine's print
    // speed and acceleration, 300 mm/s and 5000 mm/s2; on a machine with a motion plate reading of its own, 90 mm/s and 1200.
    "an old config's inner_walls.as_visible slices as the speeds it stood for, and so does the config migrate makes of it; control: the other value's do not" {
        val measured = "motion.visible.speed = \"90 mm/s\"\n        motion.visible.acceleration = \"1200 mm/s2\""
        class Case(val what: String, val switch: String, val visible: String, val machine: String, val speed: String, val accel: String)
        val sliced = listOf(
            Case("on", "true", visible, "", "75 mm/s", "1500 mm/s2"),
            Case("off", "false", visible, "", "300 mm/s", "5000 mm/s2"),
            Case("on, the visible lines' the machine's own", "true", "", measured, "90 mm/s", "1200 mm/s2"),
        ).map { c ->
            withClue(c.what) {
                val text = config("${c.visible}\ninner_walls.as_visible = \"${c.switch}\"", c.machine)
                val old = slice(text)
                val meant = slice(config("${c.visible}\ninner_walls.speed = \"${c.speed}\"\ninner_walls.acceleration = \"${c.accel}\"", c.machine))
                withClue(old.said) { old.code shouldBe 0 }
                old.said shouldContain "plan.mechanism.motion.inner_walls.as_visible"
                old.said shouldContain "split after plymeld"
                old.motion("Inner wall") shouldBe (c.speed.substringBefore(' ').toDouble() to setOf(c.accel.substringBefore(' ').toDouble()))
                (old.commands == meant.commands) shouldBe true
                val file = d.resolve("migrated.toml").also { Files.writeString(it, text) }
                Commands.invoke(listOf("migrate", file.toString(), "--journal", d.resolve("journal.json").toString()), { }) shouldBe 0
                val migrated = slice(Files.readString(file))
                ("as_visible" in migrated.said) shouldBe false
                (migrated.commands == meant.commands) shouldBe true
                old
            }
        }
        sliced[0].commands shouldNotBe sliced[1].commands
    }
})
