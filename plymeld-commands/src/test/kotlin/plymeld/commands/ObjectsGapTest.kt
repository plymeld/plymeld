package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import plymeld.config.ConfigStack
import plymeld.mesh.StlReader
import java.nio.file.Files
import java.nio.file.Path

/**
 * The distance between objects plymeld lays out on the bed (`plan.objects.gap`): copies of the hole block planned by
 * `plymeld plan`, their centers read from the object-order decision's line. Unset by the job, they lie the bundled 5 mm
 * apart. Controls: 0 gives what their lines need alone, one outer wall width; a brim whose reach needs more than the setting
 * widens the gap; a bed too small at the setting's gap refuses naming it, and does not name it as the way on where no gap
 * would fit. What a change of the gap runs again is read from a slice session kept across runs.
 */
class ObjectsGapTest : StringSpec({
    val root = Path.of("..").toAbsolutePath().normalize()
    val cfs = Files.newDirectoryStream(root.resolve("test-models/config"), "0*.toml").use { it.map { p -> p.toString() }.sorted() }
    val model = root.resolve("test-models/holeblock.stl")
    val box = StlReader.read(model).bounds()
    val width = box[3] - box[0]; val depth = box[4] - box[1]
    val base = listOf("plan.pose=as-given", "plan.placement=center", "plan.objects.printing=together")
    fun copies(n: Int) = "model.object.\"holeblock.stl\".count=$n"
    /** The sample config's outer wall line: 1.1 times its 0.4 mm bore (the bundled formula). */
    val line = 0.44

    fun plan(n: Int, vararg cv: String): Pair<Int, String> {
        val said = StringBuilder()
        val code = Commands.invoke(listOf("plan") + cfs.flatMap { listOf("-cf", it) } + (base + copies(n) + cv).flatMap { listOf("-cv", it) } +
            listOf("-m", model.toString()), { said.appendLine(it) })
        return code to said.toString()
    }

    /** The objects' x centers, from the plan's object-order line. */
    fun centers(said: String): List<Double> {
        val text = said.lines().first { "object order" in it && " at (" in it }
        return Regex(" at \\(([0-9.]+), ([0-9.]+)\\)").findAll(text).map { it.groupValues[1].toDouble() }.toList()
    }

    /** The distance in x between two copies' centers. */
    fun apart(vararg cv: String): Double = plan(2, *cv).let { (code, said) -> withClue(said) { code shouldBe 0 }; centers(said).also { it.size shouldBe 2 }.let { Math.abs(it[1] - it[0]) } }

    "two copies are laid out 5 mm apart with nothing set; controls: 0 gives one wall width, a wider gap is taken, one under a wall width is not" {
        apart() shouldBe ((width + 5.0) plusOrMinus 0.05)
        apart("plan.objects.gap=0 mm") shouldBe ((width + line) plusOrMinus 0.05)
        apart("plan.objects.gap=8 mm") shouldBe ((width + 8.0) plusOrMinus 0.05)
        apart("plan.objects.gap=0.01 mm") shouldBe ((width + line) plusOrMinus 0.05)
    }

    "a brim that needs more than the gap keeps the objects' brims apart; control: a narrow brim leaves the gap at 5 mm" {
        val brim = "plan.mechanism.adhesion.brim.enabled=true"; val reach = "plan.mechanism.adhesion.brim.width"
        apart(brim, "$reach=6 mm") shouldBe ((width + line + 12.0) plusOrMinus 0.05)
        apart(brim, "$reach=6 mm", "plan.objects.gap=0 mm") shouldBe ((width + line + 12.0) plusOrMinus 0.05)
        apart(brim, "$reach=1 mm") shouldBe ((width + 5.0) plusOrMinus 0.05)
        // the brim's own gap to the object is part of its reach
        apart(brim, "$reach=1 mm", "plan.mechanism.adhesion.brim.gap=0.5 mm", "plan.objects.gap=0 mm") shouldBe ((width + line + 3.0) plusOrMinus 0.05)
    }

    "a bed the copies fit only closer together refuses, naming the setting; controls: at 0 they fit, and where no gap fits lowering it is not offered" {
        // two copies side by side with 3 mm to spare, and no room for a second row
        fun bed(spare: Double) = arrayOf("hardware.machine.example-corexy.build.x=${2 * width + spare} mm", "hardware.machine.example-corexy.build.y=${depth + 2} mm")
        plan(2, *bed(3.0)).let { (code, said) -> withClue(said) {
            code shouldNotBe 0
            said shouldContain "objects do not fit on the bed 5.00 mm apart (plan.objects.gap), but do closer: lower plan.objects.gap (0 lays them as close as their lines and brims allow, 0.44 mm)"
        } }
        plan(2, *bed(3.0), "plan.objects.gap=0 mm").let { (code, said) -> withClue(said) { code shouldBe 0 } }
        plan(2, *bed(0.2)).let { (code, said) -> withClue(said) {
            code shouldNotBe 0
            said shouldContain "not even as close as their lines and brims allow"
            said shouldNotContain "lower plan.objects.gap"
        } }
    }

    "a change of the gap slices again only what it moves, and the same gap writes the same file" {
        val d = Files.createTempDirectory("plymeld-gap")
        fun product(n: Int, gap: String?) = Product(ConfigStack.load(cfs, base + copies(n) + listOfNotNull(gap?.let { "plan.objects.gap=$it" }), root), listOf(model), null) { }
        fun body(t: String) = t.substringBefore(SourceBlock.START)
        for (n in listOf(1, 2)) withClue("$n object(s)") {
            val session = SliceSession()
            val first = session.write(product(n, null), d.resolve("a.gcode"), { })
            // the same values again, from nothing: byte for byte
            body(SliceSession().write(product(n, null), d.resolve("b.gcode"), { }).text) shouldBe body(first.text)
            val moved = session.write(product(n, "8 mm"), d.resolve("c.gcode"), { })
            // one object has no neighbor: nothing moves, no stage runs again; control: two objects do move, and are sliced where they lie
            moved.reused shouldBe (n == 1)
            (body(moved.text) == body(first.text)) shouldBe (n == 1)
        }
        // two objects again, at gaps under what their lines need: they do not move, so nothing is sliced again
        val session = SliceSession()
        val zero = session.write(product(2, "0 mm"), d.resolve("d.gcode"), { })
        val tiny = session.write(product(2, "0.1 mm"), d.resolve("e.gcode"), { })
        tiny.reused shouldBe true
        body(tiny.text) shouldBe body(zero.text)
    }
})
