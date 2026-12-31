package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import plymeld.core.check.GcodeCheck
import plymeld.core.check.ModelCheck
import plymeld.mesh.TriangleSoup

private fun box(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float): TriangleSoup {
    val v = arrayOf(floatArrayOf(x0, y0, z0), floatArrayOf(x1, y0, z0), floatArrayOf(x1, y1, z0), floatArrayOf(x0, y1, z0),
        floatArrayOf(x0, y0, z1), floatArrayOf(x1, y0, z1), floatArrayOf(x1, y1, z1), floatArrayOf(x0, y1, z1))
    val f = intArrayOf(0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7, 0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6, 3, 0, 4, 3, 4, 7)
    val out = FloatArray(12 * 9)
    for (t in 0 until 12) for (k in 0 until 3) for (d in 0 until 3) out[9 * t + 3 * k + d] = v[f[3 * t + k]][d]
    return TriangleSoup(out, 12)
}

/**
 * The read-back checks of plymeld's output (GcodeCheck: against the config; ModelCheck: against the
 * model) on a small hand-written print of a 10 mm box, two layers: the file as written passes, and every
 * deliberately broken copy (a control) fails, so a pass means something.
 */
class OutputCheckTest : StringSpec({
    val model = listOf(box(100f, 100f, 0f, 110f, 110f, 0.4f))
    val start = "M83\nG28\nM109 S210"
    val end = "M104 S0"
    val expect = GcodeCheck.Expect(0.0, 0.0, 256.0, 256.0, 256.0, maxPrintSpeed = 300.0, maxTravelSpeed = 500.0, maxAccel = 10000.0,
        retractLengths = setOf(0.8), startTemplate = start, endTemplate = end)

    /** One layer: the outer wall square half a line in from the box's edge (minus the sides in [skip]), and an infill line. */
    fun layer(z: Double, skip: Set<Int> = emptySet(), infillTo: Double = 109.0): String {
        val a = 100.22; val b = 109.78
        val corners = listOf(a to a, b to a, b to b, a to b, a to a)
        val sb = StringBuilder("; CHANGE_LAYER\n; Z_HEIGHT: $z\n; LAYER_HEIGHT: 0.2\n")
        sb.append("G1 E-0.8 F2400\nG1 Z${z + 0.2} F600\nG1 X$a Y$a F18000\nG1 Z$z\nG1 E0.8 F2400\n; FEATURE: Outer wall\n; LINE_WIDTH: 0.44\nG1 F3000\n")
        for (k in 0 until 4) {
            val (x, y) = corners[k + 1]
            sb.append(if (k in skip) "G1 X$x Y$y\n" else "G1 X$x Y$y E0.3\n")
        }
        sb.append("; FEATURE: Sparse infill\nG1 X101 Y105 F18000\nG1 X$infillTo Y105 E0.25 F6000\n")
        return sb.toString()
    }
    fun file(layer2: String = layer(0.4), tail: String = "G1 E-0.8 F2400\nG1 Z2 F600\nG1 X150 Y150 F6000\nM104 S0\n") =
        "$start\nG1 X5 Y5 Z0.3 F6000\nG1 X50 Y5 E5\n" + layer(0.2) + layer2 + tail

    "the file as written passes both checks" {
        GcodeCheck.check(file(), expect).shouldBeEmpty()
        // (hand-written layers with no solid top: topsLaid off)
        ModelCheck.check(file(), model, 0.0, topsLaid = false).shouldBeEmpty()
    }

    "control: a wall side missing is an uncovered outline" {
        ModelCheck.check(file(layer2 = layer(0.4, skip = setOf(1))), model, 0.0).any { it.contains("no wall") } shouldBe true
    }

    "control: a line printed past the model is outside it" {
        ModelCheck.check(file(layer2 = layer(0.4, infillTo = 112.0)), model, 0.0).any { it.contains("outside the model") } shouldBe true
    }

    "control: a retraction not restored in full" {
        GcodeCheck.check(file().replaceFirst("G1 E0.8 F2400\n; FEATURE: Outer wall", "G1 E0.5 F2400\n; FEATURE: Outer wall"), expect).any { it.contains("restores") } shouldBe true
    }

    // A restore spread over the path's start (hardware.filament.retract.return.distance): 0.5 of the 0.8 mm standing still,
    // the rest with the wall's first side (0.6 mm of filament over 9.56 mm, 0.151 mm² of cross-section). With the spread
    // configured and the tool's limit at 0.64 mm², it passes; control: a limit of 0.1 mm² refuses that side.
    "a restore spread over the path's start passes within the tool's limit; control: past the limit, refused" {
        val f = file().replaceFirst("G1 E0.8 F2400\n; FEATURE: Outer wall\n; LINE_WIDTH: 0.44\nG1 F3000\nG1 X109.78 Y100.22 E0.3\n",
            "G1 E0.5 F2400\n; FEATURE: Outer wall\n; LINE_WIDTH: 0.44\nG1 F3000\nG1 X109.78 Y100.22 E0.6\n")
        fun spread(maxA: Double) = GcodeCheck.Expect(0.0, 0.0, 256.0, 256.0, 256.0, maxPrintSpeed = 300.0, maxTravelSpeed = 500.0, maxAccel = 10000.0,
            retractLengths = setOf(0.8), startTemplate = start, endTemplate = end, returnSpreadMm = 3.0, extrudeSectionMaxMm2 = maxA)
        GcodeCheck.check(f, spread(0.64)).shouldBeEmpty()
        GcodeCheck.check(f, spread(0.1)).any { it.contains("past the tool's 0.100 mm²") } shouldBe true
    }

    "control: a retraction of another length" {
        val f = file().replace("G1 E-0.8 F2400\nG1 Z0.6", "G1 E-0.5 F2400\nG1 Z0.6").replace("G1 E0.8 F2400\n; FEATURE: Outer wall\n; LINE_WIDTH: 0.44\nG1 F3000\nG1 X109.78 Y100.22 E0.3\nG1 X109.78 Y109.78 E0.3\nG1 X100.22 Y109.78 E0.3\nG1 X100.22 Y100.22 E0.3\n; FEATURE: Sparse infill\nG1 X101 Y105 F18000\nG1 X109.0 Y105 E0.25 F6000\nG1 E-0.8",
            "G1 E0.5 F2400\n; FEATURE: Outer wall\n; LINE_WIDTH: 0.44\nG1 F3000\nG1 X109.78 Y100.22 E0.3\nG1 X109.78 Y109.78 E0.3\nG1 X100.22 Y109.78 E0.3\nG1 X100.22 Y100.22 E0.3\n; FEATURE: Sparse infill\nG1 X101 Y105 F18000\nG1 X109.0 Y105 E0.25 F6000\nG1 E-0.8")
        GcodeCheck.check(f, expect).any { it.contains("the config's are") } shouldBe true
    }

    "control: a travel at print height across the outer wall" {
        // on the second layer, the travel to the infill detours out of the box and back in across the wall
        val f = file(layer2 = layer(0.4).replace("G1 X101 Y105 F18000", "G1 X101 Y95 F18000\nG1 X101 Y105 F18000"))
        GcodeCheck.check(f, expect).any { it.contains("across the Outer wall") } shouldBe true
    }

    // An arc (G2 / G3) is read where the nozzle goes, not as its chord (a tube's outer wall, written as arcs, had a
    // travel inside the wall "across the Outer wall" because the chord cut inside the circle). The wall's +X side as an arc
    // bulging 1.2 mm out (to x 110.98 at y 105): a travel from x 106 out to x 110.7 crosses the chord (x 109.78) within the part
    // the rule reads (all but its first and last 0.75 mm) and not the arc; control: one out to x 112.5 crosses the arc itself.
    "an arc read as the nozzle goes: a travel inside its bulge crosses nothing; control: one past it crosses the wall" {
        fun arcFile(to: Double) = file(layer2 = layer(0.4).replaceFirst("G1 X109.78 Y109.78 E0.3\n", "G3 X109.78 Y109.78 I-8.9 J4.78 E0.35\n")
            .replace("G1 X101 Y105 F18000", "G1 X106 Y105 F18000\nG1 X$to Y105 F18000\nG1 X101 Y105 F18000"))
        GcodeCheck.check(arcFile(110.7), expect).none { it.contains("across the Outer wall") } shouldBe true
        GcodeCheck.check(arcFile(112.5), expect).any { it.contains("across the Outer wall") } shouldBe true
    }

    "control: the end moving sideways without lifting" {
        GcodeCheck.check(file(tail = "G1 E-0.8 F2400\nG1 X150 Y150 F6000\nM104 S0\n"), expect).any { it.contains("not above the print") } shouldBe true
    }

    "the last line's last segment written with E0 (its filament rounded to nothing) is part of the line; control: the same move without E is a travel" {
        // a micron on along the infill line's end, its share of filament rounded to E0, before the end lifts as usual
        GcodeCheck.check(file(tail = "G1 X109.001 Y105 E0\nG1 E-0.8 F2400\nG1 Z2 F600\nG1 X150 Y150 F6000\nM104 S0\n"), expect).shouldBeEmpty()
        GcodeCheck.check(file(tail = "G1 X109.001 Y105\nG1 E-0.8 F2400\nG1 Z2 F600\nG1 X150 Y150 F6000\nM104 S0\n"), expect)
            .any { it.contains("not above the print") } shouldBe true
    }

    "control: printing faster than the machine prints" {
        GcodeCheck.check(file().replaceFirst("G1 F3000", "G1 F30000"), expect).any { it.contains("over the machine's 300") } shouldBe true
    }

    // A feed rate of 0 stops the print on the printer (a zero-length line under the steady share's cap can come out G1 F0).
    // Controls: the same file with F0 and with a feed that is not a number is refused; as written (F3000), it passes.
    "a move at F0 is refused, saying why; control: the same file at a feed above 0 passes" {
        GcodeCheck.check(file(), expect).none { it.contains("feed rate") } shouldBe true
        val zero = GcodeCheck.check(file().replaceFirst("G1 F3000", "G1 F0"), expect)
        println(zero.first { it.contains("F0") })
        zero.any { it.startsWith("line ") && it.contains("'G1 F0'") && it.contains("a printer stops the print at a feed rate of 0 or below") } shouldBe true
        GcodeCheck.check(file().replaceFirst("G1 F3000", "G1 F-60"), expect).any { it.contains("a printer stops the print") } shouldBe true
        GcodeCheck.check(file().replaceFirst("G1 F3000", "G1 Ffast"), expect).any { it.contains("'Ffast' is not a number") } shouldBe true
        // the feed on a move that also moves (a travel's) is read the same way
        GcodeCheck.check(file().replaceFirst("G1 X101 Y105 F18000", "G1 X101 Y105 F0"), expect).any { it.contains("'G1 X101 Y105 F0'") } shouldBe true
    }

    // NaN or Infinity where a number belongs: in a command (a printer cannot read it) or in plymeld's comment (a broken estimate,
    // as "NaN s of printing" was beside the F0). The word Infinity in a name, not where a number stands, is not one.
    "NaN or Infinity in a command's parameter or a comment's number is refused; control: none, or Infinity in a name, passes" {
        fun withLine(l: String) = file().replaceFirst("M109 S210\n", "M109 S210\n$l\n")
        GcodeCheck.check(withLine("M104 S210 T1 ; reheat, 12 s of printing before the change"), expect).shouldBeEmpty()
        GcodeCheck.check(withLine("M104 S210 T1 ; reheat, NaN s of printing before the change"), expect)
            .any { it.contains("one of its estimates is broken") } shouldBe true
        GcodeCheck.check(withLine("M104 S210 T1 ; reheat, Infinity s of printing before the change"), expect)
            .any { it.contains("one of its estimates is broken") } shouldBe true
        GcodeCheck.check(withLine("M104 SNaN T1"), expect).any { it.contains("'SNaN' is not a finite number") } shouldBe true
        GcodeCheck.check(withLine("SET_VELOCITY_LIMIT ACCEL=Infinity"), expect).any { it.contains("'ACCEL=Infinity' is not a finite number") } shouldBe true
        GcodeCheck.check(file().replaceFirst("G1 X109.78 Y100.22 E0.3", "G1 X109.78 Y100.22 ENaN"), expect).any { it.contains("'ENaN' is not a finite number") } shouldBe true
        GcodeCheck.check(file().replaceFirst("; Z_HEIGHT: 0.4", "; Z_HEIGHT: NaN"), expect).any { it.contains("one of its estimates is broken") } shouldBe true
        // a name: an object called "Infinity cube" in comments, and in a command's NAME=
        GcodeCheck.check(withLine("; object start Infinity cube\n; PAUSE: the Infinity cube's magnets"), expect).shouldBeEmpty()
        GcodeCheck.check(withLine("EXCLUDE_OBJECT_DEFINE NAME=Infinity-cube_id_0 CENTER=105,105 POLYGON=[[100,100],[110,100],[110,110]]"), expect).shouldBeEmpty()
        // the source block at the end is the config as text, not read
        GcodeCheck.check(file() + "; PLYMELD_SOURCE_BLOCK_START\n; note = \"NaN\"\n; PLYMELD_SOURCE_BLOCK_END\n", expect).shouldBeEmpty()
    }

    "a comment line one character over the machine's cap is refused, by number, length, and setting; control: the same file under a cap of 200 passes" {
        val f = file().replaceFirst("M109 S210\n", "M109 S210\n; " + "n".repeat(159) + "\n")         // a 161-character comment, line 4
        GcodeCheck.commentLines(f.lineSequence(), 160) shouldBe listOf("line 4: a comment line 161 characters long, over the machine's cap of 160 " +
            "(hardware.machine.<key>.gcode.comment.max): a printer's firmware may read lines into a buffer of fixed size, and stop at or misread a longer one")
        GcodeCheck.commentLines(f.lineSequence(), 200).shouldBeEmpty()
        // the same comment continued within the cap passes, and a command as long is not a comment line's to judge
        GcodeCheck.commentLines(plymeld.gcode.CommentLines.wrap(f, 160).lineSequence(), 160).shouldBeEmpty()
        GcodeCheck.commentLines(sequenceOf("G1 X1 Y1 ; " + "c".repeat(200)), 160).shouldBeEmpty()
    }

    "a file whose long comments are continued reads as the single-line one: a start template's long comment matched, a NaN in one caught; control: the continuations as comments of their own miss the template" {
        val note = "; " + (1..40).joinToString(" ") { "step$it" }
        val longStart = "M83\nG28\n$note\nM109 S210"
        val longExpect = GcodeCheck.Expect(0.0, 0.0, 256.0, 256.0, 256.0, maxPrintSpeed = 300.0, maxTravelSpeed = 500.0, maxAccel = 10000.0,
            retractLengths = setOf(0.8), startTemplate = longStart, endTemplate = end)
        val single = file().replaceFirst(start, longStart)
        val wrapped = plymeld.gcode.CommentLines.wrap(single, 160)
        (wrapped != single) shouldBe true
        GcodeCheck.check(single, longExpect).shouldBeEmpty()
        GcodeCheck.check(wrapped, longExpect).shouldBeEmpty()
        GcodeCheck.check(wrapped.replace("\n;+", "\n; +"), longExpect).any { it.contains("start template line") } shouldBe true
        // a broken estimate in a long comment, its NaN on a continuation: caught as on one line
        val nan = plymeld.gcode.CommentLines.wrap(file().replaceFirst("M109 S210\n", "M109 S210\n; " + "word ".repeat(40) + "reheat, NaN s of printing before the change\n"), 160)
        nan.lines().any { it.startsWith(";+") && "NaN" in it } shouldBe true
        GcodeCheck.check(nan, expect).any { it.contains("one of its estimates is broken") } shouldBe true
    }

    "control: the start template's lines missing" {
        GcodeCheck.check(file().replaceFirst("G28\n", ""), expect).any { it.contains("start template line 'G28'") } shouldBe true
    }

    // Klipper's exclude-object definition carries its outline as a list of numbers in brackets: not a placeholder (
    // every slice with exclude-object on refused its own output). Control: a square-bracket placeholder is still caught.
    "an exclude-object outline in brackets is no placeholder; control: [first_layer_temperature] is one" {
        val define = "EXCLUDE_OBJECT_DEFINE NAME=box_id_0_copy_0 CENTER=105,105 POLYGON=[[100,100],[110,100],[110,110],[100,110]]"
        GcodeCheck.check(file().replaceFirst("M109 S210\n", "M109 S210\n$define\n"), expect).none { it.contains("placeholder") } shouldBe true
        GcodeCheck.check(file().replaceFirst("M109 S210\n", "M109 S210\nM104 S[first_layer_temperature]\n"), expect).any { it.contains("placeholder") } shouldBe true
    }

    // E values are amounts: without M83 first the printer reads them as positions (a start template of "G28" alone).
    "control: extruding without relative extrusion set (no M83) is refused; the file as written is not" {
        GcodeCheck.check(file(), expect).none { it.contains("relative extrusion not set") } shouldBe true
        GcodeCheck.check(file().replaceFirst("M83\n", ""), expect).any { it.contains("relative extrusion not set") } shouldBe true
        GcodeCheck.check(file().replaceFirst("M109 S210\n", "M109 S210\nM82\n"), expect).any { it.contains("relative extrusion not set") } shouldBe true
    }

    "control: a placeholder left unrendered" {
        GcodeCheck.check(file().replaceFirst("M109 S210", "M109 S{nozzle_temperature}"), expect).any { it.contains("placeholder") } shouldBe true
    }

    // Scarf seams (plan.technique.scarf_seam.where): the second layer's outer wall starts [startZ] high (a quarter of the layer
    // above its bottom, 0.25, with plan.technique.scarf_seam.start 0.25), rises to the layer along the first side, goes round at the
    // layer, then re-prints the first side at the layer, thinning.
    fun scarfLayer(z: Double, startZ: Double, h: Double = 0.2): String {
        val a = 100.22; val b = 109.78
        return "; CHANGE_LAYER\n; Z_HEIGHT: $z\n; LAYER_HEIGHT: $h\nG1 E-0.8 F2400\nG1 Z${z + 0.2} F600\nG1 X$a Y$a F18000\nG1 Z$startZ\nG1 E0.8 F2400\n" +
            "; FEATURE: Outer wall\n; LINE_WIDTH: 0.44\nG1 F3000\n" +
            "G1 X105 Y$a Z${(startZ + z) / 2} E0.08\nG1 X$b Y$a Z$z E0.15\n" +
            "G1 X$b Y$b E0.3\nG1 X$a Y$b E0.3\nG1 X$a Y$a E0.3\n" +
            "G1 X105 Y$a E0.15\nG1 X$b Y$a E0.07\n" +
            "; FEATURE: Sparse infill\nG1 X101 Y105 F18000\nG1 X109 Y105 E0.25 F6000\n"
    }
    val scarfExpect = GcodeCheck.Expect(0.0, 0.0, 256.0, 256.0, 256.0, maxPrintSpeed = 300.0, maxTravelSpeed = 500.0, maxAccel = 10000.0,
        retractLengths = setOf(0.8), startTemplate = start, endTemplate = end, scarfStart = 0.25)

    "a scarf ramp from a quarter of the layer up passes when the config scarfs outer walls (scarf.start 0.25)" {
        GcodeCheck.check(file(layer2 = scarfLayer(0.4, 0.25)), scarfExpect).shouldBeEmpty()
    }
    // with Z anti-aliasing on too: a ramp's piece whose plastic rounds to nothing (E0) is the ramp's, not a line lowered
    // onto the model's top (the box has no top within these layers, so the anti-aliasing rule would refuse it)
    val zaaRule = plymeld.core.check.ZaaRule(model, 0.0, 0.04, 0.0125, 0.0)
    val scarfZaaExpect = GcodeCheck.Expect(0.0, 0.0, 256.0, 256.0, 256.0, maxPrintSpeed = 300.0, maxTravelSpeed = 500.0, maxAccel = 10000.0,
        retractLengths = setOf(0.8), startTemplate = start, endTemplate = end, scarfStart = 0.25, zaa = zaaRule)
    "with Z anti-aliasing on, a scarf ramp's E0 piece within the ramp passes; control: an E0 piece under the ramp's lowest is refused" {
        val ramp = scarfLayer(0.4, 0.25).replace("G1 X105 Y100.22 Z0.325 E0.08\n", "G1 X105 Y100.22 Z0.325 E0.08\nG1 X105.001 Y100.22 E0\n")
        GcodeCheck.check(file(layer2 = ramp), scarfZaaExpect).shouldBeEmpty()
        val under = scarfLayer(0.4, 0.25).replace("G1 X105 Y100.22 Z0.325 E0.08\n", "G1 X105 Y100.22 Z0.325 E0.08\nG1 Z0.22\nG1 X105.001 Y100.22 E0\nG1 Z0.325\n")
        GcodeCheck.check(file(layer2 = under), scarfZaaExpect).any { it.contains("off the model's top") } shouldBe true
    }
    "control: the same ramp without a scarf in the config is printing below the layer" {
        GcodeCheck.check(file(layer2 = scarfLayer(0.4, 0.25)), expect).any { it.contains("printing at Z0.325 on the layer at 0.400") } shouldBe true
    }
    "control: a ramp starting under the scarf's depth (Z 0.21, under 0.2 + 0.25 x 0.2 = 0.25) is refused" {
        val p = GcodeCheck.check(file(layer2 = scarfLayer(0.4, 0.21)), scarfExpect)
        // its first line ends at Z 0.305, inside the band: the start at 0.21 is what is wrong
        p.any { it.contains("an outer wall line starting at Z0.210, under a scarf ramp's lowest 0.250") } shouldBe true
    }
    // A layer whose ramp's lowest falls between the file's 0.001 mm steps: 0.245 mm thick at 0.445, its lowest
    // 0.445 - 0.75 x 0.245 = 0.26125, which a writer printing three decimals rounds to 0.261 (the adaptive Benchy)
    "a ramp starting at its lowest rounded to the file's 0.001 mm steps passes" {
        GcodeCheck.check(file(layer2 = scarfLayer(0.445, 0.261, h = 0.245)), scarfExpect).shouldBeEmpty()
    }
    "control: one step lower (Z 0.260, 0.00125 under 0.26125) is refused" {
        GcodeCheck.check(file(layer2 = scarfLayer(0.445, 0.260, h = 0.245)), scarfExpect)
            .any { it.contains("an outer wall line starting at Z0.260, under a scarf ramp's lowest 0.261") } shouldBe true
    }
})
