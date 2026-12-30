package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import plymeld.core.check.ModelCheck
import java.util.Locale

/**
 * The pre-print check's hole rule (ModelCheck, HoleCheck) on a hand-written print of a 10 mm box, two layers, three wall
 * loops and sparse infill lines inside them:
 *  - as written it passes (the infill's gaps, and the corners between the infill and the walls, are no holes);
 *  - control: a 1 mm stretch of the middle loop left out on the second layer leaves a hole closed in by the other two loops,
 *    0.36 mm wide: refused, by name, where it is (9ba9167's lens laid as a loop and a line down its middle left one 0.25 to
 *    0.29 mm wide on its top layers: refused too, read by hand when the rule was made);
 *  - fuzzy skin: the outer loop jittered 0.3 mm in and out (two points out, two in, 0.8 mm apart) opens gaps between it and
 *    the next loop, closed in by the two (read 0.30 mm wide): passed with the fuzzy skin's thickness given (the check's own
 *    allowance for it), refused without it (the control: the gaps are there to see);
 *  - a solid fill: the same box filled with lines side by side passes as a top surface, internal solid or a bridge; a 1 mm
 *    stretch of one line left out, in the middle of the box (4 mm from the innermost loop, past the walls' band) or beside
 *    the innermost loop, is a hole and refused where it is, as a stretch of a wall is; control: the same lines named sparse
 *    infill, whose gaps are by design, pass;
 *  - a coasted end (hardware.filament.retract.coast.distance): the same stretch passed over with no filament pushed, a
 *    retraction after it, is laid by the pressure left in the nozzle, no hole; controls: with no coasting set, with less
 *    set than the stretch, and with no retraction after it, a hole;
 *  - a restore spread over a line's start (hardware.filament.retract.return.distance): the line's first 2 mm laid with three
 *    times the plastic after a retraction; the rest of it is as wide as before, no hole; controls: with no such distance set,
 *    and with no retraction before the line, the rest reads narrower by that share, and the ground beside it as a hole;
 *  - what bounds a hole and what lies over it: three neighboring lines of the model's top left out over a patch (wider than two
 *    inner lines), a narrow hole joined to a wide bare area by a crack, a hole on one island while another on the layer has
 *    wave beads, and a pocket beside a top that touches one sparse line, each refused where it is, each with its control;
 *  - a closed hole the layer above covers in part, refused wherever that layer's edge crosses it; a gap just under and
 *    just over the limit, and a passage a hair under and as wide as the circle that tells spots apart, at several places on the grid.
 */
class HoleCheckTest : StringSpec({
    val model = listOf(testBox(100f, 100f, 0f, 110f, 110f, 0.4f))
    val start = "M83\nG28\nM109 S210"
    fun f(v: Double) = String.format(Locale.ROOT, "%.3f", v)

    /** A loop [inset] in from the box's edge, its points [pts] (x, y pairs), laid with E per mm. */
    fun path(feature: String, pts: List<DoubleArray>, gapFrom: Double = Double.NaN, gapTo: Double = Double.NaN, perMm: Double = 0.033): String {
        val sb = StringBuilder("G1 X${f(pts[0][0])} Y${f(pts[0][1])} F18000\n; FEATURE: $feature\n; LINE_WIDTH: 0.44\nG1 F3000\n")
        for (k in 1 until pts.size) {
            val (x0, y0) = pts[k - 1][0] to pts[k - 1][1]; val (x1, y1) = pts[k][0] to pts[k][1]
            val skip = !gapFrom.isNaN() && y0 < 101.0 && y1 < 101.0 && minOf(x0, x1) >= gapFrom - 1e-9 && maxOf(x0, x1) <= gapTo + 1e-9
            sb.append(if (skip) "G1 X${f(x1)} Y${f(y1)}\n" else "G1 X${f(x1)} Y${f(y1)} E${f(perMm * Math.hypot(x1 - x0, y1 - y0))}\n")
        }
        return sb.toString()
    }
    /** A square loop [inset] in from the box's edges, its sides cut every [step] mm; [jitter]: each point moved that far out and in, in turn. */
    fun square(inset: Double, step: Double = 0.5, jitter: Double = 0.0): List<DoubleArray> {
        val a = 100 + inset; val b = 110 - inset
        val corners = listOf(doubleArrayOf(a, a), doubleArrayOf(b, a), doubleArrayOf(b, b), doubleArrayOf(a, b))
        val pts = ArrayList<DoubleArray>()
        for (s in 0 until 4) {
            val p = corners[s]; val q = corners[(s + 1) % 4]
            val n = Math.round(Math.hypot(q[0] - p[0], q[1] - p[1]) / step).toInt()
            // outward: right of the way round (counter-clockwise)
            val ox = (q[1] - p[1]) / Math.hypot(q[0] - p[0], q[1] - p[1]); val oy = -(q[0] - p[0]) / Math.hypot(q[0] - p[0], q[1] - p[1])
            for (j in 0 until n) {
                // two points out, two in, along each side (a stretch of the wall out by the whole thickness)
                val t = j.toDouble() / n; val d = if (j == 0) 0.0 else jitter * (if ((j / 2) % 2 == 0) 1 else -1)
                pts += doubleArrayOf(p[0] + (q[0] - p[0]) * t + ox * d, p[1] + (q[1] - p[1]) * t + oy * d)
            }
        }
        pts += pts[0]
        return pts
    }
    /** Lines side by side (0.398 mm apart: bead contact for a line 0.44 mm wide and 0.2 mm thick) along X inside the three loops, named [feature]; the line nearest [gapY] left out from x 104 to 105. */
    fun filled(feature: String, gapY: Double): String {
        val sb = StringBuilder(); val n = 18; val pitch = 7.16 / n
        val at = (0..n).minByOrNull { Math.abs(101.42 + it * pitch - gapY) }
        for (k in 0..n) {
            val y = 101.42 + k * pitch
            val gone = !gapY.isNaN() && k == at
            sb.append(if (gone) path(feature, listOf(doubleArrayOf(101.42, y), doubleArrayOf(104.0, y))) + path(feature, listOf(doubleArrayOf(105.0, y), doubleArrayOf(108.58, y)))
                else path(feature, listOf(doubleArrayOf(101.42, y), doubleArrayOf(108.58, y))))
        }
        return sb.toString()
    }
    fun layer(z: Double, gap: Boolean, jitter: Double, fill: String? = null, fillGapY: Double = Double.NaN): String {
        val sb = StringBuilder("; CHANGE_LAYER\n; Z_HEIGHT: $z\n; LAYER_HEIGHT: 0.2\nG1 E-0.8 F2400\nG1 Z${f(z + 0.2)} F600\nG1 X100.22 Y100.22 F18000\nG1 Z$z\nG1 E0.8 F2400\n")
        sb.append(path("Outer wall", square(0.22, step = if (jitter > 0) 0.8 else 0.5, jitter = jitter)))
        sb.append(path("Inner wall", square(0.62), gapFrom = if (gap) 104.0 else Double.NaN, gapTo = 105.0))
        sb.append(path("Inner wall", square(1.02)))
        if (fill != null) return sb.append(filled(fill, fillGapY)).toString()
        var y = 101.6
        while (y < 108.5) { sb.append(path("Sparse infill", listOf(doubleArrayOf(101.3, y), doubleArrayOf(108.7, y)))); y += 1.2 }
        return sb.toString()
    }
    fun file(gap: Boolean = false, jitter: Double = 0.0, fill: String? = null, fillGapY: Double = Double.NaN) = "$start\nG1 X5 Y5 Z0.3 F6000\nG1 X50 Y5 E5\n" +
        layer(0.2, false, jitter) + layer(0.4, gap, jitter, fill, fillGapY) +
        "G1 E-0.8 F2400\nG1 Z2 F600\nG1 X150 Y150 F6000\nM104 S0\n"
    /** Read as a print whose top is not laid solid (its last layer sparse infill, or a fill standing for a layer within the model). */
    fun check(text: String, fuzz: Double = 0.0) = ModelCheck.check(text, model, 0.0, featureMinMm = 0.17, fuzzMm = fuzz, topsLaid = false)
    fun holes(pr: List<String>) = pr.filter { it.contains("a hole inside the walls") }

    "three loops and sparse infill pass the hole rule" {
        check(file()).shouldBeEmpty()
    }
    "control: a stretch of the middle loop left out is a hole inside the walls, refused where it is" {
        val pr = check(file(gap = true))
        println("planted hole: $pr")
        val h = holes(pr)
        h.size shouldBe 1
        h[0].startsWith("layer at z 0.400: a hole inside the walls") shouldBe true
        // where it is: between x 104 and 105, about 0.6 mm in from the box's side (y 100.4 to 100.8)
        val at = Regex("at ([0-9.]+), ([0-9.]+)\\)").find(h[0])!!.groupValues
        (at[1].toDouble() in 103.8..105.2 && at[2].toDouble() in 100.3..100.9) shouldBe true
    }
    "a path's coasted end is no hole; controls: no coasting set, less than the stretch, no retraction after it" {
        val cut = file(fill = "Top surface", fillGapY = 105.0)
        val end = Regex("G1 X104\\.000 (Y10[45]\\.[0-9]+) E[0-9.]+\n").findAll(cut).single()
        fun ended(after: String) = cut.replace(end.value, end.value + "G1 X105.000 ${end.groupValues[1]}\n" + after)
        fun with(text: String, coastMm: Double) = holes(ModelCheck.check(text, model, 0.0, surface = ModelCheck.Surface(model, 0.0, text, coastMm = coastMm), featureMinMm = 0.17))
        val coasted = ended("G1 E-0.8 F2400\nG1 E0.8 F2400\n")
        with(coasted, 1.0).shouldBeEmpty()
        with(coasted, 0.0).size shouldBe 1
        with(coasted, 0.5).size shouldBe 1
        with(ended(""), 1.0).size shouldBe 1
    }
    "a restore spread over each line's start leaves no hole beside the rest of it; controls, one read: no distance set, no retraction before the line, all of it returned standing still" {
        val whole = file(fill = "Top surface")
        val text = Regex("G1 X108\\.580 (Y[0-9.]+) E([0-9.]+)\n").replace(whole) { m ->
            val perMm = m.groupValues[2].toDouble() / 7.16
            "G1 X103.420 ${m.groupValues[1]} E${f(2 * perMm * 3)}\nG1 X108.580 ${m.groupValues[1]} E${f(5.16 * perMm)}\n" }
        (text == whole) shouldBe false
        // each such line after a travel with the filament drawn back; [before]: what is pushed back standing still
        val travels = Regex("(G1 X101\\.420 Y[0-9.]+ F18000\n)(; FEATURE: Top surface\n)")
        (travels.findAll(text).count() > 10) shouldBe true
        fun after(before: String) = travels.replace(text) { m -> "G1 E-0.8 F2400\n${m.groupValues[1]}$before${m.groupValues[2]}" }
        fun with(returnMm: Double, text: String = after("")) = holes(ModelCheck.check(text, model, 0.0, surface = ModelCheck.Surface(model, 0.0, text, returnMm = returnMm), featureMinMm = 0.1))
        println("a restore over each line's start: with its distance ${with(2.0)}; without ${with(0.0)}; not drawn back ${with(2.0, text)}")
        with(2.0).shouldBeEmpty()
        with(2.0, after("G1 E0.3 F2400\n")).shouldBeEmpty()          // part of it standing still, the rest over the line
        with(0.0).size shouldBe 1
        with(2.0, text).size shouldBe 1
        with(2.0, after("G1 E0.8 F2400\n")).size shouldBe 1
    }
    "a stretch of a solid fill's line left out is a hole, in the middle of the box and beside the walls; controls: whole, and as sparse infill, no hole" {
        for (fill in listOf("Top surface", "Internal solid infill", "Bridge")) for (y in listOf(105.0, 101.42)) {
            val whole = check(file(fill = fill)); val cut = check(file(fill = fill, fillGapY = y))
            println("$fill, a stretch at y $y left out: $cut; whole: $whole")
            whole.shouldBeEmpty()
            val h = holes(cut).single()
            h.startsWith("layer at z 0.400: a hole inside the walls") shouldBe true
            (fill.lowercase() in h) shouldBe true                                  // it names the lines beside it
            val at = Regex("at ([0-9.]+), ([0-9.]+)\\)").find(h)!!.groupValues
            (at[1].toDouble() in 104.0..105.0 && Math.abs(at[2].toDouble() - y) <= 0.3) shouldBe true
        }
        check(file(fill = "Sparse infill", fillGapY = 105.0)).shouldBeEmpty()
    }
    /** One stretch of a fill's line: from x [x0] to [x1], its feature, and its filament per mm. */
    class Stretch(val x0: Double, val x1: Double, val feature: String, val perMm: Double = 0.033)
    val from = 101.42; val to = 108.58; val pitch = 7.16 / 18
    /** The box's file, its last layer filled with lines side by side along X inside the three loops, line k (0..18, at y 101.42 + k [pitch]) as [row] lays it. */
    fun rows(row: (Int) -> List<Stretch>): String {
        val fill = (0..18).joinToString("") { k -> row(k).joinToString("") { s -> path(s.feature, listOf(doubleArrayOf(s.x0, from + k * pitch), doubleArrayOf(s.x1, from + k * pitch)), perMm = s.perMm) } }
        return file(fill = "Top surface").let { whole -> whole.substring(0, whole.indexOf("G1 X${f(from)} Y${f(from)} F18000\n; FEATURE: Top surface")) } + fill + "G1 E-0.8 F2400\nG1 Z2 F600\nG1 X150 Y150 F6000\nM104 S0\n"
    }
    /** What the walls hand to infill at the narrowest: two inner lines of 0.44 mm. */
    val infillMin = 0.88
    fun judged(text: String, topsLaid: Boolean, parts: List<plymeld.mesh.TriangleSoup> = model) = holes(ModelCheck.check(text, parts, 0.0, featureMinMm = 0.17, infillMinMm = infillMin, topsLaid = topsLaid))

    "three neighboring lines of a top left out over a patch, wider than the walls hand to infill, are a hole; controls: whole, and no top laid solid" {
        val top = Stretch(from, to, "Top surface")
        val cut = rows { k -> if (k in 8..10) listOf(Stretch(from, 104.0, "Top surface"), Stretch(106.0, to, "Top surface")) else listOf(top) }
        val h = judged(cut, topsLaid = true)
        println("three lines of a top left out: $h")
        ("0.90 mm wide or more" in h.single()) shouldBe true
        judged(rows { listOf(top) }, topsLaid = true).shouldBeEmpty()
        judged(cut, topsLaid = false).shouldBeEmpty()                                    // an infill region no line crosses on this layer
        // under more of the model it is not told from such a region either (HoleCheck)
        judged(cut, topsLaid = true, parts = listOf(testBox(100f, 100f, 0f, 110f, 110f, 0.6f))).shouldBeEmpty()
    }
    "at an open section's top the model goes on: a patch of a fill left out there is an infill region, not open air; control: refused where the section reaches the model's own top" {
        val solid = Stretch(from, to, "Internal solid infill")
        val cut = rows { k -> if (k in 8..10) listOf(Stretch(from, 104.0, solid.feature), Stretch(106.0, to, solid.feature)) else listOf(solid) }
        /** The box cut at its top, as a slice hands the check a section's parts, the section's box ending at [top]. */
        fun section(top: Double) = holes(ModelCheck.check(cut, model, 0.0, featureMinMm = 0.17, infillMinMm = infillMin,
            surface = ModelCheck.Surface(model, 0.0, cut, cut = doubleArrayOf(99.0, 111.0, 99.0, 111.0, top))))
        section(0.4).shouldBeEmpty()
        section(1.4).size shouldBe 1
    }
    "a hole closed in by a fill's lines is as wide as it is, however much of it the layer above covers; control: not left out, nothing is found" {
        // one line left out, 0.35 mm of ground bare between its neighbors; the layer above's edge moved across it, 12.5 um a step
        val solid = "Internal solid infill"; val y = from + 9 * pitch
        fun print(hole: Boolean) = rows { k -> if (hole && k == 9) listOf(Stretch(from, 104.0, solid), Stretch(105.0, to, solid)) else listOf(Stretch(from, to, solid)) }
        val holed = print(true); val whole = print(false)
        fun over(edge: Double) = listOf(testBox(100f, 100f, 0f, 110f, 110f, 0.4f), testBox(100f, 100f, 0.4f, 110f, edge.toFloat(), 0.8f))
        val said = (-32..32).map { k -> val e = y + 0.0125 * k; judged(holed, topsLaid = true, parts = over(e)).also { h -> withClue("the layer above to y ${f(e)}") { h.size shouldBe 1 } }.single() }
        println("a closed hole, the layer above's edge across it: widths " + said.map { Regex("walls ([0-9.]+) mm").find(it)!!.groupValues[1] }.toSortedSet())
        for (k in listOf(-32, 0, 32)) judged(whole, topsLaid = true, parts = over(y + 0.0125 * k)).shouldBeEmpty()
    }
    "ground bare between two lines is a hole from the limit on, wherever it lies on the check's grid: 0.03 mm under it passes, 0.03 mm over it is refused" {
        // two lines of the fill as far apart as leaves the gap between them, a line down its middle but for a millimeter
        val solid = "Internal solid infill"; val limit = 0.17 + 2 * 0.025; val bead = 0.44
        val perMm = 0.033                                                                // the plastic of a bead this wide (0.2 mm layers)
        fun gap(wide: Double, off: Double): List<String> {
            val lo = from + 9 * pitch + off; val hi = lo + bead + wide
            fun y(k: Int) = if (k <= 9) lo - (9 - k) * pitch else hi + (k - 10) * pitch
            val ks = (0..18).filter { y(it) in from - 0.01..to + 0.01 }
            val fill = ks.joinToString("") { k -> path(solid, listOf(doubleArrayOf(from, y(k)), doubleArrayOf(to, y(k))), perMm = perMm) } +
                listOf(from to 104.0, 105.0 to to).joinToString("") { (a, b) -> path(solid, listOf(doubleArrayOf(a, (lo + hi) / 2), doubleArrayOf(b, (lo + hi) / 2)), perMm = perMm) }
            val whole = file(fill = solid)
            return judged(whole.substring(0, whole.indexOf("G1 X${f(from)} Y${f(from)} F18000\n; FEATURE: $solid")) + fill + "G1 E-0.8 F2400\nG1 Z2 F600\nG1 X150 Y150 F6000\nM104 S0\n", topsLaid = false)
        }
        for (off in listOf(0.0, 0.004, 0.009, 0.0125, 0.017, 0.022)) withClue("offset $off mm") {
            gap(limit - 0.03, off).shouldBeEmpty()
            gap(limit + 0.03, off).size shouldBe 1
        }
    }
    "a hole joined by a crack to a wide bare area is a hole of its own; control: the hole filled, the crack and the wide area left" {
        val solid = "Internal solid infill"
        // lines 8 to 10 left out from x 106 to 107.5 (1.15 mm across); between it and the hole line 9 runs thinner, 0.05 mm short of its neighbors on each side
        val thin = 0.0177
        fun print(hole: Boolean) = rows { k -> when (k) {
            8, 10 -> listOf(Stretch(from, 106.0, solid), Stretch(107.5, to, solid))
            9 -> (if (hole) listOf(Stretch(from, 104.0, solid)) else listOf(Stretch(from, 105.0, solid))) + Stretch(105.0, 106.0, solid, thin) + Stretch(107.5, to, solid)
            else -> listOf(Stretch(from, to, solid)) } }
        val h = judged(print(true), topsLaid = false)
        println("a hole and a crack to a wide area: $h")
        val at = Regex("at ([0-9.]+), ([0-9.]+)\\)").find(h.single())!!.groupValues
        (at[1].toDouble() in 104.0..105.0 && Math.abs(at[2].toDouble() - (from + 9 * pitch)) <= 0.1) shouldBe true
        judged(print(false), topsLaid = false).shouldBeEmpty()
    }
    "a passage two grid cells narrower than the circle that tells spots apart keeps a hole and a wide bare area two; one as wide as it makes them one, wherever it lies on the grid" {
        val solid = "Internal solid infill"; val circle = 0.17 + 0.025; val h = 0.2; val gap = 2 * pitch - 0.44; val over = 0.04
        // lines 8 to 10 left out from x 106 to 107.5, line 9 from 104 on: between them a passage, a strip laid along either side of it, over the line there by a little
        val text = rows { k -> when (k) {
            8, 10 -> listOf(Stretch(from, 106.0, solid), Stretch(107.5, to, solid))
            9 -> listOf(Stretch(from, 104.0, solid), Stretch(107.5, to, solid))
            else -> listOf(Stretch(from, to, solid)) } }
        fun strip(y: Double, wide: Double) = path(solid, listOf(doubleArrayOf(105.0, y), doubleArrayOf(106.0, y)), perMm = h * (wide - h * (1 - Math.PI / 4)) / (Math.PI * 1.75 * 1.75 / 4))
            .replace("LINE_WIDTH: 0.44", "LINE_WIDTH: ${f(wide)}")                       // (a path is read as wide as it says, its moves by their share of its plastic)
        fun passage(wide: Double, up: Double): List<String> {
            val lo = from + 8 * pitch + 0.22; val hi = from + 10 * pitch - 0.22; val rest = gap - wide - up
            return judged(text.replace("G1 E-0.8 F2400\nG1 Z2 F600", strip(lo + (up - over) / 2, up + over) + strip(hi - (rest - over) / 2, rest + over) + "G1 E-0.8 F2400\nG1 Z2 F600"), topsLaid = false)
        }
        for (up in listOf(0.03, 0.037, 0.0425, 0.05, 0.055, 0.0625)) withClue("the passage $up mm up") {
            passage(circle - 0.05, up).size shouldBe 1
            passage(circle, up).shouldBeEmpty()
        }
    }
    "a hole on one island is refused where another island of the layer is laid as wave beads; controls: no hole, and the hole on the island with the wave beads" {
        val two = listOf(testBox(100f, 100f, 0f, 110f, 110f, 0.4f), testBox(120f, 100f, 0f, 130f, 110f, 0.4f))
        fun wave(x0: Double) = path("Wave overhang", listOf(doubleArrayOf(x0, 105.0), doubleArrayOf(x0 + 2.0, 105.0)))
        fun with(text: String, x0: Double) = text.replace("G1 E-0.8 F2400\nG1 Z2 F600", wave(x0) + "G1 E-0.8 F2400\nG1 Z2 F600")
        val holed = file(fill = "Internal solid infill", fillGapY = 105.0)
        judged(with(holed, 124.0), topsLaid = false, parts = two).size shouldBe 1
        judged(with(file(fill = "Internal solid infill"), 124.0), topsLaid = false, parts = two).shouldBeEmpty()
        judged(with(holed, 106.0), topsLaid = false, parts = two).shouldBeEmpty()
    }
    "a pocket in a top that touches a sparse infill's line is a hole; controls: whole, and no top laid solid" {
        fun print(hole: Boolean) = rows { k -> if (k != 9) listOf(Stretch(from, to, "Top surface"))
            else listOf(Stretch(from, if (hole) 104.0 else 105.0, "Top surface"), Stretch(105.0, 106.0, "Sparse infill"), Stretch(106.0, to, "Top surface")) }
        val h = judged(print(true), topsLaid = true)
        println("a pocket touching a sparse line: $h")
        h.size shouldBe 1
        judged(print(false), topsLaid = true).shouldBeEmpty()
        judged(print(true), topsLaid = false).shouldBeEmpty()
    }
    "fuzzy skin's gaps pass with its thickness given; control: refused without it" {
        val text = file(jitter = 0.3)
        val with = check(text, fuzz = 0.3)
        val without = check(text)
        println("fuzzy: with the allowance ${with.size} problem(s) ${with.take(2)}; without ${holes(without).size} hole(s) ${holes(without).take(1)}")
        holes(with).shouldBeEmpty()
        (holes(without).isNotEmpty()) shouldBe true
    }
})
