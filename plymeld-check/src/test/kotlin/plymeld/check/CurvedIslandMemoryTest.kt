package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.check.catalog.Models
import plymeld.config.ModelObject
import plymeld.core.decide.FlatLayers
import plymeld.core.decide.ObjectOrder
import plymeld.core.decide.Plan
import plymeld.core.decide.Pose

/**
 * The curved islands' survey of a wide top in a bounded heap: the stand with a spherical cup ([Models.cupStand], 30 mm
 * tall, 212 mm across, its cup 146 mm across) planned with its curved islands decided (a 45 deg, 4 mm nozzle cone) in a
 * JVM of its own with a [HEAP] heap. The survey scans a start every 0.05 mm down through the cup (about 570), each an
 * island over most of the footprint; it keeps each start's measure alone and works out as many at once as an eighth of
 * the heap holds (CurvedRegions.bestIsland). Control: with every start's island kept whole until the best is chosen (several
 * GB of them on this model), the child ran out of this heap and the test failed. A slow suite (tools/slow-suites.txt): it
 * starts a JVM and plans a large model (17 s on 18 threads).
 */
class CurvedIslandMemoryTest : StringSpec({
    "a stand with a spherical cup 146 mm across plans its curved islands in a $HEAP heap" {
        val java = ProcessHandle.current().info().command().orElseThrow()
        val p = ProcessBuilder(java, "-Xmx$HEAP", "-cp", System.getProperty("java.class.path"), "plymeld.check.CurvedIslandMemory", "30")
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        println("curved-island-memory: " + out.lines().filter { it.startsWith("curved-island-memory ") }.joinToString("; "))
        withClue(out.takeLast(4000)) { p.waitFor() shouldBe 0 }
        // the islands were decided (the survey ran to its end): their decision, naming the cup's island among its candidates
        val decision = out.lines().single { it.startsWith("curved-island-memory decision ") }
        decision shouldContain "curved islands (o)"
        decision shouldContain "candidate 'cap"
    }
}) {
    companion object {
        /** The child's heap: twice the tests' own (512 MB, buildSrc's kotlin-conventions). Claude's choice. */
        const val HEAP = "1g"
    }
}

/** The child JVM's run of [CurvedIslandMemoryTest] ([main]: the stand's height, mm). */
object CurvedIslandMemory {
    @JvmStatic fun main(args: Array<String>) {
        val setup = testSetup("hardware.tool.t1.head.nozzle.angle" to "45 deg", "hardware.tool.t1.head.nozzle.height" to "4 mm",
            models = listOf(ModelObject("o", listOf("A"), listOf(1), "o.3mf")))
        val t0 = System.nanoTime()
        val plan = Plan.makeFor(listOf("o" to listOf(Models.cupStand(args[0].toDouble()))), setup, Plan.Companion.Overrides(pose = Pose.asGiven(),
            order = ObjectOrder.TOGETHER, flatHeights = FlatLayers.Heights.ONE, objects = listOf(Plan.Companion.ObjectLocks(layerHeightMm = 0.2))))
        val ms = (System.nanoTime() - t0) / 1_000_000
        val d = plan.decisions.firstOrNull { it.step.startsWith("curved islands") }
        println("curved-island-memory decision " + (d?.describe()?.replace('\n', ' ') ?: "none"))
        println("curved-island-memory ms $ms")
        println("curved-island-memory heap at most ${Runtime.getRuntime().maxMemory() / 1_000_000} MB")
    }
}
