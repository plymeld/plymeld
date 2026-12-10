package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files

/**
 * The first-use setup's files make a setup that slices: each bundled model with the setup's defaults, as `plymeld init`
 * writes them; controls: a setup missing a value the setup asks for does not.
 */
class FirstUseTest : StringSpec({
    val c = FirstUse.choices()
    fun model(id: String) = c.models.first { it.id == id }
    /**
     * The setup's own answers for model [id]: every default taken ([omitBuild]: the build size left out), and [typed] for
     * the questions a model gives no default for.
     */
    fun printer(id: String, key: String, omitBuild: Boolean = false, host: String? = null, port: Int? = null, secrets: Map<String, String> = emptyMap(),
                typed: Map<String, String> = emptyMap()): FirstUse.Printer {
        val m = model(id)
        val values = LinkedHashMap<String, String>()
        for (a in FirstUse.printerAsks(m)) if (!(omitBuild && a.path in setOf("build.x", "build.y", "build.z"))) a.default?.let { values[a.path] = it }
        values.putAll(typed)
        host?.let { values["connection.host"] = it; values["connection.api"] = FirstUse.api(m)!! }
        port?.let { values["connection.port"] = "$it" }
        val tool = FirstUse.toolAsks(m).mapNotNull { a -> a.default?.let { a.path to it } }.toMap()
        val tools = (1..m.toolheads).map { FirstUse.Tool("$key-t$it", it, tool, if (it == 1) "pla" else null) }
        return FirstUse.Printer(key, id, values, tools, c.plates.first(), secrets)
    }

    "each g-code question says its own value's evidence, never another's; control: a value no line names says the model's name" {
        val gcode = listOf("gcode.start", "gcode.end", "gcode.pause", "gcode.pictures")
        var named = 0
        for (m in c.models) for (a in FirstUse.printerAsks(m).filter { it.path in gcode }) withClue("${m.id} ${a.path}: ${a.why}") {
            // the why quotes the model's evidence line naming this value, and no line naming another
            val own = m.gcodeWhy?.lines().orEmpty().filter { "${a.path}:" in it }
            for (l in own) { a.why shouldContain l; named++ }
            for (other in gcode - a.path) for (l in m.gcodeWhy?.lines().orEmpty().filter { "$other:" in it && "${a.path}:" !in it }) a.why shouldNotContain l
        }
        // the bundled models' start and end each have their own line (the Q2's and the Creator 5's), so the check above ran
        withClue("evidence lines quoted") { (named >= 4) shouldBe true }
        FirstUse.printerAsks(model("qidi-q2")).first { it.path == "gcode.end" }.why.let { it shouldContain "PRINT_END"; it shouldNotContain "PRINT_START" }
        // control: evidence naming only the start gives the end no evidence line, not the start's
        val onlyStart = FirstUse.Model("x", "Model X", 1, "klipper", emptyMap(), false, false, emptySet(), start = "S", end = "E",
            gcodeWhy = "firmware_config: gcode.start: the start macro")
        FirstUse.printerAsks(onlyStart).first { it.path == "gcode.end" }.why shouldBe "the model's own sequence (Model X)"
        FirstUse.printerAsks(onlyStart).first { it.path == "gcode.start" }.why shouldContain "the start macro"
    }

    "each bundled model, set up with the setup's defaults alone, slices a test cube; control: no build size, it does not" {
        c.models.map { it.id }.toSet() shouldBe setOf("generic-klipper", "qidi-q2", "flashforge-c5")
        // the defaults come from the models: their build area, and the Q2's firmware start and end
        FirstUse.printerAsks(model("qidi-q2")).first { it.path == "build.x" }.default shouldBe "270 mm"
        FirstUse.printerAsks(model("flashforge-c5")).first { it.path == "build.z" }.default shouldBe "256 mm"
        FirstUse.printerAsks(model("qidi-q2")).first { it.path == "gcode.start" }.default!! shouldContain "PRINT_START BED="
        FirstUse.printerAsks(model("flashforge-c5")).first { it.path == "gcode.start" }.default!! shouldNotContain "G28"   // the C5 model lists no G28
        // the generic model has no build area or motion limits of its own: the user types them
        FirstUse.printerAsks(model("generic-klipper")).first { it.path == "build.x" }.default shouldBe null
        FirstUse.printerAsks(model("generic-klipper")).first { it.path == "motion.print.speed" }.default shouldBe null
        val dir = Files.createTempDirectory("plymeld-firstuse-")
        val answers = FirstUse.Answers(listOf(printer("qidi-q2", "q2", host = "192.168.0.20"),
            printer("flashforge-c5", "c5", host = "192.168.0.21", secrets = mapOf("serial_number" to "SN1", "check_code" to "CC1")),
            printer("generic-klipper", "k", typed = mapOf("build.x" to "220 mm", "build.y" to "220 mm", "build.z" to "250 mm",
                "motion.acceleration.max" to "5000 mm/s2", "motion.print.speed" to "200 mm/s"))),
            listOf(FirstUse.Filament("pla", "pla-generic", "#FFFFFF")))
        val files = FirstUse.files(answers, dir)
        files.keys shouldBe setOf("10_printers.toml", "secrets/c5.toml", "20_filaments.toml", "30_loadout.toml", "40_job.toml")
        files.getValue("10_printers.toml") shouldContain "connection.credential.serial_number.file = "
        files.getValue("10_printers.toml") shouldNotContain "SN1"          // a credential's value only in its secrets file
        files.getValue("secrets/c5.toml") shouldContain "serial_number = \"SN1\""
        FirstUse.write(files, dir)
        val said = ArrayList<String>()
        withClue({ said.joinToString("\n") }) { FirstUse.check(dir, listOf("q2", "c5", "k"), { said += it }) shouldBe true }
        said.joinToString("\n") shouldContain "q2: a 20 mm test cube sliced"
        said.joinToString("\n") shouldContain "c5: a 20 mm test cube sliced"
        said.joinToString("\n") shouldContain "k: a 20 mm test cube sliced"

        // the build size left out on a machine whose model gives one: the model's stands in, and the cube slices
        val fromModel = Files.createTempDirectory("plymeld-firstuse-model-build-")
        FirstUse.write(FirstUse.files(FirstUse.Answers(listOf(printer("qidi-q2", "q2", omitBuild = true)), listOf(FirstUse.Filament("pla", "pla-generic", null))), fromModel), fromModel)
        val modelSaid = ArrayList<String>()
        withClue({ modelSaid.joinToString("\n") }) { FirstUse.check(fromModel, listOf("q2"), { modelSaid += it }) shouldBe true }
        // control: left out on one whose model gives none, the cube is refused, naming the value
        val bare = Files.createTempDirectory("plymeld-firstuse-bare-")
        FirstUse.write(FirstUse.files(FirstUse.Answers(listOf(printer("generic-klipper", "k", omitBuild = true, typed = mapOf(
            "motion.acceleration.max" to "5000 mm/s2", "motion.print.speed" to "200 mm/s"))), listOf(FirstUse.Filament("pla", "pla-generic", null))), bare), bare)
        val bareSaid = ArrayList<String>()
        FirstUse.check(bare, listOf("k"), { bareSaid += it }) shouldBe false
        bareSaid.joinToString("\n") shouldContain "build.z"
    }

    "the speeds and accelerations the setup writes are formulas of the machine's top speed and acceleration where its model gives them; control: a model with none" {
        fun ask(id: String, path: String) = FirstUse.printerAsks(model(id)).first { it.path == path }.default
        ask("qidi-q2", "motion.speed.max") shouldBe "600 mm/s"
        ask("qidi-q2", "motion.acceleration.max") shouldBe "20000 mm/s2"
        ask("qidi-q2", "motion.travel.speed") shouldBe "= machine.motion.speed.max"
        ask("qidi-q2", "motion.print.speed") shouldBe "= machine.motion.speed.max"   // the Q2's model names no print speed of its own
        ask("qidi-q2", "motion.print.acceleration") shouldBe "= machine.motion.acceleration.max / 2"
        ask("qidi-q2", "motion.travel.acceleration") shouldBe "= machine.motion.acceleration.max"
        // control: the generic model gives no limits: nothing to copy, and travel follows the print speed (the top speed's stand-in)
        ask("generic-klipper", "motion.speed.max") shouldBe null
        ask("generic-klipper", "motion.travel.speed") shouldBe "= machine.motion.print.speed"
        // a generic machine given only its print speed and acceleration: its top speed is its travel speed, so the visible lines
        // print at a quarter of it
        val dir = Files.createTempDirectory("plymeld-firstuse-generic-")
        FirstUse.write(FirstUse.files(FirstUse.Answers(listOf(printer("generic-klipper", "k", typed = mapOf("build.x" to "220 mm", "build.y" to "220 mm", "build.z" to "250 mm",
            "motion.acceleration.max" to "5000 mm/s2", "motion.print.speed" to "200 mm/s"))), listOf(FirstUse.Filament("pla", "pla-generic", null))), dir), dir)
        val configs = Files.list(dir).use { s -> s.filter { it.toString().endsWith(".toml") }.map { it.toString() }.sorted().toList() }
        val cfg = plymeld.config.Config(plymeld.config.ConfigStack.load(configs, emptyList()), emptyList())
        val visible = cfg.entry(listOf("plan", "mechanism", "motion", "visible", "speed"))!!
        cfg.quantity(visible, plymeld.config.Dimension.SPEED, plymeld.config.Site(machine = "k")) shouldBe 50.0
        // control: with no acceleration given, its travel acceleration (a formula of the highest) cannot stand in: the message names it
        val noAccel = Files.createTempDirectory("plymeld-firstuse-noaccel-")
        FirstUse.write(FirstUse.files(FirstUse.Answers(listOf(printer("generic-klipper", "k", typed = mapOf("build.x" to "220 mm", "build.y" to "220 mm", "build.z" to "250 mm",
            "motion.print.speed" to "200 mm/s"))), listOf(FirstUse.Filament("pla", "pla-generic", null))), noAccel), noAccel)
        val said = ArrayList<String>()
        FirstUse.check(noAccel, listOf("k"), { said += it }) shouldBe false
        said.joinToString("\n") shouldContain "set hardware.machine.k.motion.acceleration.max"
        said.joinToString("\n") shouldContain "cannot stand in"
    }

    "the Creator 5's defaults come from its model: Flashforge's start and end, print and travel speeds, pause, pictures, nozzle limit; controls: models without them" {
        fun ask(id: String, path: String) = FirstUse.printerAsks(model(id)).first { it.path == path }
        val start = ask("flashforge-c5", "gcode.start").default!!
        start shouldContain "M106 P101 S0"                                         // the maker's fans off
        start shouldContain "G90\\nM83\\nG1 Z5 F2400\\nT{initial_tool}\\nM109 S{first_layer_nozzle_temperature} T{initial_tool}"
        start shouldNotContain "G1 X256 Y0"                                       // the profile's prime line: plymeld lays its own
        val end = ask("flashforge-c5", "gcode.end").default!!
        end.substringBefore("\\n") shouldBe FirstUse.END_LIFT                     // the same lift as the generic end's
        end shouldContain "G1 X150 Y150 E-1.2 F12000"
        end shouldContain "M104 S0 T3"                                            // every tool's heater, the fourth's too
        ask("flashforge-c5", "gcode.pause").default shouldBe "M25"
        ask("flashforge-c5", "gcode.pictures").default shouldBe "140x110"
        // the maker's print speed below the axes' top speed, which travel takes
        ask("flashforge-c5", "motion.print.speed").default shouldBe "300 mm/s"
        ask("flashforge-c5", "motion.speed.max").default shouldBe "600 mm/s"
        ask("flashforge-c5", "motion.travel.speed").default shouldBe "= machine.motion.speed.max"
        FirstUse.toolAsks(model("flashforge-c5")).first { it.path == "temperature.max" }.default shouldBe "320 C"
        // controls: the Q2's model names no print speed of its own (its top speed, as travel) and no nozzle limit;
        // the generic model names no pause, pictures or top speed
        ask("qidi-q2", "motion.print.speed").default shouldBe "= machine.motion.speed.max"
        ask("qidi-q2", "motion.travel.speed").default shouldBe "= machine.motion.speed.max"
        FirstUse.toolAsks(model("qidi-q2")).first { it.path == "temperature.max" }.default shouldBe null
        ask("generic-klipper", "gcode.pause").default shouldBe null
        ask("generic-klipper", "gcode.pictures").default shouldBe null
        ask("generic-klipper", "motion.travel.speed").default shouldBe "= machine.motion.print.speed"
    }

    "the generic start selects the print's first tool where the model selects tools by T; the generic end lifts clear and switches every tool's heater off" {
        fun m(toolheads: Int, vararg accepts: String) = FirstUse.Model("x", "X", toolheads, "klipper", emptyMap(), false, false, accepts.toSet())
        val tools = m(2, "M140", "G90", "T0", "M109", "M104", "M106", "G1")
        FirstUse.start(tools) shouldBe "M140 S{first_layer_bed_temperature}\\nG90\\nT{initial_tool}\\nM109 S{first_layer_nozzle_temperature} T{initial_tool}"
        FirstUse.end(tools) shouldBe "${FirstUse.END_LIFT}\\nM106 S0\\nM104 S0 T0\\nM104 S0 T1\\nM140 S0"
        // control: a model with no T0 heats the one nozzle it has, by no tool
        val one = m(1, "M140", "M109", "M104")
        FirstUse.start(one) shouldBe "M140 S{first_layer_bed_temperature}\\nM109 S{first_layer_nozzle_temperature}"
        FirstUse.end(one) shouldBe "M104 S0\\nM140 S0"
    }

    "the Creator 5 set up with its defaults writes g-code that selects its first tool, heats that one, lifts at the end and carries its picture" {
        var root = java.nio.file.Path.of("").toAbsolutePath()
        while (!Files.isDirectory(root.resolve("test-models"))) root = root.parent ?: error("test-models/ not found")
        val dir = Files.createTempDirectory("plymeld-firstuse-c5-")
        FirstUse.write(FirstUse.files(FirstUse.Answers(listOf(printer("flashforge-c5", "c5")), listOf(FirstUse.Filament("pla", "pla-generic", null))), dir), dir)
        val out = dir.resolve("hole.gcode")
        val configs = Files.list(dir).use { s -> s.filter { it.toString().endsWith(".toml") }.map { it.toString() }.sorted().toList() }
        val said = ArrayList<String>()
        withClue({ said.joinToString("\n") }) {
            Commands.invoke(listOf("slice") + configs.flatMap { listOf("-cf", it) } + listOf("--machine", "c5", "-m", root.resolve("test-models/holeblock.stl").toString(), "-o", out.toString()),
                { said += it }, { said += it }) shouldBe 0
        }
        val g = Files.readAllLines(out)
        g.indexOf("T0") shouldBe g.indexOfFirst { it.startsWith("M109 S") && it.endsWith(" T0") } - 1   // the tool selected, then its nozzle waited for
        g.any { it.startsWith("; thumbnail begin 140x110") } shouldBe true
        // the 4 mm block's last layer at 4 mm: the lift goes 10 mm above it (control: no unrendered template is left)
        ("G1 Z14" in g) shouldBe true
        g.none { "{" in it && !it.startsWith(";") } shouldBe true
    }

    "a printer given an address is reached with the files as written; control: nothing listening there, it is not" {
        // a stand-in Moonraker on this machine, answering the state query as a printer would
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/printer/objects/query") { ex ->
            val body = """{"result":{"status":{"print_stats":{"state":"standby","filename":""},"extruder":{"temperature":24.0,"target":0.0},
                "heater_bed":{"temperature":23.0,"target":0.0}}}}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        val port = server.address.port
        val answers = FirstUse.Answers(listOf(printer("qidi-q2", "q2", host = "127.0.0.1", port = port)),
            listOf(FirstUse.Filament("pla", "pla-generic", null)))
        FirstUse.connected(answers) shouldBe listOf("q2")
        val dir = Files.createTempDirectory("plymeld-firstuse-reach-")
        FirstUse.write(FirstUse.files(answers, dir), dir)
        val said = ArrayList<String>()
        try {
            withClue({ said.joinToString("\n") }) { FirstUse.reach(dir, "q2", { said += it }) shouldBe true }
        } finally { server.stop(0) }
        // control: the same files, the stand-in gone
        val gone = ArrayList<String>()
        FirstUse.reach(dir, "q2", { gone += it }) shouldBe false
        gone.joinToString("\n") shouldContain "127.0.0.1"
        // a printer given no address is not one to reach
        FirstUse.connected(FirstUse.Answers(listOf(printer("qidi-q2", "q2")), emptyList())) shouldBe emptyList()
    }

    // the window and init ask the same set in the same groups: both read Ask.first
    "asked first: only what has no answer of its own; the rest are the model's values; control: the generic printer's size and speeds are asked first" {
        fun first(id: String) = FirstUse.printerAsks(model(id)).filter { it.first }.map { it.path }
        first("qidi-q2") shouldBe emptyList()
        first("flashforge-c5") shouldBe emptyList()
        first("generic-klipper") shouldBe listOf("build.x", "build.y", "build.z", "build.origin", "motion.acceleration.max", "motion.print.speed")
        // the nozzle fitted is asked on every model; its layer heights and limit are the model's values
        FirstUse.toolAsks(model("qidi-q2")).filter { it.first }.map { it.path } shouldBe listOf("bore")
        FirstUse.connectionAsks(model("qidi-q2")).all { it.first } shouldBe true
        // the g-code values are kept as one line, `\n` between the commands; their questions carry no input hint
        val start = FirstUse.printerAsks(model("qidi-q2")).first { it.path == "gcode.start" }
        start.lines shouldBe true
        start.question shouldNotContain "\\n"
        FirstUse.printerAsks(model("qidi-q2")).first { it.path == "build.x" }.lines shouldBe false
    }

    "a formula answer works out with the answers so far; control: a reference with no answer, and a loop, say so" {
        val half = "= machine.motion.acceleration.max / 2"
        FirstUse.worked("machine", "motion.print.acceleration", half, mapOf("motion.acceleration.max" to "20000 mm/s2"))!!.value shouldBe "10000 mm/s2"
        FirstUse.worked("machine", "motion.print.acceleration", half, mapOf("motion.acceleration.max" to "12000 mm/s2"))!!.value shouldBe "6000 mm/s2"
        FirstUse.withWorked("machine", "motion.print.acceleration", half, mapOf("motion.acceleration.max" to "12000 mm/s2")) shouldBe "$half (6000 mm/s2)"
        // a formula reading another formula: worked out in turn
        FirstUse.worked("machine", "motion.travel.speed", "= machine.motion.print.speed", mapOf("motion.print.speed" to "= 100 mm/s * 2"))!!.value shouldBe "200 mm/s"
        // a tool's: its own bore
        FirstUse.worked("tool", "layer.height.max", "= tool.bore * 0.75", emptyMap(), mapOf("bore" to "0.4 mm"))!!.value shouldBe "0.3 mm"
        // no formula: nothing to work out
        FirstUse.worked("machine", "motion.print.acceleration", "5000 mm/s2", emptyMap()) shouldBe null
        // controls
        val none = FirstUse.worked("machine", "motion.print.acceleration", half, mapOf("motion.acceleration.max" to ""))!!
        none.value shouldBe null
        none.problem!! shouldContain "machine.motion.acceleration.max has no value yet"
        val loop = FirstUse.worked("machine", "motion.travel.speed", "= machine.motion.print.speed",
            mapOf("motion.print.speed" to "= machine.motion.travel.speed", "motion.travel.speed" to "= machine.motion.print.speed"))!!
        loop.problem!! shouldContain "loop"
    }

    "a value of several commands: lines to edit, one line with \\n kept; control: a value of one line is unchanged" {
        FirstUse.asLines("G28\\nG90\\nM109 S{t}") shouldBe "G28\nG90\nM109 S{t}"
        FirstUse.fromLines("G28\nG90\r\nM109 S{t}") shouldBe "G28\\nG90\\nM109 S{t}"
        FirstUse.fromLines(FirstUse.asLines("M140 S0\\nM104 S0")) shouldBe "M140 S0\\nM104 S0"
        FirstUse.asLines("M25") shouldBe "M25"
    }

    "keys: lower-case letters, digits, and '-', and none the bundled config or another answer uses" {
        FirstUse.keyProblem("my-q2", c.taken) shouldBe null
        FirstUse.keyProblem("My Q2", c.taken)!! shouldContain "lower-case"
        FirstUse.keyProblem("pla-generic", c.taken)!! shouldContain "already a key"
    }

    // the serial number is on the printer's screen and box: shown as typed (a user could not see it going in); the check code
    // stays hidden (control)
    "a Creator 5's serial number is asked in the open, its check code hidden" {
        val asks = FirstUse.connectionAsks(model("flashforge-c5")).associateBy { it.path }
        asks.getValue("serial_number").secret shouldBe false
        asks.getValue("check_code").secret shouldBe true
    }
})
