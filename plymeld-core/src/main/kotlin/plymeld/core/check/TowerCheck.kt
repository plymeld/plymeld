package plymeld.core.check

import plymeld.core.Feature
import plymeld.model.Setup
import plymeld.model.SliceSettings
import plymeld.model.bridgeSpanMm
import java.util.Locale

/**
 * The pre-print check's purge-tower rule: the tower is plastic like any other, and a line of it laid over nothing holds
 * neither itself nor what is laid on it. Read from the g-code as written, by its own reader (the tower's lines are outside
 * every object, and no other rule of the check reads them):
 *
 *  - a line's thickness is read from its plastic: what it pushes per mm is its cross-section, and with its stated width and
 *    the flow the config gives it, that is the height it is laid at (a tower layer may be thicker than the layer it is laid
 *    on, where the tower was left out of the layers before it). What lies under the line is the tower's lines topping nearest
 *    its bottom, within half its thickness; none there, nothing is under it. The first layer lies on the bed;
 *  - a point of a line is held where both edges of its bead, across the line, lie over a bead under it or within the
 *    filament's overhang step past one ([Rule.stepMm]; the two edges not necessarily over the same bead), as the
 *    support-standing rule reads support and as a layer of the model is held;
 *  - a line laid as a bridge ("Prime tower, bridge") is held over air too, where the stretch over air runs between two held
 *    places of it no further apart than the filament bridges ([Rule.spanMm]). A line not laid as one is not.
 *
 * Each layer's share of line area (length times width) that is not held is measured ([read]); a layer more than half over
 * nothing is laid mostly over air, and the file is refused ([check]).
 */
object TowerCheck {
    /**
     * What a tower line may rest on, and what its plastic is read by: [stepMm], the filament's overhang step
     * (plymeld.model.Overhang.stepMm); [spanMm], the longest span a bridge holds (hardware.filament.bridge.span.max, the
     * least of the print's filaments'; null: none set, any span); [flow], the plastic pushed over the bead's own
     * (the filament's flow ratio; one filament's for all, as what lies under a line is found within half its thickness, which a
     * few percent of plastic do not change), and [bridgeFlow] times that for a bridge (plan.layer.bridge.flow); [filamentMm2], the filament's
     * cross-section.
     */
    class Rule(val stepMm: Double, val spanMm: Double?, val flow: Double, val bridgeFlow: Double, val filamentMm2: Double) {
        companion object {
            /** The rule [setup]'s values give. */
            fun of(setup: Setup): Rule {
                val s = SliceSettings.of(setup)
                return Rule(s.overhang.stepMm, setup.bridgeSpanMm(), s.flowRatio, s.bridgeFlow, Math.PI * s.filamentDiameterMm * s.filamentDiameterMm / 4)
            }
        }
    }

    /**
     * One layer of the tower as the file lays it: its top [z], the first of its lines in the file ([line], from 1), the area of its lines
     * ([areaMm2], length times width) and how much of that lies over the tower's plastic under it ([overMm2]), is laid as a bridge
     * between two such places ([bridgedMm2]), or is not held ([unheldMm2]); [belowZ], the top of the highest tower layer under
     * it (NaN: none), and [belowMm2], that layer's own lines' area.
     */
    class Layer(val z: Double, val line: Int, val areaMm2: Double, val overMm2: Double, val bridgedMm2: Double, val belowZ: Double, val belowMm2: Double) {
        val unheldMm2: Double get() = areaMm2 - overMm2 - bridgedMm2
        /** The share of the layer's line area held: over the tower under it, or a bridge between two places that are. */
        val heldShare: Double get() = if (areaMm2 > 0) (overMm2 + bridgedMm2) / areaMm2 else 1.0
        /** More of the layer over nothing than held. */
        val overAir: Boolean get() = heldShare < 0.5
    }

    /** How long a piece of a line is read as one point (mm): half the step a 0.4 mm line may hang, a geometric resolution, not a print value. plymeld's choice. */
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
            var over = 0.0; var bridged = 0.0
            var from = 0
            while (from < ms.size) {
                var to = from + 1
                while (to < ms.size && ms[to].run == ms[from].run) to++
                // the run's pieces in turn: their lengths, and whether each is held by what is under it
                val len = ArrayList<Double>(); val held = ArrayList<Boolean>(); val of = ArrayList<Move>()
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
                        len += m.len / n; of += m
                        held += on == -1 || near(x + nx, y + ny) && near(x - nx, y - ny)
                    }
                }
                var i = 0
                while (i < len.size) {
                    if (held[i]) { over += len[i] * of[i].w; i++; continue }
                    // a stretch over air: a bridge where it is laid as one, starts and ends held, and is no longer than bridges
                    var e = i; var l = 0.0; var a = 0.0
                    while (e < len.size && !held[e]) { l += len[e]; a += len[e] * of[e].w; e++ }
                    if (i > 0 && e < len.size && (i until e).all { of[it].bridge } && (r.spanMm == null || l <= r.spanMm + ROUND_MM)) bridged += a
                    i = e
                }
                from = to
            }
            Layer(tops[k] / 1000.0, ms.minOf { it.line }, areas[k], over, bridged, if (k == 0) Double.NaN else tops[k - 1] / 1000.0, if (k == 0) 0.0 else areas[k - 1])
        }
    }

    /** The problems of [text]'s tower by [r]: one, naming the first layer laid mostly over air and how many are; none where every layer is held. */
    fun check(text: String, r: Rule): List<String> {
        val bad = read(text, r).filter { it.overAir }
        val l = bad.firstOrNull() ?: return emptyList()
        return listOf("line ${l.line}: the purge tower's layer at z ${f(l.z, 3)} is laid mostly over air: ${f(100 * (1 - l.heldShare), 0)} % of its lines (${f(l.unheldMm2, 1)} of ${f(l.areaMm2, 1)} mm2) " +
            "have no tower plastic under them within the filament's overhang step (${f(r.stepMm, 2)} mm), nor are they laid as a bridge between two places that do" +
            (if (r.spanMm == null) "" else " at most ${f(r.spanMm, 0)} mm apart (hardware.filament.bridge.span.max)") + "; " +
            (if (l.belowZ.isNaN()) "there is no tower under it" else "the tower's layer under it, at z ${f(l.belowZ, 3)}, holds ${f(l.belowMm2, 1)} mm2 of lines") +
            (if (bad.size > 1) ". ${bad.size} of the tower's layers are laid so, the last at z ${f(bad.last().z, 3)}" else "") +
            ". A tower laid so can break off while it prints")
    }

    private val WORD = Regex("\\s+")
    private val LABELS = setOf(Feature.TOWER.label, Feature.TOWER_BRIDGE.label)

    /** The tower's moves as [text] lays them (arcs in chords, ModelCheck.arcChords), each with the thickness its plastic gives. */
    private fun moves(text: String, r: Rule): List<Move> {
        val out = ArrayList<Move>()
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var w = 0.4; var feature = ""; var run = 0; var going = false
        for ((i, raw) in text.lineSequence().withIndex()) {
            val l = raw.trim()
            if (l.startsWith(";TYPE:") || l.startsWith("; FEATURE:")) { feature = l.substringAfter(':').trim(); going = false; continue }
            if (l.startsWith(";WIDTH:") || l.startsWith("; LINE_WIDTH:")) { w = l.substringAfter(':').trim().toDouble(); going = false; continue }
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
                val at = out.size
                fun add(ax: Double, ay: Double, bx: Double, by: Double, h: Double) { if (ax != bx || ay != by) out += Move(ax, ay, bx, by, w, z, h, feature == Feature.TOWER_BRIDGE.label, run, i + 1) }
                val len = if (!arc) Math.hypot(nx - x, ny - y) else ToolHeatCheck.arcMm(x, y, nx, ny, num('I') ?: 0.0, num('J') ?: 0.0, c[0] == "G2")
                // a move too short for the file's rounding of E to give its thickness takes the run's before it
                val h = if (len < 1.0 && at > 0 && out[at - 1].run == run) out[at - 1].h else thick(e * r.filamentMm2 / len / (r.flow * (if (feature == Feature.TOWER_BRIDGE.label) r.bridgeFlow else 1.0)), w)
                if (arc) ModelCheck.arcChords(x, y, nx, ny, x + (num('I') ?: 0.0), y + (num('J') ?: 0.0), c[0] == "G2") { ax, ay, bx, by -> add(ax, ay, bx, by, h) }
                else add(x, y, nx, ny, h)
            } else if (moved || e < 0) going = false
            x = nx; y = ny
        }
        return out
    }

    /** How thick a bead [w] wide is whose cross-section is [mm2]: the bead model's h (w - h (1 - pi/4)), solved for h. */
    private fun thick(mm2: Double, w: Double): Double {
        val k = 1 - Math.PI / 4
        val d = w * w - 4 * k * mm2
        return (w - Math.sqrt(maxOf(0.0, d))) / (2 * k)
    }

    private fun f(v: Double, d: Int) = String.format(Locale.ROOT, "%.${d}f", v)
}
