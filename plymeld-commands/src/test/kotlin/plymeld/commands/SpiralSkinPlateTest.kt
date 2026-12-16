package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.config.ConfigStack
import java.nio.file.Files

/**
 * Spiral skin (a prototype) on a plate: three stands with a spherical cup ([CreaseModels.cupStand], 20 mm tall at 0.35 scale:
 * the cup about 21 mm round at the rim, 6.3 mm deep), two laid with a spiral skin and one in flat layers, on the test
 * hardware (TechniqueSamples), printed together and one at a time. Each skinned object keeps its own cup, hold-back and
 * stages: the pre-print check passes (each object's skin read in its own blocks, the head over every object's plastic), and
 * each object's stretches come in stage order within its own blocks. Controls the check must catch: a stage moved ahead of
 * the layers that complete the body under it (laid against an earlier layer: on air), a stage moved into another object's
 * block (laid as the wrong object's: its own cup left bare), and a stage in its own block shifted onto the other skinned
 * object's cup (a skin line lies in its own object's cup only).
 */
class SpiralSkinPlateTest : StringSpec({
    val session = SliceSession()

    fun slice(order: String): SliceSession.Written {
        val d = Files.createTempDirectory("plymeld-skin-plate")
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("plate.toml"), """
            [plan.objects]
            printing = "$order"
            [plan.object."a.stl".faces.sloped_top]
            technique = "spiral_skin"
            [plan.object."b.stl".faces.sloped_top]
            technique = "as_laid"
            [plan.object."c.stl".faces.sloped_top]
            technique = "spiral_skin"
        """.trimIndent() + "\n")
        val stl = TechniqueSamples.stl(CreaseModels.cupStand(20.0, 0.35))
        for (n in listOf("a", "b", "c")) Files.writeString(d.resolve("$n.stl"), stl)
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "plate.toml"), emptyList(), d), listOf("a", "b", "c").map { d.resolve("$it.stl") }, null) { }
        return session.write(pr, d.resolve("plate.gcode"), { })
    }
    fun problems(w: SliceSession.Written, text: String = w.text) =
        session.check(SliceSession.Written(w.pr, w.plan, w.setup, w.output, text, w.partTools, w.prediction, w.reused), { }).problems

    /** Each object's skin stretches, by the stage number in its marks, in file order (the object by its block). */
    fun stagesByObject(text: String): Map<String, List<Int>> {
        val out = LinkedHashMap<String, MutableList<Int>>()
        var obj = ""
        for (l in text.lines()) {
            if (l.startsWith(plymeld.gcode.KlipperWriter.OBJECT_START)) obj = l.removePrefix(plymeld.gcode.KlipperWriter.OBJECT_START).substringBefore(".stl")
            if (l.startsWith("; " + plymeld.core.SpiralSkin.MARK)) out.getOrPut(obj) { ArrayList() } += l.removePrefix("; " + plymeld.core.SpiralSkin.MARK).trim().toInt()
        }
        return out
    }

    /** The line ranges of the skin's blocks (from a mark to the block's end), in file order, each with its object's name. */
    fun blocks(text: String): List<Pair<String, IntRange>> {
        val lines = text.lines()
        val skin = plymeld.core.check.SkinCheck.skinLines(lines)
        val out = ArrayList<Pair<String, IntRange>>()
        var obj = ""
        var i = 0
        while (i < lines.size) {
            if (lines[i].startsWith(plymeld.gcode.KlipperWriter.OBJECT_START)) obj = lines[i].removePrefix(plymeld.gcode.KlipperWriter.OBJECT_START).substringBefore(".stl")
            if (skin[i]) { val s = i; while (i + 1 < lines.size && skin[i + 1]) i++; out += obj to (s..i) }
            i++
        }
        return out
    }

    /** [text] with the lines [from] taken out and put back before line [before] (an index into [text]'s lines). */
    fun moved(text: String, from: IntRange, before: Int): String {
        val lines = text.lines()
        val block = lines.subList(from.first, from.last + 1)
        val rest = lines.filterIndexed { i, _ -> i !in from }
        val at = if (before > from.last) before - block.size else before
        return (rest.subList(0, at) + block + rest.subList(at, rest.size)).joinToString("\n")
    }

    for (order in listOf("together", "one_at_a_time")) {
        "$order: two skins and a flat object: the check passes, each skin's stretches in stage order in its own blocks; controls: a stage laid ahead of its body, and a stage moved into another object's block, are caught" {
            val w = slice(order)
            val ps = problems(w)
            withClue(ps.joinToString("\n")) { ps.shouldBeEmpty() }
            val stages = stagesByObject(w.text)
            withClue("$stages") {
                stages.keys shouldBe setOf("a", "c")
                for ((_, s) in stages) { s.size shouldBeGreaterThan 1; s shouldBe s.indices.toList() }
            }
            val bs = blocks(w.text)
            val a = bs.filter { it.first == "a" }
            // control: a's last stage moved to straight after its first (laid against an earlier layer, before the body under it)
            val early = moved(w.text, a.last().second, a.first().second.last + 1)
            withClue("a stage laid ahead of its body") { problems(w, early).any { it.contains("a.stl") && it.contains("spiral skin: laid over nothing printed") } shouldBe true }
            // control: a's first stage moved into b's next block (laid as the wrong object's): a's cup is left bare there
            val lines = w.text.lines()
            val bEnd = (a.first().second.last until lines.size).first { lines[it].startsWith(plymeld.gcode.KlipperWriter.OBJECT_END + "b.stl") }
            val wrong = moved(w.text, a.first().second, bEnd)
            withClue("a stage laid in another object's block") { problems(w, wrong).any { it.contains("a.stl") && it.contains("spiral skin: the cup's top is bare") } shouldBe true }
            // control: a's first stage, in a's own block, shifted onto c's cup (the cups alike, the shift lays it on c's top):
            // a skin line lies in its own object's cup only
            val c = bs.first { it.first == "c" }
            fun firstXY(r: IntRange): DoubleArray = lines.subList(r.first, r.last + 1).first { it.startsWith("G1 ") && it.contains(" X") && it.contains(" Y") }
                .split(" ").let { ws -> doubleArrayOf(ws.first { it.startsWith("X") }.substring(1).toDouble(), ws.first { it.startsWith("Y") }.substring(1).toDouble()) }
            val pa = firstXY(a.first().second); val pc = firstXY(c.second)
            val shifted = lines.mapIndexed { i, l ->
                if (i !in a.first().second || !(l.startsWith("G1 ") || l.startsWith("G0 "))) l
                else l.split(" ").joinToString(" ") { t -> when {
                    t.startsWith("X") -> "X" + String.format(java.util.Locale.ROOT, "%.3f", t.substring(1).toDouble() + pc[0] - pa[0])
                    t.startsWith("Y") -> "Y" + String.format(java.util.Locale.ROOT, "%.3f", t.substring(1).toDouble() + pc[1] - pa[1])
                    else -> t } }
            }.joinToString("\n")
            withClue("a stage shifted into another object's cup") { problems(w, shifted).any { it.contains("outside its object's cup") } shouldBe true }
        }
    }
})
