package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.config.ConfigStack
import java.nio.file.Files

/**
 * The plan plymeld makes for a strip rising between two pillars ([TechniqueSamples.ramp]), nothing about its sloped top
 * locked: a curved island whose layers follow the strip. It reads back clean, though its sides have no wall of the island's in
 * two places, where none belongs:
 *  - along the strip's underside over the gap, wave beads carry the edge, as on a flat layer over air;
 *  - at the foot of its level end, which stands on the taller pillar, narrower than it: the island's layer runs down over the
 *    foot onto the pillar's top, so the side's foot is not that layer's edge.
 * Controls: a layer's wave beads left out, and the walls of a layer over that foot left out, are refused by the same rule.
 */
class CurvedIslandRampTest : StringSpec({
    "a strip rising between two pillars, planned with nothing locked, prints on a curved island and reads back clean; controls: its wave beads or its walls left out are refused" {
        val d = TechniqueSamples.dir()
        TechniqueSamples.ramp(d.resolve("ramp.3mf"))
        Files.writeString(d.resolve("head.toml"), TechniqueSamples.RAMP_HEAD)
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "head.toml"), emptyList(), d), listOf(d.resolve("ramp.3mf")), null) { }
        val session = SliceSession(keepSlicers = false)
        val w = session.write(pr, d.resolve("ramp.gcode"), { })
        fun problems(text: String) = session.check(SliceSession.Written(w.pr, w.plan, w.setup, w.output, text, w.partTools, w.prediction, w.reused), { }).problems
        val clean = problems(w.text)
        withClue(clean.joinToString("\n")) { clean.shouldBeEmpty() }

        // the island's layers: each one's lines in the file, and how much of each feature it lays
        val lines = w.text.lines()
        val starts = lines.indices.filter { lines[it].startsWith("; CHANGE_LAYER") || lines[it].startsWith(";LAYER_CHANGE") } + lines.size
        val island = starts.zipWithNext().filter { (a, b) -> (a until b).any { lines[it].startsWith(plymeld.program.LayerStart.ISLAND_MARK) } }
        island.size shouldBeGreaterThan 10
        val lays = Regex("^G[123] .*[XY].* E[0-9.]+")
        /** The file with the plastic of the lines of [features] left out on the island's layer from line [a] until [b]; how many moves that is. */
        fun without(a: Int, b: Int, features: Set<String>): Pair<String, Int> {
            var feature = ""; var n = 0
            return lines.mapIndexed { i, l ->
                if (i !in a until b) return@mapIndexed l
                if (l.startsWith("; FEATURE:") || l.startsWith(";TYPE:")) feature = l.substringAfter(':').trim()
                if (feature in features && lays.containsMatchIn(l)) { n++; l.replace(Regex(" E[0-9.]+"), "") } else l
            }.joinToString("\n") to n
        }
        fun refused(what: String, layers: List<Pair<Int, Int>>, features: Set<String>) {
            val (text, n) = layers.map { (a, b) -> without(a, b, features) }.maxBy { it.second }
            n shouldBeGreaterThan 0
            val p = problems(text)
            withClue("$what left out ($n moves): ${p.take(5).joinToString("\n")}") { p.any { "has no wall of the island's layers" in it } shouldBe true }
        }
        refused("a layer's wave beads", island, setOf("Wave overhang"))
        refused("the walls of a layer over the foot", island.takeLast(4), setOf("Outer wall", "Inner wall"))
    }
})
