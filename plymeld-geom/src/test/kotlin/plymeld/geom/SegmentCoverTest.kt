package plymeld.geom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe

/**
 * SegmentCover: the share of a segment inside an area, against an independent reference (the segment sampled at 20 000
 * points, each tested by its own even-odd ray cast). A 20 mm square with a 6 mm square hole in its middle.
 */
class SegmentCoverTest : StringSpec({
    val outer = Polygon(longArrayOf(0, 0, 20_000, 0, 20_000, 20_000, 0, 20_000))
    val hole = Polygon(longArrayOf(7_000, 7_000, 7_000, 13_000, 13_000, 13_000, 13_000, 7_000))
    val cover = SegmentCover(listOf(outer, hole))
    fun evenOdd(p: Polygon, x: Double, y: Double): Boolean {
        var c = false
        for (i in 0 until p.size) {
            val j = (i + 1) % p.size
            val xi = p.x(i).toDouble(); val yi = p.y(i).toDouble(); val xj = p.x(j).toDouble(); val yj = p.y(j).toDouble()
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) c = !c
        }
        return c
    }
    fun reference(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val n = 20_000
        return (0 until n).count { k -> val t = (k + 0.5) / n; val x = ax + t * (bx - ax); val y = ay + t * (by - ay); evenOdd(outer, x, y) && !evenOdd(hole, x, y) } / n.toDouble()
    }

    "the share inside matches the sampled reference: in from outside, across the hole, wholly inside, wholly outside" {
        for (s in listOf(doubleArrayOf(-5_000.0, 3_000.0, 10_000.0, 3_100.0), doubleArrayOf(-3_000.0, 10_000.0, 25_000.0, 10_500.0),
            doubleArrayOf(2_000.0, 2_000.0, 18_000.0, 4_000.0), doubleArrayOf(-8_000.0, -1_000.0, -1_000.0, 30_000.0), doubleArrayOf(3_000.0, 17_000.0, 17_000.0, 3_000.0)))
            cover.share(s[0], s[1], s[2], s[3]) shouldBe (reference(s[0], s[1], s[2], s[3]) plusOrMinus 1e-3)
        // control: the reference is not trivially equal everywhere (the hole takes its part of a crossing)
        reference(-3_000.0, 10_000.0, 25_000.0, 10_500.0) shouldBe ((20.0 - 6.0) / 28.0 plusOrMinus 2e-3)
    }

    "a segment touching the area's corner at a point, or leaving from its edge, has nothing inside" {
        cover.share(-5_000.0, 5_000.0, 5_000.0, -5_000.0) shouldBe 0.0
        cover.share(20_000.0, 5_000.0, 30_000.0, 5_000.0) shouldBe 0.0
        // control: the same segment moved 1 µm inside counts
        (cover.share(-5_000.0, 5_002.0, 5_002.0, -5_000.0) > 0.0) shouldBe true
    }

    "an empty area covers nothing" {
        SegmentCover(emptyList()).share(0.0, 0.0, 10_000.0, 10_000.0) shouldBe 0.0
    }
})
