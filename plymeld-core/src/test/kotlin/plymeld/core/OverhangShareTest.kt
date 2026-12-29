package plymeld.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.geom.Booleans
import plymeld.geom.Polygon
import plymeld.geom.Polygons
import java.util.Random

/**
 * The share of a bead over air ([Overhangs.fraction]) reads the edges near the point's height and looks its place up in
 * bands; it must be, to the last bit, what every edge and every island read in turn give. Random layers with holes, asked
 * at their vertices, beside their edges and anywhere. Controls: a reading of the edges within half the reach, and one that
 * takes every point for outside, are told apart.
 */
class OverhangShareTest : StringSpec({
    fun plain(px: Long, py: Long, below: List<Polygon>, widthUm: Long, reach: Double = widthUm / 2.0, outsideOnly: Boolean = false): Double {
        val x = px.toDouble(); val y = py.toDouble()
        val inside = !outsideOnly && Polygons.group(below).any { (o, hs) -> Polygons.contains(o, px, py) && hs.none { Polygons.contains(it, px, py) } }
        var best = Double.POSITIVE_INFINITY
        for (p in below) for (i in 0 until p.size) {
            val a = p.point(i); val b = p.point((i + 1) % p.size)
            val ax = a.x.toDouble(); val ay = a.y.toDouble(); val bx = b.x.toDouble(); val by = b.y.toDouble()
            if (x < minOf(ax, bx) - reach || x > maxOf(ax, bx) + reach || y < minOf(ay, by) - reach || y > maxOf(ay, by) + reach) continue
            val vx = bx - ax; val vy = by - ay
            val t = (((x - ax) * vx + (y - ay) * vy) / (vx * vx + vy * vy)).coerceIn(0.0, 1.0)
            best = minOf(best, Math.hypot(x - ax - t * vx, y - ay - t * vy))
        }
        return (((if (inside) -best else best) + widthUm / 2.0) / widthUm).coerceIn(0.0, 1.0)
    }
    fun differing(want: (Long, Long, List<Polygon>, Long) -> Double): Int {
        val r = Random(9)
        var n = 0
        repeat(24) { i ->
            val span = if (i % 2 == 0) 900 else 9_000
            val below = Booleans.normalize(List(1 + r.nextInt(6)) { Polygon(LongArray(2 * (3 + r.nextInt(12))) { (r.nextInt(2 * span) - span).toLong() }) })
            val prepared = Overhangs.Below(below)
            val points = below.flatMap { p -> (0 until p.size).flatMap { k -> listOf(p.x(k) to p.y(k), p.x(k) + 150 to p.y(k) - 90, p.x(k) - 220 to p.y(k)) } } +
                List(100) { (r.nextInt(3 * span) - 3L * span / 2) to (r.nextInt(3 * span) - 3L * span / 2) }
            for ((x, y) in points) if (Overhangs.fraction(x, y, prepared, 440).toRawBits() != want(x, y, below, 440).toRawBits()) n++
        }
        return n
    }
    "the share is that of every edge and island read in turn, to the last bit" {
        differing { x, y, below, w -> plain(x, y, below, w) } shouldBe 0
        Overhangs.fraction(0, 0, Overhangs.Below(emptyList()), 440) shouldBe 1.0
    }
    "control: edges read within half the reach, or every point taken for outside, are told apart" {
        differing { x, y, below, w -> plain(x, y, below, w, reach = w / 4.0) } shouldBeGreaterThan 50
        differing { x, y, below, w -> plain(x, y, below, w, outsideOnly = true) } shouldBeGreaterThan 50
    }
})
