package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Catalog
import plymeld.check.catalog.Fragments
import plymeld.check.catalog.Slicing
import plymeld.geom.Polygon
import plymeld.geom.Polygons
import plymeld.mesh.Slicer
import java.util.Locale

/**
 * A letter-like pocket with sloped walls recessed through a thin face down to a second part (the catalog's
 * "U pocket in a thin face", Models.pocketU): the face is cut into narrow islands laid by their beads, the one between
 * the U's uprights a loop with a line along its middle. With the walls laid inner first, the line goes before the loop;
 * laid away from the loop's start, the step back along the island to it retracted, a restart on the outer wall's start
 * (DECISIONS 73). The face leans back, so where a layer starts at the island the layer below ended on, the head is a
 * little in front of the island's seam: by travel alone the line was entered at its end beside the seam.
 *  - Sliced, no retracted travel runs from one path of such an island to another of it (the islands wholly inside the
 *    pocket's window, read from the model's own cut); the pre-print check passes. Seen to fail with the order chosen by
 *    travel alone (as before DECISIONS 73): 7 such travels, each from the line's far end back to the loop's start.
 *  - With short hops set (hardware.filament.<key>.retract.short.travel.max 5 mm, short.length 0.3 mm: example values, not
 *    measured), the retractions in the window pull back less: the full 0.8 mm each less 0.5 mm for every one shortened, a
 *    whole number of them and at least one; the pre-print check passes. Controls: unset, every one pulls back the full length;
 *    the file checked against the config without short hops, its short retractions are refused.
 *  - The counter's control: a retracted step between two points of one island is counted, one to another island is not.
 */
class PocketWallTest : StringSpec({
    val e = Catalog.byName("U pocket in a thin face")
    val win = e.fragments!!

    /** The retracted steps of [steps] that start and end in one island of [islands] (each an outline with no hole). */
    fun inIsland(steps: List<Fragments.Step>, islands: (Double) -> List<Polygon>): List<Fragments.Step> = steps.filter { s ->
        islands(s.z).any { p -> Polygons.contains(p, um(s.x0), um(s.y0)) && Polygons.contains(p, um(s.x1), um(s.y1)) } }

    "a narrow island of the face is laid with no retraction inside it; the check passes" {
        val w = Catalog.write(e)
        val part = w.plan.parts[0]
        val zBase = w.plan.parts.minOf { it.bounds()[2] }
        val cuts = HashMap<Double, List<Polygon>>()
        // the face's islands wholly inside the window at the layer's middle (the walls rig's 0.08 mm layers)
        fun islands(z: Double) = cuts.getOrPut(z) {
            Slicer.slice(part, doubleArrayOf(z - Slicing.WALLS.layerMm / 2 + zBase))[0].loops.filter { p -> p.isCcw() &&
                (0 until p.size).all { k -> win.holds(p.x(k) / 1000.0, p.y(k) / 1000.0) } } }
        val steps = Fragments.retractedSteps(w.g)
        val inside = inIsland(steps, ::islands)
        val fr = Fragments.read(w.g, win)
        println(String.format(Locale.ROOT, "window: %d layers, %d paths (%d shorter than %.0f mm), %d retractions; islands wholly inside it on %d layers",
            fr.layers.size, fr.paths, fr.short, Fragments.SHORT_MM, fr.retractions, fr.layers.count { islands(it.z).isNotEmpty() }))
        inside.forEach { println(String.format(Locale.ROOT, "  retracted inside an island: z %.2f, %.3f,%.3f -> %.3f,%.3f", it.z, it.x0, it.y0, it.x1, it.y1)) }
        // the islands are there to be read: the one between the uprights on many layers
        (fr.layers.count { islands(it.z).isNotEmpty() } >= 15) shouldBe true
        inside.size shouldBe 0
        val r = Slicing.sliceCheck(w)
        println("laid twice: ${r.laidTwice.words()}")
        r.problems shouldBe emptyList()
    }

    "short hops pull back less filament in the face's window; the check passes (control: unset, every retraction the full length)" {
        // example values for the test, not measured and not a recommendation: a retracted travel up to 5 mm pulls back 0.3 mm
        val baseW = Catalog.write(e)
        val base = Fragments.read(baseW.g, win)
        val w = Catalog.write(e, Catalog.Row("short hops", listOf("hardware.filament.test-pla.retract.short.travel.max" to "5 mm",
            "hardware.filament.test-pla.retract.short.length" to "0.3 mm")))
        val hops = Fragments.read(w.g, win)
        // each short hop pulls back 0.5 mm less than a full retraction (0.8 mm, the filament's retract.length)
        val shortened = (hops.retractions * 0.8 - hops.retractedMm) / 0.5
        println(String.format(Locale.ROOT, "window: %d retractions pulling back %.2f mm unset; %d pulling back %.2f mm with short hops (%.0f shortened)",
            base.retractions, base.retractedMm, hops.retractions, hops.retractedMm, shortened))
        // the control: unset, each retraction there pulls back the full length
        (base.retractions > 0) shouldBe true
        base.retractedMm shouldBe (base.retractions * 0.8 plusOrMinus 1e-3)
        (shortened >= 1) shouldBe true
        shortened shouldBe (Math.rint(shortened) plusOrMinus 1e-3)
        Slicing.sliceCheck(w).problems shouldBe emptyList()
        // the check's control: the same file against the config without short hops refuses the short retractions
        plymeld.core.check.GcodeCheck.check(w.g, plymeld.core.check.Expectations.forSetup(baseW.setup))
            .any { "a retraction of 0.300 mm" in it } shouldBe true
    }

    "control: a retracted step between two points of one island is counted, one to another island is not" {
        val a = Polygon(longArrayOf(0, 0, 4_000, 0, 4_000, 1_200, 0, 1_200))
        val b = Polygon(longArrayOf(6_000, 0, 8_000, 0, 8_000, 1_200, 6_000, 1_200))
        val g = """
            ;Z:1.0
            T0
            G1 X0.5 Y0.6 F6000
            G1 X3.5 Y0.6 E0.1
            G1 E-0.8 F2400
            G1 X0.4 Y0.3 F36000
            G1 E0.8 F2400
            G1 X3.6 Y0.3 E0.1
            G1 E-0.8 F2400
            G1 X6.5 Y0.6 F36000
            G1 E0.8 F2400
            G1 X7.5 Y0.6 E0.05
        """.trimIndent()
        val steps = Fragments.retractedSteps(g)
        steps.size shouldBe 2
        inIsland(steps) { listOf(a, b) }.size shouldBe 1
        // and none where the island is not one of those read
        inIsland(steps) { listOf(b) }.size shouldBe 0
    }
})

private fun um(mm: Double) = Math.round(mm * 1000)
