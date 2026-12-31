package plymeld.core

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.geom.Polygon

/**
 * What counts as a bridge between two held places of support, by each of the two rules that say so: the generator's
 * (Supports) and that of the reference it is tested by (SupportStanding). They share no code, so each is held here to the same
 * pieces, 0.4 mm wide, with the answer known from the piece alone: a bridge is held at both of its ends and no longer than the
 * span, 2 mm. On whole models a mistake in either hardly shows, the reach of what stands covering most of what a bridge would.
 */
class SupportBridgeRuleTest : StringSpec({
    fun u(v: Double) = Math.round(v * 1000)
    fun box(x0: Double, y0: Double, x1: Double, y1: Double) = Polygon(longArrayOf(u(x0), u(y0), u(x1), u(y0), u(x1), u(y1), u(x0), u(y1)))
    /** A place that holds, 1 mm wide, from [x0]. */
    fun post(x0: Double, y0: Double = 0.0) = box(x0, y0, x0 + 1, y0 + 1)
    class Case(val name: String, val piece: Polygon, val held: List<Polygon>, val bridge: Boolean)
    val cases = listOf(
        Case("1.9 mm long, held at both ends", box(1.0, 0.3, 2.9, 0.7), listOf(post(0.0), post(2.9)), true),
        Case("2.1 mm long, held at both ends", box(1.0, 0.3, 3.1, 0.7), listOf(post(0.0), post(3.1)), false),
        Case("5 mm long, held at both ends", box(1.0, 0.3, 6.0, 0.7), listOf(post(0.0), post(6.0)), false),
        Case("1.9 mm long, held at one end", box(1.0, 0.3, 2.9, 0.7), listOf(post(0.0)), false),
        Case("1.9 mm long, a second place 0.1 mm past its end", box(1.0, 0.3, 2.9, 0.7), listOf(post(0.0), post(3.0)), false),
        Case("1.9 mm long, held twice at the same end", box(1.0, 0.3, 2.9, 0.7), listOf(box(0.0, 0.0, 1.0, 0.4), box(0.0, 0.6, 1.0, 1.0)), false),
        Case("5 mm long, held at one end and 1.5 mm along it", box(1.0, 0.3, 6.0, 0.7), listOf(post(0.0), box(2.5, 0.7, 3.5, 1.7)), false),
        Case("held nowhere", box(1.0, 0.3, 2.9, 0.7), listOf(post(8.0)), false),
    )

    for ((whose, rule) in listOf<Pair<String, (List<Polygon>, List<Polygon>, Long) -> List<Polygon>>>(
        "the generator's" to Supports::bridged, "the reference's" to SupportStanding::bridged)) {
        "$whose rule takes a piece for a bridge where it is held at both ends and no longer than the span, and not otherwise" {
            for (c in cases) withClue(c.name) { rule(listOf(c.piece), c.held, 2000L).isNotEmpty() shouldBe c.bridge }
            // the span is what sets it: the 2.1 mm piece is one at 2.2
            rule(listOf(cases[1].piece), cases[1].held, 2200L).isNotEmpty() shouldBe true
            // and of two pieces, only the one that is
            rule(listOf(cases[0].piece, box(20.0, 0.3, 21.9, 0.7)), cases[0].held, 2000L).map { it.bounds().toList() } shouldBe listOf(cases[0].piece.bounds().toList())
        }
    }
})
