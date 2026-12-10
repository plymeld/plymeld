package plymeld.core.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * The rising grid's rectangle maxima (RectMax), as the head's rule asks them: against every cell of the rectangle read one
 * by one, over random raises and rectangles (clipped at the grid's edges, empty past them) on grids of odd and even sides.
 * Control: the same brute force over a rectangle one cell narrower differs from it somewhere, so the comparison sees an
 * edge cell left out.
 */
class RectMaxTest : StringSpec({
    "every rectangle's maximum is the highest of its cells; control: a rectangle one cell narrower is seen to differ" {
        val rnd = java.util.Random(7)
        for ((nx, ny) in listOf(1 to 1, 7 to 5, 16 to 16, 33 to 20)) {
            val m = RectMax(nx, ny)
            val g = Array(nx) { DoubleArray(ny) { Double.NEGATIVE_INFINITY } }
            fun brute(i0: Int, i1: Int, j0: Int, j1: Int): Double {
                var out = Double.NEGATIVE_INFINITY
                for (i in maxOf(0, i0)..minOf(nx - 1, i1)) for (j in maxOf(0, j0)..minOf(ny - 1, j1)) out = maxOf(out, g[i][j])
                return out
            }
            var narrowerDiffers = false
            repeat(400) {
                val i = rnd.nextInt(nx); val j = rnd.nextInt(ny); val v = rnd.nextDouble() * 10
                m.raise(i, j, v); g[i][j] = maxOf(g[i][j], v)
                repeat(5) {
                    val i0 = rnd.nextInt(nx + 4) - 2; val i1 = i0 + rnd.nextInt(nx + 2)
                    val j0 = rnd.nextInt(ny + 4) - 2; val j1 = j0 + rnd.nextInt(ny + 2)
                    m.max(i0, i1, j0, j1) shouldBe brute(i0, i1, j0, j1)
                    if (brute(i0, i1 - 1, j0, j1) != m.max(i0, i1, j0, j1)) narrowerDiffers = true
                }
            }
            // a rectangle past the grid holds nothing
            m.max(nx, nx + 3, 0, ny - 1) shouldBe Double.NEGATIVE_INFINITY
            if (nx * ny > 1) narrowerDiffers shouldBe true
        }
    }
})
