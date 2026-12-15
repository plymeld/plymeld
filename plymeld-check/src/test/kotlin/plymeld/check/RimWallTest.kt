package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Catalog
import plymeld.check.catalog.Models
import plymeld.check.catalog.Slicing
import plymeld.core.Walls
import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygons
import plymeld.mesh.Slicer
import plymeld.model.SliceSettings
import java.util.Locale

/**
 * A loop is mitred into the outline's corners where its fit turns sharper than 60 deg, down to
 * plan.layer.walls.corner.angle.min and kept within the outline's shrink (Walls.grown, DECISIONS 95). The catalog's leaning
 * letters (Models.leaningLetters, 2 mm walls): their face meets their sides at corners that move along the sides layer by
 * layer, and where a side curves away from such a corner the loops' fits turn sharper than 60 deg there. Grown from the
 * fit with the offset's usual miter limit, a loop is beveled across such a corner and the tip it leaves laid as a short
 * line of its own along the outline: an outer wall's two line ends at the corner, layer after layer, a ragged edge.
 *  - each layer's walls (the rig's settings), from where the arch is clear of its counter to below the letters' tops (every
 *    island there wide enough for its walls): one outer loop per island and no line laid along the outline (an outer wall
 *    with ends); control: corner.angle.min 60 deg (beveled), lines along the outline at the corners;
 *  - the letters sliced: on each of those layers every outer-wall path is closed, one per island (its one start its seam),
 *    and no ground inside the cut wider than the narrowest place a line is laid in is left bare; control: sliced with
 *    corner.angle.min 60 deg, open outer-wall paths on those layers.
 */
class RimWallTest : StringSpec({
    val entry = Catalog.byName("leaning letters")
    val s = SliceSettings.of(testSetup(*(Slicing.WALLS.values + Catalog.LETTER_WALLS).toTypedArray()))
    val part = Models.leaningLetters
    // the layers read: above the arch's counter (the face's edge crosses the counter's top about z 5.3: the arch's top a
    // band thinner than a line there) and below the letters' tops (the bar's from z 11.0, the arch's from z 11.3: narrow)
    val zFrom = 5.7; val zTo = 11.0
    val mids = (0 until 200).map { 0.2 + 0.08 * it + 0.04 }.filter { it in zFrom..zTo }
    /** The control: no corner mitred past the offset's usual limit (a fit corner of 60 deg). */
    val beveled = 60.0

    /** Over the layers read: the islands with other than one outer loop, and the lines along the outline (an outer wall's open line), with where each lies. */
    fun read(cornerMinDeg: Double): Pair<List<String>, List<String>> {
        val loops = ArrayList<String>(); val along = ArrayList<String>()
        for (z in mids) {
            val section = Slicer.slice(part, doubleArrayOf(z))[0].loops
            val w = Walls.arachne(section, s.wallLoops, s.outerWallWidthUm, s.innerWallWidthUm, 80, s.minBeadUm, s.minFeatureUm, s.minLengthFactor,
                s.transitionLengthUm, cornerMinDeg, s.wallCornerTurnDeg, toleranceUm = s.resolutionUm, endOverlap = s.infillWallOverlap,
                maxBeadUm = s.maxBeadFor(s.innerWallWidthUm))
            val outer = w.walls.getOrNull(0) ?: emptyList()
            for ((o, _) in Polygons.group(section)) {
                val n = outer.count { Polygons.contains(o, it.x(0), it.y(0)) }
                if (n != 1) loops += String.format(Locale.ROOT, "z %.2f: %d outer loops in the island from (%.2f, %.2f)", z, n, o.x(0) / 1000.0, o.y(0) / 1000.0)
            }
            for (c in w.center.filter { Walls.alongOutline(it.xy, it.widths, section) })
                along += String.format(Locale.ROOT, "z %.2f: (%.2f, %.2f) to (%.2f, %.2f)", z, c.xy[0] / 1000.0, c.xy[1] / 1000.0,
                    c.xy[c.xy.size - 2] / 1000.0, c.xy[c.xy.size - 1] / 1000.0)
        }
        return loops to along
    }

    "one outer loop round each island, no line along the outline; control: beveled at the sharp corners, lines along the outline there" {
        val (loops, along) = read(s.wallCornerMinDeg)
        val (loopsBeveled, alongBeveled) = read(beveled)
        println("${mids.size} layers; mitred to ${s.wallCornerMinDeg} deg: islands without one loop $loops, lines along the outline $along")
        println("beveled: islands without one loop $loopsBeveled, ${alongBeveled.size} lines along the outline: $alongBeveled")
        loops shouldBe emptyList()
        along shouldBe emptyList()
        // the control: the corner's tip laid as a line of its own on several layers
        (alongBeveled.size >= 3) shouldBe true
    }

    /** The letters sliced under [row]: the layers read, their open outer-wall paths, their other faults, and the bare ground wider than the floor (mm²). */
    class Sliced(val read: Int, val open: List<String>, val faults: List<String>, val bare: Double)
    fun sliced(row: Catalog.Row): Sliced {
        val w = Catalog.write(entry, row)
        val st = SliceSettings.of(w.setup)
        val r = WallCoverage.read(w.g, st.filamentDiameterMm, st.flowRatio)
        val zBase = w.plan.parts.minOf { it.bounds()[2] }
        val floor = (st.minFeatureUm + 2 * st.resolutionUm) / 1000.0
        val open = ArrayList<String>(); val faults = ArrayList<String>(); var read = 0; var bare = 0.0
        for (l in r.layers) {
            val mid = l.z - l.h / 2
            if (mid < zFrom || mid > zTo) continue
            val section = Slicer.slice(w.plan.parts[0], doubleArrayOf(mid + zBase))[0].loops
            val islands = Polygons.group(section)
            val outerPaths = l.segs.filter { it.feature == "Outer wall" }.groupBy { it.path }
            for (p in outerPaths.keys.filter { !r.paths[it].closed })
                open += outerPaths.getValue(p).first().let { String.format(Locale.ROOT, "z %.2f: (%.2f, %.2f)", l.z, it.x0, it.y0) }
            for ((o, _) in islands) {
                val n = outerPaths.values.count { segs -> Polygons.contains(o, Math.round(segs.first().x0 * 1000), Math.round(segs.first().y0 * 1000)) }
                if (n != 1) faults += String.format(Locale.ROOT, "z %.2f: %d outer-wall paths in the island from (%.2f, %.2f)", l.z, n, o.x(0) / 1000.0, o.y(0) / 1000.0)
            }
            // the walls' band: within 1.8 mm of the outline (the five loops reach about 2.1 mm in; inside them, sparse infill)
            val band = Booleans.difference(section, Offset.offset(section, -1800, Offset.Join.ROUND))
            val m = WallCoverage.measure(r, l, band, WallCoverage.Window.around(section, 0.3, 0.01), 0, floor, st.resolutionUm / 1000.0, st.infillWallOverlap)
            bare += m.uncoveredWideMm2
            if (m.uncoveredWideMm2 > 0) faults += String.format(Locale.ROOT, "z %.2f: %.4f mm2 bare wider than the floor (widest %.3f mm)", l.z, m.uncoveredWideMm2, m.widestUncoveredMm)
            read++
        }
        return Sliced(read, open, faults, bare)
    }

    "sliced, every outer wall is one closed loop per island, nothing wider than the floor left bare; control: beveled, open outer walls" {
        val got = sliced(Catalog.BASE)
        val control = sliced(Catalog.Row("corners beveled", listOf("plan.layer.walls.corner.angle.min" to "$beveled deg")))
        println("leaning letters, sliced: ${got.read} layers read; bare wider than the floor ${"%.4f".format(Locale.ROOT, got.bare)} mm2; open ${got.open}; ${got.faults}")
        println("beveled: ${control.read} layers read; ${control.open.size} open outer-wall paths: ${control.open}")
        (got.read >= 60) shouldBe true
        got.open shouldBe emptyList()
        got.faults shouldBe emptyList()
        // the control: the corners' tips laid as open outer walls on several layers
        (control.open.size >= 3) shouldBe true
    }
})