package plymeld.core

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons
import java.util.Random

/**
 * The quick reading of which pieces of ground may hold a bare place ([BarePlaces]) against the exact one, every bead cut off
 * the ground and what is left opened by the circle: it names every piece the exact one finds a place in. And the exact cut of
 * some of the pieces leaves of them, to the vertex, what the cut of all of them does.
 */
class BarePlacesTest : StringSpec({
    val tol = 12L; val half = 97L

    /** A hatch over a square of 12 mm at ([x], [y]) turned by [angle]: lines 420 µm wide, 370 apart, each off its place by up to [stray]. */
    fun hatch(r: Random, x: Long, y: Long, angle: Double, stray: Int): List<LongArray> = (-30..30).map { k ->
        val d = 370.0 * k + (if (stray > 0) r.nextInt(2 * stray) - stray else 0); val c = Math.cos(angle); val s = Math.sin(angle)
        fun at(t: Double) = longArrayOf(x + 6_000 + Math.round(-s * d + c * t), y + 6_000 + Math.round(c * d + s * t))
        at(-9_000.0) + at(9_000.0) }
    fun square(x: Long, y: Long) = Polygon(longArrayOf(x, y, x + 12_000, y, x + 12_000, y + 12_000, x, y + 12_000))
    fun cut(ground: List<Polygon>, lines: List<LongArray>, all: List<Polygon> = ground) = Walls.BeadCut(ground, tol, 64, all).also { c ->
        for (l in lines) c.chain(2, false, { l[2 * it] }, { l[2 * it + 1] }) { 210L } }.rest()
    fun opened(p: List<Polygon>) = if (p.isEmpty()) p else Offset.offset(p, -half, Offset.Join.ROUND)
    fun maybe(ground: List<Polygon>, lines: List<LongArray>, radius: Long = half) = BarePlaces.maybe(Polygons.group(ground).map { (o, hs) -> listOf(o) + hs },
        lines.map { BarePlaces.Bead(it[0].toDouble(), it[1].toDouble(), it[2].toDouble(), it[3].toDouble(), 210.0) }, radius, tol)

    "a piece with a place the circle fits in is named, wherever the grid falls; control: read for a wider circle, some are passed over" {
        val r = Random(7); var held = 0; var passedOver = 0
        repeat(150) { i ->
            val x = r.nextInt(1_000).toLong(); val y = r.nextInt(1_000).toLong()
            val ground = listOf(square(x, y)); val lines = hatch(r, x, y, r.nextDouble() * Math.PI, 90 + r.nextInt(70))
            val named = maybe(ground, lines)[0]
            if (opened(cut(ground, lines)).isNotEmpty()) { held++; withClue("case $i") { named shouldBe true }; if (!maybe(ground, lines, 4 * half)[0]) passedOver++ }
            // ... and it is of use: a hatch laid evenly is ruled out
            withClue("case $i, evenly") { maybe(ground, hatch(r, x, y, r.nextDouble() * Math.PI, 0))[0] shouldBe false }
        }
        held shouldBeGreaterThan 20; passedOver shouldBeGreaterThan 10
    }

    "of two pieces only the one with lines left out is named, and cut without the other it leaves the same, to the vertex; control: in batches of its own beads alone it need not" {
        val r = Random(3); val ground = listOf(square(0, 0), square(20_000, 0)); var other = 0
        repeat(30) { i ->
            val a = r.nextDouble() * Math.PI
            // (two hatches crossing, each with every other line left out: what one batch leaves is cut again by later ones)
            val lines = hatch(r, 0, 0, a, 0) + hatch(r, 20_000, 0, a, 0).filterIndexed { k, _ -> k % 2 != 0 } + hatch(r, 20_000, 0, a + 1, 0).filterIndexed { k, _ -> k % 2 != 0 }
            maybe(ground, lines).toList() shouldBe listOf(false, true)
            val whole = cut(ground, lines).filter { it.bounds()[0] >= 20_000 }.map { it.xy.toList() }
            opened(cut(ground, lines)).shouldNotBeEmpty()
            withClue("case $i") { cut(ground.drop(1), lines, ground).map { it.xy.toList() } shouldBe whole }
            if (cut(ground.drop(1), lines).map { it.xy.toList() } != whole) other++
        }
        other shouldBeGreaterThan 0
    }
})
