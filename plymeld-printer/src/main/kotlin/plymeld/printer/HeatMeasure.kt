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
 * A nozzle's heat-up fitted to a trace (the model of plymeld.machine.NozzleHeat: a rise of R degrees takes `lag + R / rise`),
 * from every heat to the trace's highest target (the printing temperature; a heat from cold to a lower target is not one
 * a parked tool makes):
 *
 *  - a heat (the target raised) starts at the reading before the change (the change came after it: the time counted is
 *    never short) from that reading's temperature, and ends at the first reading within [withinC] of the new target;
 *  - the rise is the slowest of the heats' least-squares slopes of temperature against time over the readings between
 *    their start and end (the heater's straight run);
 *  - the lag is the most any reading of any heat, its end included at the full rise, lags the line at that rise: the
 *    model's time to the target is never less than any heat took.
 *
 * Each heat is then given its time as read beside the model's for it, so the fit's error is stated: a second heat from
 * another temperature (the measurement makes one from halfway) shows whether one line holds over the range.
 *
 * Its cooling, given the temperature of the air around it (the room): Newton's law, the nozzle losing the same share of
 * its temperature above the room each second, read from every cool (the target lowered) over the readings after the
 * nozzle starts to fall and before it comes within [withinC] of the new target (its heater off): the share is the slope of
 * the logarithm of the temperature above the room against time, one slope for every cool, each its own start. The most the
 * model is off a reading is stated. The cooling only picks a parked tool's temperature, never when its reheat starts.
 */
object HeatFit {
    /** One heat as read: from [fromC] to [toC] in [readS] seconds, and the fitted model's time for it, [modelS]. */
    class Heat(val fromC: Double, val toC: Double, val readS: Double, val modelS: Double)

    /**
     * The cooling as read: the share of its temperature above [ambientC] lost each second, [lossPerS], from [readings]
     * readings between [fromC] and [toC]; the model at most [offC] off a reading.
     */
    class Cooling(val lossPerS: Double, val ambientC: Double, val readings: Int, val fromC: Double, val toC: Double, val offC: Double)

    class Fit(val tool: Int, val riseCps: Double, val lagS: Double, val heats: List<Heat>, val cooling: Cooling? = null) {
        /** The most the model's time runs over a heat read (it never runs under). */
        val overS: Double get() = heats.maxOf { it.modelS - it.readS }
        fun words(): String = "tool $tool: heats at ${n(riseCps)} C/s after ${n(lagS)} s; ${heats.size} heat(s) read: " +
            heats.joinToString { "${n1(it.fromC)} to ${n1(it.toC)} C in ${n1(it.readS)} s (modeled ${n1(it.modelS)} s)" } +
            "; the model's time at most ${n1(overS)} s over a heat read, never under" +
            (cooling?.let { c -> "; cools ${n3(c.lossPerS * 100)} %/s of its temperature above a ${n1(c.ambientC)} C room, read over ${c.readings} readings from ${n1(c.fromC)} to ${n1(c.toC)} C, the model at most ${n1(c.offC)} C off one" }
                ?: "; no cooling read")
        private fun n(v: Double) = "%.2f".format(Locale.ROOT, v)
        private fun n1(v: Double) = "%.1f".format(Locale.ROOT, v)
        private fun n3(v: Double) = "%.3f".format(Locale.ROOT, v)
    }

    /**
     * Each tool's fit, in tool order; a tool whose trace has no heat to read is refused with why. Its cooling is read where
     * [ambientC] (the room) is given and the trace has a cool to read.
     */
    fun fit(samples: List<HeatSample>, withinC: Double, ambientC: Double? = null): List<Fit> {
        require(withinC > 0 && withinC.isFinite()) { "the band within the target is more than 0 C (got $withinC)" }
        require(ambientC == null || ambientC.isFinite()) { "the room's temperature is a number (got $ambientC)" }
        val byTool = samples.groupBy { it.tool }.toSortedMap()
        require(byTool.isNotEmpty()) { "the trace has no readings" }
        return byTool.map { (tool, raw) ->
            val s = raw.sortedBy { it.tS }
            val f = fitOne(tool, s, withinC)
            if (ambientC == null) f else Fit(f.tool, f.riseCps, f.lagS, f.heats, cooling(s, withinC, ambientC))
        }
    }

    /** The cooling read from every cool of [s] toward [ambientC], or null with none to read (or none that falls). */
    private fun cooling(s: List<HeatSample>, within: Double, ambientC: Double): Cooling? {
        // each cool's readings: after the target is lowered, from the first below the reading before, while above the band
        val cools = ArrayList<List<HeatSample>>()
        var k = 1
        while (k < s.size) {
            if (s[k].targetC >= s[k - 1].targetC) { k++; continue }
            val start = s[k - 1]; val target = s[k].targetC
            var end = k
            while (end + 1 < s.size && s[end + 1].targetC == target) end++
            val run = s.subList(k, end + 1).dropWhile { it.actualC >= start.actualC }.takeWhile { it.actualC > target + within }
                .filter { it.actualC - ambientC >= 1.0 }
            if (run.size >= 3) cools += run
            k = end + 1
        }
        if (cools.isEmpty()) return null
        // one slope of ln(T - room) on t for all, each cool centered on its own means (its own start)
        var num = 0.0; var den = 0.0
        val means = cools.map { c -> c.map { it.tS }.average() to c.map { Math.log(it.actualC - ambientC) }.average() }
        for ((c, m) in cools.zip(means)) for (r in c) { val x = r.tS - m.first; num += x * (Math.log(r.actualC - ambientC) - m.second); den += x * x }
        if (den == 0.0) return null
        val loss = -num / den
        if (!(loss > 0)) return null
        val off = cools.zip(means).maxOf { (c, m) -> c.maxOf { r -> Math.abs(r.actualC - (ambientC + Math.exp(m.second - loss * (r.tS - m.first)))) } }
        val all = cools.flatten()
        return Cooling(loss, ambientC, all.size, all.maxOf { it.actualC }, all.minOf { it.actualC }, off)
    }

    /** One heat: its start (the reading before the change), the readings up to its end (the first within the band), its slope. */
    private class Event(val start: HeatSample, val upTo: List<HeatSample>, val rise: Double)

    private fun fitOne(tool: Int, s: List<HeatSample>, within: Double): Fit {
        val top = s.maxOf { it.targetC }
        val events = ArrayList<Event>()
        var k = 1
        while (k < s.size) {
            if (s[k].targetC == s[k - 1].targetC) { k++; continue }
            val start = s[k - 1]; val target = s[k].targetC
            var end = k
            while (end + 1 < s.size && s[end + 1].targetC == target) end++
            val ev = s.subList(k, end + 1)
            if (target == top && target > start.actualC + within) {
                val reached = ev.indexOfFirst { it.actualC >= target - within }
                if (reached >= 0) {
                    val upTo = ev.subList(0, reached + 1)
                    val run = upTo.filter { it.actualC > start.actualC + within && it.actualC < target - within }
                    if (run.size >= 2) {
                        val rise = slope(run.map { it.tS - start.tS }, run.map { it.actualC - start.actualC })
                        if (rise > 0) events += Event(start, upTo, rise)
                    }
                }
            }
            k = end + 1
        }
        require(events.isNotEmpty()) {
            "tool $tool: the trace has no heat to read (a target raised to its highest, the nozzle reaching it, with two readings or more on the way)"
        }
        val rise = events.minOf { it.rise }
        val target = top
        val lag = maxOf(0.0, events.maxOf { e ->
            maxOf(e.upTo.dropLast(1).maxOfOrNull { (it.tS - e.start.tS) - (it.actualC - e.start.actualC) / rise } ?: 0.0,
                (e.upTo.last().tS - e.start.tS) - (target - e.start.actualC) / rise)
        })
        val heats = events.map { e -> Heat(e.start.actualC, target, e.upTo.last().tS - e.start.tS, lag + (target - e.start.actualC) / rise) }
        return Fit(tool, rise, lag, heats)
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
 * The measurement of `plymeld printer heat`: each tool in turn brought to [floorC] (heated, or left to cool to it), heated
 * to [printC], let cool to halfway between the two, and heated to [printC] again, waiting at each step until it is within
 * [withinC] and then [settleS] more seconds, reading the printer's state every [everyS] seconds; its target as found is set
 * back at the end, whatever happens. [now] and [sleep] are the clock (seconds), injected so a test runs a simulated heater
 * without waiting. Refused while the printer prints.
 */
class HeatMeasure(private val p: Printer, private val floorC: Int, private val printC: Int, private val withinC: Double,
                  private val everyS: Double, private val settleS: Double, private val timeoutS: Double,
                  private val now: () -> Double, private val sleep: (Double) -> Unit, private val say: (String) -> Unit) {
    init {
        require(printC > floorC) { "the heat goes from a lower temperature to a higher one (got from $floorC C to $printC C)" }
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
                for (c in listOf(floorC, printC, halfway(floorC, printC), printC)) step(tool, c, t0, out)
            } finally {
                say(p.setNozzleTemperature(tool, Math.round(was).toInt()) + " (tool $tool's target as found)")
            }
        }
        return out
    }

    private fun heater(s: PrinterState, tool: Int): Heater = s.nozzles.getOrNull(tool - 1)
        ?: throw IllegalStateException("printer '${p.key}' reports ${s.nozzles.size} nozzle(s) in its state, not tool $tool's")

    /** Tool [tool] set to [c] and read until it is there (from above or below) and [settleS] more. */
    private fun step(tool: Int, c: Int, t0: Double, out: MutableList<HeatSample>) {
        say(p.setNozzleTemperature(tool, c) + " (tool $tool to $c C)")
        val start = now(); var there: Double? = null
        while (true) {
            val h = heater(p.state(), tool)
            val a = h.actualC.orNull ?: throw IllegalStateException("printer '${p.key}' does not report tool $tool's temperature")
            val tgt = h.targetC.orNull ?: c.toDouble()
            val t = now()
            out += HeatSample(t - t0, tool, a, tgt)
            if (there == null && Math.abs(a - c) <= withinC) there = t
            if (there != null && t - there >= settleS) return
            if (t - start > timeoutS) throw IllegalStateException("tool $tool did not get within $withinC C of $c C in ${"%.0f".format(Locale.ROOT, timeoutS)} s (at ${"%.1f".format(Locale.ROOT, a)} C): stopped")
            sleep(everyS)
        }
    }

    companion object {
        /** Halfway between [floorC] and [printC], whole degrees: where the second heat starts, a check that one line holds. */
        fun halfway(floorC: Int, printC: Int): Int = (floorC + printC) / 2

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
         * The heat program for a printer that runs it as a print: each tool (1-based) heated to [floorC] (a nozzle already
         * hotter starts its first heat from where it is) and held [settleS] s; heated to [printC] and held; set to halfway
         * and left [coolS] s to cool (a dwell, as not every firmware's M109 waits for a fall); heated to [printC] again and
         * held; then off. No move, no extrusion.
         */
        fun program(tools: List<Int>, floorC: Int, printC: Int, settleS: Double, coolS: Double): String = buildString {
            val mid = halfway(floorC, printC)
            appendLine("; plymeld printer heat: a heat program, no move and no extrusion; read it with plymeld printer heat --watch")
            appendLine("; each tool heated to $floorC C, then to $printC C; let cool toward $mid C for ${s(coolS)} s; heated to $printC C again")
            for (t in tools) {
                val i = t - 1
                appendLine("; tool $t")
                appendLine("M104 S$floorC T$i"); appendLine("M109 S$floorC T$i"); appendLine("G4 S${s(settleS)}")
                appendLine("M104 S$printC T$i"); appendLine("M109 S$printC T$i"); appendLine("G4 S${s(settleS)}")
                appendLine("M104 S$mid T$i"); appendLine("G4 S${s(coolS)}")
                appendLine("M104 S$printC T$i"); appendLine("M109 S$printC T$i"); appendLine("G4 S${s(settleS)}")
                appendLine("M104 S0 T$i")
            }
        }
        private fun s(v: Double) = java.math.BigDecimal(v).setScale(0, java.math.RoundingMode.CEILING).toPlainString()
    }
}
