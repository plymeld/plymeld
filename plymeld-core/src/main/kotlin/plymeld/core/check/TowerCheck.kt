package plymeld.core.check

import plymeld.core.Feature
import plymeld.model.Context
import plymeld.model.NozzleCone
import plymeld.model.Setup
import plymeld.model.SliceSettings
import plymeld.model.bridgeSpanMm
import java.util.Locale

/**
 * The pre-print check's purge-tower rule: the tower is plastic like any other, and a line of it laid over nothing holds
 * neither itself nor what is laid on it. Read from the g-code as written, by its own reader (the tower's lines are outside
 * every object, and no other rule of the check reads them):
 *
 *  - a line's thickness is read from its plastic: what it pushes per mm (along most of what is laid without a stop, so a
 *    retraction's restore spread over its start does not count) is its cross-section, and with its stated width and
 *    the flow the config gives the filament of the tool that lays it, that is the height it is laid at (a tower layer may be thicker than the layer it is laid
 *    on, where the tower was left out of the layers before it). What lies under the line is the tower's lines topping nearest
 *    its bottom, within half its thickness, not the layer before it (a band laid every third layer, three times as thick,
 *    stands three layers down); none there, nothing is under it. The first layer lies on the bed;
 *  - a point of a line is held where both edges of its bead, across the line, lie over a bead under it or within the
 *    filament's overhang step past one ([Rule.stepMm]; the two edges not necessarily over the same bead), as the
 *    support-standing rule reads support and as a layer of the model is held;
 *  - a line laid as a bridge ("Prime tower, bridge") is held over air too, where the stretch over air runs between two held
 *    places of it no further apart than the filament bridges ([Rule.spanMm]). A line not laid as one is not;
 *  - a line's end coasted over is laid (as the model's lines are read, ModelCheck.layers): moves that push nothing, going on
 *    from the line at its own feed rate for no longer than the filament coasts ([Plastic.coastMm]) and followed by a retraction.
 *
 * What it cannot read is whether a change's purge is done before its first bridge: the file does not say how much a change
 * purges, nor how much of that the object took.
 *
 * Every line of the tower is held, or the file is refused ([check]). The one allowance is what this reading cannot tell: a
 * line is read in pieces at most [PIECE_MM] long, each as its middle point, so where a stretch over nothing starts and
 * where it ends are each known to half a piece, and a stretch is over nothing where it is longer than one.
 */
object TowerCheck {
    /**
     * What a line's plastic is read by, its own filament's: [flow], the plastic pushed over the bead's own (the filament's flow
     * ratio), and [bridgeFlow] times that for a bridge (plan.layer.bridge.flow); [filamentMm2], the filament's cross-section;
     * [coastMm], how much of a line's end before a retraction is laid with no filament pushed, by the pressure left in the nozzle
     * (hardware.filament.retract.coast.distance; 0: none).
     */
    class Plastic(val flow: Double, val bridgeFlow: Double, val filamentMm2: Double, val coastMm: Double = 0.0)

    /**
     * What a tower line may rest on, and what its plastic is read by: [stepMm], the filament's overhang step
     * (plymeld.model.Overhang.stepMm); [spanMm], the longest span a bridge holds (hardware.filament.bridge.span.max, the
     * least of the print's filaments'; null: none set, any span); [byTool], each tool's filament (by the file's T number), and
     * [plastic], that of a line laid before the file names a tool, or by one not in [byTool].
     */
    class Rule(val stepMm: Double, val spanMm: Double?, val plastic: Plastic, val byTool: Map<Int, Plastic> = emptyMap()) {
        companion object {
            /** The rule [setup]'s values give. */
            fun of(setup: Setup): Rule {
                fun plastic(c: Context) = SliceSettings.of(setup, c).let { Plastic(it.flowRatio, it.bridgeFlow, Math.PI * it.filamentDiameterMm * it.filamentDiameterMm / 4, it.coastMm ?: 0.0) }
                val each = setup.objects.indices.flatMap { o -> listOf(Context(o)) + setup.objects[o].parts.indices.map { Context(o, it) } }
                return Rule(SliceSettings.of(setup).overhang.stepMm, setup.bridgeSpanMm(), plastic(Context()),
                    each.mapNotNull { c -> NozzleCone.toolOf(setup, c)?.let { it to c } }.distinctBy { it.first }.associate { (t, c) -> t to plastic(c) })
            }
        }
    }

    /** A stretch of a tower line over nothing: where it starts (mm), its length, and the line in the file it starts on. */
    class Stretch(val x: Double, val y: Double, val mm: Double, val line: Int)

    /**
     * One layer of the tower as the file lays it: its top [z], the area of its lines ([areaMm2], length times width), how much
     * of that is laid as a bridge over air between two held places ([bridgedMm2], the longest [bridgeMm] long) or is not held ([unheldMm2]), in which
     * stretches ([unheld], in the file's order); [belowZ], the top of the highest tower layer under it (NaN: none), and [belowMm2], that layer's own lines' area.
     */
    class Layer(val z: Double, val areaMm2: Double, val bridgedMm2: Double, val bridgeMm: Double, val unheldMm2: Double, val unheld: List<Stretch>, val belowZ: Double, val belowMm2: Double) {
        /** The share of the layer's line area held: over the tower under it, or a bridge between two places that are. */
        val heldShare: Double get() = if (areaMm2 > 0) 1 - unheldMm2 / areaMm2 else 1.0
        /** The share of it right over the tower under it: neither over nothing nor a bridge. */
        val overShare: Double get() = if (areaMm2 > 0) 1 - (unheldMm2 + bridgedMm2) / areaMm2 else 1.0
    }

    /** The longest piece of a line read as one point (mm): half the step a 0.4 mm line may hang, a geometric resolution, not a print value; the shortest stretch over nothing this can tell. plymeld's choice. */
    private const val PIECE_MM = 0.1
    /** The file's rounding of X and Y (0.001 mm), a few times over (mm): the allowance on every reach. plymeld's choice. */
    private const val ROUND_MM = 0.005

    /** A tower move: its ends, its width, its layer's top, its thickness, whether it is laid as a bridge, its run (what is laid without a stop), and its line in the file. */
    private class Move(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val w: Double, val z: Double, val h: Double, val bridge: Boolean, val run: Int, val line: Int) {
        val len get() = Math.hypot(x1 - x0, y1 - y0)
    }

    /** The tower's layers in [text], bottom up; empty where it prints no tower. */
    fun read(text: String, r: Rule): List<Layer> {
        if (!text.contains(Feature.TOWER.label)) return emptyList()
        val byTop = moves(text, r).groupBy { Math.round(it.z * 1000) }.toSortedMap()
        val tops = byTop.keys.toLongArray()
        val grids = plymeld.core.Parallel.map(tops.size) { k -> val ms = byTop.getValue(tops[k])
            ModelCheck.Grid(ms.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1) }) to DoubleArray(ms.size) { ms[it].w / 2 } }
        val areas = tops.map { t -> byTop.getValue(t).sumOf { it.len * it.w } }
        /** The index of the tower layer whose top a line of thickness [h] topping at tops[[k]] is laid on; -1: the bed; null: nothing is there. */
        fun under(k: Int, h: Double): Int? {
            val bottom = tops[k] - h * 1000
            if (bottom <= h * 500) return -1
            return (0 until k).minByOrNull { Math.abs(tops[it] - bottom) }?.takeIf { Math.abs(tops[it] - bottom) <= h * 500 }
        }
        return plymeld.core.Parallel.map(tops.size) { k ->
            val ms = byTop.getValue(tops[k])
            var bridged = 0.0; var longest = 0.0; var bare = 0.0; val stretches = ArrayList<Stretch>()
            var from = 0
            while (from < ms.size) {
                var to = from + 1
                while (to < ms.size && ms[to].run == ms[from].run) to++
                // the run's pieces in turn: their lengths, and whether each is held by what is under it
                val len = ArrayList<Double>(); val held = ArrayList<Boolean>(); val of = ArrayList<Move>(); val share = ArrayList<Double>()
                for (m in ms.subList(from, to)) {
                    val on = under(k, m.h)
                    val n = maxOf(1, Math.ceil(m.len / PIECE_MM).toInt())
                    val g = on?.takeIf { it >= 0 }?.let { grids[it] }
                    val reach = if (g == null) 0.0 else g.second.max() + r.stepMm + ROUND_MM
                    val nx = -(m.y1 - m.y0) / m.len * m.w / 2; val ny = (m.x1 - m.x0) / m.len * m.w / 2
                    for (j in 0 until n) {
                        val t = (j + 0.5) / n
                        val x = m.x0 + (m.x1 - m.x0) * t; val y = m.y0 + (m.y1 - m.y0) * t
                        fun near(px: Double, py: Double) = g != null && g.first.nearest(px, py, reach, g.second) <= r.stepMm + ROUND_MM
                        len += m.len / n; of += m; share += j.toDouble() / n
                        held += on == -1 || near(x + nx, y + ny) && near(x - nx, y - ny)
                    }
                }
                var i = 0
                while (i < len.size) {
                    if (held[i]) { i++; continue }
                    // a stretch over air: a bridge where it is laid as one, starts and ends held, and is no longer than bridges
                    var e = i; var l = 0.0; var a = 0.0
                    while (e < len.size && !held[e]) { l += len[e]; a += len[e] * of[e].w; e++ }
                    if (i > 0 && e < len.size && (i until e).all { of[it].bridge } && (r.spanMm == null || l <= r.spanMm + ROUND_MM)) { bridged += a; longest = maxOf(longest, l) }
                    else if (l > PIECE_MM + ROUND_MM) {
                        bare += a
                        stretches += of[i].let { m -> Stretch(m.x0 + (m.x1 - m.x0) * share[i], m.y0 + (m.y1 - m.y0) * share[i], l, m.line) }
                    }
                    i = e
                }
                from = to
            }
            Layer(tops[k] / 1000.0, areas[k], bridged, longest, bare, stretches, if (k == 0) Double.NaN else tops[k - 1] / 1000.0, if (k == 0) 0.0 else areas[k - 1])
        }
    }

    /** The problems of [text]'s tower by [r]: one, naming the first layer with a line over nothing and how many have one; none where every line is held. */
    fun check(text: String, r: Rule): List<String> = problems(read(text, r), r)

    /**
     * What a check that found every line held says of the tower's [layers]: how many were read, and the one with the least of its line
     * area (length times width, each line's whole) over the tower under it, its edges within [r]'s step of a bead there, with its longest bridge, measured along
     * the line between the places so held (each up to a step past the edge of the plastic under it); null where there is no tower, or a line of it is over nothing ([problems] says so).
     */
    fun words(layers: List<Layer>, r: Rule): String? {
        if (layers.isEmpty() || layers.any { it.unheld.isNotEmpty() }) return null
        val l = layers.minBy { it.overShare }
        return "purge tower: every line of its ${layers.size} layers is held, none over nothing; " +
            if (l.bridgedMm2 == 0.0) "all of it lies on the tower under it"
            else "the layer with the least on the tower under it is z ${f(l.z, 3)}: ${f(100 * l.overShare, 0)} % of its line area (length times width) within the overhang step (${f(r.stepMm, 2)} mm) of plastic under it, " +
                "the rest bridges, the longest ${f(l.bridgeMm, 1)} mm between the places so held (up to ${f(2 * r.stepMm, 2)} mm more between the edges of that plastic)"
    }

    /** The problems of a tower's [layers] ([read]), as [check] says them. */
    fun problems(layers: List<Layer>, r: Rule): List<String> {
        val bad = layers.filter { it.unheld.isNotEmpty() }
        val l = bad.firstOrNull() ?: return emptyList()
        val longest = l.unheld.maxBy { it.mm }
        return listOf("line ${l.unheld.first().line}: the purge tower's layer at z ${f(l.z, 3)} has ${f(l.unheld.sumOf { it.mm }, 1)} mm of line over nothing (${f(l.unheldMm2, 1)} of its ${f(l.areaMm2, 1)} mm2), " +
            "the longest stretch ${f(longest.mm, 1)} mm from X${f(longest.x, 2)} Y${f(longest.y, 2)}: no tower plastic lies under it within the filament's overhang step (${f(r.stepMm, 2)} mm), and it is not laid as a bridge between two places that have it" +
            (if (r.spanMm == null) "" else " at most ${f(r.spanMm, 0)} mm apart (hardware.filament.bridge.span.max)") + ". " +
            (if (l.belowZ.isNaN()) "There is no tower under it" else "The tower's layer under it, at z ${f(l.belowZ, 3)}, holds ${f(l.belowMm2, 1)} mm2 of lines") +
            (if (bad.size > 1) ". ${bad.size} of the tower's layers have such a line, the last at z ${f(bad.last().z, 3)}" else "") +
            ". A tower laid so can break off while it prints")
    }

    private val WORD = Regex("\\s+")
    private val TOOL = Regex("T\\d+")
    private val LABELS = setOf(Feature.TOWER.label, Feature.TOWER_BRIDGE.label)

    /** The tower's moves as [text] lays them (arcs in chords, ModelCheck.arcChords), each with the thickness its plastic gives. */
    private fun moves(text: String, r: Rule): List<Move> {
        val out = ArrayList<Move>()
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var w = 0.4; var feature = ""; var run = 0; var going = false; var p = r.plastic
        // the moves since the line just laid that push nothing: its coasted end, if a retraction comes before they are longer than one
        val dry = ArrayList<Move>()
        for ((i, raw) in text.lineSequence().withIndex()) {
            val l = raw.trim()
            if (l.startsWith(";TYPE:") || l.startsWith("; FEATURE:")) { feature = l.substringAfter(':').trim(); going = false; continue }
            if (l.startsWith(";WIDTH:") || l.startsWith("; LINE_WIDTH:")) { w = l.substringAfter(':').trim().toDouble(); going = false; continue }
            if (TOOL.matches(l.substringBefore(';').trim())) { p = r.byTool[l.substringBefore(';').trim().substring(1).toInt()] ?: r.plastic; going = false; continue }
            if (!l.startsWith("G")) continue
            val c = l.substringBefore(';').trim().split(WORD)
            val arc = c[0] == "G2" || c[0] == "G3"
            if (c[0] != "G0" && c[0] != "G1" && !arc) continue
            fun num(ch: Char) = c.drop(1).firstOrNull { it.isNotEmpty() && it[0] == ch }?.substring(1)?.toDoubleOrNull()
            val nx = num('X') ?: x; val ny = num('Y') ?: y; val e = num('E') ?: 0.0
            z = num('Z') ?: z
            val moved = nx != x || ny != y || arc
            if (e > 0 && moved && !x.isNaN() && feature in LABELS) {
                if (!going) { run++; going = true }
                dry.clear()
                fun add(ax: Double, ay: Double, bx: Double, by: Double, h: Double) { if (ax != bx || ay != by) out += Move(ax, ay, bx, by, w, z, h, feature == Feature.TOWER_BRIDGE.label, run, i + 1) }
                val len = if (!arc) Math.hypot(nx - x, ny - y) else ToolHeatCheck.arcMm(x, y, nx, ny, num('I') ?: 0.0, num('J') ?: 0.0, c[0] == "G2")
                val h = thick(e * p.filamentMm2 / len / (p.flow * (if (feature == Feature.TOWER_BRIDGE.label) p.bridgeFlow else 1.0)), w)
                if (arc) ModelCheck.arcChords(x, y, nx, ny, x + (num('I') ?: 0.0), y + (num('J') ?: 0.0), c[0] == "G2") { ax, ay, bx, by -> add(ax, ay, bx, by, h) }
                else add(x, y, nx, ny, h)
            } else {
                if (e < 0) { if (dry.isNotEmpty() && dry.sumOf { it.len } <= p.coastMm + ROUND_MM) out += dry; dry.clear() }
                else if (moved && e == 0.0 && !arc && num('F') == null && p.coastMm > 0 && (going || dry.isNotEmpty())) out.last().let { q -> dry += Move(x, y, nx, ny, q.w, q.z, q.h, q.bridge, q.run, i + 1) }
                else if (moved) dry.clear()
                if (moved || e < 0) going = false
            }
            x = nx; y = ny
        }
        // what is laid without a stop is laid at one thickness: the one half its length is at or under. A short move's is off by
        // the file's rounding of E, and a retraction's restore may be spread over the first moves
        return out.groupBy { it.run }.values.flatMap { ms ->
            val half = ms.sumOf { it.len } / 2; var sum = 0.0
            val h = ms.sortedBy { it.h }.first { sum += it.len; sum >= half }.h
            ms.map { Move(it.x0, it.y0, it.x1, it.y1, it.w, it.z, h, it.bridge, it.run, it.line) }
        }
    }

    /** How thick a bead [w] wide is whose cross-section is [mm2]: the bead model's h (w - h (1 - pi/4)), solved for h. */
    private fun thick(mm2: Double, w: Double): Double {
        val k = 1 - Math.PI / 4
        val d = w * w - 4 * k * mm2
        return (w - Math.sqrt(maxOf(0.0, d))) / (2 * k)
    }

    private fun f(v: Double, d: Int) = String.format(Locale.ROOT, "%.${d}f", v)
}
