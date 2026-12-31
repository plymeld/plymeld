package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Catalog
import plymeld.check.catalog.Models
import plymeld.check.catalog.Slicing
import plymeld.check.catalog.Slicing.Written
import plymeld.core.check.ModelCheck
import plymeld.mesh.TriangleSoup
import plymeld.model.SliceSettings

/**
 * A sliver of one filament on the object's surface beside another filament (plan.layer.sliver.at_surface): two parts on two
 * tools, written through Job as `slice` writes them, read back from the g-code (each line's width from its plastic), and the
 * models' faces from their own formulas, never the slicer's reading of the mesh (the models are prisms along Y, so every
 * layer's faces are the same along it). Layers 0.08 mm (TEST VALUES, as the other slicing tests').
 *
 *  - the exposed wedge: a block (part B, filament 2, T1) whose front face leans back at 62.5 deg from level, and above
 *    z 1.49 mm (a layer's middle then falls where the wedge is 0.13 mm wide, under feature.min) a wedge (part A, filament 1, T0) on that face, leaning out over it at 55 deg from level, so it starts at
 *    zero width on the block's face and the object's surface runs from the block's face onto the wedge's. By default (own):
 *    no block line's bead (anywhere along the front, y 101 to 109) stands out of the block's face by more than [ALLOW]; the
 *    block's front edge never steps out from one layer to the next (its face leans back) by more than [ALLOW], from the
 *    second layer on (the first is drawn in); the wedge's filament lays a line inside the wedge (read at y = 105) on every layer
 *    where the wedge, at the layer's middle, is as wide as the walls surely lay a line in (plan.layer.walls.feature.min and
 *    the slicing tolerance a side), and none where it is narrower than feature.min less the tolerance a side (left empty).
 *    Control: with at_surface = neighbor the block's beads stand out over the wedge's place and
 *    step out, and these readings fail;
 *  - a buried sliver: block B beside block A, a fin of A's filament 0.1 mm thick in B against A, inside the
 *    object: it still goes to B, whose wall then reaches block A's face. Control: a fin 0.5 mm thick stays A's
 *    (it is no sliver), and B's wall stops at the fin;
 *  - the pre-print check (ModelCheck with each part's tool, as `slice` runs it): the default's file reads back with no
 *    problem; the neighbor file, read as the default's (no hand-over allowed on the surface), is refused for the block over
 *    the wedge, and read with the neighbor's own allowance it passes; block lines planted along the wedge on the default's
 *    file are refused: one inside the wedge (both tool rules), and one whose middle lies within the check's tolerance of
 *    the block's face but whose bead covers the wedge to the wedge's front (the surface rule alone; the rule reading a
 *    line's middle passes it). The same line in moves of 0.02 mm is refused as it is; one as wide as that over 0.4 mm of such
 *    moves alone, and too narrow to reach the wedge's front over its long ones, is not (its width is each move's own).
 */
class ExposedSliverTest : StringSpec({
    // the catalog's exposed wedge (Models.exposedWedge) and its frame
    val z0 = Models.WEDGE_Z0; val top = Models.WEDGE_TOP
    fun face(z: Double) = Models.blockFace(z)
    fun wedgeFront(z: Double) = Models.wedgeFront(z)
    val wedgeParts = Models.exposedWedge

    /** One object of [parts] (spools: A, and C when given, filament 1; B filament 2) written through Job, [extra] over the test setup ([Slicing.SLIVER]). */
    fun write(parts: List<TriangleSoup>, vararg extra: Pair<String, Any>): Written = Slicing.write(parts, Slicing.SLIVER, *extra)

    /** A printed segment of the model: its layer (top, thickness), its tool, its ends, its width from its plastic. */
    class Line(val layerZ: Double, val layerH: Double, val tool: String, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val w: Double) {
        val mid get() = layerZ - layerH / 2
    }
    fun lines(w: Written): List<Line> {
        val s = SliceSettings.of(w.setup)
        val af = Math.PI * s.filamentDiameterMm * s.filamentDiameterMm / 4
        val out = ArrayList<Line>()
        var x = Double.NaN; var y = Double.NaN; var lz = Double.NaN; var lh = 0.0; var tool = "T0"; var feature = ""
        for ((i, raw) in w.g.lines().withIndex()) {
            val l = raw.trim()
            when {
                l.startsWith(";Z:") -> lz = l.removePrefix(";Z:").trim().toDouble()
                l.startsWith(";HEIGHT:") -> lh = l.removePrefix(";HEIGHT:").trim().toDouble()
                l.startsWith(";TYPE:") -> feature = l.removePrefix(";TYPE:").trim()
                Regex("^T\\d+$").matches(l) -> tool = l
            }
            val c = l.substringBefore(';').trim()
            require(!c.startsWith("G2 ") && !c.startsWith("G3 ")) { "line ${i + 1}: an arc (the test writes none)" }
            if (!c.startsWith("G1 ")) continue
            val ws = c.split(Regex("\\s+"))
            fun num(ch: Char) = ws.drop(1).firstOrNull { it[0] == ch }?.substring(1)?.toDouble()
            val nx = num('X') ?: x; val ny = num('Y') ?: y; val e = num('E') ?: 0.0
            val len = Math.hypot(nx - x, ny - y)
            if (!lz.isNaN() && e > 0 && len > 0 && feature in MODEL) {
                // the bead's cross-section from its plastic: h (w - h (1 - pi/4)) = E A / (L flow)
                val area = e * af / (len * s.flowRatio)
                out += Line(lz, lh, tool, x, y, nx, ny, area / lh + lh * (1 - Math.PI / 4))
            }
            x = nx; y = ny
        }
        return out
    }
    /** A line where it crosses y = [cutY]: its layer (top, thickness), its tool, its middle's x, its width. */
    class Cross(val layerZ: Double, val layerH: Double, val tool: String, val x: Double, val w: Double) {
        val back get() = x + w / 2
        val mid get() = layerZ - layerH / 2
    }
    fun crossings(w: Written, cutY: Double = 105.0): List<Cross> = lines(w).filter { (it.y0 - cutY) * (it.y1 - cutY) < 0 }
        .map { Cross(it.layerZ, it.layerH, it.tool, it.x0 + (cutY - it.y0) / (it.y1 - it.y0) * (it.x1 - it.x0), it.w) }

    /** What the exposed-wedge readings found: a list of failures (empty = all hold), and the table they read. */
    class Reading(val failures: List<String>, val table: List<String>)
    fun read(w: Written): Reading {
        val s = SliceSettings.of(w.setup)
        val res = s.resolutionUm / 1000.0; val fmin = s.minFeatureUm / 1000.0
        val fails = ArrayList<String>(); val table = ArrayList<String>()
        val cuts = crossings(w).groupBy { it.layerZ }
        // the block's lines along the object's front (away from the prism's ends, y 100 and 110), anywhere along it
        val blockLines = lines(w).filter { it.tool == "T1" }.mapNotNull { l ->
            // the part of the line within y 101..109
            val (ya, yb) = minOf(l.y0, l.y1) to maxOf(l.y0, l.y1)
            if (yb < 101.0 || ya > 109.0) return@mapNotNull null
            fun xAt(y: Double) = if (l.y1 == l.y0) minOf(l.x0, l.x1) else l.x0 + (y.coerceIn(ya, yb) - l.y0) / (l.y1 - l.y0) * (l.x1 - l.x0)
            val xs = if (l.y1 == l.y0) listOf(l.x0, l.x1) else listOf(xAt(maxOf(ya, 101.0)), xAt(minOf(yb, 109.0)))
            Line(l.layerZ, l.layerH, l.tool, xs.min(), 0.0, xs.min(), 0.0, l.w)
        }.groupBy { it.layerZ }
        var lastFront = Double.NaN
        for ((z, cs) in cuts.toSortedMap()) {
            val mid = cs[0].mid
            if (mid > top) continue
            // the object's front lines: within 1.5 mm of the block's face
            val wedgeLines = cs.filter { it.tool == "T0" && it.x < face(mid) + 1.5 }
            val wedge = if (mid > z0) face(mid) - wedgeFront(mid) else 0.0
            // the block's frontmost plastic on the layer: its lines' least x less half their width
            val front = blockLines[z].orEmpty().filter { minOf(it.x0, it.x1) < face(mid) + 1.5 }.minOfOrNull { minOf(it.x0, it.x1) - it.w / 2 } ?: Double.NaN
            table += String.format(java.util.Locale.ROOT, "z %.2f: block face %.3f, wedge %.3f wide (front %.3f); block lines' front %.3f; wedge lines %s", z, face(mid), wedge,
                if (mid > z0) wedgeFront(mid) else Double.NaN, front, wedgeLines.joinToString { String.format(java.util.Locale.ROOT, "%.3f w %.3f", it.x, it.w) })
            if (!front.isNaN() && front < face(mid) - ALLOW) fails += "z $z: a block bead stands ${face(mid) - front} mm out of the block's face"
            if (!front.isNaN() && !lastFront.isNaN() && lastFront - front > ALLOW) fails += "z $z: the block's front steps out ${lastFront - front} mm"
            // the first layer's outline is drawn in (hardware.plate.first_layer.squish): the steps are read from the second on
            if (!front.isNaN() && z > cuts.keys.min()) lastFront = front
            if (mid > z0 && wedge >= fmin + 2 * res && wedgeLines.none { it.x > wedgeFront(mid) - ALLOW && it.x < face(mid) + ALLOW })
                fails += "z $z: no wedge line in a wedge $wedge mm wide"
            if (mid > z0 && wedge < fmin - 2 * res && wedgeLines.isNotEmpty()) fails += "z $z: a wedge line in a wedge $wedge mm wide"
        }
        return Reading(fails, table)
    }

    val own by lazy { write(wedgeParts) }
    val neighbor by lazy { write(wedgeParts, "plan.layer.sliver.at_surface" to "neighbor") }

    "the exposed wedge: no block line over it, the block's front steps out no more than its face, the wedge's from its first line; control: neighbor fails" {
        val r = read(own)
        println("default (own):\n  " + r.table.joinToString("\n  "))
        r.failures.shouldBeEmpty()
        // probed: the wedge has layers on both sides of the thin-line threshold, and wedge lines
        (crossings(own).count { it.tool == "T0" } > 10) shouldBe true
        val n = read(neighbor)
        println("control (neighbor):\n  " + n.table.joinToString("\n  ") + "\n  failures: " + n.failures)
        n.failures.any { "stands" in it } shouldBe true
        n.failures.any { "steps out" in it } shouldBe true
    }

    /** The pre-print check's model rules, with each part's tool, as `slice` runs them ([surfaceHandOverMm] as slice passes it). */
    fun problems(w: Written, g: String = w.g, surfaceHandOverMm: Double = 0.0): List<String> {
        val s = SliceSettings.of(w.setup)
        val zBase = w.plan.parts.minOf { it.bounds()[2] }
        // part B (the second) on T1, the others on T0
        return ModelCheck.check(g, w.plan.parts, zBase, partTools = w.plan.parts.indices.map { if (it == 1) 1 else 0 },
            featureMinMm = (s.minFeatureUm + 2 * s.resolutionUm) / 1000.0, surfaceHandOverMm = surfaceHandOverMm)
    }

    "the check: the default's file passes; the neighbor's is refused unless read with its allowance; a planted block line on the wedge is refused" {
        val p = problems(own)
        println("own: $p")
        p.shouldBeEmpty()
        val asOwn = problems(neighbor)
        println("neighbor read as own: $asOwn")
        asOwn.any { "surface laid by the wrong tool" in it } shouldBe true
        val allowance = SliceSettings.of(neighbor.setup).sliverHandOverUm / 1000.0
        problems(neighbor, surfaceHandOverMm = allowance).filter { "wrong tool" in it }.shouldBeEmpty()
        // planted: a block (T1) outer wall 0.44 mm wide along the wedge on a layer where it is wider than [wedge], its middle at
        // [x] of the layer's middle
        // (the line's own moves, y 101 to 109: [moves])
        fun plant(wedge: Double, moves: (String) -> List<String> = { listOf("G1 X$it Y109 E0.112") }, x: (Double) -> Double): String {
            val lines = own.g.lines()
            val layerZ = crossings(own).map { it.layerZ }.distinct().first { z -> val mid = z - 0.04; mid > z0 && face(mid) - wedgeFront(mid) > wedge }
            val at = lines.indexOfFirst { it.startsWith(";Z:") && Math.abs(it.removePrefix(";Z:").trim().toDouble() - layerZ) < 1e-6 }
            // the layer's first extruding move by T1 (the tool in force), and the feature and width it is laid with
            var tool = ""; var type = ""; var width = ""; var e1 = -1
            for (i in lines.indices) {
                val l = lines[i].trim()
                if (Regex("^T\\d+$").matches(l)) tool = l
                if (l.startsWith(";TYPE:")) type = l
                if (l.startsWith(";WIDTH:")) width = l
                if (i > at && tool == "T1" && l.startsWith("G1 ") && " X" in l && Regex(" E[0-9.]").containsMatchIn(l)) { e1 = i; break }
            }
            fun coord(l: String, c: Char) = l.split(' ').first { it.startsWith(c.toString()) }.substring(1)
            val gx = x(layerZ - 0.04)
            // after it: a travel to the wedge, the line along it (8 mm, 0.44 mm wide at 0.08 mm: 0.112 mm of filament), a
            // travel back, the feature and width restored
            return (lines.subList(0, e1 + 1) + listOf("G1 X%.3f Y101 F6000".format(java.util.Locale.ROOT, gx), ";TYPE:Outer wall", ";WIDTH:0.44") +
                moves("%.3f".format(java.util.Locale.ROOT, gx)) + listOf("G1 X${coord(lines[e1], 'X')} Y${coord(lines[e1], 'Y')} F6000", type, width) +
                lines.subList(e1 + 1, lines.size)).joinToString("\n")
        }
        // in the wedge (0.6 mm wide), its middle 0.2 mm in from the wedge's front: both tool rules refuse it
        val inside = problems(own, plant(0.6) { wedgeFront(it) + 0.2 })
        println("planted in the wedge: $inside")
        inside.any { "surface laid by the wrong tool" in it } shouldBe true
        // its middle 0.05 mm out of the block's face, within the check's tolerance of the block, its bead over the whole
        // wedge (0.2 mm wide) to the wedge's front: the tool rule that reads a line's middle passes it, the surface rule does not
        val edge = problems(own, plant(0.2) { face(it) - 0.05 })
        println("planted at the block's face: $edge")
        edge.any { "printed by the wrong tool" in it } shouldBe false
        edge.any { "surface laid by the wrong tool" in it } shouldBe true
        // the same line, [wide] mm wide over [short] mm of 0.02 mm moves, and [rest] over long ones before and after
        fun e(w: Double, mm: Double) = "%.6f".format(java.util.Locale.ROOT, 0.08 * (w - 0.08 * (1 - Math.PI / 4)) / 2.405 * mm)
        fun fine(short: Double, rest: Double) = { x: String -> val n = Math.round(short / 0.02).toInt(); val a = 105 - short / 2
            listOf("G1 X$x Y%.3f E${e(rest, a - 101)}".format(java.util.Locale.ROOT, a)) + (1..n).map { "G1 X$x Y%.3f E${e(0.44, 0.02)}".format(java.util.Locale.ROOT, a + 0.02 * it) } + "G1 X$x Y109 E${e(rest, a - 101)}" }
        fun laid(short: Double, rest: Double) = problems(own, plant(0.2, fine(short, rest)) { face(it) - 0.05 }).filter { "surface laid by the wrong tool" in it }
        println("in moves of 0.02 mm: ${laid(7.8, 0.44)}; 2 mm of them that wide: ${laid(2.0, 0.2)}; 0.4 mm: ${laid(0.4, 0.2)}")
        laid(7.8, 0.44).size shouldBe 1
        laid(2.0, 0.2).size shouldBe 1
        laid(0.4, 0.2).shouldBeEmpty()
    }

    "a buried sliver still goes to its neighbor; control: a fin wide enough for a line stays its own" {
        /** Block B, block A beside it, and a fin of A's filament [t] mm thick in B against A, inside the object (the catalog's buried fin). */
        fun buried(t: Double) = Catalog.write(Catalog.byName("buried fin $t mm"))
        /** On the fin's layers, how far B's lines reach toward block A (their back edge at the cut), the least. */
        fun reach(w: Written) = crossings(w).filter { it.mid in 0.5..1.5 && it.tool == "T1" }.groupBy { it.layerZ }.values.minOf { cs -> cs.maxOf { it.back } }
        val thin = reach(buried(0.1)); val wide = reach(buried(0.5))
        println("B's reach on the fin's layers: fin 0.1 mm ${thin}, fin 0.5 mm $wide (block A's face at 50)")
        thin shouldBeGreaterThan 50.0 - ALLOW
        wide shouldBeLessThan 49.5 + ALLOW
    }
}) {
    companion object {
        /** How far a reading may differ from the model (mm): rounding of the slice and the file. plymeld's choice. */
        const val ALLOW = 0.03
        /** The model's own lines (not the purge tower, brim, or support). */
        val MODEL = setOf("Outer wall", "Inner wall", "Overhang wall", "Sparse infill", "Internal solid infill", "Solid infill",
            "Top surface", "Bottom surface", "Bridge", "Internal Bridge", "Gap infill")
    }
}
