package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Slicing
import plymeld.core.IslandCheck
import plymeld.core.LayerWalls
import plymeld.core.Walls
import plymeld.geom.Booleans
import plymeld.geom.Polygon
import plymeld.model.SliceSettings

/**
 * The thin areas are what the loops leave as their beads lay them (DECISIONS 90). The area (µm): T-shaped, an upright 3.6
 * mm wide leaning at 81 deg under a crossbar 2.6 mm thick, the crossbar's left end short under a rounded corner, and a
 * notch another part cuts into the crossbar right of the upright (its corner at 3.3, 7.0). Walls of the walls rig (three
 * of 0.44 mm on 0.08 mm layers): the notch pinches the third loop's fit where the upright meets the crossbar, its two
 * pieces cut back a spacing apart (Walls.apart), the upright's piece turning sharply where the second loop turns round
 * the notch. A loop's band is its mitred offset: past
 * that sharp turn it claims a corner no bead lays, and the pocket there, closed in by three beads, was given no line.
 *  - as laid: a thin area's line is laid in the pocket, and round it (a window 0.6 mm across) no ground is left bare wider
 *    than the narrowest place a line is laid in (plan.layer.walls.feature.min and the slicing tolerance a side), by
 *    IslandCheck's widest uncovered spot, each line at its full width;
 *  - control: with the mitred bands (Walls.arachne bandsAsLaid = false) no line is laid there and the pocket is wider than
 *    that.
 */
class WallBandsLaidTest : StringSpec({
    val s = SliceSettings.of(testSetup(*Slicing.WALLS.values.toTypedArray()))
    val area = listOf(Polygon(longArrayOf(850, 0, 4450, 0, 5250, 5600, 5400, 6050, 5850, 6500, 6850, 6700, 7250, 6950, 7917, 7000, 3300, 7000, 3396, 8100,
        250, 8100, 200, 7600, 0, 6250, 30, 5800, 200, 5600, 550, 5450, 1150, 5550, 1500, 5500, 1650, 5200)).let { if (it.isCcw()) it else it.reversed() })
    // the pocket's middle, and the window round it the bare ground is read in
    val px = 2270L; val py = 6150L
    val window = Polygon(longArrayOf(px - 300, py - 300, px + 300, py - 300, px + 300, py + 300, px - 300, py + 300))
    val floor = (s.minFeatureUm + 2 * s.resolutionUm).toDouble()

    fun walls(asLaid: Boolean) = Walls.arachne(area, s.wallLoops, s.outerWallWidthUm, s.innerWallWidthUm, 80, s.minBeadUm, s.minFeatureUm, s.minLengthFactor,
        s.transitionLengthUm, s.wallCornerMinDeg, s.wallCornerTurnDeg, toleranceUm = s.resolutionUm, endOverlap = s.infillWallOverlap, maxBeadUm = s.maxBeadFor(s.innerWallWidthUm), bandsAsLaid = asLaid)
    fun lines(w: LayerWalls) = w.walls.flatMapIndexed { k, level -> level.mapIndexed { li, p ->
            val width = (if (k == 0) s.outerWallWidthUm else s.innerWallWidthUm).toDouble(); val ws = w.widthsOf(k, li)
            IslandCheck.Line(p.xy, DoubleArray(p.size) { ws?.get(it)?.toDouble() ?: width }, true) } } +
        w.center.map { c -> IslandCheck.Line(c.xy, DoubleArray(c.widths.size) { c.widths[it].toDouble() }, false) }
    /** The widest bare ground round the pocket (µm). */
    fun bare(w: LayerWalls) = IslandCheck.measure(Booleans.intersection(area, listOf(window)), lines(w), w.inner, 0.0, 0.0, 0.0).widestUm
    /** Whether a thin area's line passes within 0.1 mm of the pocket's middle. */
    fun lineIn(w: LayerWalls) = w.center.any { c -> (0 until c.xy.size / 2).any { Math.hypot((c.xy[2 * it] - px).toDouble(), (c.xy[2 * it + 1] - py).toDouble()) < 100 } }

    "the pocket past a loop's sharp turn gets a line, nothing round it bare wider than the floor; control: the mitred bands leave it" {
        val laid = walls(true); val mitred = walls(false)
        println("pocket: as laid ${"%.0f".format(bare(laid))} um bare, line ${lineIn(laid)}; mitred ${"%.0f".format(bare(mitred))} um, line ${lineIn(mitred)}; floor ${"%.0f".format(floor)} um")
        lineIn(laid) shouldBe true
        (bare(laid) <= floor) shouldBe true
        lineIn(mitred) shouldBe false
        (bare(mitred) > floor) shouldBe true
    }
})
