package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Catalog
import plymeld.check.catalog.Models
import plymeld.check.catalog.Shapes
import plymeld.check.catalog.Slicing
import plymeld.mesh.Slicer
import plymeld.model.SliceSettings
import java.util.Locale

/**
 * What the solid fills leave bare gets a line of its own (FillGaps): the triangle in a corner a line fill crosses, the
 * crescent where its lines run nearly along a curved edge, the strip between two fills, the round middle of a piece laid in
 * loops. Each model's file passes the pre-print check's hole rule; with the lines over one such spot left out (control) the
 * check refuses it there, and the tests' own reading ([Bare]) finds a circle wider than the narrowest place a line is laid
 * in, which as written it does not. The lines over the spot lay the plastic it takes: a line hardly longer than a point
 * would cover it by its round ends, and lay next to nothing.
 *
 * Ground that is a sparse infill's is left: a part with no infill stays hollow.
 */
class FillGapsTest : StringSpec({
    val hole = Regex("layer at z ([0-9.]+): a hole inside the walls ([0-9.]+) mm wide \\(.*?, at ([0-9.]+), ([0-9.]+)\\), beside (.*?), where")
    val solid = setOf("Top surface", "Bottom surface", "Internal solid infill")
    fun holes(w: Slicing.Written, g: String) = Slicing.problems(w, g).mapNotNull { hole.find(it) }

    /** A spot a fill leaves: what it is, the catalog's model, its layer's top, its middle, and how wide a circle fits there without the line. */
    class Left(val what: String, val model: String, val z: Double, val x: Double, val y: Double, val widthMm: Double)
    for (c in listOf(Left("a corner", "exposed wedge", 0.28, 59.04, 108.99, 0.25), Left("a curved edge", "oval top in rings", 0.2, 108.94, 96.79, 0.25),
        Left("between two fills", "ridge, flat", 0.84, 68.61, 105.46, 0.67), Left("a round middle", "round posts", 1.0, 95.49, 100.01, 0.42)))
        "${c.what}: the ground the solid fills leave gets a line, with the plastic it takes; control: without it the check refuses the file there (${c.model})" {
            val w = Catalog.byName(c.model).let { e -> if (e.rig.twoTools) Catalog.write(e) else Slicing.write(e.parts(), if (e.rig === Slicing.RIDGE) Slicing.RIDGE_TWO else Slicing.TWO_TOOLS) }; val s = SliceSettings.of(w.setup)
            // (each on the two-tool machine, whose files the tests' reader reads)
            val floor = (s.minFeatureUm + 2 * s.resolutionUm) / 1000.0
            holes(w, w.g).map { it.value } shouldBe emptyList()
            val bare = Bare.withoutLinesOver(w.g, c.z, c.x, c.y, c.widthMm / 2, solid)
            val found = holes(w, bare).filter { Math.abs(it.groupValues[1].toDouble() - c.z) < 1e-6 }
            withClue("without the lines over it") { found.size shouldBe 1 }
            val (_, width, x, y, beside) = found.single().destructured
            val zBase = w.plan.parts.minOf { it.bounds()[2] }
            fun layer(g: String) = WallCoverage.read(g, s.filamentDiameterMm, s.flowRatio).layers.single { Math.abs(it.z - c.z) < 1e-6 }
            fun own(l: WallCoverage.Layer): Bare.Spot {
                val section = w.plan.parts.flatMap { Slicer.slice(it, doubleArrayOf(l.z - l.h / 2 + zBase))[0].loops }
                return Bare.widest(l.segs, section, doubleArrayOf(c.x - 0.3, c.y - 0.3, c.x + 0.3, c.y + 0.3))
            }
            val with = layer(w.g); val without = own(layer(bare)); val laid = own(with)
            // the plastic of the lines over the spot, against the largest disc the tests' reading finds bare without them
            val plastic = with.segs.filter { q -> q.feature in solid && Bare.distance(without.x, without.y, q.x0, q.y0, q.x1, q.y1) <= without.widthMm / 2 }.sumOf { it.length * it.w }
            val disc = Math.PI * without.widthMm * without.widthMm / 4
            println(String.format(Locale.ROOT, "%s: without its lines the check reads %s mm at %s, %s beside %s, the tests' own reading %s; as written %.3f mm; the lines over it lay %.3f mm2, the disc takes %.3f",
                c.model, width, x, y, beside, without, laid.widthMm, plastic, disc))
            (without.widthMm > floor) shouldBe true
            (laid.widthMm <= floor) shouldBe true
            (plastic >= 0.9 * disc) shouldBe true
        }

    "a part with no infill stays hollow: nothing is laid in the ground an infill would fill" {
        val block = Shapes.box(Models.CX - 8, Models.CY - 8, 0.0, Models.CX + 8, Models.CY + 8, 6.0)
        fun inside(density: String): Int {
            val w = Slicing.write(listOf(block), Slicing.TWO_TOOLS, "plan.layer.infill.density" to density)
            val s = SliceSettings.of(w.setup)
            val l = WallCoverage.read(w.g, s.filamentDiameterMm, s.flowRatio).layers.let { it[it.size / 2] }
            return l.segs.count { Bare.distance(Models.CX, Models.CY, it.x0, it.y0, it.x1, it.y1) < 5 }
        }
        inside("0%") shouldBe 0
        // control: with infill the same ground holds lines
        (inside("20%") > 0) shouldBe true
    }
})
