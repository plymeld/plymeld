package plymeld.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import plymeld.commands.FirstUse
import plymeld.config.Dimension
import plymeld.config.Units
import java.nio.file.Files
import java.nio.file.Path

/**
 * The window's setup form driven as a user drives it, on a Q2: what it asks first, the model's values folded in one group
 * that opens to their fields, a formula's worked-out value beside it and following what it reads as that is typed, and a
 * g-code value edited as lines and kept with `\n` between them. The pictures go to build/renders/setup/.
 */
@OptIn(ExperimentalTestApi::class)
class SetupFormTest : StringSpec({
    val shots: Path = Path.of("build", "renders", "setup").also { Files.createDirectories(it) }
    fun ComposeUiTest.shot(name: String) =
        javax.imageio.ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", shots.resolve("$name.png").toFile())
    fun ComposeUiTest.shows(text: String, substring: Boolean = false) = onAllNodes(hasText(text, substring = substring), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    /** The field labeled [label] (its content description), typed into after clearing it. */
    fun ComposeUiTest.type(label: String, text: String) {
        val f = onAllNodes(hasContentDescription(label) and hasSetTextAction(), useUnmergedTree = true).onFirst()
        f.performTextClearance(); f.performTextInput(text)
        waitForIdle()
    }
    /** What the formula field labeled [label] shows it works out to (its value or its problem), or null when it shows none. */
    fun ComposeUiTest.worked(label: String): String? = onAllNodes(hasContentDescription("$label works out to"), useUnmergedTree = true).fetchSemanticsNodes()
        .firstOrNull()?.config?.getOrElseNullable(SemanticsProperties.Text) { null }?.joinToString("") { it.text }
    /** A form on the Q2 (as if picked from the models), writing to an empty folder. */
    fun q2State(): SetupState {
        val s = SetupState(dir = Files.createTempDirectory("plymeld-setup-form"))
        val q2 = s.c.models.first { it.id == "qidi-q2" }
        s.printers[0].use(q2); s.printers[0].key = "q2"
        return s
    }
    fun ComposeUiTest.form(j: JobState, s: SetupState) {
        setContent { WindowText { Column(Modifier.verticalScroll(rememberScrollState())) { SetupForm(j, s) } } }
        waitForIdle()
    }

    "the model's values are one group, folded, holding every value not asked first; control: the nozzle is asked first, outside it" {
        Viewport3D().use { vp ->
            val j = JobState(ViewerState(vp))
            val s = q2State()
            val q2 = s.printers[0].model
            // init's count of the same group (FirstUse.modelValues), worked independently of it: every question not asked first
            val n = FirstUse.printerAsks(q2).count { !it.first } + FirstUse.toolAsks(q2).count { !it.first }
            FirstUse.modelValues(q2, listOf(0)).size shouldBe n
            runDesktopComposeUiTest(700, 4000) {
                form(j, s)
                shot("folded")
                shows("▸ ${FirstUse.MODEL_VALUES} ($n)") shouldBe true
                s.printers[0].modelValuesOpen shouldBe false
                // folded: none of its fields shows; the nozzle, asked first, does
                shows("the acceleration it prints at") shouldBe false
                shows("the g-code before every print") shouldBe false
                shows("the nozzle's bore (its opening)") shouldBe true
                onAllNodes(hasText("▸ ${FirstUse.MODEL_VALUES} ($n)")).onFirst().performClick()
                waitForIdle()
                shot("opened")
                shows("▾ ${FirstUse.MODEL_VALUES} ($n)") shouldBe true
                shows("the acceleration it prints at") shouldBe true
                shows("the g-code before every print") shouldBe true
                shows("the thickest layer it lays") shouldBe true
            }
        }
    }

    "a formula shows what it works out to, and follows the highest acceleration as it is typed; control: emptied, it says what is missing" {
        Viewport3D().use { vp ->
            val j = JobState(ViewerState(vp))
            val s = q2State()
            s.printers[0].modelValuesOpen = true
            val max = s.printers[0].values.getValue("motion.acceleration.max")
            // worked by hand from the model's highest acceleration: half of it (the print's), all of it (the travel's)
            fun accel(v: Double) = "= " + Units.show(v, Dimension.ACCEL)
            val maxV = Units.parse(max, Dimension.ACCEL, "t").value
            runDesktopComposeUiTest(700, 5000) {
                form(j, s)
                worked("the acceleration it prints at") shouldBe accel(maxV / 2)
                worked("the acceleration it travels at") shouldBe accel(maxV)
                worked("the thickest layer it lays") shouldBe "= 0.3 mm"
                worked("its highest acceleration") shouldBe null           // no formula: nothing beside it
                type("its highest acceleration", "12000 mm/s2")
                shot("formula-followed")
                s.printers[0].values["motion.acceleration.max"] shouldBe "12000 mm/s2"
                worked("the acceleration it prints at") shouldBe "= 6000 mm/s2"
                worked("the acceleration it travels at") shouldBe "= 12000 mm/s2"
                // the tool's formulas follow the bore typed
                type("the nozzle's bore (its opening)", "0.6 mm")
                worked("the thickest layer it lays") shouldBe "= 0.45 mm"
                // control: the value it reads emptied
                type("its highest acceleration", "")
                worked("the acceleration it prints at")!! shouldContain "machine.motion.acceleration.max has no value yet"
            }
        }
    }

    "a g-code value is edited as lines and kept with \\n between them; control: the question carries no one-line hint" {
        Viewport3D().use { vp ->
            val j = JobState(ViewerState(vp))
            val s = q2State()
            s.printers[0].modelValuesOpen = true
            s.printers[0].values["gcode.end"] = "M104 S0\\nM140 S0"
            runDesktopComposeUiTest(700, 5000) {
                form(j, s)
                // shown as two lines, not one with a written \n
                val node = onAllNodes(hasContentDescription("the g-code after every print") and hasSetTextAction(), useUnmergedTree = true).fetchSemanticsNodes().first()
                val shown = node.config[SemanticsProperties.EditableText].text
                shown shouldBe "M104 S0\nM140 S0"
                shows("one line; \\n between commands", substring = true) shouldBe false
                type("the g-code after every print", "G91\nG1 Z10\nM84")
                shot("gcode-lines")
                s.printers[0].values["gcode.end"] shouldBe "G91\\nG1 Z10\\nM84"
                // and the file written from it holds the commands as lines
                val p = s.printers[0]
                val files = FirstUse.files(FirstUse.Answers(listOf(FirstUse.Printer("q2", p.model.id, p.values.toMap(), emptyList(), p.plate, emptyMap())), emptyList()), s.dir)
                val printers = files.getValue("10_printers.toml")
                printers shouldContain "gcode.end = \"\"\"\nG91\nG1 Z10\nM84\n\"\"\""
                printers shouldNotContain "G91\\n"
            }
        }
    }
})
