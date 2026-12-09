package plymeld.commands

import com.github.ajalt.mordant.terminal.Terminal
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.nio.file.Files

/**
 * The terminal side of `plymeld init`: a terminal that reports no width is asked at a fallback width (a list drawn at width
 * 0 shows every entry blank); the closing line says how the files are read, by themselves only from plymeld's own config
 * folder. Controls: a terminal with a width is used as it is; the own folder needs no -cf.
 */
class InitFlowTest : StringSpec({
    "a terminal reporting no width is asked at 80 columns; control: one with a width is used as it is" {
        val none = InitFlow.sized(Terminal(width = 0, height = 0))
        none.size.width shouldBe InitFlow.FALLBACK_WIDTH
        none.size.height shouldBe InitFlow.FALLBACK_HEIGHT
        val wide = Terminal(width = 120, height = 40)
        InitFlow.sized(wide) shouldBeSameInstanceAs wide
    }

    /**
     * `plymeld init` run to its end in a recorded terminal on a Q2 with one PLA, each list answered by [down] presses and
     * Enter, each line from [lines] (an empty line takes the default); what it printed, and the printers' file it wrote.
     */
    fun initRun(modelValues: List<String>, choicesInModelValues: Int): Pair<String, String> {
        val c = FirstUse.choices()
        val rec = com.github.ajalt.mordant.terminal.TerminalRecorder(ansiLevel = com.github.ajalt.mordant.rendering.AnsiLevel.NONE, width = 200, height = 50,
            hyperlinks = false, outputInteractive = true, inputInteractive = true)
        fun pick(down: Int) = List(down) { com.github.ajalt.mordant.input.KeyboardEvent("ArrowDown") } + com.github.ajalt.mordant.input.KeyboardEvent("Enter")
        rec.inputEvents = (pick(c.models.indexOfFirst { it.id == "qidi-q2" }) +            // the model
            List(choicesInModelValues) { pick(0) }.flatten() +                              // a choice among the model's values: its default
            pick(0) +                                                                       // the build plate
            pick(c.models.size) +                                                           // another printer? done
            pick(c.filaments.indexOfFirst { it.key == "pla-generic" }) +                    // a filament: PLA
            pick(c.filaments.size) +                                                        // another filament? done
            pick(0)).toMutableList()                                                        // the filament in the tool
        rec.inputLines = (listOf("", "", "", "") +                // its name, its address, tool 1's name, its bore
            modelValues +                                         // the model's values: y, or n and an answer each
            listOf("", "", "") +                                  // the filament's name and color, Write them? yes
            emptyList()).toMutableList()
        val dir = Files.createTempDirectory("plymeld-init-run")
        val said = StringBuilder()
        InitFlow(Terminal(terminalInterface = rec)) { said.append(it).append('\n') }.run(dir) shouldBe true
        return (said.toString() + rec.output()) to Files.readString(dir.resolve("10_printers.toml"))
    }

    "init lists the model's values and yes takes them all; control: no asks each one, and the answer typed is written" {
        val q2 = FirstUse.choices().models.first { it.id == "qidi-q2" }
        val later = FirstUse.printerAsks(q2).filterNot { it.first } + FirstUse.toolAsks(q2).filterNot { it.first }
        val (yesSaid, yesFile) = initRun(listOf("y"), 0)
        yesSaid shouldContain "Use the model's values for these ${later.size}?"
        // listed by question and value, a formula with what it works out to with the model's highest acceleration
        val max = FirstUse.printerAsks(q2).first { it.path == "motion.acceleration.max" }.default!!
        val half = plymeld.config.Units.show(plymeld.config.Units.parse(max, plymeld.config.Dimension.ACCEL, "t").value / 2, plymeld.config.Dimension.ACCEL)
        yesSaid shouldContain "the acceleration it prints at: = machine.motion.acceleration.max / 2 ($half)"
        yesFile shouldContain "motion.print.acceleration = \"= machine.motion.acceleration.max / 2\""
        yesFile shouldContain "layer.height.max = \"= tool.bore * 0.75\""
        // none asked one by one
        yesSaid shouldNotContain "The g-code after every print (one line; \\n between commands)"

        // no: each asked; the print acceleration typed, every other one left at its default
        val texts = later.filter { it.choices.isEmpty() }
        val answers = texts.map { if (it.path == "motion.print.acceleration") "7000 mm/s2" else "" }
        val (noSaid, noFile) = initRun(listOf("n") + answers, later.size - texts.size)
        noSaid shouldContain "The g-code after every print (one line; \\n between commands)"
        noSaid shouldContain "The acceleration it prints at"
        noFile shouldContain "motion.print.acceleration = \"7000 mm/s2\""
        noFile shouldNotContain "motion.print.acceleration = \"= machine"
    }

    "files written to another folder are read with -cf, named; control: plymeld's own folder needs none" {
        val own = Files.createTempDirectory("plymeld-own-config")
        val other = Files.createTempDirectory("plymeld-elsewhere")
        val advice = InitFlow.readAdvice(other, own)
        advice shouldContain "-cf '${other.resolve("*.toml")}'"
        advice shouldNotContain "no -cf needed"
        InitFlow.readAdvice(own, own) shouldBe "no -cf needed"
        // the same folder named another way (a trailing "." step) is still the own one
        InitFlow.readAdvice(own.resolve("."), own) shouldBe "no -cf needed"
    }
})
