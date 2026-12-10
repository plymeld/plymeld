package plymeld.core.check

import plymeld.machine.NozzleHeat

/**
 * Every tool picked up hot and in time, read from the g-code alone (GcodeCheck's tool-heat rule): at each pickup (a `T<n>`
 * line in the body, its `M109 S<want> T<n>` after it) of a tool whose heater is known ([Rule.heaters]), the temperature the
 * file last set for it is at least the one waited for, and where that set was a rise (a reheat after a park), the print
 * time from the reheat to the pickup is at least the heater's time for the rise plus the hold ([Rule.holdS]).
 *
 * The print time is this reader's own estimate, independent of the writer's: each move's length (arcs along their arc, Z
 * too) over its feed rate, and every dwell (G4); a retraction standing still and the firmware's acceleration are left
 * out, so it runs short of the time printed rather than over. A tool's temperature set by the start template, or not at
 * all, before its first pickup is not known to have been reached: that pickup is counted, not judged (its M109 waits for
 * the rest). A set that repeats the value in force (the restore after a pause) is not a rise.
 */
object ToolHeatCheck {
    /** Each tool's (0-based) heater where known (a tool not listed is not judged) and the hold before a pickup (s). */
    class Rule(val heaters: Map<Int, NozzleHeat>, val holdS: Double)

    /** One problem: its 1-based line and what is wrong. */
    class Problem(val line: Int, val text: String)

    /**
     * [problems]; [holds]: the hold each judged reheat leaves before its pickup (s, the estimate's time less the heater's);
     * [firstPickups]: pickups of a tool whose temperature before was not known (not judged).
     */
    class Result(val problems: List<Problem>, val holds: List<Double>, val firstPickups: Int)

    private val WORD = Regex("\\s+")

    /** Reads [lines]; [isLayer] tells a layer's marker (the body starts at the first). */
    fun check(lines: Sequence<String>, rule: Rule, isLayer: (String) -> Boolean): Result {
        val problems = ArrayList<Problem>(); val holds = ArrayList<Double>(); var firstPickups = 0
        var t = 0.0
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var f = 0.0
        var tool = 0; var inBody = false
        // per tool: the temperature set in the body, the one before it, and when (s) it was set
        val set = HashMap<Int, Int>(); val before = HashMap<Int, Int>(); val setAt = HashMap<Int, Double>()
        var pickedLine = -1; var picked = -1; var pickedAt = 0.0
        for ((i, raw) in lines.withIndex()) {
            val l = raw.trim()
            if (!inBody && isLayer(l)) inBody = true
            val c = l.substringBefore(';').trim()
            if (c.isEmpty()) continue
            val w = c.split(WORD)
            fun num(ch: Char) = w.drop(1).firstOrNull { it.isNotEmpty() && it[0] == ch }?.substring(1)?.toDoubleOrNull()
            val cmd = w[0]
            when {
                cmd == "G0" || cmd == "G1" || cmd == "G2" || cmd == "G3" -> {
                    num('F')?.let { f = it }
                    val nx = num('X') ?: x; val ny = num('Y') ?: y; val nz = num('Z') ?: z
                    if (!x.isNaN() && !y.isNaN() && f > 0) {
                        val flat = if (cmd == "G2" || cmd == "G3") arcMm(x, y, nx, ny, num('I') ?: 0.0, num('J') ?: 0.0, cmd == "G2") else Math.hypot(nx - x, ny - y)
                        val dz = if (z.isNaN() || nz.isNaN()) 0.0 else nz - z
                        t += Math.hypot(flat, dz) / (f / 60)
                    }
                    x = nx; y = ny; z = nz
                }
                cmd == "G4" -> t += (num('P')?.let { it / 1000 } ?: 0.0) + (num('S') ?: 0.0)
                cmd.matches(Regex("T\\d+")) -> {
                    tool = cmd.substring(1).toInt()
                    if (inBody) { picked = tool; pickedLine = i + 1; pickedAt = t }
                    continue
                }
                cmd == "M104" || cmd == "M109" -> {
                    val n = num('T')?.toInt() ?: tool
                    val s = num('S')?.toInt() ?: continue
                    // the M109 right after a pickup: what the tool is waited for, judged before it is set
                    if (cmd == "M109" && n == picked) {
                        judge(n, s, pickedLine, pickedAt, rule, set, before, setAt, problems, holds) { firstPickups++ }
                        picked = -1
                    }
                    if (!inBody) continue
                    // waited for: the nozzle is there, nothing below it to rise from; set on the way: a change from the last
                    if (cmd == "M109") { set[n] = s; before[n] = s; setAt[n] = t }
                    else if (set[n] != s) { set[n]?.let { before[n] = it } ?: before.remove(n); set[n] = s; setAt[n] = t }
                }
            }
            if (cmd != "M109") picked = -1
        }
        return Result(problems, holds, firstPickups)
    }

    private fun judge(n: Int, want: Int, line: Int, at: Double, rule: Rule, set: Map<Int, Int>, before: Map<Int, Int>, setAt: Map<Int, Double>,
                      problems: MutableList<Problem>, holds: MutableList<Double>, unknown: () -> Unit) {
        val h = rule.heaters[n] ?: return
        val now = set[n]
        if (now == null) { unknown(); return }
        if (now < want) {
            problems += Problem(line, "T$n (tool ${n + 1}) picked up set to $now C, ${want - now} C below the $want C it prints at: not reheated before the change")
            return
        }
        val from = before[n]
        if (from == null) { unknown(); return }
        if (from >= now) return
        val lead = at - setAt.getValue(n)
        val heat = h.heatS((now - from).toDouble())
        holds += lead - heat
        if (lead + 1e-6 < heat + rule.holdS)
            problems += Problem(line, "T$n (tool ${n + 1}) reheated from $from C to $now C ${"%.1f".format(java.util.Locale.ROOT, lead)} s of printing before its pickup; " +
                "its heater takes ${"%.1f".format(java.util.Locale.ROOT, heat)} s for that and the hold is ${"%.0f".format(java.util.Locale.ROOT, rule.holdS)} s (plan.mechanism.tool_change.heat.hold): started too late")
    }

    /** The length (mm) of an arc from (x0, y0) to (x1, y1) about (x0 + i, y0 + j), clockwise for G2; a full circle where the ends meet. */
    fun arcMm(x0: Double, y0: Double, x1: Double, y1: Double, i: Double, j: Double, clockwise: Boolean): Double {
        val cx = x0 + i; val cy = y0 + j
        val a0 = Math.atan2(y0 - cy, x0 - cx); val a1 = Math.atan2(y1 - cy, x1 - cx)
        var sweep = if (clockwise) a0 - a1 else a1 - a0
        while (sweep <= 1e-12) sweep += 2 * Math.PI
        return Math.hypot(i, j) * sweep
    }
}
