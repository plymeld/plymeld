package plymeld.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.geom.Polygon

/**
 * BoundaryWalls.extended: a part of a layer split along a line inside the model is grown across a polygon all on the line
 * only where the loops kept after walling it grown follow that polygon's whole outline: the band beyond it whole in the other
 * part, and the polygon a line wide everywhere. Otherwise it keeps its full count all round (it is not grown), as one that
 * meets the model's surface does: grown, the loop along its outline where the band was cut short, or every loop of a polygon
 * narrower than a line, was left out with the growth, and that stretch of the model's outline had no wall.
 */
class BoundaryWallsTest : StringSpec({
    fun rect(x0: Long, y0: Long, x1: Long, y1: Long) = Polygon(longArrayOf(x0, y0, x1, y0, x1, y1, x0, y1))
    val strip = 900L; val line = 450L; val tol = 10L
    val all = { _: Long, _: Long -> true }
    fun area(ps: List<Polygon>) = ps.sumOf { it.signedAreaMm2() }

    "a polygon a line wide everywhere, the band beyond it whole in the other part, is grown (the control)" {
        val part = listOf(rect(15_000, 15_000, 25_000, 25_000))
        val other = listOf(rect(0, 0, 40_000, 40_000), part[0].reversed())
        area(BoundaryWalls.extended(part, other, all, strip, line, tol)) shouldBeGreaterThan area(part) + 30.0
    }

    "a polygon the other part leaves a hole beside, within the band, is not grown" {
        val part = listOf(rect(15_000, 15_000, 25_000, 25_000))
        // the model's hole 0.3 mm past the polygon's right side, inside the band
        val other = listOf(rect(0, 0, 40_000, 40_000), part[0].reversed(), rect(25_300, 18_000, 27_300, 22_000).reversed())
        BoundaryWalls.extended(part, other, all, strip, line, tol) shouldBe part
    }

    "a polygon narrower than a line is not grown; control: one a line wide is" {
        val bar = listOf(rect(15_000, 20_000, 22_000, 20_400))
        val other = listOf(rect(0, 0, 40_000, 40_000), bar[0].reversed())
        BoundaryWalls.extended(bar, other, all, strip, line, tol) shouldBe bar
        val wide = listOf(rect(15_000, 20_000, 22_000, 20_500))
        val around = listOf(rect(0, 0, 40_000, 40_000), wide[0].reversed())
        area(BoundaryWalls.extended(wide, around, all, strip, line, tol)) shouldBeGreaterThan area(wide) + 10.0
    }

    "a polygon a line wide save a neck narrower than one is not grown" {
        // two 4 mm squares joined by a 0.3 mm neck
        val dumbbell = listOf(Polygon(longArrayOf(10_000, 10_000, 14_000, 10_000, 14_000, 11_850, 16_000, 11_850, 16_000, 10_000, 20_000, 10_000,
            20_000, 14_000, 16_000, 14_000, 16_000, 12_150, 14_000, 12_150, 14_000, 14_000, 10_000, 14_000)))
        val other = listOf(rect(0, 0, 40_000, 40_000), dumbbell[0].reversed())
        BoundaryWalls.lineWide(dumbbell, line, tol) shouldBe false
        BoundaryWalls.extended(dumbbell, other, all, strip, line, tol) shouldBe dumbbell
        BoundaryWalls.lineWide(listOf(rect(10_000, 10_000, 20_000, 14_000)), line, tol) shouldBe true
    }
})
