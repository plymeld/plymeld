package plymeld.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import plymeld.config.ConfigFiles
import java.nio.file.Files

/**
 * The window's words for a first-time user: the text size, chosen on the window's own settings page, kept, and read again
 * at the next start; and step 3's summary of what matters, in the words of its choices, not the settings' keys.
 */
@OptIn(ExperimentalTestApi::class)
class WindowTextTest : StringSpec({
    "the text size chosen on the settings page is kept and read again; control: a size not offered reads as the standard one" {
        try {
            Viewport3D().use { vp ->
                val j = JobState(ViewerState(vp))
                val ui = WindowUi().also { it.page = WindowUi.SETTINGS; it.why = true }
                runDesktopComposeUiTest(1600, 1000) {
                    setContent { WindowApp(j, ui) }
                    waitForIdle()
                    onAllNodes(hasText("16 px") and hasClickAction()).onFirst().performClick()
                    waitForIdle()
                }
            }
            TextSize.px shouldBe 16
            Files.readString(TextSize.file).trim() shouldBe "16"
            // the next start
            TextSize.px = TextSize.DEFAULT
            TextSize.load()
            TextSize.px shouldBe 16
            // control: a size the window does not offer
            Files.writeString(TextSize.file, "13\n")
            TextSize.load()
            TextSize.px shouldBe TextSize.DEFAULT
        } finally {
            Files.deleteIfExists(TextSize.file)
            TextSize.px = TextSize.DEFAULT
        }
    }

    "step 3 names the choice the weights match, in words; a measure's weight only where a config of the user's sets it" {
        val bundled = ConfigFiles.bundled()
        // the bundled files weigh a measure (layer lines) of their own: no part of the summary, as nobody chose it
        bundled.any { it.key == "job.priorities.measure.layer_lines" } shouldBe true
        val balanced = JobState.mattersSummary(bundled)
        balanced shouldBe listOf("Balanced: every goal counts the same")
        balanced.joinToString(" ") shouldNotContain "measure."
        balanced.joinToString(" ") shouldNotContain "job.priorities"
        fun mine(vararg kv: Pair<String, String>) = bundled + kv.map { (k, v) -> ConfigFiles.Entry(k.split('.'), v, "mine.toml:1") }
        JobState.mattersSummary(mine("job.priorities.quality" to "5")) shouldBe listOf("Quality first: quality counts 5, the others 1")
        JobState.mattersSummary(mine("job.priorities.speed" to "3", "job.priorities.material" to "0")) shouldBe
            listOf("Custom: speed counts 3, material does not count, the others 1")
        // control: a measure's weight the user sets is named by what it measures
        JobState.mattersSummary(mine("job.priorities.measure.layer_lines" to "2")) shouldContain "visible layer lines count 2× within quality"
    }
})
