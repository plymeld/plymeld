package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import plymeld.mesh.StlReader
import java.nio.file.Files
import java.nio.file.Path

/**
 * A plan file keeps the plate's layout: `plymeld plan -o` given a gap between objects (`plan.objects.gap`) on its command
 * line writes the gap and where each object was laid out (`plan.object.<key>.position`), and a slice given the plan file
 * alone lays the objects out where the plan did. Three copies of the hole block, their centers read from the object-order
 * line `plan` and `slice` print. Controls: a plan given no gap writes the bundled one; the plan file without its gap line is refused by
 * the slice, naming where the objects land against where the plan put them; without its gap and position lines it slices
 * one outer wall line apart, which the check above is there to catch.
 *
 * A plan that records no gap was made when none was bundled, its objects one outer wall line apart: a plan file and a g-code
 * with the line taken out slice where they were laid. Controls: another gap set by the job is refused, and a re-plan takes
 * the bundled gap.
 */
class PlanLayoutTest : StringSpec({
    val root = Path.of("..").toAbsolutePath().normalize()
    val cfs = Files.newDirectoryStream(root.resolve("test-models/config"), "0*.toml").use { it.map { p -> p.toString() }.sorted() }
    val model = root.resolve("test-models/holeblock.stl")
    val width = StlReader.read(model).bounds().let { it[3] - it[0] }
    /** The sample config's outer wall line: 1.1 times its 0.4 mm bore (the bundled formula). */
    val line = 0.44
    val d: Path = Files.createTempDirectory("plymeld-plan-layout")
    val base = listOf("plan.pose=as-given", "plan.placement=center", "plan.objects.printing=together", "model.object.\"holeblock.stl\".count=3")

    /** Runs a command; its exit code and what it said. */
    fun run(cmd: String, cv: List<String>, cf: List<String>, out: Path): Pair<Int, String> {
        val said = StringBuilder()
        val code = Commands.invoke(listOf(cmd) + (cfs + cf).flatMap { listOf("-cf", it) } + cv.flatMap { listOf("-cv", it) } +
            listOf("-m", model.toString(), "-o", out.toString()), { said.appendLine(it) })
        return code to said.toString()
    }

    /** The objects' x centers, from the object-order line. */
    fun xs(said: String): List<Double> {
        val line = said.lines().first { "object order" in it && " at (" in it }
        return Regex(" at \\((-?[0-9.]+), (-?[0-9.]+)\\)").findAll(line).map { it.groupValues[1].toDouble() }.toList()
    }

    "a slice from the plan file alone lays the objects out where the plan did; controls: without the gap it is refused, without the positions too the objects lie one wall line apart" {
        val planFile = d.resolve("plan.toml")
        val (pc, ps) = run("plan", base + "plan.objects.gap=8 mm", emptyList(), planFile)
        pc shouldBe 0
        val planned = xs(ps)
        planned.size shouldBe 3
        (planned[1] - planned[0]) shouldBe ((width + 8.0) plusOrMinus 0.05)
        val text = Files.readString(planFile)
        text shouldContain "objects.gap = \"8 mm\""
        Regex("(?m)^position = ").findAll(text).count() shouldBe 3

        // the slice from the plan file alone: no gap on its command line
        val (sc, ss) = run("slice", base, listOf(planFile.toString()), d.resolve("planned.gcode"))
        sc shouldBe 0
        xs(ss) shouldBe planned

        // a plan given no gap writes the one it was laid out with, the bundled one
        val unset = d.resolve("plan-default.toml")
        run("plan", base, emptyList(), unset).first shouldBe 0
        Files.readString(unset) shouldContain "objects.gap = \"5 mm\""

        // control: the plan file without its gap: the layout differs and the slice is refused
        val noGap = d.resolve("plan-no-gap.toml")
        Files.writeString(noGap, text.lines().filterNot { it.startsWith("objects.gap = ") }.joinToString("\n"))
        val (rc, rs) = run("slice", base, listOf(noGap.toString()), d.resolve("refused.gcode"))
        println(rs.lines().first { "layout differs" in it })
        (rc == 0) shouldBe false
        rs shouldContain "the layout differs from the plan's"
        rs shouldContain "plan.object.\"holeblock.stl\".position"
        Files.exists(d.resolve("refused.gcode")) shouldBe false

        // control: without the gap and the positions, the slice lays the objects one wall line apart: what the check catches
        val bare = d.resolve("plan-bare.toml")
        Files.writeString(bare, text.lines().filterNot { it.startsWith("objects.gap = ") || it.startsWith("position = ") }.joinToString("\n"))
        val (bc, bs) = run("slice", base, listOf(bare.toString()), d.resolve("bare.gcode"))
        bc shouldBe 0
        xs(bs).let { it[1] - it[0] } shouldBe ((width + line) plusOrMinus 0.05)
    }

    "a plan file that records no gap slices where it laid its objects, one wall line apart; controls: a job's own gap is refused, a recorded gap against another too, and a re-plan takes the bundled gap" {
        val full = d.resolve("close.toml"); val old = d.resolve("close-no-gap.toml")
        val (pc, ps) = run("plan", base + "plan.objects.gap=0 mm", emptyList(), full)
        pc shouldBe 0
        val planned = xs(ps)
        (planned[1] - planned[0]) shouldBe ((width + line) plusOrMinus 0.05)
        val text = Files.readString(full)
        text shouldContain "objects.gap = \"0 mm\""
        Files.writeString(old, text.lines().filterNot { it.startsWith("objects.gap = ") }.joinToString("\n"))
        run("slice", base, listOf(old.toString()), d.resolve("old.gcode")).let { (code, said) -> withClue(said) { code shouldBe 0; xs(said) shouldBe planned } }
        // control: the job sets a gap of its own, which the plan was not made with
        run("slice", base + "plan.objects.gap=5 mm", listOf(old.toString()), d.resolve("x.gcode")).let { (code, said) -> withClue(said) { code shouldNotBe 0; said shouldContain "the layout differs from the plan's" } }
        // control: a plan that records its gap, against another the job sets
        run("slice", base + "plan.objects.gap=8 mm", listOf(full.toString()), d.resolve("y.gcode")).let { (code, said) -> withClue(said) { code shouldNotBe 0; said shouldContain "the layout differs from the plan's" } }
        // control: planned again, the layout is decided again, at the bundled gap
        run("plan", base, listOf(old.toString()), d.resolve("again.toml")).let { (code, said) -> withClue(said) { code shouldBe 0; xs(said).let { it[1] - it[0] } shouldBe ((width + 5.0) plusOrMinus 0.05) } }
    }

    "a g-code whose block records no gap slices again (--from) where it laid its objects; control: another gap given is refused" {
        val now = d.resolve("now.gcode"); val old = d.resolve("before.gcode")
        val (sc, ss) = run("slice", base + "plan.objects.gap=0 mm", emptyList(), now)
        sc shouldBe 0
        // the block as it was written with no gap set: neither its config part nor its plan names one
        val lines = Files.readAllLines(now)
        val gap = lines.filter { it.startsWith("; plan.objects.gap = ") || it.startsWith("; objects.gap = ") }
        gap.size shouldBe 2
        Files.write(old, lines - gap.toSet())
        fun from(vararg cv: String): Pair<Int, String> {
            val said = StringBuilder()
            val code = Commands.invoke(listOf("slice", "--from", old.toString(), "-m", model.toString(), "-o", d.resolve("from.gcode").toString()) + cv.flatMap { listOf("-cv", it) }, { said.appendLine(it) })
            return code to said.toString()
        }
        from().let { (code, said) -> withClue(said) { code shouldBe 0; xs(said) shouldBe xs(ss) } }
        from("plan.objects.gap=5 mm").let { (code, said) -> withClue(said) { code shouldNotBe 0; said shouldContain "the layout differs from the plan's" } }
    }
})
