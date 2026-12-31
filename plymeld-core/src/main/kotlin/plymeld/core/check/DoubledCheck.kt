package plymeld.core.check

import java.util.Locale

/**
 * The pre-print check's rule for plastic laid twice (ModelCheck): a spot of a layer where two lines lie over each other
 * further than the planner overlaps neighboring lines on purpose, wider than the narrowest place a line is laid in. The
 * hole rule ([HoleCheck]) finds plastic missing inside the walls; nothing found plastic laid where plastic of the same layer
 * already lies (a wall's center lines laid across a layer's infill, 63 mm of lines up to 0.9 mm wide on one layer, passed).
 *
 * Read on a grid of [CELL_MM] cells: each line of the model a bead of its width from its plastic (ModelCheck.Seg.bead) round
 * its center line, narrowed a side by the overlaps the planner makes on purpose (below); a cell is laid twice where the
 * narrowed beads of two runs cover it, or of one run and a further lap of its own ([laps]: a ring written with two turns). A
 * run is what the nozzle lays without stopping: consecutive extruding moves of one
 * tool, each starting where the last ended (a travel, a retraction, a tool change or a layer change ends it; a change of
 * feature or width does not). The doubled cells in spots (cells touching, diagonals too); a spot's width is twice the
 * farthest its cells lie from a cell not laid twice. A spot wider than the floor ([read]) counts: it is measured and
 * reported (the slice's "laid twice" line, [Summary]), and refused only when [REFUSES] says so.
 *
 * The overlaps made on purpose, each from the settings or the plan, never a constant of the check:
 *  - neighboring lines: two beads side by side touch with their rounded flanks overlapping, t (1 - pi/4) on a layer t
 *    thick (the bead model the planner spaces lines by, Walls.spacing; on a curved layer the thickness where the line
 *    lies): every bead narrowed by half that a side;
 *  - the slicing tolerance (method.slicing.tolerance) a side: the outline the lines are planned from is known no closer;
 *  - a line's end reaches past bead contact into the walls by plan.layer.infill.wall_overlap of its width (an interior
 *    line's: infill, a surface, a bridge, gap infill; a thin area's center line ending against a wall loop's turn, Walls:
 *    where two lines become one): an open run (one not ending where it starts) is read without that share of its width at
 *    each end;
 *  - fuzzy skin (plan.technique.fuzzy_skin.thickness, where it is on): a wall line's points move in and out by up to its
 *    thickness, so a wall line is narrowed by it a side;
 *  - one run over itself is judged only where it has turned a whole turn since and runs the same way again. Short of that
 *    it lies over itself by design: a line's round ends and the inside of its turns, a tip's run-in out and back, a center
 *    line folding back. A loop's end meeting its start lies past the end of the stretch it meets, not over it; a scarf
 *    seam's ramp and the pass laid over it at the loop's end (Scarf) are one line;
 *  - ironing is laid over a top on purpose (a share of a line's plastic, over what is already there): not read;
 *  - a wave bead (laid in its own layer, or carried into the one above) is judged by the over-air rule: not read;
 *  - a sparse infill's families cross each other on a layer (grid, cubic): two sparse infill lines over each other are
 *    not judged. A sparse line over anything else is.
 * What is left counts only over a spot wider than the narrowest place a line is laid in (the hole rule's floor,
 * plan.layer.walls.feature.min and the slicing tolerance a side) and two cells: as much plastic again as a line there. A
 * sliver along a line's side is not, and the planner lays some on purpose: a thin area's center line between walls
 * overlaps them by up to wall_overlap of the narrowest line a side (Walls), and an interior line's runs linking its lines
 * along the region's edge lie wall_overlap of its width past bead contact along the walls, and along the lines of a fill
 * that owns an edge it shares with them (Planner). Narrowing the
 * lines' sides by those too would leave a whole interior line laid over another narrower than the floor.
 * Limits: a run folded back over itself short of a whole turn, and two sparse infill lines laid over each other, pass.
 *
 * Memory, as the hole rule's (each layer is a task of its own, on every core at once): the layer is read in windows of
 * [WIN] x [WIN] cells, one at a time, each with an int and a byte a cell (the run that last laid it, the feature that
 * first did), so a layer's reading is a fixed few hundred KB however large it is; only the doubled cells are kept for the
 * whole layer, in primitive arrays, at most [MAX_CELLS] (past that the layer's reading stops, and says so:
 * [Reading.capped]; its spots and area are then at least what was read, not all of it).
 */
object DoubledCheck {
    /**
     * Whether a spot laid twice is a problem the pre-print check refuses the file on (true), or only measured and reported
     * (false): the slice's "laid twice" line ([Summary.words]), the layer's picture beside the check's others, the test
     * catalog's baseline. It reports: the planner itself still lays plastic twice in places on ordinary models (two fills
     * sharing an edge, wall junctions in narrow webs, two loops of an inset crossing a web between two pockets, outer loops
     * at a V between two pockets, small inner loops of a narrow island, two outer loops of one narrow island crossing, a concentric solid
     * ring on an inner wall, among others: DECISIONS 48 to 52), and a slicer that refuses a plain model is no use. Flip it to true when the test catalog, the regression cases (tools/regress.sh) and the slow suite's models all
     * read zero spots; DoubledCheckTest holds the setting's effect either way. Not a user setting.
     */
    val REFUSES: Boolean = false

    /** The grid's cell (mm): the hole rule's ([HoleCheck.CELL_MM]). */
    const val CELL_MM = HoleCheck.CELL_MM
    /** A window's side (cells): 6.4 mm. plymeld's choice (memory a layer; a line's capsule touches a few windows). */
    private const val WIN = 256
    /**
     * The most doubled cells kept for one layer (with their lookup, about 40 bytes each, 4 MB): 62.5 mm2 laid twice, far
     * past a spot that counts. plymeld's choice (memory, a layer on every core at once: at a million cells the curved
     * Benchy's check runs out of a 512 MB heap; a layer with more laid twice is read to the first of them, and marked so).
     */
    const val MAX_CELLS = 100_000

    /** A spot laid twice: its width (mm, to about a cell), its widest point, its area (mm2), and the features of the two lines. */
    class Spot(val widthMm: Double, val x: Double, val y: Double, val areaMm2: Double, val first: String, val second: String) {
        /** As the check says it: "a line of B laid over a line of A". */
        fun lines(): String = "a line of ${second.lowercase()} laid over a line of ${first.lowercase()}"
    }

    /** One layer's reading: its spots, widest first; [capped]: the reading stopped at [MAX_CELLS] doubled cells (more lie twice than read). */
    class Reading(val spots: List<Spot>, val capped: Boolean) {
        companion object { val NONE = Reading(emptyList(), false) }
    }

    /** A layer with a spot laid twice, or one whose reading was capped: its height, [where] (a plate's object, else empty) and its [reading]. */
    class Layer(val z: Double, val where: String, val reading: Reading)

    /**
     * What the rule found over a print: each [layers] with a spot laid twice (or a capped reading), in the check's order.
     * The measure the slice reports ([words]) and the test catalog records: how many spots, their area, how many layers
     * hold one, and the widest.
     */
    class Summary(val layers: List<Layer>) {
        val spots: Int get() = layers.sumOf { it.reading.spots.size }
        val areaMm2: Double get() = layers.sumOf { l -> l.reading.spots.sumOf { it.areaMm2 } }
        /** The layers holding a spot. */
        val spotLayers: Int get() = layers.count { it.reading.spots.isNotEmpty() }
        /** The layers whose reading stopped at [MAX_CELLS]: there more lies twice than is counted. */
        val cappedLayers: Int get() = layers.count { it.reading.capped }
        /** The widest spot (the larger area on a tie) and its layer, or null when none. */
        val widest: Pair<Layer, Spot>? get() = layers.flatMap { l -> l.reading.spots.map { l to it } }
            .maxWithOrNull(compareBy<Pair<Layer, Spot>> { it.second.widthMm }.thenBy { it.second.areaMm2 })
        /** This print's layers, then [o]'s (a plate's objects, read one after another). */
        operator fun plus(o: Summary) = Summary(layers + o.layers)
        /** Its layers said as [where]'s (an object of a plate, a frame). */
        fun at(where: String) = Summary(layers.map { Layer(it.z, if (it.where.isEmpty()) where else "$where ${it.where}", it.reading) })

        /** The slice's report line, after "laid twice: ". */
        fun words(): String {
            val cut = if (cappedLayers == 0) "" else String.format(Locale.ROOT,
                "; on %d layer(s) the reading stopped at %,d cells laid twice, so more lies twice there than these count", cappedLayers, MAX_CELLS)
            val w = widest ?: return "no spot of a layer where two lines lie over each other further than neighboring lines overlap by plan$cut"
            val (l, s) = w
            return String.format(Locale.ROOT, "%d spot(s), %.3f mm² in all, on %d layer(s); the widest %.2f mm wide (%.3f mm², %sat z %.3f, %.2f, %.2f): %s",
                spots, areaMm2, spotLayers, s.widthMm, s.areaMm2, if (l.where.isEmpty()) "" else "${l.where} ", l.z, s.x, s.y, s.lines()) + cut
        }

        companion object { val NONE = Summary(emptyList()) }
    }

    /** Features not read: ironing (laid over a top by design), wave beads (the over-air rule's). */
    private val UNREAD = setOf("Ironing", "Wave overhang", "Wave overhang, layer above")
    private const val SPARSE = "Sparse infill"

    /**
     * The spots of the layer whose lines are [segs] (in the file's order, ModelCheck.layers) laid twice wider than
     * [floorMm] and two cells, widest first, and whether the reading stopped at [MAX_CELLS]. [tolMm]: the slicing
     * tolerance; [endOverlap]: plan.layer.infill.wall_overlap (a share of a line's width); [fuzzMm]: the fuzzy skin's
     * thickness where it is on, 0 = off.
     */
    internal fun read(segs: List<ModelCheck.Seg>, floorMm: Double, tolMm: Double, endOverlap: Double, fuzzMm: Double): Reading {
        val c = CELL_MM
        val n = segs.size
        if (n < 2) return Reading.NONE
        // each line's narrowed bead: its ends (an open wall run's trimmed) and its radius; radius <= 0: not read
        val ax = DoubleArray(n); val ay = DoubleArray(n); val bx = DoubleArray(n); val by = DoubleArray(n); val rad = DoubleArray(n)
        val names = ArrayList<String>(); val code = ByteArray(n)
        for ((k, s) in segs.withIndex()) {
            ax[k] = s.x0; ay[k] = s.y0; bx[k] = s.x1; by[k] = s.y1
            if (s.feature in UNREAD) { rad[k] = -1.0; continue }
            val t = if (s.t.isNaN()) 0.0 else s.t
            rad[k] = s.bead / 2 - t * (1 - Math.PI / 4) / 2 - tolMm - (if (s.infill) 0.0 else fuzzMm)
            var i = names.indexOf(s.feature); if (i < 0) { names += s.feature; i = names.size - 1 }
            code[k] = (i + 1).toByte()
        }
        // an open run: its ends trimmed by the share of its width a line's end reaches into the walls
        if (endOverlap > 0) {
            var k = 0
            while (k < n) {
                var e = k; while (e + 1 < n && segs[e + 1].run == segs[k].run) e++
                val s0 = segs[k]; val s1 = segs[e]
                if (Math.hypot(s1.x1 - s0.x0, s1.y1 - s0.y0) > s0.w) {
                    trim(segs, k, e, true, endOverlap, ax, ay, bx, by, rad)
                    trim(segs, k, e, false, endOverlap, ax, ay, bx, by, rad)
                }
                k = e + 1
            }
        }
        // the lines as laid, in the file's order: a run's further laps over itself each apart from it, as a run of their own
        val lines = Lines(n)
        var k0 = 0
        while (k0 < n) {
            var e = k0; while (e + 1 < n && segs[e + 1].run == segs[k0].run) e++
            val laps = laps(segs, k0, e, ax, ay, bx, by, rad)
            var at = 0.0; var q = 0
            for (k in k0..e) {
                val len = Math.hypot(bx[k] - ax[k], by[k] - ay[k]); val run = segs[k].run + 1; val f = code[k].toInt()
                // (the stretches meet within rounding: one no longer than that is none, and laid would read as a dot of the run on its own lap)
                fun part(from: Double, to: Double, id: Int) { if (rad[k] > 0 && to - from > 1e-9) lines.add(ax[k] + (bx[k] - ax[k]) * from / len, ay[k] + (by[k] - ay[k]) * from / len,
                    ax[k] + (bx[k] - ax[k]) * to / len, ay[k] + (by[k] - ay[k]) * to / len, rad[k], id, f) }
                if (rad[k] <= 0) continue
                if (laps.isEmpty()) { lines.add(ax[k], ay[k], bx[k], by[k], rad[k], run, f); continue }
                var u = 0.0
                while (q < laps.size && laps[q].from < at + len) { val l = laps[q]
                    part(u, minOf(len, l.from - at), run)
                    part(maxOf(0.0, l.start - at), minOf(len, l.end - at), -run)
                    u = maxOf(u, minOf(len, l.to - at))
                    if (l.to > at + len) break
                    q++
                }
                part(u, len, run)
                at += len
            }
            k0 = e + 1
        }
        // the windows each narrowed bead reaches
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (k in 0 until lines.size) { val r = lines.r(k)
            x0 = minOf(x0, minOf(lines.ax(k), lines.bx(k)) - r); x1 = maxOf(x1, maxOf(lines.ax(k), lines.bx(k)) + r)
            y0 = minOf(y0, minOf(lines.ay(k), lines.by(k)) - r); y1 = maxOf(y1, maxOf(lines.ay(k), lines.by(k)) + r)
        }
        if (x0 > x1) return Reading.NONE
        val span = c * WIN
        val wi0 = Math.floor(x0 / span).toInt(); val wj0 = Math.floor(y0 / span).toInt()
        val nwi = Math.floor(x1 / span).toInt() - wi0 + 1; val nwj = Math.floor(y1 / span).toInt() - wj0 + 1
        val lists = arrayOfNulls<IntStack>(nwi * nwj)
        for (k in 0 until lines.size) { val r = lines.r(k)
            for (wj in Math.floor((minOf(lines.ay(k), lines.by(k)) - r) / span).toInt()..Math.floor((maxOf(lines.ay(k), lines.by(k)) + r) / span).toInt())
                for (wi in Math.floor((minOf(lines.ax(k), lines.bx(k)) - r) / span).toInt()..Math.floor((maxOf(lines.ax(k), lines.bx(k)) + r) / span).toInt()) {
                    val q = (wj - wj0) * nwi + (wi - wi0)
                    (lists[q] ?: IntStack().also { lists[q] = it }).push(k)
                }
        }
        // each window on its own
        val w = Window(names.indexOf(SPARSE) + 1); val keys = w.keys; val pairs = w.pairs
        var capped = false
        windows@ for (q in lists.indices) {
            val list = lists[q] ?: continue
            if (list.size < 2) continue
            w.start((q % nwi + wi0) * WIN, (q / nwi + wj0) * WIN)
            for (m in 0 until list.size) { val k = list[m]
                if (!w.lay(lines.ax(k), lines.ay(k), lines.bx(k), lines.by(k), lines.r(k), lines.run[k], lines.feature[k].toInt())) { capped = true; break@windows } }
        }
        if (keys.size == 0) return Reading.NONE
        // the doubled cells in spots
        val set = LongSet(keys.size)
        for (p in 0 until keys.size) set.add(keys[p])
        val seen = BooleanArray(set.capacity)
        val stack = IntStack(); val cells = IntStack()
        val result = ArrayList<Spot>()
        for (p0 in 0 until keys.size) {
            val s0 = set.slot(keys[p0])
            if (seen[s0]) continue
            seen[s0] = true; stack.push(p0); cells.clear()
            while (stack.size > 0) {
                val p = stack.pop(); cells.push(p)
                val i = (keys[p] shr 32).toInt(); val j = (keys[p] and 0xffffffffL).toInt()
                for (d in 0 until 8) {
                    val nk = ((i + DI[d]).toLong() shl 32) or ((j + DJ[d]).toLong() and 0xffffffffL)
                    val sl = set.slot(nk)
                    if (sl < 0 || seen[sl]) continue
                    seen[sl] = true; stack.push(set.index(sl))
                }
            }
            // its width: the farthest its cells lie from a cell not laid twice
            var far = 0.0; var fp = cells[0]
            val limit = Math.ceil(Math.sqrt(cells.size.toDouble())).toInt() + 1
            for (m in 0 until cells.size) {
                val p = cells[m]
                val i = (keys[p] shr 32).toInt(); val j = (keys[p] and 0xffffffffL).toInt()
                val d = HoleCheck.nearestOut(i, j, limit) { pi, pj -> set.slot((pi.toLong() shl 32) or (pj.toLong() and 0xffffffffL)) >= 0 }
                if (d > far) { far = d; fp = p }
            }
            val width = 2 * far * c
            if (width <= floorMm + 2 * c) continue
            val i = (keys[fp] shr 32).toInt(); val j = (keys[fp] and 0xffffffffL).toInt()
            val pr = pairs[fp]
            result += Spot(width, (i + 0.5) * c, (j + 0.5) * c, cells.size * c * c, names[(pr shr 8) - 1], names[(pr and 0xff) - 1])
        }
        return Reading(result.sortedByDescending { it.widthMm }, capped)
    }

    /** Beads one after another: each its axis's two ends, its half-width, its run and its feature. */
    private class Lines(n: Int) {
        private var v = DoubleArray(5 * n); var run = IntArray(n); var feature = ByteArray(n); var size = 0
        fun add(ax: Double, ay: Double, bx: Double, by: Double, r: Double, id: Int, f: Int) {
            if (size == run.size) { v = v.copyOf(v.size * 2); run = run.copyOf(size * 2); feature = feature.copyOf(size * 2) }
            val o = 5 * size; v[o] = ax; v[o + 1] = ay; v[o + 2] = bx; v[o + 3] = by; v[o + 4] = r
            run[size] = id; feature[size++] = f.toByte()
        }
        fun ax(k: Int) = v[5 * k]
        fun ay(k: Int) = v[5 * k + 1]
        fun bx(k: Int) = v[5 * k + 2]
        fun by(k: Int) = v[5 * k + 3]
        fun r(k: Int) = v[5 * k + 4]
    }

    /**
     * A stretch of a run laid over an earlier one of its own, [from]..[to] along the run (mm), and what of it is read as a line
     * of its own, [start]..[end]: where the run goes on into it or out of it, its bead's round end lies over the run's own there.
     */
    private class Lap(val from: Double, val to: Double, val start: Double, val end: Double)

    /**
     * Whether a run that has turned by [a] since a stretch runs along it once more: a whole turn round or more, and nearer
     * along it than across it. The inside of a turn and a line folding back have turned less.
     */
    private fun again(a: Double) = Math.abs(a) >= ROUND && Math.abs(Math.cos(a)) >= Math.sqrt(0.5)
    /** The least a run has turned where it runs the same way again, nearer along than across: an eighth short of a whole turn. */
    private const val ROUND = 1.75 * Math.PI

    /**
     * Where run [k0]..[e] lies over itself again, in its order: its narrowed bead on that of a stretch it laid before it
     * turned a whole turn ([again]), read at points half a bead's half-width apart, each beside that stretch, not past its
     * end. So a loop whose end meets its start does not (it ends where the other begins), nor a ring or a spiral's turn laid
     * beside the last (narrowed, neighboring beads do not touch), nor the step from one ring to the next (it runs across),
     * nor the inside of a turn. A scarf seam's ramp and the pass over it are one line ([ModelCheck.Seg.scarf]). Sparse
     * infill over itself is not judged.
     */
    private fun laps(segs: List<ModelCheck.Seg>, k0: Int, e: Int, ax: DoubleArray, ay: DoubleArray, bx: DoubleArray, by: DoubleArray, rad: DoubleArray): List<Lap> {
        val n = e - k0 + 1
        if (n < 3) return emptyList()
        // the way it runs, turns and all, segment by segment
        val way = DoubleArray(n); var before = Double.NaN; var lo = 0.0; var hi = 0.0
        for (i in 0 until n) { val s = segs[k0 + i]; val dx = s.x1 - s.x0; val dy = s.y1 - s.y0
            if (dx == 0.0 && dy == 0.0) { way[i] = if (before.isNaN()) 0.0 else way[i - 1]; continue }
            val a = Math.atan2(dy, dx)
            way[i] = if (before.isNaN()) 0.0 else way[i - 1] + Math.IEEEremainder(a - before, 2 * Math.PI)
            before = a; lo = minOf(lo, way[i]); hi = maxOf(hi, way[i]) }
        if (hi - lo < ROUND) return emptyList()
        var rMax = 0.0
        for (k in k0..e) rMax = maxOf(rMax, rad[k])
        if (rMax <= 0) return emptyList()
        // its segments by where they lie, each in the bins its box reaches: two beads touch within one bin of each other
        val bin = 2 * rMax; val bins = HashMap<Long, IntStack>()
        fun at(v: Double) = Math.floor(v / bin).toInt()
        fun key(i: Int, j: Int) = (i.toLong() shl 32) or (j.toLong() and 0xffffffffL)
        val out = ArrayList<Lap>(); var along = 0.0; var from = Double.NaN; var last = 0.0; var r0 = 0.0; var r1 = 0.0
        fun over(k: Int, x: Double, y: Double): Boolean {
            for (i in at(x) - 1..at(x) + 1) for (j in at(y) - 1..at(y) + 1) { val list = bins[key(i, j)] ?: continue
                for (m in 0 until list.size) { val q = list[m]
                    if (!again(way[k - k0] - way[q - k0]) || (segs[k].scarf && segs[q].scarf)) continue
                    val dx = bx[q] - ax[q]; val dy = by[q] - ay[q]; val l = Math.hypot(dx, dy); if (l == 0.0) continue
                    val u = ((x - ax[q]) * dx + (y - ay[q]) * dy) / l
                    // past its end and before the next one's start: round the outside of the turn between them
                    val turn = u > l && q < e && rad[q + 1] > 0 && (x - ax[q + 1]) * (bx[q + 1] - ax[q + 1]) + (y - ay[q + 1]) * (by[q + 1] - ay[q + 1]) < 0
                    val d = if (turn) Math.hypot(x - bx[q], y - by[q]) else if (u < 0 || u > l) continue else Math.abs((x - ax[q]) * dy - (y - ay[q]) * dx) / l
                    if (d < rad[k] + rad[q]) return true
                } }
            return false
        }
        fun end(to: Double, whole: Boolean) { if (!from.isNaN()) { val a = from + 2 * r0; val b = if (whole) to else to - 2 * r1; out += Lap(from, to, a, maxOf(a, b)) }; from = Double.NaN }
        for (k in k0..e) {
            if (rad[k] <= 0) continue
            val len = Math.hypot(bx[k] - ax[k], by[k] - ay[k])
            if (len > 0 && segs[k].feature != SPARSE) {
                if (way[k - k0] - lo >= ROUND || hi - way[k - k0] >= ROUND) { val m = Math.ceil(2 * len / rad[k]).toInt()
                    for (i in 0 until m) { val u = (i + 0.5) / m
                        if (over(k, ax[k] + (bx[k] - ax[k]) * u, ay[k] + (by[k] - ay[k]) * u)) { if (from.isNaN()) { from = along + len * i / m; r0 = rad[k] }; r1 = rad[k] }
                        else end(along + len * i / m, false) } }
                else end(along, false)
                for (i in at(minOf(ax[k], bx[k]))..at(maxOf(ax[k], bx[k]))) for (j in at(minOf(ay[k], by[k]))..at(maxOf(ay[k], by[k]))) bins.getOrPut(key(i, j)) { IntStack() }.push(k)
            } else end(along, false)
            along += len; last = along
        }
        end(last, true)
        return out
    }

    /** A window of cells read line by line: each cell's last run (0: none yet) and first feature; the cells laid twice, and the two features each. */
    private class Window(private val sparse: Int) {
        private val lastRun = IntArray(WIN * WIN); private val first = ByteArray(WIN * WIN)
        val keys = LongStack(); val pairs = IntStack()
        private val out = DoubleArray(2); private var i0 = 0; private var j0 = 0
        fun start(i0: Int, j0: Int) { this.i0 = i0; this.j0 = j0; java.util.Arrays.fill(lastRun, 0); java.util.Arrays.fill(first, 0) }
        /** The bead of half-width [r] round (ax, ay)-(bx, by) laid over the window, of run [run] and feature [f]; false: [MAX_CELLS] are laid twice. */
        fun lay(ax: Double, ay: Double, bx: Double, by: Double, r: Double, run: Int, f: Int): Boolean {
            val c = CELL_MM
            val ja = maxOf(j0, Math.floor((minOf(ay, by) - r) / c - 0.5).toInt())
            val jb = minOf(j0 + WIN - 1, Math.ceil((maxOf(ay, by) + r) / c - 0.5).toInt())
            for (j in ja..jb) {
                if (!plymeld.core.IslandCheck.capsuleSpan(ax, ay, bx, by, r, (j + 0.5) * c, out)) continue
                val ia = maxOf(i0, Math.ceil(out[0] / c - 0.5).toInt()); val ib = minOf(i0 + WIN - 1, Math.floor(out[1] / c - 0.5).toInt())
                if (!row(ia, ib, j, run, f)) return false
            }
            return true
        }
        private fun row(ia: Int, ib: Int, j: Int, run: Int, f: Int): Boolean {
            val row = (j - j0) * WIN - i0
            for (i in ia..ib) {
                val p = row + i
                val lr = lastRun[p]
                if (lr == run) continue
                lastRun[p] = run
                if (lr == 0) { first[p] = f.toByte(); continue }
                val g = first[p].toInt()
                if (g < 0) continue                                   // already doubled
                if (g == sparse && f == sparse) continue              // a sparse infill's families crossing
                first[p] = (g or 0x80).toByte()
                if (keys.size >= MAX_CELLS) return false
                keys.push((i.toLong() shl 32) or (j.toLong() and 0xffffffffL)); pairs.push((g shl 8) or f)
            }
            return true
        }
    }

    /**
     * Trims [endOverlap] of the line's width off one end ([atStart]: the first) of run [k]..[e]: the segments within it from
     * that end left out, the next one shortened.
     */
    private fun trim(segs: List<ModelCheck.Seg>, k: Int, e: Int, atStart: Boolean, endOverlap: Double,
                     ax: DoubleArray, ay: DoubleArray, bx: DoubleArray, by: DoubleArray, rad: DoubleArray) {
        var left = endOverlap * segs[if (atStart) k else e].w
        var m = if (atStart) k else e
        while (left > 0 && m in k..e) {
            val len = Math.hypot(bx[m] - ax[m], by[m] - ay[m])
            if (len <= left) { rad[m] = -1.0; left -= len }
            else {
                val u = left / len
                if (atStart) { ax[m] += (bx[m] - ax[m]) * u; ay[m] += (by[m] - ay[m]) * u }
                else { bx[m] += (ax[m] - bx[m]) * u; by[m] += (ay[m] - by[m]) * u }
                left = 0.0
            }
            m += if (atStart) 1 else -1
        }
    }

    private val DI = intArrayOf(1, -1, 0, 0, 1, 1, -1, -1)
    private val DJ = intArrayOf(0, 0, 1, -1, 1, -1, 1, -1)

    private class IntStack {
        var a = IntArray(64); var size = 0
        fun push(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        fun pop(): Int = a[--size]
        operator fun get(i: Int) = a[i]
        fun clear() { size = 0 }
    }
    private class LongStack {
        var a = LongArray(64); var size = 0
        fun push(v: Long) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
    }

    /** Cell keys by open addressing: each key's slot, and the index it was added with. */
    private class LongSet(n: Int) {
        val capacity = Integer.highestOneBit(maxOf(4, n) * 2) * 2
        private val keys = LongArray(capacity) { EMPTY }
        private val idx = IntArray(capacity)
        private var count = 0
        private fun h(k: Long): Int { var x = k * -0x61c8864680b583ebL; x = x xor (x ushr 29); return (x.toInt()) and (capacity - 1) }
        fun add(k: Long) {
            var s = h(k)
            while (keys[s] != EMPTY) { if (keys[s] == k) return; s = (s + 1) and (capacity - 1) }
            keys[s] = k; idx[s] = count++
        }
        /** [k]'s slot; -1: not in the set. */
        fun slot(k: Long): Int {
            var s = h(k)
            while (keys[s] != EMPTY) { if (keys[s] == k) return s; s = (s + 1) and (capacity - 1) }
            return -1
        }
        fun index(slot: Int) = idx[slot]
        companion object { const val EMPTY = Long.MIN_VALUE }
    }
}
