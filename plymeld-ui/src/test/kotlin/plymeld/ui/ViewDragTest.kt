package plymeld.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.Path

/**
 * A drag on the stage turns the view by the drag's whole length on the Model tab and on the Plan tab. The Plan tab draws
 * its overlay over the view and redraws it with every frame; the overlay passes the drag on to the view, and a frame drawn
 * in the middle of a drag must not cost the drag its place. The drag is made in steps with a frame drawn and shown after each, as a real drag
 * meets frames; the view's turn is compared with the turn the drag's length makes on a camera of its own.
 */
@OptIn(ExperimentalTestApi::class)
class ViewDragTest : StringSpec({
    val repo: Path = Path.of("..").toAbsolutePath().normalize()
    val config = repo.resolve("test-models").resolve("config").toString() + java.io.File.separator + "0*.toml"
    val model = repo.resolve("test-models/holeblock.stl").toString()
    val steps = 12
    val step = 20f

    "a drag turns the view by its whole length on the Model tab and on the Plan tab" {
        Viewport3D().use { vp ->
            val j = JobState(ViewerState(vp))
            val ui = WindowUi()
            runDesktopComposeUiTest(1600, 1000) {
                setContent { WindowApp(j, ui) }
                val opened = java.util.concurrent.CountDownLatch(1)
                j.open(listOf(config), listOf(model), null) { opened.countDown() }
                opened.await()
                waitForIdle()
                // the Plan tab draws its overlay only with a plan: the case needs one
                withClue("the job has a plan to draw") { j.marks.shouldNotBeNull() }

                /** The camera's turn (degrees of yaw) after a drag of [steps] x [step] px to the right on [tab]'s stage. */
                fun drag(tab: StageTab): Double {
                    ui.tab = tab
                    waitForIdle(); j.viewer.awaitFrames(); waitForIdle()
                    // the stage's middle: right of the steps, under the bar, clear of the view cube and the tabs
                    val at = Offset(1000f, 520f)
                    val yaw0 = j.viewer.camera.yawDeg
                    onRoot().performMouseInput { moveTo(at); press() }
                    repeat(steps) {
                        onRoot().performMouseInput { moveBy(Offset(step, 0f)) }
                        // the frame the move asked for, drawn and shown before the next move
                        j.viewer.awaitFrames(); waitForIdle()
                    }
                    onRoot().performMouseInput { release() }
                    waitForIdle(); j.viewer.awaitFrames(); waitForIdle()
                    return j.viewer.camera.yawDeg - yaw0
                }

                // the reference: the turn the drag's length makes on a camera of its own, in one move
                val want = Camera().let { c -> val y0 = c.yawDeg; c.orbit((steps * step).toDouble(), 0.0); c.yawDeg - y0 }
                val model = drag(StageTab.MODEL)
                val plan = drag(StageTab.PLAN)
                println("view drag: ${steps * step} px wanted $want deg of yaw; the Model tab turned $model, the Plan tab $plan")
                withClue("the Model tab's turn") { model shouldBe (want plusOrMinus 1e-6) }
                withClue("the Plan tab's turn") { plan shouldBe (want plusOrMinus 1e-6) }
            }
        }
    }
})
