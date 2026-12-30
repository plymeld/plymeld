package plymeld.core

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/**
 * The lines down what a layer's solid fills leave bare (FillGaps.down), on synthetic spots (µm):
 *  - each lies inside its spot, whatever its shape: a crescent and a ring, whose bounding boxes' middles lie outside them (the
 *    control: a line centered there would lie on what is laid), and a round spot, whose middle line is a point;
 *  - two spots with a laid line between them get a line each; controls: joined where the ground between them is bare, and
 *    where nothing says what is laid (a wall's middle lines, read from the outline alone).
 */
class GapLinesTest : StringSpec({
    val minBead = 300L; val minFeature = 150L; val widest = 880L; val tol = 13L
    // the model's outline, far from the spots: they lie between lines
    val outline = listOf(Polygon(longArrayOf(-9000, -9000, 9000, -9000, 9000, 9000, -9000, 9000)))
    fun circle(cx: Double, cy: Double, r: Double, n: Int = 72) = Polygon(LongArray(2 * n) { i -> val a = 2 * Math.PI * (i / 2) / n; Math.round(if (i % 2 == 0) cx + r * Math.cos(a) else cy + r * Math.sin(a)) })
    fun down(spots: List<Polygon>, bare: List<Polygon> = spots, transition: Long = 300) = FillGaps.down(spots, bare, outline, minBead, minFeature, widest, 2.0, transition, tol, 0.25)
    fun inside(spot: List<Polygon>, x: Long, y: Long) = Polygons.group(spot).any { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } }
    /** Whether every point of [l], read at each eighth of each move, lies in [spot]. */
    fun within(l: CenterLine, spot: List<Polygon>) = (0 until l.xy.size / 2 - 1).all { k -> (0..8).all { q ->
        inside(spot, l.xy[2 * k] + (l.xy[2 * k + 2] - l.xy[2 * k]) * q / 8, l.xy[2 * k + 1] + (l.xy[2 * k + 3] - l.xy[2 * k + 1]) * q / 8) } }

    val shapes = linkedMapOf(
        "a crescent" to plymeld.geom.Booleans.difference(listOf(circle(0.0, 0.0, 900.0)), listOf(circle(0.0, 300.0, 850.0))),
        "a small crescent" to plymeld.geom.Booleans.difference(listOf(circle(0.0, 0.0, 330.0)), listOf(circle(0.0, 200.0, 330.0))),
        "a ring" to plymeld.geom.Booleans.difference(listOf(circle(0.0, 0.0, 800.0)), listOf(circle(0.0, 0.0, 500.0))),
        "a small ring" to plymeld.geom.Booleans.difference(listOf(circle(0.0, 0.0, 300.0)), listOf(circle(0.0, 0.0, 90.0))),
        "a round spot" to listOf(circle(0.0, 0.0, 150.0)))
    for ((name, spot) in shapes) "$name: every line laid in it lies inside it" {
        val ls = down(spot)
        ls.size shouldBeGreaterThan 0
        println("$name: " + ls.joinToString("; ") { l -> (0 until l.xy.size / 2).joinToString(" ") { "(${l.xy[2 * it]}, ${l.xy[2 * it + 1]}; ${l.widths[it]})" } })
        withClue(name) { ls.all { within(it, spot) } shouldBe true }
        // control: the middle of the spot's box is not in it, but the round one's
        val b = spot.map { it.bounds() }; val mx = (b.minOf { it[0] } + b.maxOf { it[2] }) / 2; val my = (b.minOf { it[1] } + b.maxOf { it[3] }) / 2
        withClue("$name's box's middle") { inside(spot, mx, my) shouldBe (name == "a round spot") }
    }

    "two spots with a laid line between them get a line each; controls: bare ground between them, or nothing said of what is laid, joins them" {
        fun box(x0: Long, y0: Long, x1: Long, y1: Long) = Polygon(longArrayOf(x0, y0, x1, y0, x1, y1, x0, y1))
        val spots = listOf(box(0, 0, 1500, 320), box(1800, 0, 3300, 320))
        fun crosses(ls: List<CenterLine>) = ls.any { l -> (0 until l.xy.size / 2).any { l.xy[2 * it] < 1500 } && (0 until l.xy.size / 2).any { l.xy[2 * it] > 1800 } }
        val apart = down(spots, transition = 1000)
        println("a laid line between: ${apart.map { it.xy.toList() }}")
        crosses(apart) shouldBe false
        apart.size shouldBe 2
        crosses(down(spots, bare = listOf(box(0, 0, 3300, 320)), transition = 1000)) shouldBe true
        crosses(Walls.centerLines(spots, minBead, minFeature, widest, 2.0, 1000, outline, minFeature, minFeature + 2 * tol, 0.25)) shouldBe true
    }
})
