package plymeld.printer

import java.util.Locale

/** One reading of one nozzle: seconds from the trace's start, the tool (1-based), its actual and target temperatures in C. */
data class HeatSample(val tS: Double, val tool: Int, val actualC: Double, val targetC: Double)

/** A heat trace as a CSV file: `t_s,tool,actual_c,target_c`, one reading a line, the header first. */
object HeatTrace {
    const val HEADER = "t_s,tool,actual_c,target_c"

    fun toCsv(samples: List<HeatSample>): String = buildString {
        appendLine(HEADER)
        for (s in samples) appendLine("${n(s.tS)},${s.tool},${n(s.actualC)},${n(s.targetC)}")
    }

    fun fromCsv(text: String, source: String = "the trace"): List<HeatSample> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        require(lines.isNotEmpty() && lines[0] == HEADER) { "$source does not start with the header '$HEADER'" }
        return lines.drop(1).mapIndexed { i, l ->
            val f = l.split(',')
            fun d(k: Int) = f.getOrNull(k)?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: throw IllegalArgumentException("$source line ${i + 2}: '$l' is not t_s,tool,actual_c,target_c in numbers")
            val tool = d(1)
            require(tool >= 1 && tool == Math.floor(tool)) { "$source line ${i + 2}: the tool is counted from 1 (got ${f[1]})" }
            HeatSample(d(0), tool.toInt(), d(2), d(3))
        }
    }

    private fun n(v: Double) = java.math.BigDecimal(v).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
}

/**
 * A nozzle's heat-up and cool-down fitted to a trace (the model of plymeld.machine.NozzleHeat: a rise of R degrees takes
 * `lag + R / rise`, a fall of R takes `R / cool`), each event read from where its target was changed:
 *
 *  - a heat (the target raised): it starts at the reading before the change (the change came after it: the time counted
 *    is never short) from that reading's temperature, and ends at the first reading within [withinC] of the new target.
 *    The rise is the least-squares slope of temperature against time over the readings between the two (the heater's
 *    straight run), and the lag is the most any reading of the event, its end included at the full rise, lags that line:
 *    the model's time to the target is never less than any event took;
 *  - a cool (the target lowered): the fall to the first reading within [withinC] of the new target, over its time; one
 *    that does not get there before the next change or the trace's end counts to its last reading.
 *
 * Over several events: the slowest rise, the longest lag, the slowest cool.
 */
object HeatFit {
    class Fit(val tool: Int, val riseCps: Double, val lagS: Double, val coolCps: Double, val heats: Int, val cools: Int) {
        fun words(): String = "tool $tool: heats at ${n(riseCps)} C/s after ${n(lagS)} s, cools at ${n(coolCps)} C/s ($heats heat(s), $cools cool(s) read)"
        private fun n(v: Double) = "%.2f".format(Locale.ROOT, v)
    }

    /** Each tool's fit, in tool order; a tool whose trace has no heat or no cool to read is refused with why. */
    fun fit(samples: List<HeatSample>, withinC: Double): List<Fit> {
        require(withinC > 0 && withinC.isFinite()) { "the band within the target is more than 0 C (got $withinC)" }
        val byTool = samples.groupBy { it.tool }.toSortedMap()
        require(byTool.isNotEmpty()) { "the trace has no readings" }
        return byTool.map { (tool, raw) -> fitOne(tool, raw.sortedBy { it.tS }, withinC) }
    }

    private fun fitOne(tool: Int, s: List<HeatSample>, within: Double): Fit {
        val rises = ArrayList<Double>(); val lags = ArrayList<Double>(); val cools = ArrayList<Double>()
        var k = 1
        while (k < s.size) {
            if (s[k].targetC == s[k - 1].targetC) { k++; continue }
            val start = s[k - 1]; val target = s[k].targetC
            var end = k
            while (end + 1 < s.size && s[end + 1].targetC == target) end++
            val ev = s.subList(k, end + 1)
            if (target > start.actualC + within) {
                val reached = ev.indexOfFirst { it.actualC >= target - within }
                val upTo = if (reached < 0) ev else ev.subList(0, reached + 1)
                val run = upTo.filter { it.actualC > start.actualC + within && it.actualC < target - within }
                if (reached >= 0 && run.size >= 2) {
                    val rise = slope(run.map { it.tS - start.tS }, run.map { it.actualC - start.actualC })
                    if (rise > 0) {
                        rises += rise
                        val full = target - start.actualC
                        lags += maxOf(0.0, upTo.dropLast(1).maxOfOrNull { (it.tS - start.tS) - (it.actualC - start.actualC) / rise } ?: 0.0,
                            (upTo.last().tS - start.tS) - full / rise)
                    }
                }
            } else if (target < start.actualC - within) {
                val reached = ev.indexOfFirst { it.actualC <= target + within }
                val last = if (reached < 0) ev.last() else ev[reached]
                val fall = start.actualC - last.actualC; val dt = last.tS - start.tS
                if (fall > within && dt > 0) cools += fall / dt
            }
            k = end + 1
        }
        require(rises.isNotEmpty()) { "tool $tool: the trace has no heat to read (a target raised, the nozzle reaching it, with two readings or more on the way)" }
        require(cools.isNotEmpty()) { "tool $tool: the trace has no cool to read (a target lowered and the nozzle falling)" }
        return Fit(tool, rises.min(), lags.max(), cools.min(), rises.size, cools.size)
    }

    /** The least-squares slope of y on x. */
    private fun slope(x: List<Double>, y: List<Double>): Double {
        val mx = x.average(); val my = y.average()
        var num = 0.0; var den = 0.0
        for (i in x.indices) { num += (x[i] - mx) * (y[i] - my); den += (x[i] - mx) * (x[i] - mx) }
        return if (den == 0.0) 0.0 else num / den
    }
}

/**
 * The measurement of `plymeld printer heat`: each tool in turn heated to [toC], cooled to [fromC], and heated to [toC]
 * again, waiting at each step until it is within [withinC] and then [settleS] more seconds, reading the printer's state
 * every [everyS] seconds; its target as found is set back at the end, whatever happens. [now] and [sleep] are the
 * clock (seconds), injected so a test runs a simulated heater without waiting. Refused while the printer prints.
 */
class HeatMeasure(private val p: Printer, private val fromC: Int, private val toC: Int, private val withinC: Double,
                  private val everyS: Double, private val settleS: Double, private val timeoutS: Double,
                  private val now: () -> Double, private val sleep: (Double) -> Unit, private val say: (String) -> Unit) {
    init {
        require(toC > fromC) { "the heat goes from a lower temperature to a higher one (got from $fromC C to $toC C)" }
        require(everyS > 0 && settleS >= 0 && timeoutS > 0) { "the reading interval and the time-out are more than 0 s, the settle 0 s or more" }
    }

    /** What [p] can be measured by: setting a nozzle's temperature and reading the state. */
    fun check() {
        if (!p.can(Capability.STATE)) p.refuse(Capability.STATE)
        if (!p.can(Capability.SET_NOZZLE_TEMPERATURE)) p.refuse(Capability.SET_NOZZLE_TEMPERATURE)
    }

    /** The trace of [tools] (1-based), measured one after another. */
    fun run(tools: List<Int>): List<HeatSample> {
        check()
        val first = p.state()
        if (first.status == Status.PRINTING || first.status == Status.PAUSED)
            throw IllegalStateException("printer '${p.key}' is ${first.status.words}: a heat measurement sets its nozzles' temperatures, so it waits for an idle printer")
        val t0 = now()
        val out = ArrayList<HeatSample>()
        for (tool in tools) {
            val was = heater(first, tool).targetC.orNull ?: 0.0
            try {
                step(tool, toC, up = true, t0, out)
                step(tool, fromC, up = false, t0, out)
                step(tool, toC, up = true, t0, out)
            } finally {
                say(p.setNozzleTemperature(tool, Math.round(was).toInt()) + " (tool $tool's target as found)")
            }
        }
        return out
    }

    private fun heater(s: PrinterState, tool: Int): Heater = s.nozzles.getOrNull(tool - 1)
        ?: throw IllegalStateException("printer '${p.key}' reports ${s.nozzles.size} nozzle(s) in its state, not tool $tool's")

    private fun step(tool: Int, c: Int, up: Boolean, t0: Double, out: MutableList<HeatSample>) {
        say(p.setNozzleTemperature(tool, c) + " (tool $tool to $c C)")
        val start = now(); var there: Double? = null
        while (true) {
            val h = heater(p.state(), tool)
            val a = h.actualC.orNull ?: throw IllegalStateException("printer '${p.key}' does not report tool $tool's temperature")
            val tgt = h.targetC.orNull ?: c.toDouble()
            val t = now()
            out += HeatSample(t - t0, tool, a, tgt)
            if (there == null && (if (up) a >= c - withinC else a <= c + withinC)) there = t
            if (there != null && t - there >= settleS) return
            if (t - start > timeoutS) throw IllegalStateException("tool $tool did not get within $withinC C of $c C in ${"%.0f".format(Locale.ROOT, timeoutS)} s (at ${"%.1f".format(Locale.ROOT, a)} C): stopped")
            sleep(everyS)
        }
    }

    companion object {
        /**
         * The printer's state read every [everyS] seconds while a heat program prints (for a printer plymeld cannot set a
         * temperature on: it prints [program] instead): waits up to [timeoutS] for it to start printing, then reads every
         * nozzle until it stops.
         */
        fun watch(p: Printer, everyS: Double, timeoutS: Double, now: () -> Double, sleep: (Double) -> Unit, say: (String) -> Unit): List<HeatSample> {
            if (!p.can(Capability.STATE)) p.refuse(Capability.STATE)
            val t0 = now(); val out = ArrayList<HeatSample>(); var printing = false
            say("reading printer '${p.key}' every ${everyS} s; start the heat program on it")
            while (true) {
                val s = p.state(); val t = now()
                if (s.status == Status.PRINTING) printing = true
                else if (printing) { say("the printer is ${s.status.words}: reading stopped"); return out }
                else if (t - t0 > timeoutS) throw IllegalStateException("printer '${p.key}' did not start printing in ${"%.0f".format(Locale.ROOT, timeoutS)} s: nothing read")
                if (printing) s.nozzles.forEachIndexed { i, h ->
                    val a = h.actualC.orNull; val tgt = h.targetC.orNull
                    if (a != null && tgt != null) out += HeatSample(t - t0, i + 1, a, tgt)
                }
                sleep(everyS)
            }
        }

        /**
         * The heat program for a printer that runs it as a print: for each tool (1-based) heated to [toC] and held
         * [settleS] s, cooled to [fromC] for [coolS] s, heated to [toC] and held again; every nozzle off at the end. No move,
         * no extrusion. `M109` waits for the heat; the cool is a dwell (G4), as not every firmware's M109 waits for a fall.
         */
        fun program(tools: List<Int>, fromC: Int, toC: Int, settleS: Double, coolS: Double): String = buildString {
            appendLine("; plymeld printer heat: a heat program, no move and no extrusion; read it with plymeld printer heat --watch")
            appendLine("; each tool heated to $toC C, cooled to $fromC C for ${s(coolS)} s, heated to $toC C again")
            for (t in tools) {
                val i = t - 1
                appendLine("; tool $t")
                appendLine("M104 S$toC T$i"); appendLine("M109 S$toC T$i"); appendLine("G4 S${s(settleS)}")
                appendLine("M104 S$fromC T$i"); appendLine("G4 S${s(coolS)}")
                appendLine("M104 S$toC T$i"); appendLine("M109 S$toC T$i"); appendLine("G4 S${s(settleS)}")
                appendLine("M104 S0 T$i")
            }
        }
        private fun s(v: Double) = java.math.BigDecimal(v).setScale(0, java.math.RoundingMode.CEILING).toPlainString()
    }
}
