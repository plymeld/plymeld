package plymeld.commands

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import plymeld.commands.TechniqueSamples.box
import plymeld.commands.TechniqueSamples.prism
import plymeld.commands.TechniqueSamples.stl
import plymeld.commands.TechniqueSamples.tri
import java.nio.file.Files
import java.nio.file.Path

/**
 * The search's estimate of support's plastic (SupportPlastic, `support ~N mm³` on the decided technique's line) against the
 * plastic the slice lays: every support and support interface move's filament in the g-code `plymeld slice` writes for the
 * same job, x the filament's cross-section (1.75 mm, flow 100 %: set here, so the reference reads no value of the code
 * under test). Support is locked on and the undersides laid as laid (wave overhangs, the bundled underside technique, would
 * lay the shelf and the T's bar, within their reach, without support); four synthetic models, the first three's support standing on the bed:
 *
 * - a T: a 10 x 10 x 10 mm post under a 30 x 10 x 4 mm bar (two level undersides 10 mm up);
 * - a ramp: a block 20 x 10 x 9 mm whose underside rises from the bed 3 mm in to 4.6 mm at the far end (15 degrees from
 *   level, flatter than any layer height holds);
 * - a shelf: a 10 x 10 mm shelf 4 mm thick off the top of a 6 x 10 x 20 mm wall (a level underside 16 mm up);
 * - the T on a 34 x 14 x 10 mm block (its undersides 20 mm up, 10 mm over the block): its support stands on the model.
 *
 * The bound: the estimate within [TOLERANCE] of what is laid. Claude's choice, for these reasons: the estimate leaves out
 * the gap kept beside the model (0.4 mm of a 10 mm wide region here, 4 %), the lines' links along the body's edge, and
 * the first layer's wider lines, each a few percent on these models; the estimate read 0.98 to 1.08 of the slice when
 * the bound was set. The air column under the faces, the estimate before (worked here from the models' shapes), is 2.5 to
 * 4 times the plastic, so the bound refuses it: the control. Of the T on the block a second one: the estimate of the same T
 * on a post from the bed, as high up, is the estimate its columns counted down to the bed would be, and outside the bound.
 * Arcs are off, so every line is a G1 move.
 */
class SupportPlasticTest : StringSpec({
    val root = Path.of("..").toAbsolutePath().normalize()
    val cfs = Files.newDirectoryStream(root.resolve("test-models/config"), "0*.toml").use { it.map { p -> p.toString() }.sorted() }
    val d = Files.createTempDirectory("plymeld-support-plastic")
    val fixed = listOf("plan.support.enabled=true", "plan.faces.under.technique=as_laid", "plan.pose=as-given", "plan.placement=center",
        "hardware.filament.pla-white.diameter=1.75 mm", "hardware.filament.pla-white.flow=100%", "hardware.machine.example-corexy.firmware.arcs=false")
    val filamentMm2 = Math.PI * 1.75 * 1.75 / 4

    /** A prism of the x z outline [xz] (convex, counter-clockwise), from y [y0] to [y1]: [prism] with y and z swapped, turned outward again. */
    fun sideways(xz: List<Pair<Double, Double>>, y0: Double, y1: Double): List<DoubleArray> =
        prism(xz, y0, y1).map { t -> tri(doubleArrayOf(t[0], t[2], t[1]), doubleArrayOf(t[6], t[8], t[7]), doubleArrayOf(t[3], t[5], t[4])) }

    /** A model, and the air column under its faces needing support (mm³), worked from its shape. */
    class Model(val name: String, val tris: List<DoubleArray>, val airColumnMm3: Double)
    val models = listOf(
        // two 10 x 10 mm undersides 10 mm up
        Model("tee", box(-5.0, -5.0, 0.0, 5.0, 5.0, 10.0) + box(-15.0, -5.0, 10.0, 15.0, 5.0, 14.0), 2 * 100.0 * 10),
        // the underside 17 x 10 mm, rising 0 to 4.6 mm: its mean height 2.3 mm (the column under its area seen from above)
        Model("ramp", sideways(listOf(0.0 to 0.0, 3.0 to 0.0, 20.0 to 4.6, 20.0 to 9.0, 0.0 to 9.0), 0.0, 10.0), 17.0 * 10 * 2.3),
        // a 10 x 10 mm underside 16 mm up
        Model("shelf", box(0.0, 0.0, 0.0, 6.0, 10.0, 20.0) + box(6.0, 0.0, 16.0, 16.0, 10.0, 20.0), 100.0 * 16),
        // the T's undersides 10 mm over the block's top
        Model("on a block", box(-17.0, -7.0, 0.0, 17.0, 7.0, 10.0) + box(-5.0, -5.0, 10.0, 5.0, 5.0, 20.0) + box(-15.0, -5.0, 20.0, 15.0, 5.0, 24.0), 2 * 100.0 * 10))

    /** The slice's estimate (mm³) and the support and interface plastic its g-code lays (mm³). */
    fun slice(m: Model): Pair<Double, Double> {
        val stl = d.resolve("${m.name}.stl").also { Files.writeString(it, stl(m.tris)) }
        val g = d.resolve("${m.name}.gcode")
        val out = StringBuilder()
        val code = Commands.invoke(listOf("slice") + cfs.flatMap { listOf("-cf", it) } + fixed.flatMap { listOf("-cv", it) } +
            listOf("-m", stl.toString(), "-o", g.toString()), { out.append(it).append('\n') })
        if (code != 0) println(out)
        code shouldBe 0
        val decided = out.lines().first { it.startsWith("decided technique") }
        val estimate = Regex("support ~(\\d+) mm³").find(decided)!!.groupValues[1].toDouble()
        // relative extrusion (M83): each printing move's E, under the feature its ;TYPE: line names; only moves in X or Y
        // (an un-retraction carries the previous feature's label and moves nowhere)
        var feature = ""; var e = 0.0
        for (l in Files.readAllLines(g)) {
            if (l.startsWith(";TYPE:")) feature = l.substringAfter(':').trim()
            if (l.startsWith("G1 ") && (" X" in l || " Y" in l) && " E" in l && (feature == "Support" || feature == "Support interface"))
                e += l.substringAfter(" E").substringBefore(' ').substringBefore(';').toDouble().coerceAtLeast(0.0)
            check(!l.startsWith("G2 ") && !l.startsWith("G3 ")) { "an arc in the g-code: arcs are not read here" }
        }
        return estimate to e * filamentMm2
    }

    for (m in models) "${m.name}: the estimate within ${(TOLERANCE * 100).toInt()} % of the plastic laid; control: the air column is not" {
        val (estimate, laid) = slice(m)
        println("${m.name}: estimate $estimate mm³, laid $laid mm³, air column ${m.airColumnMm3} mm³")
        laid shouldBeGreaterThan 0.0
        Math.abs(estimate / laid - 1) shouldBeLessThan TOLERANCE
        Math.abs(m.airColumnMm3 / laid - 1) shouldBeGreaterThan TOLERANCE
    }

    "a column on the model is counted from the model's surface; control: the same underside as high over the bed" {
        val (_, laid) = slice(models.last())
        val (toBed, _) = slice(Model("as high", box(-5.0, -5.0, 0.0, 5.0, 5.0, 20.0) + box(-15.0, -5.0, 20.0, 15.0, 5.0, 24.0), 2 * 100.0 * 20))
        println("on a block: laid $laid mm³, the estimate to the bed $toBed mm³")
        Math.abs(toBed / laid - 1) shouldBeGreaterThan TOLERANCE
    }
}) {
    companion object {
        /** How far (a share either way) the estimate may be from the plastic laid: Claude's choice, the reasons in the class's KDoc. */
        const val TOLERANCE = 0.15
    }
}
