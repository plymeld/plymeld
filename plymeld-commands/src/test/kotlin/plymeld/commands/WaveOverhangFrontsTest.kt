package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import plymeld.check.TechniqueRender
import plymeld.check.TechniqueRender.Coloring
import plymeld.check.TechniqueRender.Mark
import plymeld.check.TechniqueRender.Panel
import plymeld.check.TechniqueRender.View
import plymeld.check.TechniqueRender.Window
import plymeld.check.reviewRender
import plymeld.commands.TechniqueSamples.box
import plymeld.commands.TechniqueSamples.stl
import java.nio.file.Files

/**
 * A wave overhang's fronts through `plymeld slice` on the sample machine (TechniqueSamples), the pre-print check's reading
 * of every file included (a problem fails the slice): plan.technique.wave_overhang.fronts "joined", the default, lays a
 * shelf's consecutive fronts back and forth as one path, "separate" (the control) a path per front; either way no front
 * lays more plastic than the strip it covers. The sample toolpath (docs/renders/technique_wave_overhang_fronts.png) draws a
 * shelf both ways.
 */
class WaveOverhangFrontsTest : StringSpec({
    val d = TechniqueSamples.dir()
    // a 16 mm wide shelf 6 mm out, 2 mm thick, off the top of a wall: the spacing (0.35 mm) does not divide it
    Files.writeString(d.resolve("shelf.stl"), stl(box(0.0, 0.0, 0.0, 16.0, 6.0, 12.0) + box(0.0, 6.0, 10.0, 16.0, 12.0, 12.0)))
    // a shelf round a wall's corner: its fronts bend, so they are arcs where the machine reads them
    Files.writeString(d.resolve("corner.stl"), stl(box(0.0, 0.0, 0.0, 8.0, 8.0, 10.0) + box(0.0, 0.0, 10.0, 12.0, 12.0, 12.0)))
    fun fronts(v: String?) = "[plan.support]\nenabled = \"false\"\n" + if (v == null) "" else "[plan.technique.wave_overhang]\nfronts = \"$v\"\n"
    fun gcode(model: String, toml: String, out: String): String {
        Files.writeString(d.resolve("$out.toml"), toml)
        val lines = ArrayList<String>()
        val status = Commands.invoke(listOf("slice", "-cf", d.resolve("hw.toml").toString(), "-cf", d.resolve("plan.toml").toString(),
            "-cf", d.resolve("$out.toml").toString(), "-m", d.resolve(model).toString(), "-o", d.resolve(out).toString()), lines::add)
        withClue(lines.joinToString("\n")) { status shouldBe 0 }
        return Files.readString(d.resolve(out))
    }
    /** The wave moves of a file as paths: a new one where a move does not start where the last wave move ended. */
    fun paths(p: TechniqueRender.Toolpath): List<List<TechniqueRender.Move>> {
        val out = ArrayList<MutableList<TechniqueRender.Move>>()
        for (m in p.moves.filter { it.feature == "Wave overhang" }) {
            val last = out.lastOrNull()?.last()
            if (last != null && last.index == m.index - 1 && Math.hypot(m.x0 - last.x1, m.y0 - last.y1) < 1e-6) out.last() += m else out += mutableListOf(m)
        }
        return out
    }
    val area = 0.16 / (Math.PI * 1.75 * 1.75 / 4)      // the bundled bead section in filament a mm

    val joinedText = gcode("shelf.stl", fronts(null), "joined.gcode")
    val joined = TechniqueRender.read(joinedText)
    val separate = TechniqueRender.read(gcode("shelf.stl", fronts("separate"), "separate.gcode"))

    "by default a shelf's fronts are one path, back and forth; separate (the control), a path each, as many fronts" {
        val one = paths(joined); val each = paths(separate)
        one.size shouldBe 1
        each.size shouldBe 18
        val long = one[0].filter { it.length > 8 }
        long.size shouldBe each.size
        long.zipWithNext().all { (a, b) -> (a.x1 > a.x0) != (b.x1 > b.x0) }.shouldBeTrue()
        withClue("the same fronts, and the links") {
            (joined.length("Wave overhang") - separate.length("Wave overhang")) shouldBe (17 * 0.336 plusOrMinus 0.5)
        }
    }

    "each front past the first lays the same plastic per area, joined and separate, the last strip as wide as the others" {
        for ((name, p) in listOf("joined" to joined, "separate" to separate)) withClue(name) {
            val rows = paths(p).flatten().filter { it.length > 8 }.sortedBy { it.y0 + it.y1 }
            val strips = rows.zipWithNext().map { (a, b) -> (b.y0 + b.y1 - a.y0 - a.y1) / 2 }
            for ((k, s) in strips.withIndex()) { s shouldBeLessThan 0.3525; (rows[k + 1].ePerMm / area) * 0.35 / s shouldBe (1.0 plusOrMinus 0.02) }
            strips.last() shouldBeGreaterThan 0.9 * strips.first()
        }
    }

    "joined fronts round a corner keep their arcs" {
        val arcs = "[hardware.machine.m.firmware]\narcs = \"true\"\n"
        /** The wave overhangs' arcs, and their paths (a lay after a move that lays nothing). */
        fun count(g: String): Pair<Int, Int> {
            var wave = false; var n = 0; var starts = 0; var laying = false
            for (l in g.lineSequence()) {
                if (l.startsWith(";TYPE:") || l.startsWith("; FEATURE:")) { wave = l.substringAfter(':').trim() == "Wave overhang"; laying = false }
                val arc = l.startsWith("G2 ") || l.startsWith("G3 ")
                if (!wave || !(arc || l.startsWith("G1 ") || l.startsWith("G0 ")) || !l.contains(" X")) continue
                val lays = l.contains(Regex(" E[0-9.]"))
                if (lays && !laying) starts++
                laying = lays
                if (arc && lays) n++
            }
            return n to starts
        }
        val (n, starts) = count(gcode("corner.stl", fronts("joined") + arcs, "corner.gcode"))
        val (m, each) = count(gcode("corner.stl", fronts("separate") + arcs, "corner_separate.gcode"))
        n shouldBeGreaterThan 5
        n shouldBe m
        starts shouldBeLessThan each / 2
    }

    "the same input gives the same file" {
        fun commands(g: String) = g.lines().filter { !it.startsWith(";") }
        commands(gcode("shelf.stl", fronts(null), "again.gcode")) shouldBe commands(joinedText)
    }

    "sample toolpath: a shelf's fronts joined back and forth beside each its own path" {
        val wall = joined.layer(joined.nearestLayer(5.0)).filter { it.feature == "Outer wall" }
        val x0 = wall.minOf { it.x0 }; val y0 = wall.minOf { it.y0 }
        fun panel(p: TechniqueRender.Toolpath, vararg words: String): Panel {
            val ps = paths(p); val z = ps[0][0].layer
            return Panel(words.toList() + "${ps.size} path${if (ps.size == 1) "" else "s"}, colored in the order laid; a ring where each starts", p, { it.layer == z },
                Coloring.ORDER, marks = ps.map { Mark(it[0].x0, it[0].y0, it[0].z0) }, highlight = { it.feature == "Wave overhang" })
        }
        TechniqueRender.render("A wave overhang's fronts: the first layer of a shelf 6 mm out from a wall (at the bottom)", View.TOP, listOf(
            panel(joined, "joined back and forth (the default)", "plan.technique.wave_overhang.fronts = \"joined\""),
            panel(separate, "each front its own path", "plan.technique.wave_overhang.fronts = \"separate\""),
        ), reviewRender("technique_wave_overhang_fronts.png"), window = Window(x0 - 1.0..x0 + 17.0, y0 + 3.0..y0 + 12.5))
    }
})
