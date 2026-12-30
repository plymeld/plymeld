package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.config.ConfigStack
import plymeld.core.check.CurvedCheck
import plymeld.mesh.TriangleSoup
import java.nio.file.Files

/**
 * The plan plymeld makes for a strip rising between two pillars ([TechniqueSamples.ramp]), nothing about its sloped top
 * locked: a curved island whose layers follow the strip. It reads back clean, though its sides have no wall of the island's in
 * two places, where none belongs:
 *  - along the strip's underside over the gap, wave beads carry the edge, as on a flat layer over air;
 *  - at the foot of its level end, which stands on the taller pillar, narrower than it: the island's layer runs down over the
 *    foot onto the pillar's top, which is the island's too, so the side's foot is not that layer's edge.
 * Controls: a layer's wave beads left out, and the walls round that foot left out on the layers over it, are refused by the same
 * rule, there; and the file is refused at the foot against a model whose taller pillar is too wide to be the island's, so that the
 * flat layers print it and the island's layer ends at the strip's side.
 */
class CurvedIslandRampTest : StringSpec({
    /** The ramp [model] sliced under the default plan and its file's layers; what the check says of it altered. */
    class Ramp(model: (java.nio.file.Path) -> Unit) {
        val d = TechniqueSamples.dir()
        val pr = run {
            model(d.resolve("ramp.3mf")); Files.writeString(d.resolve("head.toml"), TechniqueSamples.RAMP_HEAD)
            Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "head.toml"), emptyList(), d), listOf(d.resolve("ramp.3mf")), null) { }
        }
        val session = SliceSession(keepSlicers = false)
        val w = session.write(pr, d.resolve("ramp.gcode"), { })
        fun problems(text: String) = session.check(SliceSession.Written(w.pr, w.plan, w.setup, w.output, text, w.partTools, w.prediction, w.reused), { }).problems
        val lines = w.text.lines()
        private val starts = lines.indices.filter { lines[it].startsWith("; CHANGE_LAYER") || lines[it].startsWith(";LAYER_CHANGE") } + lines.size
        /** The island's layers: each one's lines in the file. */
        val island = starts.zipWithNext().filter { (a, b) -> (a until b).any { lines[it].startsWith(plymeld.program.LayerStart.ISLAND_MARK) } }
        /** Whether a point on the bed lies at the strip's end on the taller pillar (x 20..28, y -2.5..2.5 of the model's own, its left end at x -28), a line round it. */
        fun atFoot(x: Double, y: Double): Boolean {
            val x0 = w.plan.parts.minOf { it.bounds()[0] } + 28.0; val y0 = w.plan.parts.let { ps -> (ps.minOf { it.bounds()[1] } + ps.maxOf { it.bounds()[4] }) / 2 }
            return x - x0 in 19.5..28.5 && Math.abs(y - y0) <= 3.0
        }
        private val lays = Regex("^G[123] .*[XY].* E[0-9.]+")
        /** The file with the plastic of the lines of [features] left out on the layer from line [a] until [b], where both their ends lie [where]; how many moves that is. */
        fun without(a: Int, b: Int, features: Set<String>, where: (Double, Double) -> Boolean = { _, _ -> true }): Pair<String, Int> {
            var feature = ""; var n = 0; var x = Double.NaN; var y = Double.NaN
            fun word(l: String, c: Char) = l.split(' ').firstOrNull { it.startsWith(c) }?.drop(1)?.toDoubleOrNull()
            return lines.mapIndexed { i, l ->
                val x0 = x; val y0 = y
                if (l.startsWith("G1 ") || l.startsWith("G0 ")) { word(l, 'X')?.let { x = it }; word(l, 'Y')?.let { y = it } }
                if (i !in a until b) return@mapIndexed l
                if (l.startsWith("; FEATURE:") || l.startsWith(";TYPE:")) feature = l.substringAfter(':').trim()
                if (feature in features && lays.containsMatchIn(l) && where(x, y) && where(x0, y0)) { n++; l.replace(Regex(" E[0-9.]+"), "") } else l
            }.joinToString("\n") to n
        }
        /** Where the check says the island's side has no wall. */
        fun unwalled(text: String) = unwalled(problems(text))
        fun unwalled(said: List<String>): List<Pair<Double, Double>> = said.filter { "has no wall of the island's layers" in it }
            .map { p -> Regex("the first at \\((-?[0-9.]+), (-?[0-9.]+)\\)").find(p)!!.destructured.let { (x, y) -> x.toDouble() to y.toDouble() } }
        /** For each of the island's layers with walls round the foot, how many of them there are and where the check says a wall is missing with them left out. */
        fun footLeftOut() = island.map { (a, b) -> without(a, b, setOf("Outer wall", "Inner wall"), ::atFoot) }.filter { it.second > 0 }.map { (text, n) -> n to unwalled(text) }
    }

    "a strip rising between two pillars, planned with nothing locked, prints on a curved island and reads back clean; controls: its wave beads, or its walls round its foot, left out are refused there" {
        val r = Ramp(TechniqueSamples::ramp)
        val clean = r.problems(r.w.text)
        withClue(clean.joinToString("\n")) { clean.shouldBeEmpty() }
        r.island.size shouldBeGreaterThan 10
        val (text, n) = r.island.map { (a, b) -> r.without(a, b, setOf("Wave overhang")) }.maxBy { it.second }
        n shouldBeGreaterThan 0
        r.unwalled(text).size shouldBeGreaterThan 0
        val foot = r.footLeftOut()
        println("walls round the foot left out, a layer each: " + foot.joinToString { (m, at) -> "$m moves: ${at.count { (x, y) -> r.atFoot(x, y) }} refused there" })
        foot.count { (_, at) -> at.any { (x, y) -> r.atFoot(x, y) } } shouldBeGreaterThan 0
    }

    "a pillar the flat layers print does not stand in for the walls round the strip's foot, nor does a mesh turned inside out: the same file read against each" {
        val r = Ramp(TechniqueSamples::ramp)
        val (islands, lim) = placedIslands(r.w.plan, r.w.setup)!!
        val parts = r.w.plan.parts
        fun read(text: String, parts: List<TriangleSoup>) = CurvedCheck.readIslands(text, parts, parts.minOf { it.bounds()[2] }, islands, lim).problems.let(r::unwalled)
        read(r.w.text, parts).size shouldBe 0
        // the taller pillar so much wider that its loop is not the island's: the island's lowest layer over the foot, which has no
        // wall round it, ends there
        val x = parts.minOf { it.bounds()[0] } + 28.0; val y = (parts.minOf { it.bounds()[1] } + parts.maxOf { it.bounds()[4] }) / 2; val z = parts.minOf { it.bounds()[2] }
        val wide = parts + TechniqueSamples.box(x + 20, y - 30, z, x + 80, y + 30, z + 12).let { ts -> TriangleSoup(FloatArray(9 * ts.size) { ts[it / 9][it % 9].toFloat() }, ts.size) }
        val foot = read(r.w.text, wide)
        println("the pillar the flat layers': no wall at $foot")
        foot.count { (px, py) -> r.atFoot(px, py) } shouldBeGreaterThan 0
        // the model as one mesh, and that turned inside out (its loops run the other way round): the same sides are read, so the
        // file with a layer's wave beads left out is refused alike
        val one = TriangleSoup(parts.map { it.coords.copyOf(9 * it.count) }.reduce { a, b -> a + b }, parts.sumOf { it.count })
        val turned = TriangleSoup(FloatArray(9 * one.count) { k -> one.coords[k / 9 * 9 + (2 - k % 9 / 3) * 3 + k % 3] }, one.count)
        turned.signedVolume() shouldBeLessThan 0.0
        val (text, _) = r.island.map { (a, b) -> r.without(a, b, setOf("Wave overhang")) }.maxBy { it.second }
        read(text, listOf(one)).size shouldBeGreaterThan 0
        read(text, listOf(turned)).map { it.first } shouldBe read(text, listOf(one)).map { it.first }   // (each cut's first place, the other way round: across the strip)
    }
})
