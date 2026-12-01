package plymeld.check.catalog

/**
 * How fragmented one tool's lines are inside a window of the bed: per layer, its paths there (runs of extruding moves, each
 * starting where the last ended; a travel, a retraction, a tool change or a layer change ends one), how many of them are
 * shorter than [SHORT_MM], and the retractions made there and the filament they pulled back. A path counts where it starts, a
 * retraction (all of its pull) where the head is when it begins. Read from the g-code alone (G1 moves; arcs are refused:
 * slice with arcs off).
 */
object Fragments {
    /**
     * A path shorter than this (mm) is counted as short: a restart for a stretch of line a few widths long (plymeld's
     * choice: a bound of this measure, not a print value).
     */
    const val SHORT_MM = 3.0

    /** The window (mm, bed coordinates) and the tool read in it (the file's own number: T0 is 0). */
    class Window(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val tool: Int = 0) {
        fun holds(x: Double, y: Double) = x >= x0 && x <= x1 && y >= y0 && y <= y1
    }

    /**
     * One layer's reading: its Z, the paths starting in the window, those shorter than [SHORT_MM], the retractions made there,
     * and the filament they pulled back (mm, a wipe's moves included).
     */
    class Layer(val z: Double, val paths: Int, val short: Int, val retractions: Int, val retractedMm: Double = 0.0)

    /** The layers holding any of the window's paths or retractions, in print order. */
    class Result(val layers: List<Layer>) {
        val paths get() = layers.sumOf { it.paths }
        val short get() = layers.sumOf { it.short }
        val retractions get() = layers.sumOf { it.retractions }
        val retractedMm get() = layers.sumOf { it.retractedMm }
    }

    /** A retracted travel of one layer: the layer's Z, where the head retracted, and where the next path of the tool starts. */
    class Step(val z: Double, val x0: Double, val y0: Double, val x1: Double, val y1: Double)

    /**
     * The retracted travels between two of [tool]'s paths on one layer: from where each retraction begins to the start of the
     * tool's next path. The travel to a layer's or a tool's first path (the head coming from the layer below or the tool
     * change) is not one, nor is one a layer change or another tool's lines interrupt.
     */
    fun retractedSteps(gcode: String, tool: Int = 0): List<Step> {
        val out = ArrayList<Step>()
        var x = 0.0; var y = 0.0; var t = 0; var z = Double.NaN
        var from: DoubleArray? = null; var retracting = false; var laid = false
        fun num(parts: List<String>, c: Char): Double? = parts.drop(1).firstOrNull { it.isNotEmpty() && it[0].uppercaseChar() == c }?.substring(1)?.toDoubleOrNull()
        for (raw in gcode.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith(";Z:")) { z = line.substringAfter(':').trim().toDouble(); from = null; laid = false; continue }
            if (line[0] == ';') continue
            val code = line.substringBefore(';').trim()
            if (code.isEmpty()) continue
            val parts = code.split(' ', '\t').filter { it.isNotEmpty() }
            val cmd = parts[0].uppercase()
            if (cmd == "G2" || cmd == "G3") error("an arc in the g-code: slice with firmware.arcs = false")
            if (Regex("T[0-9]+").matches(cmd)) { t = cmd.substring(1).toInt(); from = null; retracting = false; laid = false; continue }
            if (cmd != "G0" && cmd != "G1") continue
            val nx = num(parts, 'X') ?: x; val ny = num(parts, 'Y') ?: y
            val e = num(parts, 'E') ?: 0.0
            if (e < 0) { if (!retracting && t == tool && laid) from = doubleArrayOf(x, y); retracting = true }
            else if (e > 0) {
                retracting = false
                if (nx != x || ny != y) { from?.let { if (t == tool) out += Step(z, it[0], it[1], x, y) }; from = null; laid = true }
            }
            x = nx; y = ny
        }
        return out
    }

    fun read(gcode: String, w: Window): Result {
        val out = ArrayList<Layer>()
        var x = 0.0; var y = 0.0; var tool = 0; var z = Double.NaN
        var paths = 0; var short = 0; var retractions = 0; var retracted = 0.0
        // the path being laid: where it started, its length; whether the last move retracted, and whether that retraction
        // began in the window (its filament counted there)
        var inPath = false; var startX = 0.0; var startY = 0.0; var length = 0.0; var retracting = false; var counted = false
        fun endPath() {
            if (inPath && w.holds(startX, startY)) { paths++; if (length < SHORT_MM) short++ }
            inPath = false
        }
        fun endLayer() {
            endPath()
            if (!z.isNaN() && (paths > 0 || retractions > 0)) out += Layer(z, paths, short, retractions, retracted)
            paths = 0; short = 0; retractions = 0; retracted = 0.0
        }
        fun num(parts: List<String>, c: Char): Double? = parts.drop(1).firstOrNull { it.isNotEmpty() && it[0].uppercaseChar() == c }?.substring(1)?.toDoubleOrNull()
        for (raw in gcode.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith(";Z:")) { endLayer(); z = line.substringAfter(':').trim().toDouble(); continue }
            if (line[0] == ';') continue
            val code = line.substringBefore(';').trim()
            if (code.isEmpty()) continue
            val parts = code.split(' ', '\t').filter { it.isNotEmpty() }
            val cmd = parts[0].uppercase()
            if (cmd == "G2" || cmd == "G3") error("an arc in the g-code: slice with firmware.arcs = false")
            if (Regex("T[0-9]+").matches(cmd)) { endPath(); tool = cmd.substring(1).toInt(); retracting = false; continue }
            if (cmd != "G0" && cmd != "G1") continue
            val nx = num(parts, 'X') ?: x; val ny = num(parts, 'Y') ?: y
            val e = num(parts, 'E') ?: 0.0
            val moved = nx != x || ny != y
            when {
                e > 0 && moved -> {
                    if (tool == w.tool) {
                        if (!inPath) { inPath = true; startX = x; startY = y; length = 0.0 }
                        length += Math.hypot(nx - x, ny - y)
                    }
                    retracting = false
                }
                e < 0 -> {
                    endPath()
                    if (!retracting) { counted = tool == w.tool && w.holds(x, y); if (counted) retractions++ }
                    if (counted) retracted += -e
                    retracting = true
                }
                e > 0 -> retracting = false
                moved -> endPath()
            }
            x = nx; y = ny
        }
        endLayer()
        return Result(out)
    }
}
