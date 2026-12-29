package plymeld.core

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.geom.Polygon
import plymeld.geom.Polygons
import java.util.Locale

/**
 * An outer loop mitred into a part's tip that another part closes in leaves no hole at the tip (Walls.outerAsLaid). A part
 * ending in a 40 deg tip, set in another part: its outer loop is mitred into the tip (sharper than 60 deg, down to
 * plan.layer.walls.corner.angle.min, 30 deg), and its bead, round, stops short of it, leaving a pocket about 0.22 mm
 * across, closed in by the other part's walls: a hole inside the walls, wider than the narrowest line between walls
 * (0.15 mm) and than the narrowest place a line is laid in. Read as its bead lays it there, the loop leaves the pocket to
 * the thin areas, which lay a line into it. Control: the same tip at the object's surface (no other part round it), where
 * the corner past the bead is the outline's, open to the outside: left as it was, the pocket as wide.
 */
class TipBetweenPartsTest : StringSpec({
    // the part: a wedge 8 mm long, its tip at the origin, 34 deg (the catalog's tip inside a second part); the object: a block round it
    val half = Math.tan(Math.toRadians(17.0)) * 8000
    val wedge = Polygon(longArrayOf(-8000, -Math.round(half), 0, 0, -8000, Math.round(half)))
    val block = Polygon(longArrayOf(-8000, -5000, 4000, -5000, 4000, 5000, -8000, 5000))

    /** The widest disc of the wedge near its tip that no line of its walls covers (mm), its edge closing it in. */
    fun pocket(surface: List<Polygon>?, cornerMinDeg: Double = 30.0): Double {
        val w = Walls.arachne(listOf(wedge), 3, 440, 440, 80, 300, 150, 2.0, 300, cornerMinDeg, 60.0, toleranceUm = 12, endOverlap = 0.25,
            maxBeadUm = 880, surface = surface)
        val lines = w.center.map { it.xy to it.widths } + w.walls.flatMapIndexed { k, lv -> lv.mapIndexed { li, p ->
            (p.xy + longArrayOf(p.x(0), p.y(0))) to ((w.widthsOf(k, li) ?: LongArray(p.size) { 440L }).let { it + it[0] }) } }
        // a 10 um grid over the tip's last 1.5 mm: 0 outside the wedge, 1 covered by a bead, 2 bare
        val step = 10; val nx = 150; val ny = 120
        val st = ByteArray(nx * ny)
        for (j in 0 until ny) for (i in 0 until nx) {
            val x = -1500 + (i + 0.5) * step; val y = -600 + (j + 0.5) * step
            if (!Polygons.contains(wedge, Math.round(x), Math.round(y))) continue
            val cov = lines.any { (xy, ws) -> (0 until xy.size / 2 - 1).any { m ->
                val qx = xy[2 * m].toDouble(); val qy = xy[2 * m + 1].toDouble(); val dx = xy[2 * m + 2] - qx; val dy = xy[2 * m + 3] - qy
                val l2 = dx * dx + dy * dy; val t = if (l2 == 0.0) 0.0 else (((x - qx) * dx + (y - qy) * dy) / l2).coerceIn(0.0, 1.0)
                Math.hypot(x - qx - t * dx, y - qy - t * dy) <= (ws[m] + (ws[m + 1] - ws[m]) * t) / 2.0 } }
            st[j * nx + i] = if (cov) 1 else 2
        }
        var far = 0.0
        for (q in st.indices) if (st[q] == 2.toByte()) {
            val i = q % nx; val j = q / nx
            var d2 = Int.MAX_VALUE
            for (b in 0 until ny) for (a in 0 until nx) if (st[b * nx + a] != 2.toByte()) d2 = minOf(d2, (a - i) * (a - i) + (b - j) * (b - j))
            far = maxOf(far, Math.sqrt(d2.toDouble()) * step)
        }
        return 2 * far / 1000
    }

    "a part's tip inside another part: no pocket at the tip wider than a line's floor; control: the tip at the surface, the pocket left" {
        val between = pocket(listOf(block))
        val atSurface = pocket(null)
        val beveled = pocket(listOf(block), 60.0)
        println(String.format(Locale.ROOT, "tip between parts: widest bare %.3f mm; at the surface (control) %.3f mm; beveled (corner.angle.min 60) %.3f mm", between, atSurface, beveled))
        (between < 0.15) shouldBe true
        (atSurface > 0.18) shouldBe true
    }
    "the object's surface shrunk once for all its parts gives the same walls; control: another surface's, other walls" {
        fun walls(inset: ((Long) -> List<Polygon>)?) = Walls.arachne(listOf(wedge), 3, 440, 440, 80, 300, 150, 2.0, 300, 30.0, 60.0,
            toleranceUm = 12, endOverlap = 0.25, maxBeadUm = 880, surface = listOf(block), surfaceInset = inset)
            .let { w -> listOf(w.walls.map { l -> l.map { it.xy.toList() } }, w.inner.map { it.xy.toList() }, w.center.map { it.xy.toList() to it.widths.toList() }) }
        val kept = Walls.Insets(listOf(listOf(block)))
        repeat(2) { walls { d -> kept.at(0, d) } shouldBe walls(null) }
        val other = Walls.Insets(listOf(listOf(wedge)))
        (walls { d -> other.at(0, d) } == walls(null)) shouldBe false
    }
})
