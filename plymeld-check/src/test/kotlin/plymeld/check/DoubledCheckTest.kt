package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import plymeld.core.check.DoubledCheck
import plymeld.core.check.ModelCheck
import java.util.Locale

/**
 * The pre-print check's rule for plastic laid twice (ModelCheck, DoubledCheck) on a hand-written print of a 10 mm box, two
 * layers 0.2 mm thick, three wall loops 0.44 mm wide 0.40 mm apart (bead contact: 0.44 - 0.2 (1 - pi/4)), and sparse infill
 * lines inside them whose ends reach 0.16 mm into the innermost loop (bead contact and a quarter of their width,
 * plan.layer.infill.wall_overlap = 25 %), read with a slicing tolerance of 0.01 mm. The rule finds and measures (the
 * check's laid-twice measure, DoubledCheck.Summary); while DoubledCheck.REFUSES is off it refuses nothing:
 *  - as written it finds nothing (neighboring loops touch, the infill's ends reach into the walls as planned);
 *  - control: the middle loop laid again on the second layer, as a run of its own: found, an inner wall over an inner wall;
 *  - control: an inner wall line laid along an infill line on the second layer: found where it is, an inner wall over
 *    sparse infill;
 *  - control: the infill's ends laid 0.40 mm further in, through the innermost loop: found, sparse infill over an inner
 *    wall; 0.18 mm further in is not found with the planned reach given and is without it (the allowance's control);
 *  - one run over itself: a ring written with two turns is found, and a loop whose first 2 mm are laid again at its end
 *    without stopping; not found: a ring of one turn, its end on its start; rings joined into one path, a step from each to
 *    the next; a spiral, its turns a line apart; a line run out and back; and a scarf seam, the loop's first 2 mm laid as a
 *    ramp under the layer's top, its plastic rising, and again at the loop's end, its plastic falling;
 *  - a line written in moves of 0.02 mm, as a curve is, is as wide as the file says: laid over another it is found as in long
 *    moves; and where only its short moves are that wide and its long ones half as wide, it is found along the short ones alone;
 *    control: that wide throughout, all along;
 *  - the switch: with REFUSES off, a file with a spot laid twice passes the check, the spot in its measure; the measure's
 *    words name the spots, their area, the layers, and the widest;
 *  - a layer laid twice over more than the rule keeps (two solid fills over the whole box, over 62.5 mm2): its reading is
 *    marked cut short, and the words say so.
 * And the catalog's inlay on a leaning face, its plate's first layer as an earlier version wrote it (a fixture: the walls'
 * center lines, up to 0.9 mm wide, laid across the infill, DECISIONS 45): found at that layer; as written now, not there.
 */
class DoubledCheckTest : StringSpec({
    val model = listOf(testBox(100f, 100f, 0f, 110f, 110f, 0.4f))
    val start = "M83\nG28\nM109 S210"
    fun f(v: Double) = String.format(Locale.ROOT, "%.3f", v)

    /** A run through [pts] (x, y pairs) after a travel, laid with E per mm for a 0.44 mm line on 0.2 mm. */
    fun path(feature: String, pts: List<DoubleArray>): String {
        val sb = StringBuilder("G1 E-0.8 F2400\nG1 X${f(pts[0][0])} Y${f(pts[0][1])} F18000\nG1 E0.8 F2400\n; FEATURE: $feature\n; LINE_WIDTH: 0.44\nG1 F3000\n")
        for (k in 1 until pts.size) sb.append("G1 X${f(pts[k][0])} Y${f(pts[k][1])} E${f(0.033 * Math.hypot(pts[k][0] - pts[k - 1][0], pts[k][1] - pts[k - 1][1]))}\n")
        return sb.toString()
    }
    fun square(inset: Double): List<DoubleArray> {
        val a = 100 + inset; val b = 110 - inset
        return listOf(doubleArrayOf(a, a), doubleArrayOf(b, a), doubleArrayOf(b, b), doubleArrayOf(a, b), doubleArrayOf(a, a))
    }
    /** One layer; [reach]: how far the infill's ends lie past the innermost loop's center line toward it (mm). */
    fun layer(z: Double, extra: String = "", reach: Double = 0.0, loopAgain: Boolean = false, infill: Boolean = true): String {
        val sb = StringBuilder("; CHANGE_LAYER\n; Z_HEIGHT: $z\n; LAYER_HEIGHT: 0.2\nG1 Z$z F600\n")
        sb.append(path("Outer wall", square(0.22)))
        // the middle loop; [loopAgain]: its first 2 mm laid again at its end, without stopping
        sb.append(path("Inner wall", square(0.62).let { if (loopAgain) it + listOf(doubleArrayOf(101.62, 100.62), doubleArrayOf(102.62, 100.62)) else it }))
        sb.append(path("Inner wall", square(1.02)))
        var y = 101.6
        while (infill && y < 108.5) { sb.append(path("Sparse infill", listOf(doubleArrayOf(101.30 - reach, y), doubleArrayOf(108.70 + reach, y)))); y += 1.2 }
        sb.append(extra)
        return sb.toString()
    }
    fun file(second: String) = "$start\nG1 X5 Y5 Z0.3 F6000\nG1 X50 Y5 E5\n" + layer(0.2) + second + "G1 E-0.8 F2400\nG1 Z2 F600\nG1 X150 Y150 F6000\nM104 S0\n"
    // (hand-written layers with no solid top: topsLaid off)
    fun check(text: String, endOverlap: Double = 0.25) = ModelCheck.checkAll(text, model, 0.0, featureMinMm = 0.17, slicingTolMm = 0.01, endOverlap = endOverlap, topsLaid = false)
    /** The spots the rule found, each with its layer's height. */
    fun found(r: ModelCheck.Result) = r.laidTwice.layers.flatMap { l -> l.reading.spots.map { l.z to it } }
    fun refusedTwice(r: ModelCheck.Result) = r.problems.filter { it.contains("plastic laid twice") }

    "three loops and sparse infill reaching into them as planned: nothing found, nothing refused" {
        val r = check(file(layer(0.4)))
        r.problems.shouldBeEmpty()
        r.laidTwice.layers.shouldBeEmpty()
        r.laidTwice.words().startsWith("no spot") shouldBe true
    }
    "control: a loop laid again as a run of its own is found, an inner wall over an inner wall" {
        val s = found(check(file(layer(0.4, extra = path("Inner wall", square(0.62))))))
        println("loop again: ${s.map { (z, p) -> "z $z ${p.lines()} ${p.widthMm} mm ${p.areaMm2} mm2" }}")
        s.size shouldBe 1
        (Math.abs(s[0].first - 0.4) < 1e-9) shouldBe true
        s[0].second.lines() shouldBe "a line of inner wall laid over a line of inner wall"
    }
    "control: a wall line laid along an infill line is found where it is, an inner wall over sparse infill" {
        val s = found(check(file(layer(0.4, extra = path("Inner wall", listOf(doubleArrayOf(103.0, 105.2), doubleArrayOf(107.0, 105.2)))))))
        println("wall over infill: ${s.map { (z, p) -> "z $z ${p.lines()} at ${p.x}, ${p.y}" }}")
        s.size shouldBe 1
        s[0].second.lines() shouldBe "a line of inner wall laid over a line of sparse infill"
        (s[0].second.x in 102.8..107.2 && s[0].second.y in 105.0..105.4) shouldBe true
    }
    "control: infill ends laid through the innermost loop are found; ends 0.18 mm further in are not with the planned reach given, and are without it" {
        val through = found(check(file(layer(0.4, reach = 0.40))))
        println("through: ${through.take(1).map { it.second.lines() }}")
        through.isNotEmpty() shouldBe true
        through[0].second.lines() shouldBe "a line of sparse infill laid over a line of inner wall"
        val further = file(layer(0.4, reach = 0.18))
        found(check(further)).shouldBeEmpty()
        val unplanned = found(check(further, endOverlap = 0.0))
        println("no reach given: ${unplanned.size} spot(s)")
        unplanned.isNotEmpty() shouldBe true
    }
    "one run over itself: a loop's first 2 mm laid again at its end without stopping are found; control: laid as a scarf seam they are not" {
        val r = check(file(layer(0.4, loopAgain = true)))
        println("a loop's first 2 mm again: ${found(r).map { (z, p) -> "z $z ${p.lines()} ${p.widthMm} mm ${p.areaMm2} mm2 at ${p.x}, ${p.y}" }}")
        val (z, s) = found(r).single()
        (Math.abs(z - 0.4) < 1e-9) shouldBe true
        s.lines() shouldBe "a line of inner wall laid over a line of inner wall"
        (s.x in 100.6..102.7 && Math.abs(s.y - 100.62) < 0.2) shouldBe true
        // the same loop with a scarf seam, a loop of its own in the middle: its first 2 mm in ten steps, each higher and with
        // more plastic, the loop round, and the same ten steps over them at the layer's top, each with less
        val a = 103.0; val b = 107.0; val per = 0.033 * 0.2
        val sb = StringBuilder("G1 E-0.8 F2400\nG1 X$a Y$a Z0.21 F18000\nG1 E0.8 F2400\n; FEATURE: Inner wall\n; LINE_WIDTH: 0.44\nG1 F3000\n")
        for (k in 1..10) sb.append(String.format(Locale.ROOT, "G1 X%.3f Y%.3f Z%.3f E%.5f\n", a + 0.2 * k, a, 0.2 + 0.02 * k, per * (k - 0.5) / 10))
        for ((x, y) in listOf(b to a, b to b, a to b, a to a)) sb.append("G1 X$x Y$y E${f(0.033 * (if (x == b && y == a) 2.0 else 4.0))}\n")
        for (k in 1..10) sb.append(String.format(Locale.ROOT, "G1 X%.3f Y%.3f E%.5f\n", a + 0.2 * k, a, per * (10.5 - k) / 10))
        found(check(file(layer(0.4, extra = sb.toString(), infill = false)))).shouldBeEmpty()
    }
    "one run over itself: a ring written with two turns is found; controls: one turn, rings joined into one path, a spiral, a line out and back are not" {
        fun turn(r: Double, turns: Double = 1.0, grow: Double = 0.0): List<DoubleArray> { val n = Math.round(72 * turns).toInt()
            return (0..n).map { k -> val q = Math.PI / 2 + 2 * Math.PI * k / 72; val rk = r + grow * k / 72; doubleArrayOf(105 + rk * Math.cos(q), 105 + rk * Math.sin(q)) } }
        fun spots(pts: List<DoubleArray>) = found(check(file(layer(0.4, extra = path("Top surface", pts), infill = false))))
        val twice = spots(turn(3.0, 2.0))
        println("a ring of two turns: ${twice.map { (z, p) -> "z $z ${p.lines()} ${p.widthMm} mm ${p.areaMm2} mm2" }}")
        twice.size shouldBe 1
        twice[0].second.lines() shouldBe "a line of top surface laid over a line of top surface"
        // the whole ring: its narrowed bead, 0.44 less the flanks (0.043) and the tolerance twice (0.02), round it but for its ends
        (twice[0].second.areaMm2 in 0.85 * 2 * Math.PI * 3 * 0.377..1.02 * 2 * Math.PI * 3 * 0.377) shouldBe true
        spots(turn(3.0)).shouldBeEmpty()
        spots(turn(1.8) + turn(2.2) + turn(2.6) + turn(3.0)).shouldBeEmpty()
        spots(turn(1.0, 5.0, grow = 0.4)).shouldBeEmpty()
        spots(listOf(doubleArrayOf(102.0, 105.0), doubleArrayOf(108.0, 105.0), doubleArrayOf(102.0, 105.0))).shouldBeEmpty()
    }
    "a line in moves shorter than 0.05 mm laid over another is found as in long ones, and only where it is wide enough; control: that wide throughout" {
        /** A run through stretches of [x], y [y]: each to an x, in moves [step] mm long, as wide as given; 0.88 mm the stated width where it is the widest. */
        fun run(feature: String, wide: Double, y: Double, x: Double, vararg to: Triple<Double, Double, Double>): String = buildString {
            append("G1 E-0.8 F2400\nG1 X${f(x)} Y${f(y)} F18000\nG1 E0.8 F2400\n; FEATURE: $feature\n; LINE_WIDTH: $wide\nG1 F3000\n")
            var at = x
            for ((end, step, w) in to) { val n = Math.round((end - at) / step).toInt(); val from = at
                for (k in 1..n) { at = from + (end - from) * k / n; append("G1 X${f(at)} E${String.format(Locale.ROOT, "%.6f", 0.2 * (w - 0.2 * (1 - Math.PI / 4)) / 2.405 * (end - from) / n)}\n") } }
        }
        fun area(extra: String) = found(check(file(layer(0.4, extra = extra)))).map { it.second }
        // over the infill line at y 105.2, along it
        val short = area(run("Inner wall", 0.44, 105.2, 103.0, Triple(107.0, 0.02, 0.44))).single(); val long = area(run("Inner wall", 0.44, 105.2, 103.0, Triple(107.0, 4.0, 0.44))).single()
        println("over infill in short moves ${short.areaMm2} mm2, in long ones ${long.areaMm2}")
        short.areaMm2 shouldBe (long.areaMm2 plusOrMinus 0.01 * long.areaMm2)
        // 0.38 mm beside it: 0.88 mm wide it lies over the line's side by 0.28 mm, 0.22 of it more than lines overlap by; 0.44 mm wide by 0.06, as lines do
        val part = area(run("Inner wall", 0.88, 105.58, 102.5, Triple(104.5, 0.02, 0.88), Triple(107.5, 3.0, 0.44))).single()
        val all = area(run("Inner wall", 0.88, 105.58, 102.5, Triple(104.5, 0.02, 0.88), Triple(107.5, 3.0, 0.88))).single()
        println("beside infill, wide over short moves alone: ${part.areaMm2} mm2 at ${part.x}; throughout: ${all.areaMm2}")
        part.areaMm2 shouldBe (0.217 * 2.0 plusOrMinus 0.1); (part.x in 102.4..104.9) shouldBe true
        all.areaMm2 shouldBe (0.217 * 5.0 plusOrMinus 0.1)
    }
    "the switch: the rule reports and does not refuse (DoubledCheck.REFUSES off); a spot laid twice is in the measure, not among the problems" {
        // flipping REFUSES to true (when the catalog, the regression cases and the slow suite's models read zero spots)
        // changes this test: the same file is then refused at z 0.400 for the same spot
        DoubledCheck.REFUSES shouldBe false
        val r = check(file(layer(0.4, extra = path("Inner wall", square(0.62)))))
        refusedTwice(r).shouldBeEmpty()
        r.problems.shouldBeEmpty()
        r.laidTwice.spots shouldBe 1
        r.laidTwice.spotLayers shouldBe 1
        r.laidTwice.cappedLayers shouldBe 0
        val words = r.laidTwice.words()
        println("laid twice: $words")
        words.startsWith("1 spot(s), ") shouldBe true
        words.contains("on 1 layer(s); the widest ") shouldBe true
        words.contains("at z 0.400, ") shouldBe true
        words.contains("a line of inner wall laid over a line of inner wall") shouldBe true
        words.contains("stopped") shouldBe false
    }
    "a layer laid twice over more than the rule keeps is marked cut short, and its words say so" {
        // a second layer of two solid fills over the whole box and nothing else, each one run (a zigzag 0.4 mm apart): laid
        // twice over about 80 mm2, past the 100,000 cells (62.5 mm2) the rule keeps a layer
        val zig = ArrayList<DoubleArray>()
        var y = 100.3; var right = true
        while (y < 109.75) { if (right) { zig += doubleArrayOf(100.3, y); zig += doubleArrayOf(109.7, y) } else { zig += doubleArrayOf(109.7, y); zig += doubleArrayOf(100.3, y) }; right = !right; y += 0.4 }
        fun fills(n: Int) = "; CHANGE_LAYER\n; Z_HEIGHT: 0.4\n; LAYER_HEIGHT: 0.2\nG1 Z0.4 F600\n" + (1..n).joinToString("") { path("Internal solid infill", zig) }
        val r = check(file(fills(2)))
        val l = r.laidTwice.layers.single { Math.abs(it.z - 0.4) < 1e-9 }
        l.reading.capped shouldBe true
        r.laidTwice.cappedLayers shouldBe 1
        val words = r.laidTwice.words()
        println("two fills: $words")
        words.contains("on 1 layer(s) the reading stopped at 100,000 cells laid twice, so more lies twice there than these count") shouldBe true
        // control: one fill alone (one run, its lines beside each other) is not cut short
        check(file(fills(1))).laidTwice.cappedLayers shouldBe 0
    }
    "the inlay's walls laid across its plate's infill (the file an earlier version wrote, its one layer) are found; as written now, that layer has none" {
        val e = plymeld.check.catalog.Catalog.byName("inlay on a leaning face")
        val w = plymeld.check.catalog.Catalog.write(e)
        val old = DoubledCheckTest::class.java.getResource("/plymeld/check/inlay-walls-over-infill.gcode")!!.readText()
        val r = plymeld.check.catalog.Slicing.checked(w, old)
        val l = r.laidTwice.layers.filter { it.reading.spots.isNotEmpty() }
        println("inlay, old walls: ${l.map { "z ${it.z}: ${it.reading.spots.size} spots, ${it.reading.spots.sumOf { s -> s.areaMm2 }} mm2, widest ${it.reading.spots[0].lines()}" }}")
        l.size shouldBe 1
        (Math.abs(l[0].z - 0.6) < 1e-6) shouldBe true
        l[0].reading.spots[0].lines().startsWith("a line of inner wall laid over") shouldBe true
        refusedTwice(r).shouldBeEmpty()
        plymeld.check.catalog.Slicing.checked(w).laidTwice.layers.filter { Math.abs(it.z - 0.6) < 1e-6 && it.reading.spots.isNotEmpty() }.shouldBeEmpty()
    }
})
