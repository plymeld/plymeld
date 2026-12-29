package plymeld.gcode

import plymeld.program.Counter
import plymeld.model.SliceSettings
import plymeld.program.Extrude
import plymeld.program.LayerStart
import plymeld.program.LiftTo
import plymeld.program.ObjectEnd
import plymeld.program.ObjectStart
import plymeld.program.OverhangSpeed
import plymeld.program.PrintProgram
import plymeld.program.RampSpeed
import java.io.Writer
import java.util.Locale

/**
 * Klipper-flavor g-code writer.
 *
 * Emits the same comment markers QIDIStudio does (`; CHANGE_LAYER`, `; Z_HEIGHT:`,
 * `; LAYER_HEIGHT:`, `; FEATURE:`, `; LINE_WIDTH:`, `; total layer number:`) so one reader
 * checks both slicers' output. Relative extrusion (M83: the start template's, else written after it). A path's line
 * width and acceleration are written when they change (and at a calibration cell's start, which is read alone), not
 * before every path; no travel goes to where the head already is.
 *
 * Extrusion per mm of path = bead cross-section / filament area × flow ratio, bead
 * cross-section = h·(w − h(1 − π/4)) (the same bead model as the walls' spacing).
 *
 * No number a printer may refuse or act wrongly on is written: a feed rate that is not a number above 0 fails the write
 * where it is formatted ([f]; a printer stops the print at F0), one rounded to a whole number (a fan, a wait, an
 * acceleration) that is not finite where it is rounded ([whole]), and every line written passes BadNumbers on its way out
 * (CommandCheck: a NaN written with decimals, a template's line), each refusal saying where.
 *
 * Travel: retract + lift when longer than the filament's retract.travel.min, with a wipe when set, the lift straight up
 * before the head moves sideways; a short hop (a retracted travel no longer than retract.short.travel.max along its route)
 * retracts, lifts, and wipes by the filament's short-hop values.
 * Also here: the minimum-layer-time slow-down (never below its minimum speed), graded overhang
 * speeds, the speed caps by a line's length (short walls, the steady share: lengthCap), arc fitting, exclude-object
 * markers, pauses, and tool changes (each made over the start of the incoming filament's first line, after the outgoing
 * tool leaves its last line as for any retracted travel). The part fan is one
 * fixed speed from a set layer, raised to the filament's overhang fan while a line hangs past the
 * one below (the conditions its overhang share holds at), not on the first layers whose fan is off.
 * NOT YET: bridge fan boost.
 *
 * An exact program ([PrintProgram.exact], a calibration plate) skips all of that: each path prints at
 * its own speeds, acceleration, flow ratio, and retraction, between `; CELL: <label>` and `; CELL END`, and the fan,
 * temperatures, and pressure advance change only where the program says (SetFan, SetTemp, SetPressureAdvance). No wipe,
 * no arcs.
 *
 * [foreignVars]: the variable table of the slicer the start/end/layer-change templates were
 * imported from (they are written in its placeholder language); used only to render them.
 * [plate]: the settings of the print as a whole: the machine (its dialect, templates, bed), the values set for the plate
 * alone (the travel's route, the prime line), and, for a program of one object, everything. [perObject]: each object's own
 * settings by its program name; inside that object's [ObjectStart]..[ObjectEnd] they decide how its paths print (speeds,
 * accelerations, flow, overhang and bridge handling, arcs), and its filament's values (retraction, the part fan and its
 * fan-off layers, the slow-down for cooling) follow each line. The templates' temperatures are the first line's; between
 * objects the head keeps the settings of the last line laid. Objects not listed use [plate].
 */
class KlipperWriter(private val plate: SliceSettings, private val foreignVars: Map<String, List<String>>, private val version: String,
                    private val perObject: Map<String, SliceSettings> = emptyMap(),
                    /**
                     * An object's settings for the paths one of its tools prints (object name, 0-based tool), where a part prints
                     * with another filament than the object's own: its flow, melt rate, retraction, overhang handling, wipe, and
                     * z hop are that part's filament's (every part printed with the object's first part's). A path of
                     * a tool not listed uses [perObject].
                     */
                    private val perObjectTool: Map<Pair<String, Int>, SliceSettings> = emptyMap(),
                    /**
                     * An object's settings for the lines of one of its part groups with settings of their own (object name, the
                     * group: Extrude.partSettings): their speeds (times the group's speed factor), accelerations, fan, flow,
                     * retraction, and minimum layer time are that group's, the rest of the object keeping its own. A path
                     * marked with a group not listed is refused.
                     */
                    private val perObjectPart: Map<Pair<String, String>, SliceSettings> = emptyMap(),
                    /**
                     * A parked tool's temperature and its reheat before its next pickup ([ToolHeat]); null = every tool put down
                     * at its idle temperature (ToolChange.fromIdleC), and each pickup waits for its tool.
                     */
                    private val toolHeat: ToolHeat? = null,
                    /**
                     * Pressure advance by tool (0-based, seconds; Setup.pressureAdvanceByTool): set when a tool starts
                     * printing (after the start template, after each tool change), with the machine model's own command
                     * (MachineDescription.pressureAdvance; a value with no command to write it is refused). A tool not listed
                     * gets none written: the firmware's own value applies (CONTRIBUTING.md: the firmware's by default).
                     */
                    private val pressureAdvance: Map<Int, Double> = emptyMap(),
                    /** Each layer written is reported here, and a cancel seen between layers stops the file (plymeld.program.Progress). */
                    private val progress: plymeld.program.Progress = plymeld.program.Progress.NONE) {
    companion object {
        /** A travel's length (mm) from ([x0], [y0]) to ([x1], [y1]) through [via] (x, y, x, y ... µm; null = straight). */
        fun travelMm(x0: Double, y0: Double, via: LongArray?, x1: Double, y1: Double): Double {
            var len = 0.0; var ax = x0; var ay = y0
            if (via != null) { var k = 0; while (k + 1 < via.size) { val vx = via[k] / 1000.0; val vy = via[k + 1] / 1000.0; len += Math.hypot(vx - ax, vy - ay); ax = vx; ay = vy; k += 2 } }
            return len + Math.hypot(x1 - ax, y1 - ay)
        }

        /**
         * The comment that opens and closes every object's block of a layer (the name follows), whatever the firmware
         * (Klipper's exclude-object markers are written only when it has them): the pre-print check of objects printed
         * together reads each object's lines by them (PlateCheck.together), and the firmware ignores comments.
         */
        const val OBJECT_START = "; object start "
        /** Between an object's name and a curved island's key in the cooling's stack of a layer's paths (never in a name). */
        private const val ISLAND_STACK = "\u0000island "
        /** A filament swapped by hand on a tool: `; FILAMENT_SWAP: T0 filament 1 -> 5 (...)`; from here that tool's lines push filament 5. */
        const val FILAMENT_SWAP = "; FILAMENT_SWAP:"
        val FILAMENT_SWAP_LINE = Regex("""^; FILAMENT_SWAP: T(\d+) filament (\d+) -> (\d+)""")
        const val OBJECT_END = "; object end "
    }
    /** Settings in force at this point of the program: the current object's (its line's), else the last line's, else the plate's. */
    private var s = plate

    /**
     * The settings path [p] of object [o] prints with where they are not the object's own: its part group's
     * ([perObjectPart], by [Extrude.partSettings]), else its tool's in the object ([perObjectTool]); null = the object's.
     */
    private fun ownSettings(o: String, p: Extrude): SliceSettings? =
        p.partSettings?.let { k -> perObjectPart[o to k] ?: error("a '${p.feature}' line of '$o' is marked for the settings of its part group '$k', which the writer was not given") }
            ?: perObjectTool[o to p.tool]
    /** The path being written (null before the first) and its layer's height (mm), for the refusal of a number ([f], [whole]). */
    private var writing: Extrude? = null
    private var writingZ = Double.NaN
    /** Which settings each path prints with (filled per program; the minimum-layer-time estimate needs it ahead of time). */
    private val pathSettings = java.util.IdentityHashMap<Extrude, SliceSettings>()
    /** The line each path laid as a piece of a longer one belongs to (a scarfed loop's, [Line]); a path not listed is a line of its own. */
    private val lineOf = java.util.IdentityHashMap<Extrude, Line>()

    /**
     * One printed line laid as several paths with no stop between them: a scarfed loop's ramp, the rest of the loop, and its
     * closing pass (Scarf.extrudes). The caps by length ([lengthCap]) read it whole; [main] (the rest of the loop) has the
     * line's own speed.
     */
    private class Line(val pieces: List<Extrude>, val main: Extrude) {
        /** Its length as laid (mm), from where it starts pushing plastic to where it stops: the closing pass included. */
        val laidMm = pieces.sumOf { laidMm(it) }
        /** The wall's length (mm): the loop, its closing pass left out. */
        val wallMm = laidMm - laidMm(pieces.last())
    }
    /** The filament's cross-section (mm2) for [s]: each filament's own diameter (the plate's for every tool). */
    private fun filamentArea(s: SliceSettings) = Math.PI * (s.filamentDiameterMm / 2) * (s.filamentDiameterMm / 2)
    private val filamentArea get() = filamentArea(s)
    private val dialect = plate.dialect
    /** What this machine accepts, with evidence; every emitted line is checked against it. */
    private val machine = plate.machineDescription
    /** string_risk and restart_starved of the last program written (StringRisk); null before a write, or for an exact program. */
    var strings: StringRisk.Result? = null; private set
    /** How the last program's parked tools were set and reheated ([ToolHeat]); null before a write, or without [toolHeat]. */
    var heat: ToolHeat.Report? = null; private set
    /**
     * The bed temperatures (C: the first layer's, then the rest's) the last program's templates were given: the first printed
     * line's filament's, the bed being one per file; null before a write.
     */
    var bedC: Pair<Int, Int>? = null; private set
    /**
     * The settings each path is laid with, as the writer picks them where it lays it: its object's (its part group's, its tool's
     * in the object), and a path outside any object (a purge tower's) the last object's; before any object, [plate]'s. The
     * travel into a path retracts by these (its filament's minimum travel, short hop, restart lag), in the g-code and in
     * [strings] alike.
     */
    private val laidBy = java.util.IdentityHashMap<Extrude, SliceSettings>()

    /**
     * Writes a [PrintProgram]. Events decide the structure: [LayerStart] gives the layer markers,
     * the layer-change template, and per-layer policies (fan, minimum layer time — the time between
     * two layer starts); [ObjectStart]/[ObjectEnd] become exclude-object markers. The lift at the
     * start of a layer is written before the next thing that moves after the layer start.
     */
    fun write(given: PrintProgram, target: Writer) {
        // plymeld's own prime line, next to the first object (PrimeLine), in place of a start template's: the plate's own (one
        // per file), laid by that object's settings
        val primed = PrimeLine.insert(given, plate) { name -> perObject[name] ?: plate }
        // travels around the layer's other islands and inside their own (plan.mechanism.motion.avoid_crossing; TravelRouter), not for an exact program
        val routed = if (s.avoidCrossing && !given.exact) TravelRouter.routed(primed.program, s.detourMarginUm ?: TravelRouter.MARGIN_UM,
            s.detourMaxRatio ?: TravelRouter.MAX_DETOUR_RATIO, s.detourMaxExtraUm ?: TravelRouter.MAX_DETOUR_EXTRA_UM, s.detourInsetUm,
            s.detourSpeckMaxRatio ?: TravelRouter.SPECK_MAX_RATIO, s.detourSpeckMaxExtraUm ?: TravelRouter.SPECK_MAX_EXTRA_UM) else null
        val program = routed?.program ?: primed.program
        // each layer's comb regions (by its LayerStart's step index), the router's, for a travel planned again from where a wipe
        // left the head (below, at the travel)
        val combOf: Map<Int, Lazy<TravelRouter.CombLayer>> = if (routed == null) emptyMap() else
            program.steps.indices.filter { program.steps[it] is LayerStart }.withIndex().associate { (k, i) -> i to routed.combs[k] }
        val detourRatio = s.detourMaxRatio ?: TravelRouter.MAX_DETOUR_RATIO
        val detourExtraUm = s.detourMaxExtraUm ?: TravelRouter.MAX_DETOUR_EXTRA_UM
        val out = CommandCheck(target, machine)
        // printed exactly as specified (calibration): every path carries its own values, and none of the
        // writer's own rules below (layer fan, minimum layer time, melt cap, overhangs, arcs, wipe) apply
        val exact = program.exact
        if (exact) program.steps.filterIsInstance<Extrude>().firstOrNull { it.exact == null }?.let {
            error("an exact program has a '${it.feature}' path without its own exact values")
        }
        // the settings each path is laid with (laidBy), as the writer picks them below; a line before any object's (the prime line,
        // beside the first object, in its tool) by the first object's
        val firstObject = program.objects.singleOrNull()?.name ?: program.steps.firstNotNullOfOrNull { (it as? ObjectStart)?.name }
        laidBy.clear()
        run {
            var o: String? = firstObject
            for (st in program.steps) when (st) {
                is ObjectStart -> o = st.name
                is Extrude -> laidBy[st] = o?.let { ownSettings(it, st) ?: perObject[it] } ?: plate
                else -> Unit
            }
        }
        fun laid(p: Extrude) = laidBy[p] ?: plate
        // the stringing and restart measures of the program as written (StringRisk), each travel by its path's filament; not for
        // an exact program (its own retractions)
        strings = if (exact) null else StringRisk.measure(program, { laid(it).retractMinTravelMm }, { laid(it).restartLagMm },
            plate.detourMarginUm ?: TravelRouter.MARGIN_UM, shortMaxMm = { laid(it).shortTravelMaxMm })
        val obj = program.objects.firstOrNull()
        val exclude = s.excludeObject && obj != null
        val layerStarts = program.layerStarts
        val layersWritten = progress.Counter("g-code", layerStarts.size)
        // highest point printed: layer tops when there are layers, and any path's own Z (programs need not be layered)
        val maxZ = maxOf(layerStarts.maxOfOrNull { it.zUm } ?: 0L, program.steps.filterIsInstance<Extrude>().maxOfOrNull { it.zUm } ?: 0L) / 1000.0
        // the tool the start template selects: the one the program prints with before any tool change of its own
        // (a program that changes tools first starts from the tool it changes from)
        val initialTool = program.steps.firstOrNull { it is Extrude || it is plymeld.program.ToolChange }
            ?.let { if (it is Extrude) it.tool else (it as plymeld.program.ToolChange).fromTool } ?: 0
        // the templates' values (the nozzle and bed temperatures the start template heats to, the filament's): the first line's,
        // the line the start template prepares (its tool is the initial tool)
        s = program.steps.firstNotNullOfOrNull { (it as? Extrude)?.let(::laid) } ?: plate
        bedC = s.bedTempFirstC to s.bedTempC
        val vars = templateVars(layerStarts.size, maxZ, initialTool)
        // each layer's extrusions, for the minimum-layer-time factor
        val layerPaths = HashMap<LayerStart, MutableList<Extrude>>()
        s = plate
        writing = null; writingZ = Double.NaN
        pathSettings.clear()
        lineOf.clear()
        // each extrusion's object (null: outside any object, e.g. the purge tower), for the cooling gap; a curved island's
        // layer is a stack of its own (the object's name and the island's), whose layer above is the island's next, however
        // many flat layers come between (read as the object's, each small island layer would be slowed to the minimum
        // layer time as if its next landed straight on it)
        val pathObject = HashMap<Extrude, String?>()
        run {
            // a one-object program has no object markers: its object from the start
            var cur: MutableList<Extrude>? = null; var osName: String? = program.objects.singleOrNull()?.name; var os = osName?.let { perObject[it] } ?: plate
            var island: String? = null
            for (st in program.steps) when (st) {
                is LayerStart -> { cur = ArrayList(); layerPaths[st] = cur; island = st.island }
                is ObjectStart -> { os = perObject[st.name] ?: plate; osName = st.name }
                is ObjectEnd -> { os = plate; osName = null }
                is Extrude -> { cur?.add(st); pathSettings[st] = osName?.let { ownSettings(it, st) } ?: os; pathObject[st] = osName?.let { if (island != null) it + ISLAND_STACK + island else it } }
                else -> Unit
            }
        }
        // a scarfed loop's three runs, laid one after the other with no stop between them, are one line for the caps by length
        run {
            val st = program.steps
            fun joins(a: Extrude, b: Extrude) = a.xy[a.xy.size - 2] == b.xy[0] && a.xy[a.xy.size - 1] == b.xy[1]
            for (i in 0 until st.size - 2) {
                val a = st[i] as? Extrude ?: continue; val b = st[i + 1] as? Extrude ?: continue; val c = st[i + 2] as? Extrude ?: continue
                if (a.ofLoop && a.scarf && b.ofLoop && !b.scarf && c.ofLoop && c.scarf && joins(a, b) && joins(b, c)) {
                    val line = Line(listOf(a, b, c), b)
                    lineOf[a] = line; lineOf[b] = line; lineOf[c] = line
                }
            }
        }
        // Minimum layer time per layer start (slowOf): if a layer would print faster, its extrusion speeds are scaled
        // down, never below the minimum speed; travel is not slowed. Objects printed together with layers of different
        // heights put one object's layer between two of another's, and that layer's time cools the other:
        // for each object in a layer, the time printed between its paths here and its paths in its next layer (this
        // layer's rest after them, the layers between, the next layer's paths before them) counts, at the unslowed
        // speeds (a lower bound, so the slow-down never falls short); each object's paths in the layer are slowed by its
        // own factor (a small post's 5 mm beside a base's 600 s does not slow the base). An object with no next layer counts as
        // if one followed at once (its top layer slowed).
        // Each object's factors: [hidden lines, visible lines] (VISIBLE). plan.mechanism.cooling.slowdown.style = "even" scales every
        // line by one factor; "hidden_first" (with one factor, a small part's outer walls change speed every layer, which
        // shows as banding, while its inner walls keep their own) takes the time from
        // the hidden lines first, each down to the minimum speed, and slows the visible lines only for what is still missing.
        val slowOf = HashMap<LayerStart, Map<String?, DoubleArray>>()
        // the seconds a layer start still falls short of its objects' minimum layer time with its factors applied (the most
        // of its objects'): with plan.mechanism.cooling.dwell.enabled the head waits that long beside the layer before the next
        val dwellOf = HashMap<LayerStart, Double>()
        // the object whose shortfall [dwellOf] holds: its dwell's style and lift
        val dwellBy = HashMap<LayerStart, SliceSettings>()
        // each object's own cooling (its filament's slow-down, minimum speed and minimum layer time, its own style and dwell);
        // what belongs to no object (a purge tower's lines) the plate's
        fun cooling(o: String?) = o?.let { perObject[it.substringBefore(ISLAND_STACK)] } ?: plate
        if (!exact && (listOf(plate) + perObject.values).any { it.slowDownForCooling }) {
            class Timed(val extrudeS: DoubleArray, val travelS: DoubleArray, val obj: List<String?>, val speed: DoubleArray, val visible: BooleanArray) {
                val total get() = extrudeS.sum() + travelS.sum()
            }
            val timed = layerStarts.map { st ->
                val ps = layerPaths.getValue(st); val fl = st.objectLayer == 0
                val ex = DoubleArray(ps.size); val tr = DoubleArray(ps.size); val sp = DoubleArray(ps.size)
                var px = Double.NaN; var py = 0.0
                for ((i, p) in ps.withIndex()) {
                    val sx = p.xy[0] / 1000.0; val sy = p.xy[1] / 1000.0
                    // the travel as the head goes: through its detour's points where it has one (TravelRouter), else straight
                    if (!px.isNaN()) tr[i] = travelMm(px, py, p.via, sx, sy) / plate.travelSpeed
                    var len = 0.0; val m = p.xy.size / 2; val count = if (p.closed) m else m - 1
                    var x = sx; var y = sy
                    for (k in 1..count) { val idx = k % m; val nx = p.xy[2 * idx] / 1000.0; val ny = p.xy[2 * idx + 1] / 1000.0; len += Math.hypot(nx - x, ny - y); x = nx; y = ny }
                    // a path of no length takes no time, whatever its speed (0 / 0 made the layer's time NaN)
                    sp[i] = pathSpeed(p, fl); ex[i] = if (len == 0.0) 0.0 else pathSeconds(p, fl, len); px = x; py = y
                }
                Timed(ex, tr, ps.map { pathObject[it] }, sp, BooleanArray(ps.size) { ps[it].feature in VISIBLE })
            }
            // the next layer start holding each object's paths, from each layer start
            val nextOf = HashMap<String?, Int>()
            val next = Array(timed.size) { HashMap<String?, Int>() }
            for (i in timed.indices.reversed()) { for (o in timed[i].obj.toSet()) { nextOf[o]?.let { next[i][o] = it }; nextOf[o] = i } }
            for ((i, t) in timed.withIndex()) {
                val slow = HashMap<String?, DoubleArray>()
                for (o in t.obj.toSet()) {
                    val os = cooling(o)
                    // an object whose filament is not slowed for cooling: its lines as they are, no dwell for it
                    if (!os.slowDownForCooling) { slow[o] = doubleArrayOf(1.0, 1.0); continue }
                    val from = t.obj.indexOf(o)
                    var eoa = 0.0; var gap = 0.0
                    for (k in from until t.obj.size) { eoa += t.extrudeS[k]; gap += t.travelS[k] }
                    val j = next[i][o]
                    if (j != null) {
                        for (k in i + 1 until j) gap += timed[k].total
                        val upTo = timed[j].obj.indexOf(o)
                        for (k in 0 until upTo) gap += timed[j].extrudeS[k] + timed[j].travelS[k]
                    }
                    // each object's own minimum layer time (plan.mechanism.cooling.layer.time.min over its filament's), or the
                    // longest of a part group's with settings of its own that has lines in its layer here: the object's layer
                    // takes at least that long, so the group's lines in it do
                    val ps = layerPaths.getValue(layerStarts[i])
                    val target = (from until t.obj.size).filter { t.obj[it] == o && ps[it].partSettings != null }.maxOfOrNull { pathSettings.getValue(ps[it]).slowDownLayerTimeS }
                        .let { own -> Math.max(os.slowDownLayerTimeS, own ?: 0.0) }
                    slow[o] = if (os.coolingSlowdown == "even") slowFactor(eoa, gap, target).let { doubleArrayOf(it, it) }
                    // hidden_first: what belongs to no object (the prime tower's purge) gets no factor of its own (with one,
                    // it would be slowed for its own minimum as well, and the layer would overshoot its minimum); it is hidden, so it is part of each object's hidden lines, the
                    // first to give time, and takes the objects' factor below
                    else if (o == null) doubleArrayOf(1.0, 1.0) else {
                        // the object's own paths in the layer from its first, hidden and visible, and the tower's paths
                        // among them (hidden): their lengths and speeds
                        val mine = (from until t.obj.size).filter { t.obj[it] == o || t.obj[it] == null }
                        hiddenFirst(eoa + gap, target, os.slowDownMinSpeed, mine.filter { !t.visible[it] }.map { t.extrudeS[it] * t.speed[it] to t.speed[it] },
                            mine.filter { t.visible[it] }.map { t.extrudeS[it] * t.speed[it] to t.speed[it] })
                    }
                    // what the factors leave short (the minimum speed binding), for the dwell: the object's own paths
                    if (o != null && os.coolingDwell) {
                        val f = slow.getValue(o)
                        val floor = os.slowDownMinSpeed
                        var added = 0.0
                        // (hidden_first: the tower's paths too, slowed by the objects' hidden factor)
                        for (k in from until t.obj.size) if (t.obj[k] == o || (t.obj[k] == null && os.coolingSlowdown != "even")) {
                            val v = t.speed[k]; val len = t.extrudeS[k] * v
                            added += len / Math.max(Math.min(floor, v), v * (if (t.visible[k]) f[1] else f[0])) - t.extrudeS[k]
                        }
                        val short = target - (eoa + gap + added)
                        if (short > (dwellOf[layerStarts[i]] ?: 0.0)) { dwellOf[layerStarts[i]] = short; dwellBy[layerStarts[i]] = os }
                    }
                }
                // hidden_first: the tower's paths slowed as the objects' hidden lines (the most slowed of them, where several
                // objects share the layer: their minimums are then met, a little over for the others)
                if (plate.coolingSlowdown != "even" && null in slow) {
                    val f = slow.filterKeys { it != null }.values.minOfOrNull { it[0] } ?: 1.0
                    slow[null] = doubleArrayOf(f, f)
                }
                slowOf[layerStarts[i]] = slow
            }
        }
        // A parked tool's temperature and its reheat (ToolHeat). The print time between two steps is the estimate of the
        // extrusions between them (length / speed; travel and the minimum layer time's slow-down left out, so the time
        // estimated is never more than the time printed: a reheat lands EARLIER than needed, never later). For each pickup
        // of a tool put down at an earlier change: the park's length, with the heater's cooling estimate, sets what it is set
        // to (parkC, by the change that put it down) and the reheat is written before the first extrusion from which the time
        // left to the pickup reaches its lead, never before the park itself. A first pickup is heated as from its floor, never before the program's start.
        val parkC = HashMap<Int, Int?>()
        class Reheat(val tool: Int, val tempC: Int, val line: String)
        val reheatBefore = HashMap<Int, MutableList<Reheat>>()
        heat = null
        if (toolHeat != null && !exact) {
            val stepsList = program.steps
            val firstLayer = BooleanArray(stepsList.size)
            run { var fl = false; for ((k, st) in stepsList.withIndex()) { if (st is LayerStart) fl = st.objectLayer == 0; firstLayer[k] = fl } }
            fun seconds(p: Extrude, fl: Boolean): Double {
                var len = 0.0; val m = p.xy.size / 2; val segs = if (p.closed) m else m - 1
                for (k in 0 until segs) { val j = (k + 1) % m; len += Math.hypot((p.xy[2 * j] - p.xy[2 * k]).toDouble(), (p.xy[2 * j + 1] - p.xy[2 * k + 1]).toDouble()) }
                // a path of no length takes no time, whatever its speed (0 / 0 wrote "NaN s" in a comment's time)
                return if (len == 0.0) 0.0 else pathSeconds(p, fl, len / 1000.0)
            }
            // the estimate up to each step: before[k] = the extrusions' seconds of steps 0 until k
            val before = DoubleArray(stepsList.size + 1)
            for ((k, st) in stepsList.withIndex()) before[k + 1] = before[k] + (if (st is Extrude) seconds(st, firstLayer[k]) else 0.0)
            check(before.last().isFinite()) { "the print's time estimate came to ${before.last()} s: a path's time estimate is not a number (a speed of 0 or below?); nothing written" }
            // the change each parked tool was put down at, and its floor there (its idle temperature; null: none)
            val parkedAt = HashMap<Int, Pair<Int, Int?>>()
            // a tool's first floor in the program, for its first pickup (heated as from there)
            val firstFloor = HashMap<Int, Int>()
            for (st in stepsList) if (st is plymeld.program.ToolChange) { val f = st.fromTool; val c = st.fromIdleC; if (f != null && c != null) firstFloor.putIfAbsent(f, c) }
            val anyFloorDrop = stepsList.firstNotNullOfOrNull { st -> (st as? plymeld.program.ToolChange)?.let { t -> t.tempC?.let { p -> firstFloor[t.tool]?.let { p - it } } } }
            val pickups = ArrayList<ToolHeat.Pickup>(); val unknown = java.util.TreeSet<Int>()
            fun pct(v: Double) = "%.0f".format(java.util.Locale.ROOT, v)
            for ((cj, st) in stepsList.withIndex()) {
                if (st !is plymeld.program.ToolChange) continue
                val a = st.tool; val printC = st.tempC
                val h = toolHeat.heaters[a]
                val park = parkedAt.remove(a)
                if (printC != null && h == null) unknown += a
                if (printC != null && h != null) {
                    // the reheat by [rise] degrees, its lead in print seconds, written no earlier than step [from]
                    fun reheat(rise: Double, from: Int, what: String): Double? {
                        val lead = toolHeat.leadS(h, rise)
                        var j = cj - 1; var at = -1
                        while (j > from) { if (stepsList[j] is Extrude) { at = j; if (before[cj] - before[j] >= lead) break }; j-- }
                        if (at < 0) return null
                        val acc = before[cj] - before[at]
                        reheatBefore.getOrPut(at) { ArrayList() } += Reheat(a, printC, "M104 S$printC T$a ; $what, ${pct(acc)} s of printing before the change (heat ${pct(h.heatS(rise))} s, hold ${pct(toolHeat.holdS)} s)\n")
                        return acc
                    }
                    if (park != null) {
                        val (ci, floor) = park
                        val parkS = before[cj] - before[ci + 1]
                        val p = toolHeat.park(h, printC, floor ?: printC, parkS)
                        parkC[ci] = p.targetC
                        val acc = p.targetC?.let { reheat((printC - it).toDouble(), ci, "reheat") }
                        pickups += ToolHeat.Pickup(a, parkS, p.targetC, printC, acc, if (p.targetC == null) 0.0 else p.heatS, known = true, startC = p.startC)
                    } else {
                        // a first pickup: heated as from its floor (its own first one, else the drop the print's parks use)
                        val rise = firstFloor[a]?.let { printC - it }?.toDouble() ?: anyFloorDrop?.toDouble() ?: 0.0
                        val acc = reheat(rise, -1, "heat")
                        pickups += ToolHeat.Pickup(a, null, null, printC, acc, h.heatS(rise), known = false)
                    }
                }
                st.fromTool?.let { f -> parkedAt[f] = cj to st.fromIdleC }
            }
            heat = ToolHeat.Report(pickups, unknown, toolHeat.holdS)
        }
        out.write("; generated by plymeld $version\n")
        out.write("; total layer number: ${layerStarts.size}\n")
        if (exclude) for (o in program.objects) {
            val pts = (0 until o.footprint.size / 2).joinToString(",", "[", "]") { "[${n(o.footprint[2 * it])},${n(o.footprint[2 * it + 1])}]" }
            out.write("EXCLUDE_OBJECT_DEFINE NAME=${o.name} CENTER=${n(o.centerX)},${n(o.centerY)} POLYGON=$pts\n")
        }
        val start = Template.render(s.startGcode, vars)
        out.write(start + "\n")
        // plymeld writes relative extrusion: a start template that does not set it (M83) gets it here. Firmware starts in absolute
        // E, so without it every E value would be read as a position (the sample machine's start, "G28" alone; the
        // prediction read the file the same way and said "filament -1 mm")
        if (!RELATIVE_E.containsMatchIn(start)) out.write("M83 ; relative extrusion: plymeld writes E as amounts\n")
        out.write("; prime line: ${primed.note}\n")
        // the nozzle temperature last set on each tool (the start template's own M104 / M109 first): an object's first layer
        // at its first-layer temperature, the layers after at its print temperature, each object at its own (the
        // print temperature was never set after the first layer). A program that changes tools sets its tools' temperatures
        // with its tool changes; one printed exactly as specified sets its own.
        val toolTemp = HashMap<Int, Int>()
        for (m in Regex("(?m)^M10[49] S(\\d+)(?: T(\\d+))?").findAll(start)) toolTemp[m.groupValues[2].toIntOrNull() ?: initialTool] = m.groupValues[1].toInt()
        val ownTemps = !exact && program.steps.none { it is plymeld.program.ToolChange }
        // the tool in hand, and each tool's temperature as last set (its tool changes' too), for the restore after a pause
        var toolInHand = initialTool
        val setTemp = HashMap<Int, Int>(toolTemp)
        // the objects printed with an arched lifted bridge (an object starting in a layer marked as one's): their bridge's own
        // layers at the bridge temperature when set (plan.technique.bridge.temperature: arches printed
        // best cooler; the bridge's layers only, below)
        val bridgeObjects = HashSet<String>()
        run { var bridgeNow = false; for (st in program.steps) when (st) { is LayerStart -> bridgeNow = st.archedBridge; is ObjectStart -> if (bridgeNow) bridgeObjects += st.name; else -> {} } }
        var objectNow: String? = firstObject
        // pressure advance for the tool the start template selected (Klipper: the active extruder)
        fun pressureAdvanceFor(tool: Int) { pressureAdvance[tool]?.let { out.write(pressureAdvanceLine(it) + "\n") } }
        pressureAdvanceFor(initialTool)
        var x = Double.NaN; var y = Double.NaN; var z = 0.0
        // what every travel must clear: the plastic printed so far, under the tip, its cone, and the head (Clearance)
        // the strictest head of every tool on the plate (not the first object's tool alone): the widest bore, the narrowest
        // cone, the lowest nozzle, the furthest reach each way
        val heads = listOf(plate) + perObject.values + perObjectTool.values + perObjectPart.values
        val reaches = heads.mapNotNull { it.headReachUm }
        val clearance = Clearance(plate.bedUm?.let { b -> DoubleArray(4) { b[it] / 1000.0 } }, heads.maxOf { it.nozzleDiameterUm } / 1000.0, heads.mapNotNull { it.nozzleAngleDeg }.minOrNull(),
            heads.mapNotNull { it.nozzleHeightUm }.minOrNull()?.let { it / 1000.0 }, if (reaches.isEmpty()) null else DoubleArray(4) { i -> reaches.maxOf { it[i] } / 1000.0 })
        var retracted = false
        var lastPath: Extrude? = null
        // the settings the last path was laid with (its tool's in its object): a tool change leaves that path by them
        var laidWith = plate
        // the line a tool change travelled to and was made over: its own travel after the change goes straight down to it
        var changedOver: Extrude? = null
        var feature = ""
        // the line width and acceleration last written: a path that keeps them writes neither again (a scarf seam's ramp, loop
        // and down pass are three paths, each had its own); forgotten at every step that is not a path (a layer change, an
        // object, a tool change, a template: what they write, and where a reader of one block starts, is not known here)
        var widthWritten: String? = null; var accelWritten: Long? = null
        var lz = 0.0
        var first = false      // first-layer speeds apply only after a LayerStart with index 0
        var slowLayer: Map<String?, DoubleArray>? = null   // this layer start's slow-down per object, [hidden, visible] (slowOf)
        var liftPending = false
        var fanOn = false      // a layer start turned the part fan on (its first line's filament past its fan-off layers)
        var fanNow = 0.0       // the part fan as last commanded, %
        var objectLayer = 0    // the last layer start's layer of its object (LayerStart.objectLayer)
        /** Whether the part fan is on for a line laid with [ls] on this layer: its own filament's fan-off layers past. */
        fun fanOnFor(ls: SliceSettings) = !exact && objectLayer >= ls.fanOffFirstLayers
        fun fanTo(pct: Double) { if (pct != fanNow) { out.write("M106 S${whole(255 * pct / 100, "a part fan speed")}\n"); fanNow = pct } }
        // retraction length: the next exact path's own when it has one (the travel into it), else the filament's;
        // what was retracted is restored (an exact program only: other programs restore the filament's length)
        var nextRetract: Double? = null
        var retractedMm = 0.0
        // an arched lifted bridge's layer (LayerStart.archedBridge): its own speeds when the object sets them (plan.technique.bridge.print.speed, every
        // extrusion unless the path gives speeds per segment, as the first layer over the hollow and the ramp after it do;
        // plan.technique.bridge.travel.speed, the most any head move without one may take: travels, lifts, drops. Not
        // retractions and their restores: the head
        // stays still in them, and capped at 8 mm/s a retraction pulled the filament back too slowly to break it off clean)
        var bridgeLayer = false
        var printTempLayer = false
        fun moveF(v: Double): Double = if (bridgeLayer) s.bridgeMoveSpeed?.let { Math.min(v, it) } ?: v else v
        /** Whether [lp], the path just laid, is a waved bridge's bead (on an arched bridge's layer): its own retraction and wipe apply. */
        fun leavingBead(lp: Extrude?) = bridgeLayer && lp != null && lp.feature.startsWith("Wave overhang")
        /**
         * The retraction, [length] and [wipe] the filament's unless a short hop's ([departForTravel]); an exact path's own
         * length and a waved bridge's bead's own retraction and wipe come first.
         */
        fun retract(length: Double = s.retractMm, wipe: Boolean = s.wipe) {
            // leaving a waved bridge's bead: the object's own retraction and wipe when it sets them (plan.technique.bridge.wave.retract
            // / wave.wipe), wherever the retraction falls (a lift, a travel)
            val lp = lastPath
            val bead = leavingBead(lp)
            val len = nextRetract ?: (if (bead) s.bridgeWaveRetractMm else null) ?: length
            // no wipe after a line the head leaves below its highest point (an X or an edge strip laid sloping down to the
            // span's edge): the wipe retraces it at the head's height, under the line where the line rises
            val endsLow = lp != null && leftLow(lp, x, y)
            if (bead && lp != null && ((s.bridgeWaveWipe ?: wipe)) && !exact && s.wipeDistanceMm > 0 && !x.isNaN() && !endsLow) {
                // retrace the bead backwards while retracting (retract_before_wipe of it first, the rest spread over the wipe)
                val pre = len * s.retractBeforeWipe
                if (pre > 0) out.write("G1 E-${n(pre)} F${f(s.retractSpeed)}\n")
                val pts = wipePoints(lp, x, y, s.wipeDistanceMm)
                var wx = x; var wy = y
                val total = pts.windowed(2, 2).sumOf { (a, b) -> Math.hypot(a - wx, b - wy).also { wx = a; wy = b } }
                wx = x; wy = y
                var k = 0
                while (k + 1 < pts.size) {
                    val ax = pts[k]; val ay = pts[k + 1]
                    val seg = Math.hypot(ax - wx, ay - wy)
                    val de = if (total > 0) (len - pre) * seg / total else 0.0
                    out.write("G1 X${n(ax)} Y${n(ay)} E-${e(de)} F${f(s.wipeSpeed)}\n")
                    wx = ax; wy = ay; k += 2
                }
                if (total == 0.0 && len - pre > 0) out.write("G1 E-${n(len - pre)} F${f(s.retractSpeed)}\n")
                x = wx; y = wy
            } else out.write("G1 E-${n(len)} F${f(s.retractSpeed)}\n")
            retracted = true; retractedMm = len
        }
        fun flushLift() {
            if (!liftPending) return
            liftPending = false
            if (!retracted) retract()
            // only ever RISE here: when the head is above this layer (arriving from a taller finished
            // object), the next travel moves sideways at that height first and descends after
            val hop = lz + s.zHopUm / 1000.0
            if (z < hop - 1e-9) { out.write("G1 Z${n(hop)} F${f(moveF(s.travelSpeed))}\n"); z = hop }
        }
        /** Retracted, lifted clear of what is printed on the way, to ([px], [py]), waiting [dwellS] there (a Park step). */
        fun park(px: Double, py: Double, dwellS: Double) {
            flushLift()
            if (!retracted) retract()
            // clear of what is printed on the way there (Clearance; from an unknown place, of everything printed)
            val tip = if (x.isNaN()) maxOf(lz, clearance.highest) else clearance.need(x, y, px, py, lz)
            val hop = tip + s.zHopUm / 1000.0
            if (z.isNaN() || z < hop - 1e-9) { out.write("G1 Z${n(hop)} F${f(s.travelSpeed)}\n"); z = hop }
            out.write("G1 X${n(px)} Y${n(py)} F${f(s.travelSpeed)}\n"); x = px; y = py
            if (dwellS > 0) out.write("G4 P${whole(dwellS * 1000, "a wait (ms)")}\n")
        }
        /**
         * Leaves the path just laid ([lastPath]) for a retracted travel, as before every such travel (and before a tool change,
         * whose travel is one): the retraction, with the wipe back along the path where the writer wipes, nothing when already
         * retracted. Returns where a wipe took the head (the path's end first, then each wipe point), or null. A short hop
         * ([shortHop]: hardware.filament.retract.short.travel.max) retracts the filament's short length and wipes as its
         * short wipe says.
         */
        fun departForTravel(shortHop: Boolean = false): List<Double>? {
            if (retracted) return null
            var wiped: List<Double>? = null
            val lp = lastPath
            val hopLen = if (shortHop) s.shortRetractMm else s.retractMm
            val hopWipe = if (shortHop) s.shortWipe else s.wipe
            val len = nextRetract ?: hopLen
            // no wipe after a path some of whose points lie below its top (a line Z anti-aliasing lowers, a curved
            // layer's), or after an open line the head leaves below its highest point (a line laid sloping down):
            // the wipe retraces it at the head's height, under the line where the line rises
            val lowered = lp?.zs?.let { zs -> zs.min() < lp.zUm || leftLow(lp, x, y) } ?: false
            if (hopWipe && !exact && lp != null && s.wipeDistanceMm > 0 && !leavingBead(lp) && !lowered) {
                // Wipe: retrace the last path backwards while retracting (retract_before_wipe
                // of the retraction happens first, the rest spread over the wipe).
                retractedMm = len
                // a wall loop's wipe inside it (hardware.filament.retract.wipe.inward), the outer wall's and the inner walls':
                // along the outer wall, the wipe's last ooze would lie on the visible face; at the end of the wall beside it
                // (laid after the outer one, inner_outer_inner), the retraction would stand a line behind the face, in line
                // with the seam layer after layer, and show through as a column of scars. Stepping inward, all of the
                // retraction is spread over the wipe, none of it standing where the loop ended
                val inward = s.wipeInward && (lp.closed || lp.ofLoop) && (lp.feature == "Outer wall" || lp.feature == "Inner wall")
                val pre = if (inward) 0.0 else len * s.retractBeforeWipe
                if (pre > 0) out.write("G1 E-${n(pre)} F${f(s.retractSpeed)}\n")
                val pts = if (inward) inwardWipePoints(lp, x, y, s.wipeDistanceMm) else wipePoints(lp, x, y, s.wipeDistanceMm)
                var wx = x; var wy = y
                val total = pts.windowed(2, 2).sumOf { (a, b) -> Math.hypot(a - wx, b - wy).also { wx = a; wy = b } }
                wx = x; wy = y
                var k2 = 0
                while (k2 + 1 < pts.size) {
                    val ax = pts[k2]; val ay = pts[k2 + 1]
                    val seg = Math.hypot(ax - wx, ay - wy)
                    val de = if (total > 0) (len - pre) * seg / total else 0.0
                    out.write("G1 X${n(ax)} Y${n(ay)} E-${e(de)} F${f(s.wipeSpeed)}\n")
                    wx = ax; wy = ay; k2 += 2
                }
                if (total == 0.0 && len - pre > 0) out.write("G1 E-${n(len - pre)} F${f(s.retractSpeed)}\n")
                if (pts.isNotEmpty()) wiped = listOf(x, y) + pts
                x = wx; y = wy
            } else retract(hopLen, hopWipe)
            retracted = true
            return wiped
        }
        /**
         * The travel to path [p]'s start, the head left retracted where it travels lifted ([lifts]: by the filament's hop over
         * the path's layer, straight up before it moves sideways), along [via] (TravelRouter's route; null = straight), first rising
         * to clear what is printed on the way (Clearance); to the point [inside] gives (asked once the head is there, ahead of the
         * last move) in place of the start where the path is restored inside its seam, which it returns. From an unknown place
         * (after a tool change) the head first rises clear of everything printed so far. [liftMm]: the lift over the layer (a
         * short hop's own, hardware.filament.retract.short.z_hop); what is printed in the way is cleared by the filament's z hop.
         *
         * Onto a scarf seam's ramp, whose first point lies below the layer's top, an unretracted travel at the layer's height goes
         * down on its way, in the one move: lowered after it, the nozzle would stand over the ramp's first point, the thinnest gap
         * of the layer, with the pressure of the line before still in it. A fraction of a layer lower at the travel's end only, where
         * the ramp is laid at that height anyway. A lifted head comes straight down there instead, retracted, to the ramp's
         * height at once; and so does a retracted one that travels at the layer's height (no z hop): its travel may be long and
         * cross what the layer has laid.
         */
        fun travelTo(p: Extrude, via: LongArray?, lifts: Boolean, liftMm: Double = s.zHopUm / 1000.0, insideOf: () -> DoubleArray?): DoubleArray? {
            val pz = p.zUm / 1000.0
            val sx = p.xy[0] / 1000.0; val sy = p.xy[1] / 1000.0
            val zHop = s.zHopUm / 1000.0
            val hop = pz + liftMm
            // after a tool change the head's place is unknown: rise where it is, clear of everything printed so far
            if (z.isNaN()) { val up = maxOf(hop, clearance.highest + zHop); out.write("G1 Z${n(up)} F${f(moveF(s.travelSpeed))}\n"); z = up }
            // plastic this travel must clear above the layer (a taller finished object, a curved layer's higher part, a
            // support's top beside a bridge): the head rises straight up to clear the tip, its cone, and its body, then
            // crosses, then comes down (Clearance)
            // over a detour (TravelRouter) the head follows the via points: the need is the greatest over its legs
            val tipNeeds = if (x.isNaN()) pz else run {
                var need = pz; var ax = x; var ay = y
                via?.let { vs -> var k = 0; while (k + 1 < vs.size) { val vx = vs[k] / 1000.0; val vy = vs[k + 1] / 1000.0; need = maxOf(need, clearance.need(ax, ay, vx, vy, pz)); ax = vx; ay = vy; k += 2 } }
                maxOf(need, clearance.need(ax, ay, sx, sy, pz))
            }
            if (tipNeeds > pz + 1e-9 && z < tipNeeds + zHop - 1e-9) {
                if (!retracted) { retract(); retracted = true }
                out.write("G1 Z${n(tipNeeds + zHop)} F${f(moveF(s.travelSpeed))}\n"); z = tipNeeds + zHop
            }
            // the lift straight up where the head is, before it moves sideways: lifted on the way, the nozzle would leave at
            // the layer's height and pass over what is laid beside it (the line it just left, a top it finished) with almost
            // none of the lift under it (DECISIONS 91)
            if (lifts && z < hop - 1e-9) { out.write("G1 Z${n(hop)} F${f(moveF(s.travelSpeed))}\n"); z = hop }
            // the detour around the layer's other islands first (TravelRouter)
            via?.let { vs ->
                var k = 0
                while (k + 1 < vs.size) {
                    val vx = vs[k] / 1000.0; val vy = vs[k + 1] / 1000.0
                    out.write("G1 X${n(vx)} Y${n(vy)} F${f(moveF(s.travelSpeed))}\n")
                    x = vx; y = vy; k += 2
                }
            }
            val inside = insideOf()
            val tx = inside?.get(0) ?: sx; val ty = inside?.get(1) ?: sy
            if (x.isNaN() || n(tx) != n(x) || n(ty) != n(y)) {   // none to where the head is
                val endZ = if (p.scarfRamp && !retracted && z <= pz + 1e-9) p.zs!![0] / 1000.0 else z
                out.write("G1 X${n(tx)} Y${n(ty)}${if (endZ != z) " Z${n(endZ)}" else ""} F${f(moveF(s.travelSpeed))}\n"); z = endZ
            }
            x = tx; y = ty
            return inside
        }
        /**
         * A closed outer wall after a retracted travel: the point a line inside its seam where the head comes down, restores
         * there, and moves onto the seam with nothing pushed (hardware.filament.retract.return.inside), or null: restored at the
         * seam, the retraction's push leaves a blob on the visible face where a scarf seam's ramp starts thinnest. Flat walls and a
         * scarf's ramp only (whose top is the layer's): a loop lowered as a whole (Z anti-aliasing) has its top below the layer,
         * and the move onto its start would travel below the layer.
         */
        fun insideFor(p: Extrude): DoubleArray? =
            if (retracted && p.exact == null && (p.closed || p.ofLoop) && p.feature == "Outer wall" && (p.zs == null || p.scarf) && s.returnInside && s.returnDistanceMm == null) insidePoint(p) else null
        /**
         * The first line laid after step [i] (a tool change) and its step index: the incoming filament's first line (its purge
         * on the purge tower, or its first line on a part), past object markers, fan settings, and temperatures set without a
         * wait. Null where something else that moves or holds the head comes first (a wait, a pause, a filament swap, a park, a
         * lift, custom g-code, a layer change, another change), or the line is printed exactly as given (a calibration cell's).
         */
        fun firstLineAfter(i: Int): IndexedValue<Extrude>? {
            for (j in i + 1 until program.steps.size) when (val st = program.steps[j]) {
                is ObjectStart, is ObjectEnd, is plymeld.program.SetFan -> {}
                is plymeld.program.SetTemp -> if (st.wait) return null
                is Extrude -> return if (st.exact == null) IndexedValue(j, st) else null
                else -> return null
            }
            return null
        }
        /**
         * The cooling dwell after layer start [ls] (plan.mechanism.cooling.dwell.enabled; a gap found reviewing a
         * slice: a small post's top printed in 0.1-5 s a layer at the minimum speed, no wait): the nozzle parked where the head's
         * edge just clears the layer's printed area (the head's reach from the nozzle, hardware.tool.head.size / head.nozzle.x/y),
         * on the nearest side that keeps it on the bed, waiting what the layer still falls short; without the head's size or
         * room on the bed, a comment says so and nothing waits (a hot nozzle held over the part would warm it).
         */
        fun coolingDwell(ls: LayerStart) {
            val shortS = dwellOf[ls] ?: return
            if (shortS < 0.05) return
            val by = dwellBy.getValue(ls)
            // lift (plan.mechanism.cooling.dwell.style: kept clear of the model, so ooze is not
            // trailed over it): retracted, straight up
            // where the layer ended, within the machine's height, then the wait; the next layer comes back down on its own
            if (by.coolingDwellStyle == "lift") {
                flushLift()
                if (!retracted) retract()
                val top = s.maxPrintHeightMm
                val up = minOf((if (z.isNaN()) lz else z) + by.coolingDwellLiftUm / 1000.0, top)
                out.write("; cooling dwell: the layer ${"%.1f".format(java.util.Locale.ROOT, shortS)} s short of its minimum time at the minimum speed, the head lifted\n")
                if (z.isNaN() || up > z + 1e-9) { out.write("G1 Z${n(up)} F${f(moveF(s.travelSpeed))}\n"); z = up }
                out.write("G4 P${whole(shortS * 1000, "a wait (ms)")}\n")
                return
            }
            val ps = layerPaths[ls] ?: return
            if (ps.isEmpty()) return
            var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
            for (p in ps) for (k in 0 until p.xy.size / 2) { val px = p.xy[2 * k] / 1000.0; val py = p.xy[2 * k + 1] / 1000.0
                x0 = minOf(x0, px); x1 = maxOf(x1, px); y0 = minOf(y0, py); y1 = maxOf(y1, py) }
            val bed = plate.bedUm?.let { b -> DoubleArray(4) { b[it] / 1000.0 } }
            val reach = if (reaches.isEmpty()) null else DoubleArray(4) { i -> reaches.maxOf { it[i] } / 1000.0 }
            if (bed == null || reach == null) { out.write("; cooling dwell: ${"%.1f".format(java.util.Locale.ROOT, shortS)} s short, no wait: the head's size or the bed is not set\n"); return }
            val cx = if (x.isNaN()) (x0 + x1) / 2 else x.coerceIn(bed[0], bed[2]); val cy = if (y.isNaN()) (y0 + y1) / 2 else y.coerceIn(bed[1], bed[3])
            // reach: [-X, +X, -Y, +Y] from the nozzle; the nozzle where that edge of the head meets the printed area's side
            val spots = listOf(x1 + reach[0] to cy, x0 - reach[1] to cy, cx to y1 + reach[2], cx to y0 - reach[3])
                .filter { (px, py) -> px in bed[0]..bed[2] && py in bed[1]..bed[3] }
            val spot = spots.minByOrNull { (px, py) -> Math.hypot(px - cx, py - cy) }
            if (spot == null) { out.write("; cooling dwell: ${"%.1f".format(java.util.Locale.ROOT, shortS)} s short, no wait: no room on the bed beside the layer for the head\n"); return }
            out.write("; cooling dwell: the layer ${"%.1f".format(java.util.Locale.ROOT, shortS)} s short of its minimum time at the minimum speed\n")
            park(spot.first, spot.second, shortS)
        }
        /**
         * Whether the head retracts after step [i], a path ending at ([ex], [ey]) mm: the next step that moves is a travel that
         * retracts, a layer change, a tool change, or a park. False where that is not known (custom g-code, a pause, a lift, a
         * filament swap) and after the last path (the end template's moves follow it): coasting ([SliceSettings.coastMm]) lays a
         * path's end with no filament only before a retraction.
         */
        fun retractsAfter(i: Int, ex: Double, ey: Double): Boolean {
            for (j in i + 1 until program.steps.size) when (val st = program.steps[j]) {
                is ObjectEnd, is ObjectStart, is plymeld.program.SetFan -> {}
                is plymeld.program.SetTemp -> if (st.wait) return true
                is Extrude -> {
                    if (st.exact != null) return false
                    val d = Math.hypot(st.xy[0] / 1000.0 - ex, st.xy[1] / 1000.0 - ey)
                    return (d > laid(st).retractMinTravelMm || st.via != null) && st.retractBefore && !st.hops(d)
                }
                is LayerStart, is plymeld.program.ToolChange, is plymeld.program.Park -> return true
                else -> return false
            }
            return false
        }
        // each layer start's first line (by the layer start's step index): its filament opens the layer's part fan
        val layerFirst = HashMap<Int, Extrude>()
        run { var at = -1; for ((i, st) in program.steps.withIndex()) { if (st is LayerStart) at = i else if (st is Extrude && at >= 0) { layerFirst[at] = st; at = -1 } } }
        var lastLayerStart: LayerStart? = null
        var combNow: Lazy<TravelRouter.CombLayer>? = null; var combBelow: Lazy<TravelRouter.CombLayer>? = null; var firstInLayer = false
        for ((stepIndex, step) in program.steps.withIndex()) { reheatBefore[stepIndex]?.forEach { out.write(it.line); setTemp[it.tool] = it.tempC }
            if (step !is Extrude) { widthWritten = null; accelWritten = null }
            if (step is LayerStart) { lastLayerStart?.let { coolingDwell(it) }; lastLayerStart = step; combBelow = combNow; combNow = combOf[stepIndex]; firstInLayer = true }
            when (step) {
            // every object's block is marked by a comment whatever the firmware (objects printed together have their layers
            // merged by height, each at its own heights, so the pre-print check reads each object's lines by these: PlateCheck)
            is ObjectEnd -> { flushLift(); if (exclude) out.write("EXCLUDE_OBJECT_END NAME=${step.name}\n"); out.write(OBJECT_END + step.name + "\n"); s = laidWith }
            // the feature is forgotten at each object's start so its first extrusion names its own (PlateCheck reads each
            // block alone: a quad tube after an elephant ending on an outer wall had its first ring's wall unnamed)
            is ObjectStart -> { out.write(OBJECT_START + step.name + "\n"); if (exclude) out.write("EXCLUDE_OBJECT_START NAME=${step.name}\n"); s = perObject[step.name] ?: plate; objectNow = step.name; feature = "" }
            is plymeld.program.ToolChange -> {
                // The outgoing tool leaves the part as it leaves for any retracted travel (its retraction and wipe, by the
                // settings its last line was laid with; then its lift), and travels, lifted, routed and cleared like any other
                // travel, to where the incoming filament's first line starts (its purge on the tower, or its first line on a
                // part): the change is made there, never standing on what the outgoing filament just laid (made where the last
                // line ended, every change would stand on the last object's face, stringing and blobbing it). Where no line follows directly (a wait, a pause, a swap by hand) or the head's place is
                // not known (the print's first selection), it is made where the head is, retracted.
                // Then the tool-changer sequence the tool changer's own slicer writes for it: the old tool
                // set lower for its park (ToolHeat), the swap, wait for the new tool (its reheat, written ahead, leaves the
                // wait nothing to do where the estimate holds). Afterwards the head's position is unknown, so the
                // incoming line rises first and comes down at its start (see Extrude).
                val sIn = s
                s = laidWith
                flushLift()
                val next = if (exact || x.isNaN()) null else firstLineAfter(stepIndex)
                if (next != null) {
                    val p = next.value
                    val wiped = departForTravel()
                    // routed again from where a wipe left the head, as before any travel
                    val cl = combNow
                    val via = if (wiped == null || cl == null) p.via else replanAfterWipe(cl, combBelow, firstInLayer, wiped, p.xy[0] / 1000.0, p.xy[1] / 1000.0, p, lastPath, detourRatio, detourExtraUm)
                    firstInLayer = false
                    // over the line's start, or over the point inside its seam where it will come down: by the settings the
                    // incoming line is laid with (its object's, as the steps up to it set them)
                    var o = objectNow; var sAt = sIn
                    for (j in stepIndex + 1 until next.index) when (val st = program.steps[j]) { is ObjectStart -> { o = st.name; sAt = perObject[st.name] ?: plate }; is ObjectEnd -> sAt = plate; else -> {} }
                    val sIncoming = o?.let { ownSettings(it, p) ?: perObject[it] ?: plate } ?: sAt
                    travelTo(p, via, lifts = true) { val sOut = s; s = sIncoming; insideFor(p).also { s = sOut } }
                    changedOver = p
                } else if (!retracted) retract()
                s = sIn
                // the tool put down: as its park sets it (ToolHeat), else its idle temperature; none where it stays as it is
                val parked = if (stepIndex in parkC) parkC[stepIndex] else step.fromIdleC
                if (step.fromTool != null && parked != null) { out.write("M104 S$parked T${step.fromTool}\n"); setTemp[step.fromTool!!] = parked }
                out.write("T${step.tool}\n")
                toolInHand = step.tool
                step.tempC?.let { out.write("M109 S$it T${step.tool}\n"); setTemp[step.tool] = it }
                pressureAdvanceFor(step.tool)
                x = Double.NaN; y = Double.NaN; z = Double.NaN
            }
            is plymeld.program.FilamentSwap -> {
                // swapped by hand at the pause before it (Pauses.placeSwaps): noted for the file's filament accounting (the
                // header and the pre-print check read the note: FILAMENT_SWAP), the new filament brought to its temperature
                flushLift()
                out.write("$FILAMENT_SWAP T${step.tool} filament ${step.fromId} -> ${step.toId} (${step.fromSpool} -> ${step.toSpool}, swapped by hand at the pause)\n")
                step.tempC?.let { if (!retracted) retract(); out.write("M109 S$it T${step.tool}\n"); toolTemp[step.tool] = it; setTemp[step.tool] = it }
            }
            is plymeld.program.Pause -> {
                flushLift()
                val cmd = s.pauseGcode ?: error("a pause is asked for (${step.reason}) but the machine has no pause command (machine_pause_gcode)")
                out.write("; PAUSE: ${step.reason}\n" + Template.render(cmd, vars) + "\n")
                // the temperatures back as they were, the tool in hand waited for: a printer may turn its nozzles off while
                // paused (a Creator 5 set every nozzle to 0 and kept the bed), and printing would resume with a cold nozzle
                // where no tool change follows to heat it. Where the printer kept them, the wait ends at once.
                for ((t, c) in setTemp.toSortedMap()) if (t != toolInHand) out.write("M104 S$c T$t\n")
                setTemp[toolInHand]?.let { out.write("M109 S$it T$toolInHand\n") }
            }
            is LiftTo -> {
                flushLift()
                val tz = step.zUm / 1000.0
                if (z < tz - 1e-9) {
                    if (!retracted) retract()
                    out.write("G1 Z${n(tz)} F${f(moveF(s.travelSpeed))}\n"); z = tz
                }
            }
            is LayerStart -> {
                // a waved bridge's last bead on its layer: its retraction and wipe now, on the layer it was laid on (written after
                // the layer change, the wipe back along the bead read as a move below the next layer)
                if (!retracted && !exact && leavingBead(lastPath)) retract()
                flushLift()
                layersWritten.tick()
                lz = step.zUm / 1000.0
                bridgeLayer = step.archedBridge
                printTempLayer = step.printTemp
                out.write(dialect.layerChange(n(lz), n(step.heightUm / 1000.0)))
                step.island?.let { out.write("${LayerStart.ISLAND_MARK}$it\n") }
                val layerVars = { name: String ->
                    when (name) {
                        "layer_z" -> Template.num(lz)
                        "layer_number" -> Template.num(step.index.toLong())
                        // the name other slicers' templates use (investigation)
                        "layer_num" -> Template.num(step.index.toLong())
                        else -> vars(name)
                    }
                }
                s.layerChangeGcode.takeIf { it.isNotBlank() }?.let { out.write(Template.render(it, layerVars) + "\n") }
                // part fan: off for an object's first layers (a new object after one with the fan on
                // turns it off again), on from each line's filament's fan-off layers (hardware.filament.cooling.fan_off_layers)
                // (an exact program sets its fan with SetFan only)
                if (!exact && step.objectLayer == 0 && fanOn) { out.write("M106 S0\n"); fanOn = false; fanNow = 0.0 }
                objectLayer = step.objectLayer
                // past the fan-off layers of the layer's first line: its fan here; each line's own from its first (layerFan)
                val opens = layerFirst[stepIndex]?.let(::laid) ?: plate
                if (!exact && step.objectLayer == opens.fanOffFirstLayers) { out.write("M106 S${whole(255 * opens.fanMinPct / 100, "a part fan speed")}\n"); fanOn = true; fanNow = opens.fanMinPct }
                first = step.objectLayer == 0
                // Minimum layer time (slowOf, worked out above, per object; 1 = not slowed)
                slowLayer = slowOf[step]
                liftPending = true
            }
            is plymeld.program.SetTemp -> {
                if (step.wait && !retracted) { flushLift(); if (!retracted) retract() }   // a wait holds the nozzle still: retracted, against oozing
                out.write("${if (step.wait) "M109" else "M104"} S${step.tempC} T${step.tool}\n")
            }
            is plymeld.program.SetFan -> fanTo(step.pct)
            is plymeld.program.SetPressureAdvance -> out.write(pressureAdvanceLine(step.seconds) + "\n")
            is plymeld.program.Custom -> { flushLift(); out.write("; ${step.label}\n" + Template.render(step.gcode, vars) + "\n") }
            // lift clear, retracted, travel there, and wait
            is plymeld.program.Park -> park(step.xUm / 1000.0, step.yUm / 1000.0, step.dwellS)
            is Extrude -> {
                // the settings of this path's part group (a part with settings of its own: perObjectPart), else of its tool
                // in its object (a part printing with another filament: perObjectTool), else its object's
                objectNow?.let { o -> s = ownSettings(o, step) ?: perObject[o] ?: plate }
                laidWith = s
                writing = step; writingZ = lz
                nextRetract = step.exact?.retractMm
                flushLift()
                val p = step
                if (ownTemps) {
                    // this object's temperature for this layer: waited for on a first layer (adhesion), set on the way after
                    // an arched bridge's top layer printed as usual (LayerStart.printTemp): the print temperature, waited for when it
                    // is a rise (a thin top layer would otherwise be laid while the nozzle heats)
                    // the bridge temperature on the arched bridge's own layers only (as the whole object's from its second
                    // layer, it would print the rest of the object cooler, weakening its bonds): waited for both
                    // ways, so the nozzle is already cooler when the first strand goes over air and hot again for the wall above
                    val bridgeTemp = s.bridgeTempC?.takeIf { objectNow in bridgeObjects }
                    val want = if (first) s.nozzleTempFirstC else if (printTempLayer) s.nozzleTempC else if (bridgeLayer) bridgeTemp ?: s.nozzleTempC else s.nozzleTempC
                    if (toolTemp[p.tool] != want) {
                        val wait = first || (printTempLayer && want > (toolTemp[p.tool] ?: 0)) || bridgeTemp != null
                        if (wait) { if (!retracted) retract(); out.write("M109 S$want T${p.tool}\n") } else out.write("M104 S$want T${p.tool}\n")
                        toolTemp[p.tool] = want; setTemp[p.tool] = want
                    }
                }
                // the path's highest Z (the lifts clear it); a curved path starts at its first vertex's own Z
                val pz = p.zUm / 1000.0
                val startZ = (p.zs?.get(0) ?: p.zUm) / 1000.0
                // a calibration cell is read alone (its block from its CELL line): it states its width and acceleration
                p.exact?.let { out.write("; CELL: ${it.label}\n"); widthWritten = null; accelWritten = null }
                val sx = p.xy[0] / 1000.0; val sy = p.xy[1] / 1000.0
                // travel
                val d = if (x.isNaN()) Double.POSITIVE_INFINITY else Math.hypot(sx - x, sy - y)
                val hiddenTravel = !p.retractBefore
                // where a wipe took the head (the path's end first, then each wipe point), when it did
                var wiped: List<Double>? = null
                // a speck's hop (Extrude.hops): lifted over the wall it crosses below, not retracted
                val speckHop = p.hops(d)
                val retracts = (d > s.retractMinTravelMm || p.via != null) && !hiddenTravel && !speckHop
                // a short hop (hardware.filament.retract.short.travel.max): a travel that retracts here, no longer than that
                // along its route from where the path just laid ended; not where the head is already retracted (a layer's
                // first travel, after a lift or a wait), nor into a path printed exactly as given
                val shortHop = retracts && !retracted && p.exact == null && !x.isNaN() &&
                    s.shortTravelMaxMm?.let { p.travelMm(x, y) <= it } == true
                if (retracts) wiped = departForTravel(shortHop)
                // the path's feature and width after the retraction and its wipe, which belong to the path just laid (written
                // before them, a wipe along an inner wall was labelled as the outer wall that followed)
                if (p.feature != feature) { out.write(dialect.feature(p.feature)); feature = p.feature; widthWritten = null }
                n(p.widthUm / 1000.0).let { wt -> if (wt != widthWritten) { out.write(dialect.width(wt)); widthWritten = wt } }
                // the travel's route: TravelRouter planned it from the path's end, and a wipe left the head up to its distance back
                // along the path, so it is planned again from there (on the regression Benchy, 77 of the 123 travels
                // still crossing their own island's outer wall were a wipe's: its end cut back across the wall it had followed)
                // After a tool change made over this line's start the route was already taken (the change's travel): from the
                // head's unknown place after the change it rises and goes straight back over the start
                val w = wiped; val cl = combNow
                val via = if (p === changedOver) null else if (w == null || cl == null) p.via else replanAfterWipe(cl, combBelow, firstInLayer, w, sx, sy, p, lastPath, detourRatio, detourExtraUm)
                changedOver = null
                firstInLayer = false
                // the most it may accelerate: its object's cap (plan.mechanism.motion.acceleration.max), and its first segment's
                // region's (Extrude.accelMax; the rest per segment, below)
                val accelBase = listOfNotNull(accelFor(p.feature), (pathSettings[p] ?: s).accelMax).min()
                whole(minOf(p.exact?.accel ?: accelBase, p.accelMax?.get(0)?.takeIf { !it.isNaN() } ?: Double.POSITIVE_INFINITY), "an acceleration").let { a -> if (a != accelWritten) { out.write(dialect.accel(a)); accelWritten = a } }
                val inside = travelTo(p, via, (d > s.retractMinTravelMm || p.via != null || speckHop) && !hiddenTravel,
                    if (shortHop) s.shortZHopUm / 1000.0 else s.zHopUm / 1000.0) { insideFor(p) }
                // the drop to the path's start: at the travel's speed, or, on a lifted bridge's layer with its own, at that
                val dropF = if (bridgeLayer && s.bridgeMoveSpeed != null) " F${f(moveF(s.travelSpeed))}" else ""
                // (none onto a scarf's ramp the travel already went down to: travelTo).
                // Restored inside the seam: at the path's top there (a ramp's start lies below the layer, and the walls already laid
                // inside it stand at the layer's top), then onto the start, going down to it on the way
                val dropTo = if (inside != null) pz else startZ
                if (z != dropTo) { out.write("G1 Z${n(dropTo)}$dropF\n"); z = dropTo }
                // the push back: an exact path's standing still here; any other path's below, once its plastic per mm is known
                // (part of it may be spread over the path's first mm: hardware.filament.retract.return.distance)
                val toReturn = if (retracted) retractedMm else 0.0
                if (retracted && p.exact != null) out.write("G1 E${n(retractedMm)} F${f(s.deretractSpeed)}\n")
                retracted = false
                nextRetract = null
                // printed from here on: every later travel clears it
                clearance.add(p.xy, p.closed, p.zUm, p.zs)
                val ex = p.exact
                if (ex != null) {
                    // exactly as given: the bead model times the path's own flow ratio, its own speed per segment; a path with its own
                    // Z and thickness per vertex (a scarf seam's ramp on the seam plate, Scarf.extrudes) lays each segment from the
                    // mean of its ends' thickness and rises with its Z, as the writer's own paths do; so with a width per vertex (a wall
                    // of varying width, planned as a slice plans it: the wave shelves' upper layers). A path with its own filament
                    // per mm (Extrude.ePerMmOverride: a wave bead's own section, nothing to squash it against, as the planner lays
                    // one) lays that, times its flow ratio; each segment times its own share (Extrude.flowShares), and accelerating
                    // no faster than its own cap (Extrude.accelMax: the shelves' walls over their beads)
                    fun eOf(hUm: Double, wUm: Double) = hUm / 1000.0 * (wUm / 1000.0 - hUm / 1000.0 * (1 - Math.PI / 4)) / filamentArea * ex.flowRatio
                    val ePerMmX = p.ePerMmOverride?.let { it * ex.flowRatio } ?: eOf(p.heightUm.toDouble(), p.widthUm.toDouble())
                    val varies = p.ePerMmOverride == null && (p.heights != null || p.widths != null)
                    val m = p.xy.size / 2
                    var curF = ""
                    for (k in 1..(if (p.closed) m else m - 1)) {
                        val fk = f(ex.speed(k - 1))
                        if (fk != curF) { out.write("G1 F$fk\n"); curF = fk }
                        p.accelMax?.let { am -> whole(minOf(ex.accel, am[k - 1].takeIf { !it.isNaN() } ?: Double.POSITIVE_INFINITY), "an acceleration").let { a -> if (a != accelWritten) { out.write(dialect.accel(a)); accelWritten = a } } }
                        val idx = k % m
                        val nx = p.xy[2 * idx] / 1000.0; val ny = p.xy[2 * idx + 1] / 1000.0
                        val len = Math.hypot(nx - x, ny - y)
                        val nz = p.zs?.let { it[idx] / 1000.0 } ?: z
                        val eMm = (p.flowShares?.get(k - 1) ?: 1.0) * if (!varies) ePerMmX else eOf(p.heights?.let { (it[k - 1] + it[idx]) / 2.0 } ?: p.heightUm.toDouble(),
                            p.widths?.let { (it[k - 1] + it[idx]) / 2.0 } ?: p.widthUm.toDouble())
                        if (len > 0 || nz != z) out.write("G1 X${n(nx)} Y${n(ny)}" + (if (nz != z) " Z${n(nz)}" else "") + " E${e(len * eMm)}\n")
                        x = nx; y = ny; z = nz
                    }
                    out.write("; CELL END\n")
                    lastPath = p
                    continue
                }
                // extrude
                // a scarf seam's ramp and closing pass: times the scarf's own flow (plan.technique.scarf_seam.flow)
                val scarfFlow = if (p.scarf) (pathSettings[p] ?: s).scarfFlow else 1.0
                val ePerMm = p.ePerMmOverride ?: (p.heightUm / 1000.0 * (p.widthUm / 1000.0 - p.heightUm / 1000.0 * (1 - Math.PI / 4)) / filamentArea * s.flowRatio *
                    featureFlow(p.feature) * scarfFlow)
                // a lifted bridge's own print speed: exactly as set, no slow-down for layer time, no floor, no overhang grading,
                // no cap by length (lengthCap); the melt cap stays (it lowers a speed only where the
                // filament cannot melt fast enough)
                val meltCap = s.maxVolumetric / (p.heightUm / 1000.0 * (p.widthUm / 1000.0 - p.heightUm / 1000.0 * (1 - Math.PI / 4)))
                // a path with its own speeds per segment (an arched bridge's layers: its slow speed over air only, ramping
                // up layer by layer) takes them where given and the usual speed elsewhere; without them, every extrusion of the
                // bridge's layers at its print speed, as before
                val segFixed = p.segmentSpeeds
                // wave beads on a waved bridge's first layer keep their own speed (plan.technique.wave_overhang.speed)
                // the fastest it may print: its object's cap (plan.mechanism.motion.speed.max), over every speed below (a region's,
                // per segment: Extrude.speedMax)
                val cap = minOf(meltCap, (pathSettings[p] ?: s).speedMax ?: Double.POSITIVE_INFINITY)
                val fixedSpeed = if (!bridgeLayer || segFixed != null || p.feature == "Wave overhang" || p.feature == "Wave overhang, layer above") null else s.bridgePrintSpeed?.let { v -> Math.min(scaled(pathSettings[p] ?: s, v), cap) }
                /** Segment [k]'s own speed (mm/s), the melt cap and the caps applied; null = the usual. */
                fun ownSpeed(k: Int): Double? = segFixed?.get(k)?.takeIf { !it.isNaN() }?.let { Math.min(scaled(pathSettings[p] ?: s, it), cap) }
                val slowF = slowLayer?.get(pathObject[p])?.let { if (p.feature in VISIBLE) it[1] else it[0] } ?: 1.0
                // one cap on every segment (the purge tower's first layer: plan.mechanism.purge.tower.first_layer.speed) caps the
                // path's own speed, so the path is still fitted to arcs; caps that differ along it are laid segment by segment
                val uniformCap = p.speedMax?.let { a -> a.firstOrNull()?.takeIf { c -> !c.isNaN() && a.all { it == c } } }
                val unslowed = pathSpeed(p, first)
                val slowed = Math.max(Math.min(s.slowDownMinSpeed, unslowed), unslowed * slowF)
                val baseSpeed = Math.min(fixedSpeed ?: slowed, uniformCap ?: Double.POSITIVE_INFINITY)
                // a scarf seam's ramp at constant flow: each segment's own speed ([rampSpeeds], every cap on the path in it but a
                // region's, applied below), all slowed alike for the layer's minimum time: its flow stays one, and its time grows by
                // as much as the slow-down counted ([pathSeconds])
                val ramp = if (fixedSpeed != null) null else rampSpeeds(p, unslowed, first)?.let { a -> DoubleArray(a.size) { a[it] * (slowed / unslowed) } }
                val m = p.xy.size / 2
                val count = if (p.closed) m else m - 1
                // variable width (arachne center lines) or a curved layer's varying thickness: each segment's
                // extrusion from the mean of its ends' widths and thicknesses; the speed cap above uses the
                // widest and thickest (widthUm, heightUm). A path with its own flow (ironing) keeps it: the bead model does
                // not apply to it (an arched bridge's ironed top layer follows the arch, so carries thicknesses, and
                // was laid a whole line's plastic from them, about 36 times its flow)
                val beadE = if (p.ePerMmOverride != null || (p.widths == null && p.heights == null)) null else {
                    val fl = s.flowRatio * featureFlow(p.feature) * scarfFlow
                    val ws = p.widths; val hs = p.heights
                    DoubleArray(count) { k ->
                        val w = if (ws == null) p.widthUm / 1000.0 else (ws[k] + ws[(k + 1) % m]) / 2000.0
                        val h = if (hs == null) p.heightUm / 1000.0 else (hs[k] + hs[(k + 1) % m]) / 2000.0
                        h * (w - h * (1 - Math.PI / 4)) / filamentArea * fl
                    }
                }
                // each segment's own share of it (Extrude.flowShares: a wave bead where its strip is narrower than the spacing)
                val shares = p.flowShares
                val segE = if (shares == null) beadE else DoubleArray(count) { k -> (beadE?.get(k) ?: ePerMm) * shares[k] }
                // the path's length seen from above, for the restore spread over its start and the coasting at its end
                val pathMm = if (s.returnDistanceMm == null && s.coastMm == null) 0.0 else (1..count).sumOf { k ->
                    val a = k - 1; val b = k % m
                    Math.hypot((p.xy[2 * b] - p.xy[2 * a]) / 1000.0, (p.xy[2 * b + 1] - p.xy[2 * a + 1]) / 1000.0)
                }
                // coasting (hardware.filament.retract.coast.distance): the path's last mm with no filament pushed, before a
                // retraction only; a path no longer than it is laid whole
                val coastMm = s.coastMm?.takeIf { it > 0 && pathMm > it && run {
                    val e = if (p.closed) 0 else m - 1
                    retractsAfter(stepIndex, p.xy[2 * e] / 1000.0, p.xy[2 * e + 1] / 1000.0)
                } } ?: 0.0
                // the restore spread over the path's first mm (hardware.filament.retract.return.distance; never into the coasting),
                // as much as the tool's limit on a move's extruded cross-section (hardware.tool.extrude.section.max) leaves over
                // the line's own plastic; the rest standing still first (all of it with either unset)
                val returnOverMm = s.returnDistanceMm?.let { Math.min(it, pathMm - coastMm) } ?: 0.0
                val returnOnPath = s.extrudeSectionMaxMm2?.takeIf { toReturn > 0 && returnOverMm > 0 }?.let { maxA ->
                    val lineE = segE?.max() ?: ePerMm
                    Math.min(toReturn, returnOverMm * Math.max(0.0, maxA / filamentArea - lineE))
                } ?: 0.0
                if (toReturn - returnOnPath > 1e-9) out.write("G1 E${n(toReturn - returnOnPath)} F${f(s.deretractSpeed)}\n")
                // either laid segment by segment, not fitted to arcs
                val ownEnds = returnOnPath > 0 || coastMm > 0
                // (a ramp at constant flow starts at its first segment's; the move onto the seam, with nothing pushed, is no part of it)
                val startSpeed = if (ramp == null || inside != null) baseSpeed else Math.min(ramp[0], p.speedMax?.get(0)?.takeIf { !it.isNaN() } ?: Double.POSITIVE_INFINITY)
                out.write("G1 F${f(startSpeed)}\n")
                // restored inside the seam: onto it, nothing pushed, and down to a ramp's start in the same move: lowered after it,
                // the nozzle would stand over the seam with the pressure just restored
                if (inside != null) {
                    out.write("G1 X${n(sx)} Y${n(sy)}${if (z != startZ) " Z${n(startZ)}" else ""}\n"); x = sx; y = sy; z = startZ
                }
                // the part fan back to the layer's after a raised overhang fan (a path with overhangs sets its own per segment):
                // the object's own (plan.mechanism.cooling.fan over its filament's), from its filament's fan-off layers, not the plate's
                val fanOnHere = fanOnFor(s)
                val layerFan = if (fanOnHere) s.fanMinPct else 0.0
                if (p.overhangShare == null) fanTo(layerFan)
                // a region's speed caps per segment (MotionRegions): laid segment by segment, not fitted to arcs
                val segCaps = p.speedMax != null && uniformCap == null
                // speeds or accelerations of its own along it (the layers over a wave overhang's beads, an arched bridge's): fitted
                // run by run, below
                val byRun = segFixed != null || p.accelMax != null
                /** Segment [k]'s acceleration, as written: the path's, held to its own cap there (Extrude.accelMax). */
                fun segAccel(k: Int) = whole(minOf(accelBase, p.accelMax?.get(k)?.takeIf { !it.isNaN() } ?: Double.POSITIVE_INFINITY), "an acceleration")
                fun accelTo(k: Int) { if (p.accelMax != null) segAccel(k).let { a -> if (a != accelWritten) { out.write(dialect.accel(a)); accelWritten = a } } }
                if (s.arcFitting && !ownEnds && !segCaps && !byRun && p.overhangShare == null && segE == null && !p.curved && count >= 3) {
                    // Arc fitting (enable_arc_fitting): tolerance = resolution. The path's own points,
                    // closed back to the start for loops; arcs as G2/G3 with I/J relative to here.
                    val pts = DoubleArray(2 * (count + 1))
                    for (k in 0..count) { val idx = k % m; pts[2 * k] = p.xy[2 * idx] / 1000.0; pts[2 * k + 1] = p.xy[2 * idx + 1] / 1000.0 }
                    for (mv in ArcFit.fit(pts, s.resolutionUm / 1000.0, minLengthMm = s.arcSegmentMm ?: 0.0)) {
                        when (mv) {
                            is ArcFit.Line -> { val len = Math.hypot(mv.x - x, mv.y - y); if (len > 0) out.write("G1 X${n(mv.x)} Y${n(mv.y)} E${e(len * ePerMm)}\n") }
                            is ArcFit.Arc -> out.write("${if (mv.cw) "G2" else "G3"} X${n(mv.x)} Y${n(mv.y)} I${n(mv.cx - x)} J${n(mv.cy - y)} E${e(mv.length * ePerMm)}\n")
                        }
                        x = mv.x; y = mv.y
                    }
                    lastPath = p
                    continue
                }
                // overhangs: the speed graded per segment by its overhang share (OverhangSpeed); the
                // wall keeps its own label. A segment hanging past the line below
                // prints at the conditions the filament's overhang share holds at: no faster than its
                // overhang speed, with the part fan at its overhang fan (back to the layer's after)
                val ps = pathSettings[p] ?: s
                val from = OverhangSpeed.from(p.widthUm, p.heightUm)
                var curF = f(startSpeed)
                /** Segment [k]'s (from vertex k) speed (as written) and part fan (%), by its overhang share. */
                fun segSpeedFan(k: Int): Pair<String, Double> {
                    val share = p.overhangShare!![k]
                    val over = share / 1000.0 > from
                    val fk = (ownSpeed(k) ?: fixedSpeed)?.let { f(it) } ?: f(Math.min(cap, overhangSpeed(ps, share, baseSpeed, from)))
                    // the overhang fan over air, on the first layer too, where the fan is otherwise off: a first layer
                    // has over-air shares only where layers follow an arch's underside (its first layer over the hollow)
                    return fk to (if (over && (fanOnHere || first)) Math.max(layerFan, ps.overhangFanPct) else layerFan)
                }
                if (s.arcFitting && !ownEnds && !segCaps && (p.overhangShare != null || shares != null || byRun) && beadE == null && !p.curved && count >= 3) {
                    // Arc fitting on a wall with overhang shares (every outer wall above the first layer has them,
                    // so none was ever fitted), on a wave overhang's fronts joined or thinner in part (flow shares), and on a path
                    // with speeds or accelerations of its own along it: the path in runs of segments that print at one speed,
                    // fan, flow, and acceleration, each run fitted on its own, those changed between runs as segment by segment
                    fun ofSegment(k: Int): Pair<String, Double> = if (p.overhangShare != null) segSpeedFan(k) else f(ownSpeed(k) ?: baseSpeed) to layerFan
                    var a = 0
                    while (a < count) {
                        val sf = ofSegment(a)
                        val runE = ePerMm * (shares?.get(a) ?: 1.0)
                        var b = a
                        while (b + 1 < count && ofSegment(b + 1) == sf && (shares == null || shares[b + 1] == shares[a]) && (p.accelMax == null || segAccel(b + 1) == segAccel(a))) b++
                        accelTo(a)
                        fanTo(sf.second)
                        if (sf.first != curF) { out.write("G1 F${sf.first}\n"); curF = sf.first }
                        val pts = DoubleArray(2 * (b - a + 2))
                        for (k in a..b + 1) { val idx = k % m; pts[2 * (k - a)] = p.xy[2 * idx] / 1000.0; pts[2 * (k - a) + 1] = p.xy[2 * idx + 1] / 1000.0 }
                        for (mv in ArcFit.fit(pts, s.resolutionUm / 1000.0, minLengthMm = s.arcSegmentMm ?: 0.0)) {
                            when (mv) {
                                is ArcFit.Line -> { val len = Math.hypot(mv.x - x, mv.y - y); if (len > 0) out.write("G1 X${n(mv.x)} Y${n(mv.y)} E${e(len * runE)}\n") }
                                is ArcFit.Arc -> out.write("${if (mv.cw) "G2" else "G3"} X${n(mv.x)} Y${n(mv.y)} I${n(mv.cx - x)} J${n(mv.cy - y)} E${e(mv.length * runE)}\n")
                            }
                            x = mv.x; y = mv.y
                        }
                        a = b + 1
                    }
                    lastPath = p
                    continue
                }
                var walked = 0.0
                // the path's last vertex (where the nozzle is, unless a move was merged into the next: below), and the plastic of
                // merged moves not yet written
                var vx = x; var vy = y; var vz = z; var carry = 0.0
                for (k in 1..count) {
                    val idx = k % m
                    val share = p.overhangShare?.get(k - 1)
                    val own = ownSpeed(k - 1)
                    // the segment's region cap (MotionRegions), over whatever speed it prints at
                    val segCap = p.speedMax?.get(k - 1)?.takeIf { !it.isNaN() } ?: Double.POSITIVE_INFINITY
                    // the speed it prints at where nothing slows it: the path's, or its own on a ramp at constant flow (its flow is the
                    // full-height line's there, which the melt cap already holds)
                    val baseK = ramp?.get(k - 1) ?: baseSpeed
                    val capK = if (ramp != null) baseK else cap
                    val speedK: Double? = if (share != null) {
                        val over = share / 1000.0 > from
                        val graded = OverhangSpeed.graded(share / 1000.0, baseK, scaled(ps, s.bridgeSpeed), from)
                        // the overhang fan over air, on the first layer too, where the fan is otherwise off: a first layer
                        // has over-air shares only where layers follow an arch's underside (its first layer over the hollow)
                        fanTo(if (over && (fanOnHere || first)) Math.max(layerFan, ps.overhangFanPct) else layerFan)
                        own ?: fixedSpeed ?: Math.min(capK, if (over && ps.overhangSpeed != null) Math.min(graded, scaled(ps, ps.overhangSpeed!!)) else graded)
                    } else if (segFixed != null) own ?: baseK
                    else if (p.speedMax != null || ramp != null) baseK else null
                    if (speedK != null) { val fk = f(Math.min(speedK, segCap)); if (fk != curF) { out.write("G1 F$fk\n"); curF = fk } }
                    accelTo(k - 1)
                    val nx = p.xy[2 * idx] / 1000.0; val ny = p.xy[2 * idx + 1] / 1000.0
                    val len = Math.hypot(nx - vx, ny - vy)
                    // One rule: the filament for a move is its whole length, in X, Y, and Z, times its bead's
                    // cross-section. Over air the bead is a strand, its full cross-section: a bridge line, a tack (its rise most of
                    // all), a wall segment wholly over air. On what is printed below, the bead fills a
                    // layer measured vertically, which on a slope θ is h cos θ thick at right angles to its surface: its
                    // cross-section that much thinner (the plastic for the slab, h times the area under the line seen from above).
                    val nz = p.zs?.let { it[idx] / 1000.0 } ?: vz
                    val dz = if (vz.isNaN()) 0.0 else nz - vz
                    val length = Math.hypot(len, dz)
                    val strand = p.feature == "Bridge" || p.feature == "Bridge tack" || (share != null && share >= 1000)
                    // 1, or cos θ on a supported slope; nothing for a move straight up or down (a step of a curved layer's surface,
                    // where the top meets a face rising from it: it lays no line, and plastic there reads as a restore)
                    val section = if (len == 0.0) 0.0 else if (strand || length == 0.0) 1.0 else len / length
                    val eSeg = length * section * (segE?.get(k - 1) ?: ePerMm)
                    if (!ownEnds) {
                        // a move inside the line whose plastic the file's E rounds to nothing (a scarf seam's closing pass where
                        // its flow runs out over a narrow loop's short segments) is merged into the next where its point lies
                        // within the slicing tolerance (method.slicing.tolerance: the path is known no closer) of the straight
                        // move that replaces the two: written, "E0" reads as a move without plastic, the line broken in two
                        // there for a reader (the pre-print check read the closing pass's last stretch as a line of its own, at
                        // the line's full width, over the loop's start); its plastic goes with the next move. A point farther
                        // off is kept (an ironing line's step to the next line, its plastic a share of a line's: merged, the
                        // next line would run askew). The line's last move is always written.
                        val eAll = eSeg + carry
                        if (len > 0 || nz != vz) {
                            if (k < count && eAll > 0 && e(eAll) == "0" && run {
                                    val j = (k + 1) % m
                                    val tol = s.resolutionUm / 1000.0
                                    val bx = p.xy[2 * j] / 1000.0; val by = p.xy[2 * j + 1] / 1000.0
                                    // and, on a path with its own heights (a curved layer's), within it of the straight move's
                                    // height there too: the point is where the path bends over the layer's surface (a split at a
                                    // kink of it, a few µm long), and merged away, the straight move cut under or over the
                                    // surface by more than the slicing tolerance
                                    val pzs = p.zs
                                    offChord(nx, ny, x, y, bx, by) <= tol && (pzs == null || z.isNaN() ||
                                        Math.abs(nz - (z + chordT(nx, ny, x, y, bx, by) * (pzs[j] / 1000.0 - z))) <= tol)
                                }) carry = eAll
                            else {
                                out.write("G1 X${n(nx)} Y${n(ny)}" + (if (nz != z) " Z${n(nz)}" else "") + " E${e(eAll)}\n")
                                carry = 0.0; x = nx; y = ny; z = nz
                            }
                        }
                    } else {
                        // the restore's share over this segment (the part of it within the first returnOverMm), and coasting from cut
                        val back = if (returnOverMm > 0) returnOnPath * (Math.min(walked + len, returnOverMm) - Math.min(walked, returnOverMm)) / returnOverMm else 0.0
                        val cut = pathMm - coastMm
                        fun zPart(zz: Double) = if (zz != z) " Z${n(zz)}" else ""
                        when {
                            coastMm == 0.0 || walked + len <= cut -> if (len > 0 || nz != z) out.write("G1 X${n(nx)} Y${n(ny)}${zPart(nz)} E${e(eSeg + back)}\n")
                            walked >= cut -> if (len > 0 || nz != z) out.write("G1 X${n(nx)} Y${n(ny)}${zPart(nz)}\n")
                            else -> {
                                // the segment the coasting starts in: laid to the cut, then on with no filament pushed
                                val t = (cut - walked) / len
                                val cx = x + t * (nx - x); val cy = y + t * (ny - y); val cz = z + t * (nz - z)
                                out.write("G1 X${n(cx)} Y${n(cy)}${zPart(cz)} E${e(eSeg * t + back)}\n")
                                out.write("G1 X${n(nx)} Y${n(ny)}" + (if (nz != cz) " Z${n(nz)}" else "") + "\n")
                            }
                        }
                        walked += len
                        x = nx; y = ny; z = nz
                    }
                    vx = nx; vy = ny; vz = nz
                }
                lastPath = p
            }
        } }
        flushLift()
        out.write("G1 E-${n(s.retractMm)} F${f(s.retractSpeed)}\n")
        out.write(Template.render(s.endGcode, { name ->
            when (name) {
                "max_layer_z" -> Template.num(maxZ)
                "current_extruder" -> Template.num(0)
                else -> vars(name)
            }
        }) + "\n")
        out.finish()
    }

    /** What a path is laid at: its speed, one for the whole path or one per segment (mm/s), its acceleration (mm/s²), and its flow ratio. */
    class LaidAt(val speeds: DoubleArray, val accel: Double, val flowRatio: Double)

    /**
     * What this writer lays the line [pieces] at above an object's first layer (one path, or a scarfed loop's three runs,
     * Scarf.extrudes), by its plate settings: the feature's speed and its caps ([pathSpeed]; a scarf's ramp at constant flow
     * its own along it, [rampSpeeds]), graded over an overhang, its
     * acceleration (its own caps along it, [Extrude.accelMax], left out: the path carries them), and its flow ratio (1 for a path
     * with its own filament per mm); where the path has its own speeds along it ([Extrude.segmentSpeeds]), those, under the
     * melt and speed caps. For a calibration plate whose paths are a
     * slice's, printed exactly as given (the wave shelves' upper layers). What a layer's time does to a slice's speeds (the
     * minimum layer time's slow-down) is not in it.
     */
    fun laidAt(pieces: List<Extrude>): List<LaidAt> {
        if (pieces.size == 3) Line(pieces, pieces[1]).let { l -> for (p in pieces) lineOf[p] = l }
        try {
            return pieces.map { p ->
                val base = pathSpeed(p, first = false); val from = OverhangSpeed.from(p.widthUm, p.heightUm)
                val ramp = rampSpeeds(p, base, first = false)
                val speeds = p.overhangShare?.takeIf { a -> a.any { it / 1000.0 > from } }?.let { a -> DoubleArray(if (p.closed) p.xy.size / 2 else p.xy.size / 2 - 1) { k -> overhangSpeed(plate, a[k], ramp?.get(k) ?: base, from) } } ?: ramp
                val m = p.xy.size / 2; val count = if (p.closed) m else m - 1
                val cap = minOf(plate.maxVolumetric / (p.heightUm / 1000.0 * (p.widthUm / 1000.0 - p.heightUm / 1000.0 * (1 - Math.PI / 4))), plate.speedMax ?: Double.POSITIVE_INFINITY)
                val own = p.segmentSpeeds?.let { a -> DoubleArray(count) { k -> if (a[k].isNaN()) speeds?.get(k) ?: base else minOf(scaled(plate, a[k]), cap) } }
                LaidAt(own ?: speeds ?: doubleArrayOf(base), Math.round(capped(p.feature, plate)).toDouble(), if (p.ePerMmOverride != null) 1.0 else plate.flowRatio * featureFlow(p.feature) * (if (p.scarf) plate.scarfFlow else 1.0))
            }
        } finally { for (p in pieces) lineOf.remove(p) }
    }

    /** A segment's speed (mm/s) at overhang share [share] (thousandths) on a wall laid at [base]: graded toward the bridge speed ([OverhangSpeed]), past [from] no faster than the filament's overhang speed. */
    private fun overhangSpeed(ps: SliceSettings, share: Int, base: Double, from: Double): Double {
        val graded = OverhangSpeed.graded(share / 1000.0, base, scaled(ps, ps.bridgeSpeed), from)
        return ps.overhangSpeed?.takeIf { share / 1000.0 > from }?.let { Math.min(graded, scaled(ps, it)) } ?: graded
    }

    /**
     * [p]'s speed: its own ([ownSpeed]), a scarf seam's ramp and closing pass no faster than the scarf's speed, and the caps
     * by its line's length ([lengthCap]), the lowest of them. A scarf's ramp at constant flow is laid at it where its bead is
     * the layer's full height, faster before that ([rampSpeeds]).
     */
    private fun pathSpeed(p: Extrude, first: Boolean): Double {
        val ps = pathSettings[p] ?: s
        // a scarf seam's ramp and closing pass: no faster than the scarf's own speed (plan.technique.scarf_seam.speed)
        val scarf = if (p.scarf) ps.scarfSpeed else Double.POSITIVE_INFINITY
        return minOf(ownSpeed(p, ps, first), scarf, lengthCap(p, ps, first))
    }

    /**
     * Each segment's speed (mm/s) on [p], a scarf seam's ramp laid at constant flow (plan.technique.scarf_seam.ramp), from
     * [full], its speed at full height ([pathSpeed]): RampSpeed, held to [rampCap]. Null for any other path, for a ramp laid at
     * one speed, and on an object's first layer, where no line goes past the first layer's speed.
     */
    private fun rampSpeeds(p: Extrude, full: Double, first: Boolean): DoubleArray? {
        if (!p.scarfRamp || first || !(pathSettings[p] ?: s).scarfConstantFlow) return null
        return RampSpeed.speeds(p, full, rampCap(p, pathSettings[p] ?: s, first).first)
    }

    /**
     * The fastest a scarf's ramp [p] is laid, however thin its bead, and the setting that says so: the machine's print speed (no
     * printing move goes faster, which the pre-print check holds), its object's cap, and the caps by its line's length. The
     * filament's melt rate is none of them: at constant flow the ramp carries what its full-height line does, held to it
     * already ([ownSpeed]).
     */
    private fun rampCap(p: Extrude, ps: SliceSettings, first: Boolean): Pair<Double, String> = listOfNotNull(
        ps.hiddenSpeed to "the machine's print speed (hardware.machine.<key>.motion.print.speed)",
        ps.speedMax?.let { it to "the fastest any line prints (plan.mechanism.motion.speed.max)" },
        lengthCap(p, ps, first).takeIf { it.isFinite() }?.let { it to "the caps by a line's length (plan.mechanism.motion.short_walls, .steady)" }).minBy { it.first }

    /**
     * How the ramp of a scarfed loop's three runs [pieces] (Scarf.extrudes) is laid by this writer's plate settings, for the
     * plan to say: [full] mm/s where its bead is full height, each segment at [speeds] mm/s with [shares] of the full line's
     * cross-section; [cap] the fastest it may go and [capBy] what says so; [accel] its acceleration (mm/s²).
     */
    class RampLaid(val full: Double, val speeds: DoubleArray, val shares: DoubleArray, val cap: Double, val capBy: String, val accel: Double)
    fun rampLaid(pieces: List<Extrude>): RampLaid {
        require(pieces.size == 3 && pieces[0].scarf) { "a scarfed loop's three runs, its ramp first" }
        val up = pieces[0]
        Line(pieces, pieces[1]).let { l -> for (p in pieces) lineOf[p] = l }
        try {
            val full = pathSpeed(up, first = false); val n = up.xy.size / 2 - 1
            val (cap, by) = rampCap(up, plate, first = false)
            return RampLaid(full, rampSpeeds(up, full, first = false) ?: DoubleArray(n) { full }, DoubleArray(n) { RampSpeed.share(up, it) }, cap, by, accelOf(up, plate))
        } finally { for (p in pieces) lineOf.remove(p) }
    }

    /** The seconds [p], [lenMm] mm long, takes at its unslowed speed ([pathSpeed]; a scarf's ramp at constant flow, [rampSpeeds]), overhangs not counted. */
    private fun pathSeconds(p: Extrude, first: Boolean, lenMm: Double): Double {
        val v = pathSpeed(p, first)
        val ramp = rampSpeeds(p, v, first) ?: return lenMm / v
        return ramp.indices.sumOf { k -> Math.hypot((p.xy[2 * k + 2] - p.xy[2 * k]) / 1000.0, (p.xy[2 * k + 3] - p.xy[2 * k + 1]) / 1000.0) / ramp[k] }
    }

    /** [p]'s feature speed capped by the filament's melt rate for its bead (w, h) and by its object's speed cap (motion.speed.max). */
    private fun ownSpeed(p: Extrude, ps: SliceSettings, first: Boolean): Double {
        val area = p.heightUm / 1000.0 * (p.widthUm / 1000.0 - p.heightUm / 1000.0 * (1 - Math.PI / 4))   // mm²
        return minOf(speedFor(ps, p.feature, first), ps.maxVolumetric / area, ps.speedMax ?: Double.POSITIVE_INFINITY)
    }

    /**
     * The caps by the length of the line [p] lays or belongs to ([lineOf]), one for the whole line, so it is laid at one
     * speed; infinity = none. Both are caps: they never raise a speed, and the lowest of every cap wins.
     *
     * A short wall (plan.mechanism.motion.short_walls.*): a wall loop or line of length L under short_walls.length no faster
     * than short_walls.speed; from there to short_walls.full_length (unset: length, a single step) no faster than a speed
     * rising in a straight line from short_walls.speed at length to the wall's own speed at full_length; from full_length on,
     * no cap. L is the wall's own length: a scarfed loop's, its closing pass left out.
     *
     * A line's steady share (plan.mechanism.motion.steady.share): a line starting and ending at rest at acceleration a takes
     * v²/(2a) of its length to reach v and as much to stop, so at v it is laid steadily over L − v²/a; it is laid no faster
     * than the speed at which that is the share of L: v ≤ sqrt(a · L · (1 − share)), L the line as laid (a scarfed loop's
     * closing pass included) and a the lowest acceleration it is laid at ([accelOf]). Not the purge tower's lines nor the
     * prime line (they push filament through, at speeds of their own), nor a calibration plate's paths (printed as specified),
     * nor a line of no length (its points all one: it lays nothing, and its cap would be 0, a feed that stops the printer).
     * A lifted bridge's own speeds over air (plan.technique.bridge.print.speed, ramp_speeds) are laid as set, by neither cap.
     */
    private fun lengthCap(p: Extrude, ps: SliceSettings, first: Boolean): Double {
        val line = lineOf[p]
        var cap = Double.POSITIVE_INFINITY
        // (short_walls.speed and .full_length read only for a wall the cap may slow: a setting read counts as used)
        val shortMm = ps.shortWallLengthMm
        if (shortMm != null && (p.feature == "Outer wall" || p.feature == "Inner wall")) {
            val wall = line?.wallMm ?: laidMm(p)
            if (wall < shortMm) ps.shortWallSpeed?.let { cap = it }
            else {
                val fullMm = ps.shortWallFullLengthMm ?: shortMm
                if (wall < fullMm) ps.shortWallSpeed?.let { floor -> cap = floor + (ownSpeed(line?.main ?: p, ps, first) - floor) * (wall - shortMm) / (fullMm - shortMm) }
            }
        }
        val share = ps.steadyShare
        if (share != null && p.exact == null && p.feature !in STEADY_EXEMPT) {
            val laid = line?.laidMm ?: laidMm(p)
            val a = (line?.pieces ?: listOf(p)).minOf { accelOf(it, ps) }
            if (laid > 0 && a > 0 && a.isFinite()) cap = minOf(cap, Math.sqrt(a * laid * (1 - share)))
        }
        return cap
    }

    /** [feature]'s acceleration (mm/s²) under the object's cap (motion.acceleration.max). */
    private fun capped(feature: String, ps: SliceSettings): Double = listOfNotNull(accelFor(feature, ps), ps.accelMax).min()
    /** The acceleration (mm/s², as the file writes it) this writer lays a line of [feature] at, by its plate settings: for a calibration plate's lines that stand for a slice's. */
    fun accelOfFeature(feature: String): Double = Math.round(capped(feature, plate)).toDouble()

    /**
     * The lowest acceleration [p] is laid at (mm/s², as the file writes it): a calibration cell's own; else its feature's, under
     * its object's cap (motion.acceleration.max) and its regions' along it ([Extrude.accelMax]).
     */
    private fun accelOf(p: Extrude, ps: SliceSettings): Double {
        p.exact?.let { return Math.round(it.accel).toDouble() }
        val base = capped(p.feature, ps)
        val region = p.accelMax?.filter { !it.isNaN() }?.minOrNull() ?: Double.POSITIVE_INFINITY
        return Math.round(minOf(base, region)).toDouble()
    }

    /**
     * Factor (<= 1) that stretches [extrudeS] of extrusion (an object's paths in a layer and everything after them in it)
     * so that, with [gapS] of other printing before the object's next layer (travel, other layers), the layer below has
     * the minimum layer time to cool.
     */
    private fun slowFactor(extrudeS: Double, gapS: Double, target: Double): Double {
        if (extrudeS + gapS >= target || extrudeS <= 0.0) return 1.0
        return (extrudeS / (target - gapS).coerceAtLeast(extrudeS)).coerceIn(0.0, 1.0)
    }

    /**
     * The factors [hidden, visible] (plan.mechanism.cooling.slowdown.style = "hidden_first") that bring [currentS] (the time until
     * the object's next layer, as now) up to [target]: the [hidden] paths (length mm, speed mm/s each) slowed first, each to
     * no less than the minimum speed [floor] (as the writer applies a factor: max(min(floor, v), v f)); the [visible] paths only for
     * what the hidden ones cannot give. A factor of 0 = every such path at its floor.
     */
    private fun hiddenFirst(currentS: Double, target: Double, floor: Double, hidden: List<Pair<Double, Double>>, visible: List<Pair<Double, Double>>): DoubleArray {
        if (currentS >= target) return doubleArrayOf(1.0, 1.0)
        fun time(ps: List<Pair<Double, Double>>, f: Double) = ps.sumOf { (len, v) -> len / Math.max(Math.min(floor, v), v * f) }
        /** The factor adding [extra] seconds to [ps] (bisection: the time falls as the factor rises); 0 when even that is short. */
        fun factorFor(ps: List<Pair<Double, Double>>, extra: Double): Double {
            val now = time(ps, 1.0)
            if (time(ps, 0.0) - now <= extra) return 0.0
            var lo = 0.0; var hi = 1.0
            repeat(40) { val mid = (lo + hi) / 2; if (time(ps, mid) - now > extra) lo = mid else hi = mid }
            return hi
        }
        val need = target - currentS
        val fromHidden = time(hidden, 0.0) - time(hidden, 1.0)
        if (fromHidden >= need) return doubleArrayOf(factorFor(hidden, need), 1.0)
        return doubleArrayOf(0.0, factorFor(visible, need - fromHidden))
    }

    /**
     * Points (mm, flat x y ...) walking `dist` backwards along the path just printed, starting at
     * its end (x, y). Loops walk back around the loop; open paths stop at their start.
     */
    /**
     * The point (mm) one line width inside wall loop [p]'s start: on its left, where a wall loop's material lies (its
     * outward normal is to the right of its direction), along the bisector of its first and last segments' normals (a
     * loop's run, [Extrude.ofLoop]: its first segment's).
     */
    private fun insidePoint(p: Extrude): DoubleArray {
        val m = p.xy.size / 2
        val x0 = p.xy[0].toDouble(); val y0 = p.xy[1].toDouble()
        val ax = p.xy[2].toDouble() - x0; val ay = p.xy[3].toDouble() - y0
        val bx = if (p.closed) x0 - p.xy[2 * (m - 1)] else ax; val by = if (p.closed) y0 - p.xy[2 * (m - 1) + 1] else ay
        val la = Math.hypot(ax, ay).coerceAtLeast(1e-9); val lb = Math.hypot(bx, by).coerceAtLeast(1e-9)
        // the left normals (-dy, dx) of both segments, averaged
        var nx = -ay / la - by / lb; var ny = ax / la + bx / lb
        val ln = Math.hypot(nx, ny)
        if (ln < 1e-9) { nx = -ay / la; ny = ax / la } else { nx /= ln; ny /= ln }
        return doubleArrayOf((x0 + nx * p.widthUm) / 1000.0, (y0 + ny * p.widthUm) / 1000.0)
    }

    /**
     * A wall loop's wipe (closed, or a loop's run: [Extrude.ofLoop]) from the head at (x, y) (mm), [dist] long in all: first a step one line width (at most [dist])
     * to the loop's left, where a wall loop's material lies, then back along the loop as [wipePoints] retraces it, displaced
     * by that step. The loop's direction is read on its segment nearest the head.
     */
    private fun inwardWipePoints(p: Extrude, x: Double, y: Double, dist: Double): List<Double> {
        val m = p.xy.size / 2
        // the left normals (-dy, dx) of the segments nearest the head, averaged: at a vertex, the two meeting there (their
        // bisector: a step square to one edge at a corner stays on the other edge)
        var best = Double.MAX_VALUE; var sx = 0.0; var sy = 0.0
        for (k in 0 until (if (p.closed) m else m - 1)) {
            val j = (k + 1) % m
            val ax = p.xy[2 * k] / 1000.0; val ay = p.xy[2 * k + 1] / 1000.0; val bx = p.xy[2 * j] / 1000.0; val by = p.xy[2 * j + 1] / 1000.0
            val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
            if (l2 == 0.0) continue
            val t = (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
            val d = Math.hypot(ax + t * dx - x, ay + t * dy - y)
            val l = Math.sqrt(l2)
            if (d < best - 1e-6) { best = d; sx = -dy / l; sy = dx / l } else if (d <= best + 1e-6) { sx += -dy / l; sy += dx / l }
        }
        val ln = Math.hypot(sx, sy).takeIf { it > 1e-9 } ?: return wipePoints(p, x, y, dist)
        val step = Math.min(p.widthUm / 1000.0, dist)
        val nx = sx / ln * step; val ny = sy / ln * step
        val back = wipePoints(p, x, y, dist - step)
        return listOf(x + nx, y + ny) + back.mapIndexed { i, v -> v + if (i % 2 == 0) nx else ny }
    }

    /**
     * Whether the head at (x, y) (mm) leaves the line [p] below the line's highest point: an open line at the nearer of its
     * two ends (it may be laid from either), a loop at its first point, where it closes (an edge strip laid over an arch and
     * back); that point's height against the highest of the line's. False for a level line, and for a scarf's loop, whose
     * closing pass ends at the layer's top over its ramp's start.
     */
    private fun leftLow(p: Extrude, x: Double, y: Double): Boolean {
        val zs = p.zs ?: return false
        if (p.closed) return !p.scarf && zs[0] < zs.max()
        if (x.isNaN()) return false
        val m = p.xy.size / 2
        val dFirst = Math.hypot(p.xy[0] / 1000.0 - x, p.xy[1] / 1000.0 - y); val dLast = Math.hypot(p.xy[2 * m - 2] / 1000.0 - x, p.xy[2 * m - 1] / 1000.0 - y)
        return (if (dFirst < dLast) zs[0] else zs[m - 1]) < zs.max()
    }

    private fun wipePoints(p: Extrude, x: Double, y: Double, dist: Double): List<Double> {
        val m = p.xy.size / 2
        val seq = ArrayList<Double>()
        // vertex order walking backwards from the end
        val order = if (p.closed) (m - 1 downTo 0).toList() + (m - 1 downTo 1).toList() else (m - 2 downTo 0).toList()
        var cx = x; var cy = y; var left = dist
        for (idx in order) {
            val vx = p.xy[2 * idx] / 1000.0; val vy = p.xy[2 * idx + 1] / 1000.0
            val seg = Math.hypot(vx - cx, vy - cy)
            if (seg == 0.0) continue
            if (seg >= left) { val t = left / seg; seq.add(cx + (vx - cx) * t); seq.add(cy + (vy - cy) * t); return seq }
            seq.add(vx); seq.add(vy); left -= seg; cx = vx; cy = vy
        }
        return seq
    }

    /**
     * A travel's route (µm, flat x y ..., null: straight) from where a wipe left the head to [to]'s start (sx, sy, mm); [wiped]
     * is the path's end then each wipe point (mm). Straight when that crosses none of the layer's outer walls; else combed from
     * there (TravelRouter.combFrom; a layer's first travel against the layer below, [first]); else, when the route planned from the path's end ([to]'s via, or straight) crosses no outer
     * wall, back along the wipe (it lay on the path just printed) and on along that route; else that route as planned.
     */
    private fun replanAfterWipe(layer: Lazy<TravelRouter.CombLayer>, below: Lazy<TravelRouter.CombLayer>?, first: Boolean, wiped: List<Double>,
                                sx: Double, sy: Double, to: Extrude, last: Extrude?, ratio: Double, extraUm: Long): LongArray? {
        val m = wiped.size / 2
        val wx = wiped[2 * m - 2] * 1000; val wy = wiped[2 * m - 1] * 1000; val bx = sx * 1000; val by = sy * 1000
        // a layer's first travel runs over the layer below, nothing of this one printed yet (TravelRouter.combFrom)
        val walls = if (first && below != null) below.value else layer.value
        if (!walls.crossesWall(wx, wy, bx, by)) return null
        TravelRouter.combFrom(wx, wy, to, first, layer, below, ratio, extraUm, fromOpenOuter = last != null && last.feature == "Outer wall" && !last.closed)?.let { return it }
        val planned = to.via
        var px = wiped[0] * 1000; var py = wiped[1] * 1000
        var k = 0
        while (planned != null && k + 1 < planned.size) {
            if (walls.crossesWall(px, py, planned[k].toDouble(), planned[k + 1].toDouble())) return planned
            px = planned[k].toDouble(); py = planned[k + 1].toDouble(); k += 2
        }
        if (walls.crossesWall(px, py, bx, by)) return planned
        val back = ArrayList<Long>()
        for (i in m - 2 downTo 0) { back.add(Math.round(wiped[2 * i] * 1000)); back.add(Math.round(wiped[2 * i + 1] * 1000)) }
        planned?.let { for (v in it) back.add(v) }
        return back.toLongArray()
    }

    /** A feature's own extrusion multiplier, on top of the flow ratio. */
    private fun featureFlow(feature: String): Double = when (feature) {
        "Bridge", "Internal Bridge", "Bridge tack" -> s.bridgeFlow
        else -> 1.0
    }

    /**
     * Speeds: the first layer at its own (adhesion), the purge tower at its own (plan.mechanism.purge.tower.speed), its
     * first layer no faster than the first layer's; visible lines
     * at the visible cap; bridges at the bridge speed (sag); support at its own (plan.support.speed; its interface at
     * plan.support.interface.speed, unset the bridge speed); everything else, hidden, at the machine's fastest move.
     * [ownSpeed] then caps each by the filament's melt rate, and [pathSpeed] by the rest.
     */
    private fun speedFor(s: SliceSettings, feature: String, first: Boolean): Double = scaled(s, ownFeatureSpeed(s, feature, first))

    /**
     * [v] times the print-speed factor (plan.mechanism.motion.speed.factor): every printing speed plymeld decides, travels
     * and retractions left as they are; a factor above 1 never past the machine's printing speed (or [v] where it was
     * already over it). The melt cap, the minimum layer time and the time prediction then read the speed scaled.
     */
    private fun scaled(s: SliceSettings, v: Double): Double {
        val k = s.speedFactor
        return if (k <= 1.0) v * k else Math.min(v * k, Math.max(v, s.hiddenSpeed))
    }

    /** A feature's own speed, before the print-speed factor ([speedFor]). */
    private fun ownFeatureSpeed(s: SliceSettings, feature: String, first: Boolean): Double = when {
        // the tower's first layer holds to the bed like the model's (laid at the hidden speed, a first layer holds less well)
        feature == "Prime tower" -> if (first) Math.min(s.towerSpeed, s.firstLayerSpeed) else s.towerSpeed
        feature == "Ironing" -> s.ironingSpeed
        // a bridge on the first layer (layers that follow an arch's underside: its first layer over the hollow is in the
        // air) prints as a bridge, not at the first layer's adhesion speed
        feature == "Bridge" || feature == "Internal Bridge" || feature == "Bridge tack" -> s.bridgeSpeed
        // a bead laid in the air beside the one before: the technique's own speed, about 2 mm/s in the sources
        feature == "Wave overhang" || feature == "Wave overhang, layer above" -> s.waveSpeed
        // the fill right over a wave overhang's beads: its own (plan.technique.wave_overhang.cover.speed)
        feature == "Wave overhang, cover" -> s.waveCoverSpeed
        // a waved first layer's line laid again over it (plan.technique.bridge.wave.second_pass.zones): its own speed
        feature == "Wave overhang, second pass" -> s.bridgeWaveSecondPassSpeed ?: s.waveSpeed
        // its Xs (wave.x_layer) and its layer along the span (wave.span_layer): theirs
        feature == "Wave overhang, X layer" -> s.bridgeWaveXLayerSpeed ?: s.waveSpeed
        feature == "Wave overhang, span layer" -> s.bridgeWaveSpanLayerSpeed ?: s.waveSpeed
        first || feature == "Brim" -> s.firstLayerSpeed
        // support's own speeds (plan.support.speed, interface.speed), no faster than the machine's print speed: the body
        // unset at that speed, as the other hidden lines; the interface unset at the bridge speed, its lines spanning the
        // gaps between the body's lines under them as a bridge spans air
        feature == "Support" -> Math.min(s.supportSpeed ?: s.hiddenSpeed, s.hiddenSpeed)
        feature == "Support interface" -> Math.min(s.supportInterfaceSpeed ?: s.bridgeSpeed, s.hiddenSpeed)
        feature in VISIBLE -> s.visibleSpeed
        // inner walls held to the visible lines' (plan.mechanism.motion.inner_walls.as_visible): their ripple shows through
        feature == "Inner wall" && s.innerWallsAsVisible -> s.visibleSpeed
        feature in HIDDEN -> s.hiddenSpeed
        else -> error("no speed rule for feature '$feature'")
    }

    private fun accelFor(feature: String, st: SliceSettings = s): Double = if (feature == "Wave overhang, cover") st.waveCoverAccel else if (feature in VISIBLE || (feature == "Inner wall" && st.innerWallsAsVisible)) st.visibleAccel else st.defaultAccel

    /**
     * Template variables: plymeld's own names (for templates in plymeld config: nozzle_temperature,
     * first_layer_nozzle_temperature, bed_temperature, first_layer_bed_temperature, layers, max_z, max_layer_z,
     * initial_tool, max_filament_flow (mm³/s), filament_diameter (mm), z_hop (mm), max_print_height (mm, the build height)), the names other slicers'
     * templates use (investigation), and every imported setting. [initialTool]: the tool the program
     * prints with before any tool change of its own (0-based, as T<n>).
     */
    private fun templateVars(layerCount: Int, maxZ: Double, initialTool: Int): (String) -> Template.Value? {
        val computed = mapOf(
            // the filament's maximum flow as the config has it: a template passes it on as the filament's (plymeld's own caps
            // keep the melt buffer below it)
            "max_filament_flow" to tnum(s.maxVolumetricMeasured),
            "filament_diameter" to tnum(s.filamentDiameterMm),
            "z_hop" to tnum(s.zHopUm / 1000.0),
            "nozzle_temperature" to Template.num(s.nozzleTempC.toLong()),
            "first_layer_nozzle_temperature" to Template.num(s.nozzleTempFirstC.toLong()),
            "bed_temperature" to Template.num(s.bedTempC.toLong()),
            "first_layer_bed_temperature" to Template.num(s.bedTempFirstC.toLong()),
            "layers" to Template.num(layerCount.toLong()),
            "max_z" to Template.num(maxZ),
            "bed_temperature_initial_layer_single" to Template.num(s.bedTempFirstC.toLong()),
            "initial_no_support_extruder" to Template.num(initialTool.toLong()),
            "initial_tool" to Template.num(initialTool.toLong()),
            "initial_extruder" to Template.num(initialTool.toLong()),
            "total_layer_count" to Template.num(layerCount.toLong()),
            "outer_wall_volumetric_speed" to outerWallVolumetric(),
            "max_print_height" to tnum(s.maxPrintHeightMm),
            "max_layer_z" to Template.num(maxZ),
        )
        return { name -> computed[name] ?: foreignVars[name]?.let { v -> if (v.size == 1) Template.parse(v[0]) else Template.Vec(v.map(Template::parse)) } }
    }

    /**
     * min(outer wall speed × width × height, filament max volumetric speed): the value a start template's
     * outer-wall volumetric speed variable is given. The rule is inferred, not documented by any maker — flagged, not
     * established.
     */
    private fun outerWallVolumetric(): Template.Value {
        val v = s.visibleSpeed * s.outerWallWidthUm / 1000.0 * s.layerHeightUm / 1000.0
        val cap = s.maxVolumetric
        return if (cap < v) tnum(cap) else Template.num(v)
    }

    /** A number as a template value: whole numbers render without a decimal point, as when typed. */
    private fun tnum(v: Double): Template.Value = if (v == Math.floor(v) && Math.abs(v) < 1e15) Template.num(v.toLong()) else Template.num(v)
    private fun n(v: Double): String = Num.trimmed(v, 3)
    private fun e(v: Double): String = Num.trimmed(v, 5, minusZero = true)

    /**
     * [seconds] of pressure advance as the machine model's own command (hardware.model.<key>.pressure_advance.command), its
     * value in the command's unit to five decimals. Refused, nothing written, when the model has no such command: a value set
     * for a machine plymeld cannot set it on is never dropped silently.
     */
    private fun pressureAdvanceLine(seconds: Double): String {
        val pa = machine.pressureAdvance ?: error("pressure advance is set (${e(seconds)} s), but plymeld knows no command to set it on the " +
            "machine's model '${machine.id}' (hardware.model.${machine.id}.pressure_advance.command, with .unit): describe the command there, or set no pressure_advance; nothing written")
        // written as the writer writes a number to five decimals (a value that is not one comes out as such, and the line is
        // refused where it is passed on: CommandCheck)
        val v = Template.Str(e(pa.inUnit(seconds)))
        return Template.render(pa.template) { name -> if (name == "pressure_advance") v else null }
    }
    /**
     * A feed rate (mm/min, whole) for a speed of [mmPerS] mm/s. A speed that is not a number, infinite, or 0 or below is never
     * written: a printer stops the print at F0 (a move with no speed), so the slice fails here, saying where. A speed above 0
     * that rounds to F0 is written as F1, the slowest feed the format writes.
     */
    private fun f(mmPerS: Double): String {
        if (!(mmPerS > 0) || mmPerS.isInfinite())
            error("a feed rate of $mmPerS mm/s ${where()}: a move's speed must be a number above 0, and a printer stops the print at F0. " +
                "This is plymeld's fault, or a speed setting of 0 in the config. The g-code stops here, unfinished: do not print it")
        val v = Math.round(mmPerS * 60)
        return if (v < 1) "1" else v.toString()
    }

    /**
     * [v] rounded to a whole number for a command ([what]: a fan's speed, a wait, an acceleration). One that is not a finite
     * number fails the write, saying where: rounded, NaN would be written as 0 (a fan off, no wait), a wrong command that reads
     * as a right one. (Numbers written with decimals, [n] and [e], write NaN as "NaN", which CommandCheck refuses at its line.)
     */
    private fun whole(v: Double, what: String): Long {
        if (!v.isFinite()) error("$what of $v ${where()}: not a number, so no command can be written for it. " +
            "This is plymeld's fault, or a value of the config's. The g-code stops here, unfinished: do not print it")
        return Math.round(v)
    }

    /** Where the writer is, for a refusal: the line being written ([writing]) and its layer, or before the first line. */
    private fun where(): String {
        val p = writing ?: return "before the first line"
        return "at the '${p.feature}' line starting at X${n(p.xy[0] / 1000.0)} Y${n(p.xy[1] / 1000.0)} on the layer at Z${n(writingZ)} (or the moves after it)"
    }
}

/** A start template that sets relative extrusion: M83 as a command (not in a comment), at a line start. */
private val RELATIVE_E = Regex("(?m)^\\s*M83\\b")

/** Lines seen on the finished part: capped by the visible speed and acceleration. */
private val VISIBLE = setOf("Outer wall", "Top surface", "Bottom surface")
/** Lines inside the part: as fast as the machine and the melt rate allow (support, removed after printing, has speeds of its own). */
private val HIDDEN = setOf("Inner wall", "Sparse infill", "Internal solid infill")
/** Lines the steady share does not cap ([KlipperWriter]'s lengthCap): purges, laid to push filament through at speeds of their own. */
private val STEADY_EXEMPT = setOf("Prime tower", "Prime line")

/** The length of [p] as laid, seen from above (mm): a loop closed back to its start. */
private fun laidMm(p: Extrude): Double {
    val m = p.xy.size / 2; var sum = 0.0
    for (k in 0 until (if (p.closed) m else m - 1)) { val j = (k + 1) % m; sum += Math.hypot((p.xy[2 * j] - p.xy[2 * k]).toDouble(), (p.xy[2 * j + 1] - p.xy[2 * k + 1]).toDouble()) }
    return sum / 1000.0
}

/** How far (px, py) lies from the segment (ax, ay)-(bx, by) (mm): from its nearest point on it. */
private fun offChord(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
    val dx = bx - ax; val dy = by - ay
    val t = chordT(px, py, ax, ay, bx, by)
    return Math.hypot(px - (ax + t * dx), py - (ay + t * dy))
}

/** Where (px, py) lies along the chord from (ax, ay) to (bx, by) across XY: 0 at its start, 1 at its end (the nearest point of it). */
private fun chordT(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
    val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
    return if (l2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
}
