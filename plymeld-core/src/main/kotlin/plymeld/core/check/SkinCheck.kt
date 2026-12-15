package plymeld.core.check

import plymeld.core.SpiralSkin
import plymeld.geom.Polygon
import plymeld.mesh.TriangleSoup
import java.util.Locale

/**
 * Where a spiral skin's line must lie (GcodeCheck's rule): [off] the first point of the line, laid in the block of the object
 * named [obj] (the writer's `; object start` name; null outside every block), off the model's top in that object's cup, or null.
 */
fun interface SkinRule { fun off(obj: String?, x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): DoubleArray? }

/**
 * The pre-print check's rules for a spiral skin (plan.faces.sloped_top.technique = "spiral_skin", a prototype: SpiralSkin),
 * made from the MODEL (the object's parts as placed, [zBase] the bed's height in their frame: g-code Z = mesh Z - zBase) and
 * the config ([p], the nozzle's [tip]), never from what the slicer planned: the cup found again from them.
 *
 *  - [off]: a skin line (its g-code block: from its mark, `; ` + SpiralSkin.MARK, to the next feature, mark or layer) lies on
 *    the model's top in the cup, within [tolMm] (the slicing resolution and the file's rounding), all along it;
 *  - [check]:
 *     - the head: at every skin move, the plastic printed before it under the head (CurvedCheck.headWorst, the head's box, over
 *       every object's lines on a plate) is less than the nozzle's height above the tip, and the top under the skin no steeper
 *       than the nozzle's angle (its cone);
 *     - over plastic: at every skin move, its object's flat layers under it already printed up to within the skin's thickness
 *       and two layers (a stretch laid before the body under it would lie on air);
 *     - no bare top: every point of the cup, but the strip of half a line inside its edge, lies within half a line (and
 *       [tolMm]) of a skin line, along the top;
 *     - nothing laid twice: no flat layer's line in the cup above the model's top less the skin's thickness (and [tolMm]); no
 *       skin line nearer another stretch of the skin than a line's width (less twice [tolMm]).
 *
 * The flat layers' own rules (ModelCheck) read the model with the cup held back ([clip]) and the skin's lines left out
 * ([withoutSkin]).
 */
class SkinCheck(parts: List<TriangleSoup>, private val zBase: Double, val p: SpiralSkin.Params, private val tip: CurvedCheck.Tip?,
                /** The flat layers' height (mm): the clip reads a layer's top from its middle. */ private val layerMm: Double) : SkinRule {
    /** The cup, in the parts' frame; why there is none, when the model has none. */
    private val found: Result<SpiralSkin.Cup> = runCatching { SpiralSkin.find(if (parts.size == 1) parts[0] else merged(parts), p) }
    val cup: SpiralSkin.Cup? get() = found.getOrNull()
    /** How far off the model's top a skin line may be (mm): the slicing resolution (a straight move against the top's curve) and the file's µm rounding. */
    val tolMm = p.tolMm + CurvedCheck.ON_SURFACE_MM

    /** The model's top at (x, y) in the g-code's frame (mm), NaN off it. */
    private fun top(x: Double, y: Double): Double = cup?.ts?.top(x, y)?.let { it - zBase } ?: Double.NaN

    /**
     * Whether the straight skin line (x0, y0, z0) -> (x1, y1, z1) (g-code frame) lies on the model's top in the cup within
     * [tolMm], at both ends and every [ZaaRule.ALONG_MM] between; the first point off it (x, y, z, the top there), or null.
     */
    /** A lone object's skin: its one cup, whatever block a line is in. */
    override fun off(obj: String?, x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): DoubleArray? = off(x0, y0, z0, x1, y1, z1)

    fun off(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double): DoubleArray? {
        val c = cup ?: return doubleArrayOf(x0, y0, z0, Double.NaN)
        val n = maxOf(1, Math.ceil(Math.hypot(x1 - x0, y1 - y0) / ZaaRule.ALONG_MM).toInt())
        for (i in 0..n) {
            val t = i.toDouble() / n
            val px = x0 + (x1 - x0) * t; val py = y0 + (y1 - y0) * t; val pz = z0 + (z1 - z0) * t
            val m = top(px, py)
            if (m.isNaN() || Math.abs(pz - m) > tolMm || !c.inside(px, py, tolMm)) return doubleArrayOf(px, py, pz, m)
        }
        return null
    }

    /** The flat layers' cut at [cutZ] (the parts' frame, a layer's middle) with the cup held back as the slicer holds it: for ModelCheck. */
    fun clip(cutZ: Double, loops: List<Polygon>): List<Polygon> {
        val c = cup ?: return loops
        val hole = c.hole(cutZ + layerMm / 2 + p.thicknessMm) ?: return loops
        return if (loops.isEmpty()) loops else plymeld.geom.Booleans.difference(loops, listOf(hole))
    }

    /** A skin line read back: its ends (g-code frame), its stage, its line index, and how far along the skin it starts (mm). */
    private class Seg(val x0: Double, val y0: Double, val z0: Double, val x1: Double, val y1: Double, val z1: Double, val stage: Int, val idx: Int, val along: Double)

    /**
     * The problems with the skin laid in g-code [text] ([lineOffset]: the file's line number of the text's first line, less
     * one). [mine]: on a plate, the object's own lines (by line index; null = every line): only its skin and its flat lines are
     * judged, while the head is read over everything printed before each of its skin moves, every object's.
     */
    fun check(text: String, lineOffset: Int = 0, mine: ((Int) -> Boolean)? = null): List<String> {
        val c = cup ?: return listOf("spiral skin: ${found.exceptionOrNull()?.message}")
        val problems = ArrayList<String>()
        val lines = text.lines()
        val all = skinLines(lines)
        val marked = if (mine == null) all else BooleanArray(all.size) { all[it] && mine(it) }
        val skin = ArrayList<Seg>(); val flat = ArrayList<DoubleArray>()
        // the moves, as GcodeCheck reads them
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var along = 0.0; var stage = -1
        for ((i, raw) in lines.withIndex()) {
            val l = raw.trim()
            if (l.startsWith("; " + SpiralSkin.MARK)) { stage = l.removePrefix("; " + SpiralSkin.MARK).trim().toIntOrNull() ?: -1; continue }
            val cmd = l.substringBefore(';').trim()
            if (!(cmd.startsWith("G0 ") || cmd.startsWith("G1 ") || cmd.startsWith("G2 ") || cmd.startsWith("G3 "))) continue
            val w = cmd.split(Regex("\\s+"))
            fun num(ch: Char) = w.drop(1).firstOrNull { it.isNotEmpty() && it[0] == ch }?.substring(1)?.toDoubleOrNull()
            val nx = num('X') ?: x; val ny = num('Y') ?: y; val nz = num('Z') ?: z; val e = num('E') ?: 0.0
            if (e > 0 && !x.isNaN() && (nx != x || ny != y)) {
                fun add(ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double) {
                    if (marked[i]) { skin += Seg(ax, ay, az, bx, by, bz, stage, i, along); along += Math.sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay) + (bz - az) * (bz - az)) }
                    else if (!all[i] && (mine == null || mine(i))) flat += doubleArrayOf(ax, ay, az, bx, by, bz, i.toDouble())
                }
                // an arc (G2, G3) as its chords, its Z shared out along them: read as one straight line, its chord cuts inside the
                // curve the plastic follows
                if (w[0] == "G2" || w[0] == "G3") {
                    val pts = ArrayList<Double>()
                    ModelCheck.arcChords(x, y, nx, ny, x + (num('I') ?: 0.0), y + (num('J') ?: 0.0), w[0] == "G2") { _, _, bx, by -> pts += bx; pts += by }
                    val n = pts.size / 2
                    var ax = x; var ay = y; var az = z
                    for (k in 0 until n) { val bz = z + (nz - z) * (k + 1) / n; add(ax, ay, az, pts[2 * k], pts[2 * k + 1], bz); ax = pts[2 * k]; ay = pts[2 * k + 1]; az = bz }
                } else add(x, y, z, nx, ny, nz)
            }
            x = nx; y = ny; z = nz
        }
        if (skin.isEmpty()) return listOf("spiral skin: the g-code lays no skin over the cup (no line marked '${SpiralSkin.MARK}')")
        fun at(i: Int) = "line ${i + 1 + lineOffset}"
        fun f(v: Double, d: Int) = String.format(Locale.ROOT, "%.${d}f", v)
        val w = p.lineMm
        // the head's box over what was printed before each skin move, and the top's slope against the nozzle's cone
        if (tip?.reach == null) problems += "spiral skin needs the nozzle's angle and height and the head's size of the tool printing it (${plymeld.model.NozzleCone.WHERE}): the head's clearance over the skin cannot be judged"
        else {
            CurvedCheck.headWorst(lines, tip.reach) { marked[it] }?.let { r ->
                if (r[3] >= tip.protrusionMm) problems += "spiral skin: with the nozzle at (${f(r[0], 2)}, ${f(r[1], 2)}) z ${f(r[2], 3)}, the head is over plastic ${f(r[3], 3)} mm higher, not under the nozzle height ${f(tip.protrusionMm, 3)} mm: the head could meet it (${at(r[4].toInt())})" }
            skin.firstOrNull { s -> val a = c.ts.slopeDeg(s.x1, s.y1); !a.isNaN() && a > tip.coneDeg + CurvedCheck.CONE_SLACK_DEG }?.let { s ->
                problems += "spiral skin: the top under the skin is ${f(c.ts.slopeDeg(s.x1, s.y1), 1)} deg steep at (${f(s.x1, 2)}, ${f(s.y1, 2)}), over the nozzle angle (${f(tip.coneDeg, 1)} deg): the nozzle's cone would meet it (${at(s.idx)})" }
        }
        // the skin over plastic: each skin move is laid once its object's flat layers under it are printed, up to within the
        // skin's thickness and two of their layers (the bead fills from their stepped top, a layer, to the model's top; a second
        // layer for a line of the layer below standing nearer than one of its own): a stretch laid before the body under it,
        // against an earlier layer, would lie on air
        run {
            val cs = BODY_CELL_MM
            val bx0 = skin.minOf { minOf(it.x0, it.x1) } - 1.0; val by0 = skin.minOf { minOf(it.y0, it.y1) } - 1.0
            val nx = Math.ceil((skin.maxOf { maxOf(it.x0, it.x1) } + 1.0 - bx0) / cs).toInt() + 1
            val ny = Math.ceil((skin.maxOf { maxOf(it.y0, it.y1) } + 1.0 - by0) / cs).toInt() + 1
            val body = FloatArray(nx * ny) { Float.NEGATIVE_INFINITY }
            fun lay(px: Double, py: Double, pz: Double) {
                val i = ((px - bx0) / cs).toInt(); val j = ((py - by0) / cs).toInt()
                if (i in 0 until nx && j in 0 until ny && pz > body[j * nx + i]) body[j * nx + i] = pz.toFloat()
            }
            fun under(px: Double, py: Double): Double {
                val i0 = ((px - bx0) / cs).toInt(); val j0 = ((py - by0) / cs).toInt()
                var best = Double.NEGATIVE_INFINITY
                for (j in j0 - 1..j0 + 1) for (i in i0 - 1..i0 + 1) if (i in 0 until nx && j in 0 until ny) best = maxOf(best, body[j * nx + i].toDouble())
                return best
            }
            val reach = p.thicknessMm + 2 * layerMm + tolMm
            var fi = 0
            for (s in skin) {
                while (fi < flat.size && flat[fi][6] < s.idx) {
                    val g = flat[fi]; val n = maxOf(1, Math.ceil(Math.hypot(g[3] - g[0], g[4] - g[1]) / (cs / 2)).toInt())
                    for (k in 0..n) { val t = k.toDouble() / n; lay(g[0] + (g[3] - g[0]) * t, g[1] + (g[4] - g[1]) * t, g[2] + (g[5] - g[2]) * t) }
                    fi++
                }
                val u = under(s.x1, s.y1)
                if (s.z1 - u > reach) {
                    problems += "spiral skin: laid over nothing printed: its line at (${f(s.x1, 2)}, ${f(s.y1, 2)}) z ${f(s.z1, 3)} has its object's layers under it printed " +
                        (if (u.isInfinite()) "nowhere near" else "up to z ${f(u, 3)} only") + ", more than the skin's thickness and two layers (${f(reach, 3)} mm) under it: laid before the body under it (${at(s.idx)})"
                    break
                }
            }
        }
        // the skin's lines by cell, for the nearest-line questions below
        val cell = maxOf(w, 1.0)
        val grid = HashMap<Long, MutableList<Int>>()
        fun key(i: Int, j: Int) = i.toLong() * 1_000_003L + j
        for ((k, s) in skin.withIndex()) {
            val i0 = Math.floor(minOf(s.x0, s.x1) / cell).toInt(); val i1 = Math.floor(maxOf(s.x0, s.x1) / cell).toInt()
            val j0 = Math.floor(minOf(s.y0, s.y1) / cell).toInt(); val j1 = Math.floor(maxOf(s.y0, s.y1) / cell).toInt()
            for (i in i0..i1) for (j in j0..j1) grid.getOrPut(key(i, j)) { ArrayList() } += k
        }
        /** The 3D distance from (px, py, pz) to skin line [k], and how far along the skin its nearest point is. */
        fun dist(k: Int, px: Double, py: Double, pz: Double, out: DoubleArray) {
            val s = skin[k]
            val dx = s.x1 - s.x0; val dy = s.y1 - s.y0; val dz = s.z1 - s.z0
            val l2 = dx * dx + dy * dy + dz * dz
            val t = if (l2 == 0.0) 0.0 else (((px - s.x0) * dx + (py - s.y0) * dy + (pz - s.z0) * dz) / l2).coerceIn(0.0, 1.0)
            val qx = s.x0 + t * dx - px; val qy = s.y0 + t * dy - py; val qz = s.z0 + t * dz - pz
            out[0] = Math.sqrt(qx * qx + qy * qy + qz * qz); out[1] = s.along + t * Math.sqrt(l2)
        }
        /** The nearest skin line to (px, py, pz) within [reach] (3D, mm) whose place along the skin [keep] accepts; its distance, or +inf. */
        fun nearest(px: Double, py: Double, pz: Double, reach: Double, keep: (Double) -> Boolean): Double {
            val r = Math.ceil(reach / cell).toInt()
            val i0 = Math.floor(px / cell).toInt(); val j0 = Math.floor(py / cell).toInt()
            var best = Double.POSITIVE_INFINITY
            val o = DoubleArray(2)
            for (i in i0 - r..i0 + r) for (j in j0 - r..j0 + r) grid[key(i, j)]?.forEach { k -> dist(k, px, py, pz, o); if (o[0] < best && keep(o[1])) best = o[0] }
            return best
        }
        // no bare top: the cup sampled every quarter line, but its edge's strip of half a line
        val step = w / 4
        val b = c.outline.bounds()
        var bare = 0; var bareAt: DoubleArray? = null
        var yy = b[1] / 1000.0
        while (yy <= b[3] / 1000.0) {
            var xx = b[0] / 1000.0
            while (xx <= b[2] / 1000.0) {
                if (c.inside(xx, yy) && c.arcAt(xx, yy) <= c.edgeArc(Math.atan2(yy - c.cy, xx - c.cx)) - w / 2) {
                    val m = top(xx, yy)
                    if (!m.isNaN() && nearest(xx, yy, m, w / 2 + tolMm) { true } > w / 2 + tolMm) { bare++; if (bareAt == null) bareAt = doubleArrayOf(xx, yy, m) }
                }
                xx += step
            }
            yy += step
        }
        bareAt?.let { problems += "spiral skin: the cup's top is bare at $bare points a quarter line apart (first at (${f(it[0], 2)}, ${f(it[1], 2)}) z ${f(it[2], 3)}): no skin line within half a line (${f(w / 2, 3)} mm) of it along the top" }
        // nothing laid twice: the flat layers under the skin held back by its thickness
        for (s in flat) {
            val n = maxOf(1, Math.ceil(Math.hypot(s[3] - s[0], s[4] - s[1]) / ZaaRule.ALONG_MM).toInt())
            var hit: DoubleArray? = null
            for (q in 0..n) {
                val t = q.toDouble() / n
                val px = s[0] + (s[3] - s[0]) * t; val py = s[1] + (s[4] - s[1]) * t; val pz = s[2] + (s[5] - s[2]) * t
                if (!c.inside(px, py)) continue
                val m = top(px, py)
                if (!m.isNaN() && pz > m - p.thicknessMm + tolMm) { hit = doubleArrayOf(px, py, pz, m); break }
            }
            hit?.let { h -> problems += "spiral skin: a flat layer's line in the cup at Z${f(h[2], 3)} at (${f(h[0], 2)}, ${f(h[1], 2)}), above the model's top there (${f(h[3], 3)}) less the skin's thickness (${f(p.thicknessMm, 3)} mm): it and the skin are laid in the same place (${at(s[6].toInt())})"; return problems }
        }
        // nothing laid twice: no skin line nearer another stretch of the skin than a line's width
        val near = w - 2 * tolMm
        for (s in skin) {
            val n = maxOf(1, Math.ceil(Math.hypot(s.x1 - s.x0, s.y1 - s.y0) / ZaaRule.ALONG_MM).toInt())
            val len = Math.sqrt((s.x1 - s.x0) * (s.x1 - s.x0) + (s.y1 - s.y0) * (s.y1 - s.y0) + (s.z1 - s.z0) * (s.z1 - s.z0))
            for (q in 0..n) {
                val t = q.toDouble() / n
                val px = s.x0 + (s.x1 - s.x0) * t; val py = s.y0 + (s.y1 - s.y0) * t; val pz = s.z0 + (s.z1 - s.z0) * t
                val a = s.along + t * len
                // the spiral's first turn, round its lowest point, comes closer than a line to the start by its nature (its points a line
                // out to 0.92 of a line from the turn inside): judged from a line and a half out, where the turn inside is a line away
                if (c.arcAt(px, py) < 1.5 * w) continue
                val d = nearest(px, py, pz, near) { b2 -> Math.abs(b2 - a) > 2 * w }
                if (d < near) { problems += "spiral skin: the skin laid twice: its line at (${f(px, 2)}, ${f(py, 2)}) z ${f(pz, 3)} lies ${f(d, 3)} mm from another stretch of it, under a line's width (${f(w, 3)} mm) (${at(s.idx)})"; return problems }
            }
        }
        return problems
    }

    companion object {
        /** The cell (mm) the body under the skin is read on: the highest flat line printed in it and its eight neighbors. plymeld's choice. */
        const val BODY_CELL_MM = 0.5

        /**
         * Which of g-code [lines] are a spiral skin's: from a mark (`; ` + SpiralSkin.MARK) to the next feature, mark, layer, or
         * object's block start or end (a skin is laid within its object's block; the next object's block may start without
         * naming its feature again).
         */
        fun skinLines(lines: List<String>): BooleanArray {
            val out = BooleanArray(lines.size)
            var on = false
            for ((i, raw) in lines.withIndex()) {
                val l = raw.trim()
                if (ends(l) || raw.startsWith(plymeld.gcode.KlipperWriter.OBJECT_START) || raw.startsWith(plymeld.gcode.KlipperWriter.OBJECT_END)) on = false
                if (l.startsWith("; " + SpiralSkin.MARK)) on = true
                out[i] = on
            }
            return out
        }

        /** Whether g-code line [l] (trimmed) ends a skin's block by itself: a layer change or a feature. */
        fun ends(l: String): Boolean = l.startsWith(";LAYER_CHANGE") || l.startsWith("; CHANGE_LAYER") || l.startsWith(";TYPE:") || l.startsWith("; FEATURE:")

        /** Which of g-code [lines] lie in the writer's blocks for the object named [name] (`; object start` .. `; object end`). */
        fun objectLines(lines: List<String>, name: String): BooleanArray {
            val out = BooleanArray(lines.size)
            var on = false
            for ((i, raw) in lines.withIndex()) {
                if (raw.startsWith(plymeld.gcode.KlipperWriter.OBJECT_START)) on = plymeld.core.IncrementalSlicer.namesObject(raw.removePrefix(plymeld.gcode.KlipperWriter.OBJECT_START), name)
                out[i] = on
                if (raw.startsWith(plymeld.gcode.KlipperWriter.OBJECT_END)) on = false
            }
            return out
        }

        /**
         * A plate's skins ([skins]: each object's name and its skin): a skin line lies on the model's top in the cup of the
         * object whose block it is in, never another's (a stretch laid in the wrong object's cup is refused); null for none.
         */
        fun byObject(skins: List<Pair<String, SkinCheck>>): SkinRule? = if (skins.isEmpty()) null else
            SkinRule { obj, x0, y0, z0, x1, y1, z1 ->
                val s = skins.firstOrNull { obj != null && plymeld.core.IncrementalSlicer.namesObject(obj, it.first) }?.second
                s?.off(x0, y0, z0, x1, y1, z1) ?: if (s == null) doubleArrayOf(x0, y0, z0, Double.NaN) else null }

        /** [text] with a spiral skin's printing moves made comments (its line count kept): the flat layers' text, for ModelCheck. */
        fun withoutSkin(text: String): String {
            val lines = text.lines()
            val marked = skinLines(lines)
            if (marked.none { it }) return text
            return lines.mapIndexed { i, l ->
                if (!marked[i]) l else { val c = l.substringBefore(';').trim()
                    if ((c.startsWith("G1 ") || c.startsWith("G2 ") || c.startsWith("G3 ")) && c.split(Regex("\\s+")).any { it.startsWith("E") }) "; spiral skin: $c" else l }
            }.joinToString("\n")
        }

        private fun merged(parts: List<TriangleSoup>): TriangleSoup = plymeld.core.IncrementalSlicer.merged(parts)
    }
}
