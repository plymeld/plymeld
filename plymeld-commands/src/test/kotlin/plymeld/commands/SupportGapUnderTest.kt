package plymeld.commands

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files

/**
 * The gap under support standing on the model (plan.support.gap.bottom), read from the written g-code: from the top of the
 * model's highest line over the base to the underside of the lowest support line there.
 *
 * The model: a 20 x 20 mm base, a 6 x 6 mm post on it, and a 20 x 20 mm head over them, supported all round the post.
 * Unset, the gap is one layer but at least plan.support.gap.bottom.min (0.2 mm, as gap.top.min); set, it is that.
 */
class SupportGapUnderTest : StringSpec({
    val b = SupportRegionBench("support-gap-under")
    b.put("m.toml", b.machine)
    b.put("head.stl", b.tower(0.0 to 10.0, 2.4 to 10.0, 2.4 to 3.0, 8.0 to 3.0, 8.0 to 10.0, 9.2 to 10.0))
    // the same on a base whose top slopes up to the post on every side, 0.4 mm in 7 mm
    b.put("sloped.stl", b.tower(0.0 to 10.0, 2.0 to 10.0, 2.4 to 3.0, 8.0 to 3.0, 8.0 to 10.0, 9.2 to 10.0))
    fun rule(model: String) = b.region("under", "-10 -10 5 mm", "10 10 8.6 mm", "always", model)
    b.put("head.toml", rule("head.stl"))
    b.put("sloped.toml", rule("sloped.stl"))

    /** Every extruded line of a slice: its feature, its middle's x and y from the bed's middle, its top z, and its plastic per mm. */
    class Line(val feature: String, val x: Double, val y: Double, val z: Double, val perMm: Double)
    fun lines(gcode: String): List<Line> {
        var x = Double.NaN; var y = Double.NaN; var z = 0.0; var feature = ""; val out = ArrayList<Line>()
        for (l in Files.readString(b.d.resolve(gcode)).lines()) {
            if (l.startsWith("; FEATURE: ")) { feature = l.removePrefix("; FEATURE: "); continue }
            if (!l.startsWith("G1 ")) continue
            val w = l.substringBefore(';').trim().split(' ').drop(1).filter { it.length > 1 }.associate { it[0] to it.substring(1).toDouble() }
            val nx = w['X'] ?: x; val ny = w['Y'] ?: y; z = w['Z'] ?: z
            val e = w['E'] ?: 0.0; val mm = Math.hypot(nx - x, ny - y)
            if (e > 0 && mm > 0.05) out += Line(feature, (x + nx) / 2 - 125, (y + ny) / 2 - 125, z, e / mm)
            x = nx; y = ny
        }
        return out
    }
    fun support(l: Line) = l.feature.startsWith("Support")

    /** The slice of the straight model at [layer] mm layers with [plan]'s values: the gap under its support, mm, and what the slice said. */
    fun gap(layer: Double, vararg plan: String): Pair<Double, String> {
        b.put("case.toml", "[plan]\ntechnique.flat.layer.height = \"$layer mm\"\n" + plan.joinToString("") { "support.$it\n" })
        val said = b.slice("case.gcode", "head.stl", "m.toml", "head.toml", "case.toml")
        // over the base, clear of the post and the base's edge
        val over = lines("case.gcode").filter { maxOf(Math.abs(it.x), Math.abs(it.y)) in 4.0..9.0 && it.z < 7 }
        val top = over.filter { !support(it) }.maxOf { it.z }
        val feet = over.filter { support(it) }
        val foot = feet.minOf { it.z }
        // the lowest layer of support is laid like the one over it, not squeezed or stretched
        fun perMm(z: Double) = feet.filter { Math.abs(it.z - z) < 1e-6 }.map { it.perMm }.sorted().let { it[it.size / 2] }
        perMm(foot) shouldBe (perMm(feet.filter { it.z > foot + 1e-6 }.minOf { it.z }) plusOrMinus 1e-3)
        println("layers %.2f, %s: the base's top at %.3f, support from %.3f: a gap of %.3f mm".format(layer, plan.toList(), top, foot - layer, foot - layer - top))
        return (foot - layer - top) to said
    }
    /** At least the least gap and no more than a layer beyond it. */
    fun holds(gap: Double, least: Double, layer: Double) = gap >= least - 1e-6 && gap < least + layer - 1e-6

    "unset, one layer but at least 0.2 mm: three layers at 0.08 mm, one at 0.2 mm, and nothing said to rest on nothing; control: one layer at 0.08 mm fails" {
        for ((layer, want) in listOf(0.08 to 0.24, 0.2 to 0.2)) {
            val (g, said) = gap(layer)
            holds(g, 0.2, layer) shouldBe true
            g shouldBe (want plusOrMinus 1e-6)
            said shouldNotContain "rest on nothing"
        }
        val (one, _) = gap(0.08, "gap.bottom.min = \"0 mm\"")
        one shouldBe (0.08 plusOrMinus 1e-6)
        holds(one, 0.2, 0.08) shouldBe false
    }

    "a value set is what is laid, under the least too, and 0 lays support onto the model" {
        for (want in listOf(0.08, 0.4, 0.0)) {
            val (g, said) = gap(0.08, "gap.bottom.value = \"$want mm\"")
            g shouldBe (want plusOrMinus 1e-6)
            said shouldNotContain "rest on nothing"
        }
    }

    "the least is the top's unless set: raised with gap.top.min, and by its own setting alone" {
        gap(0.08, "gap.top.min = \"0.3 mm\"").first shouldBe (0.32 plusOrMinus 1e-6)
        gap(0.08, "gap.top.min = \"0.3 mm\"", "gap.bottom.min = \"0.16 mm\"").first shouldBe (0.16 plusOrMinus 1e-6)
    }

    "on a sloping base support stands across the gap all along the slope: nothing said to rest on nothing" {
        b.slice("sloped.gcode", "sloped.stl", "m.toml", "sloped.toml") shouldNotContain "rest on nothing"
        lines("sloped.gcode").any { support(it) && it.z < 4 } shouldBe true
    }
})
