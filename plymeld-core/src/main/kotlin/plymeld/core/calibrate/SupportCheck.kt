package plymeld.core.calibrate

import plymeld.geom.Polygons
import java.util.Locale

/**
 * Reads a support plate's g-code back ([SupportPlate]) and checks it against its specification, as the printer will run it.
 * Its reference is the [SupportSpec] and what it works out itself from the g-code's own lines, never the generator's paths:
 *
 *  - as many layers as the plate has, and nothing but its cells: the base, the labels, the pads, the purge tower where a
 *    second filament is laid; no other extrusion between the plate's first line and its last;
 *  - each pad's gap: from the top of its highest roof line to the bottom of the lowest pad line in front of its wall, against
 *    the gap its label names; its roof on as many layers as the settings lay, and nothing of its support above;
 *  - each pad's roof spacing: the distance between neighboring long roof lines on its top roof layer, against the spacing
 *    its label names (touching: the beads' contact);
 *  - each pad where specified, and its labels its own: every line of them inside the glyphs of its gap and its spacing, and
 *    the glyphs filled;
 *  - who lays what, and how: the pads, the support's body, and its roof each by its filament's tool, at its print
 *    temperature, waited for; the roof no faster than the interface's speed and, on its long lines, at it (held back only by
 *    the steady share), at the bead's plastic times its filament's flow ratio;
 *  - the part fan: off on the base's first layer, above it the fan of the filament in hand, or its overhang fan;
 *  - the base's size, its chamfer, and its first layer's temperature.
 *
 * Returns the problems (empty = the plate prints as specified).
 */
object SupportCheck {
    private class Move(val cell: String, val block: Int, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val zUm: Long, val e: Double,
                       val speed: Double, val accel: Double, val tool: Int, val tempC: Int?, val waited: Boolean, val fanPct: Double, val layer: Int) {
        val len get() = Math.hypot(x1 - x0, y1 - y0)
    }

    fun check(spec: SupportSpec, gcode: String): List<String> {
        val out = ArrayList<String>(); val once = HashSet<String>()
        fun bad(s: String) { if (out.size < 60) out += s }
        fun bad(key: String, s: String) { if (once.add(key)) bad(s) }
        val g = SupportGeometry
        val (moves, layers) = parse(gcode)
        if (layers != spec.layers) bad("$layers layers in the g-code, not ${spec.layers}")
        val part = spec.part; val h = spec.layerUm
        val byCell = moves.groupBy { it.cell }

        // the cells
        for (l in 0 until g.baseLayers) if (SupportPlate.baseCell(l) !in byCell) bad("no '${SupportPlate.baseCell(l)}' cell")
        for (p in spec.pads) if (SupportPlate.labelCell(p) !in byCell) bad("pad ${p.index + 1} has no label")
        val second = listOf(spec.body, spec.roof).any { it.spool != part.spool }
        if (second && SupportPlate.TOWER !in byCell) bad("no purge tower, and a second filament is laid")
        val own = (0 until g.baseLayers).map { SupportPlate.baseCell(it) } + spec.pads.map { SupportPlate.labelCell(it) } + (if (second) listOf(SupportPlate.TOWER) else emptyList())
        for ((c, ms) in byCell) if (c !in own && !Part.isPrimeLine(c) && padOf(c)?.let { (k, _) -> k in spec.pads.indices } != true) bad("${ms.size} extrusion move(s) in '$c', which the specification does not have")

        // the base
        val base = byCell[SupportPlate.baseCell(0)].orEmpty()
        if (base.isNotEmpty()) {
            val fw = part.settings.firstWidthMm()
            val x0 = base.minOf { minOf(it.x0, it.x1) } - fw / 2; val x1 = base.maxOf { maxOf(it.x0, it.x1) } + fw / 2
            val y0 = base.minOf { minOf(it.y0, it.y1) } - fw / 2; val y1 = base.maxOf { maxOf(it.y0, it.y1) } + fw / 2
            if (Math.abs(x0 - spec.originXUm / 1e3) > 0.03 || Math.abs(y0 - spec.originYUm / 1e3) > 0.03 || Math.abs(x1 - x0 - spec.baseW / 1e3) > 0.06 || Math.abs(y1 - y0 - spec.baseD / 1e3) > 0.06)
                bad("the base is ${f(x1 - x0, 2)} x ${f(y1 - y0, 2)} mm from (${f(x0, 2)}, ${f(y0, 2)}), not ${f(spec.baseW / 1e3, 2)} x ${f(spec.baseD / 1e3, 2)} from (${f(spec.originXUm / 1e3, 2)}, ${f(spec.originYUm / 1e3, 2)})")
            val cut = base.minOf { minOf(it.x0 - x0 + it.y0 - y0, it.x1 - x0 + it.y1 - y0) } - fw / 2 * Math.sqrt(2.0)
            if (Math.abs(cut - PlateMarks.CHAMFER / 1e3) > 0.06) bad("the base's front-left corner is cut ${f(cut, 2)} mm, not the ${f(PlateMarks.CHAMFER / 1e3, 1)} mm chamfer")
        }
        for (m in moves) {
            if (m.cell == SupportPlate.baseCell(0)) {
                if (m.tempC != part.settings.nozzleTempFirstC || !m.waited) bad("firsttemp", "the base's first layer at ${m.tempC} C${if (m.waited) "" else ", not waited for"}, not the first layer's ${part.settings.nozzleTempFirstC} C")
                if (m.fanPct > 0.5) bad("firstfan", "the part fan at ${f(m.fanPct, 0)} % on the first layer")
            }
            else if (m.layer > 0) {
                val fans = listOf(part, spec.body, spec.roof).filter { it.tool == m.tool }.flatMap { listOf(it.settings.fanMinPct, it.settings.overhangFanPct) }
                // (a fan command is one of 255 steps)
                if (fans.isNotEmpty() && fans.none { Math.abs(it - m.fanPct) < 0.5 }) bad("fan/${m.cell}", "'${m.cell}': the part fan at ${f(m.fanPct, 0)} %, not the filament's ${fans.distinct().joinToString(" or ") { f(it, 0) }} %")
            }
            if (m.layer < g.baseLayers) continue
            val who = padOf(m.cell)?.let { (_, feature) -> when (feature) { "support" -> spec.body; "support interface" -> spec.roof; else -> part } } ?: if (m.cell == SupportPlate.TOWER) null else part
            if (who != null && m.tool != who.tool) bad("tool/${m.cell}", "'${m.cell}' laid by tool ${m.tool + 1}, not tool ${who.tool + 1} (${who.filament})")
            else if (who != null && (m.tempC != who.tempC || !m.waited)) bad("temp/${m.cell}", "'${m.cell}' at ${m.tempC} C${if (m.waited) "" else ", not waited for"}, not ${who.tempC} C")
        }

        for (p in spec.pads) pad(spec, p, moves.filter { padOf(it.cell)?.first == p.index }, ::bad, ::bad)
        for (p in spec.pads) label(spec, p, byCell[SupportPlate.labelCell(p)].orEmpty(), ::bad)
        val top = moves.maxOfOrNull { it.zUm } ?: 0L
        if (top != spec.topZ) bad("the plate's top is at ${mm(top)} mm, not ${mm(spec.topZ)}")
        if (h <= 0) bad("no layer height")
        return out
    }

    private fun pad(spec: SupportSpec, p: SupportPad, mine: List<Move>, bad: (String) -> Unit, once: (String, String) -> Unit) {
        val name = "pad ${p.index + 1}"
        val s = spec.part.settings; val h = spec.layerUm
        val u = spec.underside(p).let { longArrayOf(it[0] + spec.originXUm, it[1] + spec.originYUm, it[2] + spec.originXUm, it[3] + spec.originYUm) }.map { it / 1e3 }
        val roof = mine.filter { it.cell.endsWith(" support interface") }; val body = mine.filter { it.cell.endsWith(" support") }
        val model = mine - roof.toSet() - body.toSet()
        // the pad: its lines in front of its wall (whose own lines lie behind the underside's back edge)
        val over = model.filter { minOf(it.y0, it.y1) < u[3] - 0.5 }
        if (over.isEmpty()) { bad("$name: nothing laid in front of its wall"); return }
        val low = over.minOf { it.zUm }
        val w = s.outerWallWidthUm / 1e3
        val at = listOf(over.minOf { minOf(it.x0, it.x1) } - w / 2, over.minOf { minOf(it.y0, it.y1) } - w / 2, over.maxOf { maxOf(it.x0, it.x1) } + w / 2)
        for ((k, what) in listOf("left", "front", "right").withIndex()) if (Math.abs(at[k] - u[k]) > 0.06) once("$name/$what", "$name: its $what edge at ${f(at[k], 2)} mm, not ${f(u[k], 2)}")
        if (low - h != spec.undersideUm) bad("$name: its underside at ${mm(low - h)} mm, not ${mm(spec.undersideUm)}")
        if (body.isEmpty()) bad("$name: no support under it")
        if (roof.isEmpty()) { bad("$name: no roof on its support"); return }
        // the gap: from the roof's top to the underside
        val roofTop = roof.maxOf { it.zUm }; val gap = low - h - roofTop
        if (gap != spec.gapUm(p)) bad("$name: ${mm(gap)} mm between its roof and its underside, and its label says ${spec.gapLabel(p)}")
        if (body.any { it.zUm > roofTop }) bad("$name: support laid above its roof")
        val onLayers = roof.map { it.zUm }.distinct().size
        if (onLayers != spec.roofLayers) bad("$name: its roof is $onLayers layer(s), not the ${spec.roofLayers} of plan.support.interface.top_layers")
        // the spacing: between neighboring long lines of the top roof layer, across their direction
        val long = roof.filter { it.zUm == roofTop && it.len > SupportGeometry.pad / 2e3 }
        if (long.size < 3) { bad("$name: ${long.size} long line(s) in its top roof layer, too few to read a spacing"); return }
        val a = long.first(); val nx = -(a.y1 - a.y0) / a.len; val ny = (a.x1 - a.x0) / a.len
        val rows = long.filter { Math.abs((it.x1 - it.x0) * nx + (it.y1 - it.y0) * ny) < 0.02 }.map { it.x0 * nx + it.y0 * ny }.sorted()
        val want = spec.pitchUm(p) / 1e3
        val off = rows.zipWithNext { q, r -> r - q }.firstOrNull { Math.abs(it - want) > 0.02 }
        if (off != null) bad("$name: its roof's lines ${f(off, 3)} mm from center to center, not ${f(want, 3)} (${p.spacingUm?.let { "${mm(it)} mm between them" } ?: "touching"}), and its label says ${spec.spacingLabel(p)}")
        // how the roof is laid: the interface's speed, held back only by the steady share (a line's own length)
        val r = spec.roof.settings; val fa = Math.PI * r.filamentDiameterMm * r.filamentDiameterMm / 4
        val ePerMm = spec.beadMm2(s.supportWidthUm, h) / fa * r.flowRatio
        for (b in roof.groupBy { it.block }.values) {
            val length = b.sumOf { it.len }; val m = b.first()
            val v = minOf(spec.roofSpeed, r.steadyShare?.let { Math.sqrt(m.accel * length * (1 - it)) } ?: Double.POSITIVE_INFINITY)
            if (Math.abs(m.speed - v) > maxOf(0.1, v * 0.01)) once("$name/speed", "$name: a roof line at ${f(m.speed, 1)} mm/s, not ${f(v, 1)}")
            val e = b.sumOf { it.e } / length
            if (Math.abs(e - ePerMm) > ePerMm * 0.02) once("$name/e", "$name: its roof's lines lay ${f(e, 5)} mm of filament per mm, not ${f(ePerMm, 5)}")
        }
    }

    /** Pad [p]'s labels read back: every line inside the glyphs of the gap and spacing it is to say, and those glyphs filled. */
    private fun label(spec: SupportSpec, p: SupportPad, ms: List<Move>, bad: (String) -> Unit) {
        if (ms.isEmpty()) return
        val glyphs = spec.labels(p)
        // (a glyph's hole is a polygon of its own: within an odd number of them is inside)
        fun covers(x: Long, y: Long) = glyphs.count { Polygons.contains(it, x, y) } % 2 == 1
        // (a coordinate is rounded in the file)
        fun inside(x: Double, y: Double) = Math.round(x * 1000).let { ux -> Math.round(y * 1000).let { uy ->
            listOf(0L to 0L, 20L to 0L, -20L to 0L, 0L to 20L, 0L to -20L).any { (dx, dy) -> covers(ux + dx, uy + dy) } } }
        val says = "'${spec.gapLabel(p)}' and '${spec.spacingLabel(p)}'"
        if (ms.any { m -> (0..4).any { t -> !inside(m.x0 + (m.x1 - m.x0) * t / 4, m.y0 + (m.y1 - m.y0) * t / 4) } }) { bad("pad ${p.index + 1}: its label has a line outside the glyphs of $says"); return }
        val b = longArrayOf(glyphs.minOf { it.bounds()[0] }, glyphs.minOf { it.bounds()[1] }, glyphs.maxOf { it.bounds()[2] }, glyphs.maxOf { it.bounds()[3] })
        val reach = spec.part.settings.outerWallWidthUm / 1e3
        var x = b[0]; while (x <= b[2]) { var y = b[1]; while (y <= b[3]) {
            if (covers(x, y) && ms.none { distance(it, x / 1e3, y / 1e3) <= reach }) { bad("pad ${p.index + 1}: its label leaves part of the glyphs of $says unlaid"); return }
            y += SAMPLE_UM }; x += SAMPLE_UM }
    }

    private const val SAMPLE_UM = 300L
    private fun distance(m: Move, x: Double, y: Double): Double {
        val dx = m.x1 - m.x0; val dy = m.y1 - m.y0; val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (((x - m.x0) * dx + (y - m.y0) * dy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(x - m.x0 - t * dx, y - m.y0 - t * dy)
    }

    private fun plymeld.model.SliceSettings.firstWidthMm() = firstLayerWidthUm / 1e3
    private val PAD = Regex("pad (\\d+) (.+)")
    /** The pad a cell's lines belong to (0-based) and their feature, or null. */
    fun padOf(cell: String): Pair<Int, String>? = PAD.matchEntire(cell)?.let { it.groupValues[1].toInt() - 1 to it.groupValues[2] }

    /**
     * Extrusion moves inside cells with the state they ran in (the tool in hand, its nozzle's target, and whether a wait to
     * that target came after it was set), and the number of layer markers. Extrusion outside every cell between the plate's
     * first cell and its last comes under the cell "(none)". Relative extrusion (M83).
     */
    private fun parse(gcode: String): Pair<List<Move>, Int> {
        val inCells = ArrayList<Move>(); val outside = ArrayList<Pair<Int, Move>>()
        var cell: String? = null; var block = 0; var closed = 0
        var x = Double.NaN; var y = Double.NaN; var zUm = 0L; var feed = 0.0; var accel = Double.NaN; var fan = 0.0; var tool = 0; var layer = -1
        val target = HashMap<Int, Int>(); val waited = HashMap<Int, Boolean>()
        for (raw in gcode.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith(";LAYER_CHANGE") || line.startsWith("; CHANGE_LAYER")) { layer++; continue }
            if (line.startsWith("; CELL: ")) { cell = line.removePrefix("; CELL: ").trim(); block++; continue }
            if (line == "; CELL END") { cell = null; closed++; continue }
            val words = line.substringBefore(';').trim().split(Regex("\\s+"))
            fun num(c: Char) = words.drop(1).firstOrNull { it.isNotEmpty() && it[0] == c }?.substring(1)?.toDoubleOrNull()
            when (val w = words[0]) {
                "G0", "G1" -> {
                    num('F')?.let { feed = it }
                    val nx = num('X') ?: x; val ny = num('Y') ?: y
                    num('Z')?.let { zUm = Math.round(it * 1000) }
                    val e = num('E') ?: 0.0
                    if (e > 0 && !x.isNaN() && (nx != x || ny != y)) {
                        val m = Move(cell ?: "(none)", block, x, y, nx, ny, zUm, e, feed / 60, accel, tool, target[tool], waited[tool] == true, fan, layer)
                        if (cell != null) inCells += m else outside += closed to m
                    }
                    x = nx; y = ny
                }
                "M204" -> num('S')?.let { accel = it }
                "SET_VELOCITY_LIMIT" -> words.firstOrNull { it.startsWith("ACCEL=") }?.let { accel = it.removePrefix("ACCEL=").toDouble() }
                "M104" -> { val t = num('T')?.toInt() ?: tool; num('S')?.toInt()?.let { if (target[t] != it) waited[t] = false; target[t] = it } }
                "M109" -> { val t = num('T')?.toInt() ?: tool; num('S')?.toInt()?.let { target[t] = it; waited[t] = true } }
                "M106" -> if (num('P') == null) fan = (num('S') ?: 255.0) / 255 * 100
                "M107" -> fan = 0.0
                else -> if (w.length >= 2 && w[0] == 'T' && w.drop(1).all { it.isDigit() }) tool = w.drop(1).toInt()
            }
        }
        return (inCells + outside.filter { (n, _) -> n in 1 until closed }.map { it.second }) to (layer + 1)
    }

    private fun mm(um: Long) = java.math.BigDecimal(um).movePointLeft(3).stripTrailingZeros().toPlainString()
    private fun f(v: Double, d: Int) = String.format(Locale.ROOT, "%.${d}f", v)
}
