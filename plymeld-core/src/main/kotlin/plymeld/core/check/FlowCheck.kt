package plymeld.core.check

import plymeld.model.Context
import plymeld.model.NozzleCone
import plymeld.model.Setup
import plymeld.model.SliceSettings
import java.util.Locale

/**
 * The pre-print check's flow rule: no line, the model's or the purge tower's, asks its filament for more plastic a second than
 * it melts. Read from the g-code as written, by its own reader: a move's plastic is the filament it feeds times the filament's
 * cross-section, its time its length at its feed rate. The limit is the filament's in the nozzle that lays it, less the buffer
 * kept unused (hardware.filament.<key>.melt.flow.max, plan.mechanism.motion.melt.buffer), as the lines are laid to.
 *
 * Plastic a retraction pulled back and a line's start returns (hardware.filament.retract.return.distance) was melted before:
 * as much as is still owed counts for nothing. What plymeld does not lay as a line (the start, tool change, and end g-code, before
 * the file's first line label or standing still) is not read. The one allowance is rounding: the file's of lengths, feeds, and
 * filament, and plymeld's of a line's width.
 */
object FlowCheck {
    /** The filament's cross-section (mm²) and the most it is to be asked for (mm³/s). */
    class Limit(val filamentMm2: Double, val mm3s: Double)

    /** Each tool's limit (by the file's T number), and [plate]'s, for a line laid before the file names a tool or by one not in [byTool]. */
    class Rule(val plate: Limit, val byTool: Map<Int, Limit> = emptyMap()) {
        companion object {
            /** The rule [setup]'s values give; where objects or parts on one tool have limits of their own, the highest of them. */
            fun of(setup: Setup): Rule {
                fun limit(c: Context) = SliceSettings.of(setup, c).let { Limit(Math.PI * it.filamentDiameterMm * it.filamentDiameterMm / 4, it.maxVolumetric) }
                val each = setup.objects.indices.flatMap { o -> listOf(Context(o)) + setup.objects[o].parts.indices.map { Context(o, it) } }
                return Rule(limit(Context()), each.mapNotNull { c -> NozzleCone.toolOf(setup, c)?.let { it to limit(c) } }.groupBy({ it.first }, { it.second }).mapValues { (_, l) -> l.maxBy { it.mm3s } })
            }
        }
    }

    /** What the file writes its numbers to: X, Y, and E in mm, a feed in mm/min; half of each is how far one may be off, so a length by a step of X and one of Y. */
    private const val XY_MM = 0.001
    private const val E_MM = 0.00001
    private const val F_MM_MIN = 1.0
    /** The grid a line's width is planned on (mm, plymeld.geom.Units); its speed is capped by the width so rounded. */
    private const val WIDTH_MM = 1.0 / plymeld.geom.Units.PER_MM

    private val WORD = Regex("\\s+")
    private val TOOL = Regex("T\\d+")

    /** A move of a line: [line] in the file, and the flow it asks for (mm³/s), read with the file's rounding in its favor, against its filament's [limit]. */
    class Ask(val line: Int, val flow: Double, val limit: Double, val feature: String, val z: Double, val mm2: Double, val speed: Double)

    /** What the file asks for: [most], the move nearest its filament's limit or furthest past it (null: no line in the file), and every move past it, [over]. */
    class Reading(val most: Ask?, val over: List<Ask>)

    fun read(text: String, r: Rule): Reading {
        val over = ArrayList<Ask>(); var top: Ask? = null
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var f = 0.0; var feature: String? = null; var limit = r.plate; var owed = 0.0; var w = Double.NaN
        for ((i, raw) in text.lineSequence().withIndex()) {
            val l = raw.trim()
            if (l.startsWith(";TYPE:") || l.startsWith("; FEATURE:")) { feature = l.substringAfter(':').trim(); continue }
            if (l.startsWith(";WIDTH:") || l.startsWith("; LINE_WIDTH:")) { w = l.substringAfter(':').trim().toDouble(); continue }
            val code = l.substringBefore(';').trim()
            if (TOOL.matches(code)) { limit = r.byTool[code.substring(1).toInt()] ?: r.plate; owed = 0.0; continue }
            if (!code.startsWith("G")) continue
            val c = code.split(WORD)
            val arc = c[0] == "G2" || c[0] == "G3"
            if (c[0] != "G0" && c[0] != "G1" && !arc) continue
            fun num(ch: Char) = c.drop(1).firstOrNull { it.isNotEmpty() && it[0] == ch }?.substring(1)?.toDoubleOrNull()
            val nx = num('X') ?: x; val ny = num('Y') ?: y; val e = num('E') ?: 0.0
            z = num('Z') ?: z; f = num('F') ?: f
            val mm = if (arc) ToolHeatCheck.arcMm(x, y, nx, ny, num('I') ?: 0.0, num('J') ?: 0.0, c[0] == "G2") else Math.hypot(nx - x, ny - y)
            if (e < 0) owed -= e
            else if (e > 0 && (mm.isNaN() || mm == 0.0)) owed = maxOf(0.0, owed - e)
            else if (e > 0 && feature != null && f > 0) {
                // the most its time allows, read with the file's rounding in its favor; what is past it, less what a retraction is still owed
                val most = limit.mm3s * (mm + XY_MM * Math.sqrt(2.0)) / ((f - F_MM_MIN / 2) / 60) / limit.filamentMm2
                val fed = e * (1 - if (w > 0) WIDTH_MM / 2 / w else 0.0) - E_MM / 2
                val returned = minOf(owed, maxOf(0.0, fed - most)); owed -= returned
                val share = (fed - returned) / most; val t = top
                if (share > 1 || t == null || share > t.flow / t.limit) {
                    val ask = Ask(i + 1, share * limit.mm3s, limit.mm3s, feature, z, e * limit.filamentMm2 / mm, f / 60)
                    if (t == null || share > t.flow / t.limit) top = ask
                    if (share > 1) over += ask
                }
            }
            x = nx; y = ny
        }
        return Reading(top, over)
    }

    /** What a file whose every line is within its limit asks for at most, for the check's summary; null where one is past it (a problem) or there is no line. */
    fun words(got: Reading): String? = got.most?.takeIf { got.over.isEmpty() }?.let { m ->
        "flow: every line within what its filament melts; the most asked for is ${n(m.flow, 1)} of ${n(m.limit, 1)} mm3/s (${m.feature} at z ${n(m.z, 2)})" }

    /** The problems of [text]'s lines by [r] ([problems]). */
    fun check(text: String, r: Rule): List<String> = problems(read(text, r))

    /** One problem, naming the line that asks for the most and how many do, by kind; none where every line is within its limit. */
    fun problems(got: Reading): List<String> {
        val over = got.over
        val o = got.most?.takeIf { over.isNotEmpty() } ?: return emptyList()
        return listOf("line ${o.line}: a line of ${o.feature} at z ${n(o.z, 3)} asks for ${n(o.flow, 2)} mm3/s (${n(o.mm2, 3)} mm2 at ${n(o.speed, 0)} mm/s), more than the ${n(o.limit, 2)} mm3/s its filament melts " +
            "(hardware.filament.<key>.melt.flow.max, less plan.mechanism.motion.melt.buffer)" + (if (over.size == 1) "" else
            ". ${over.size} moves do: " + over.groupBy { it.feature }.entries.sortedWith(compareBy({ -it.value.size }, { it.key })).joinToString { (k, v) -> "${v.size} of $k" }) +
            ". A line asked for more than melts is laid thin and holds badly")
    }

    private fun n(v: Double, d: Int) = String.format(Locale.ROOT, "%.${d}f", v)
}
