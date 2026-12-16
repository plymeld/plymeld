package plymeld.core

import plymeld.geom.Polygon
import plymeld.mesh.TopSurface
import plymeld.mesh.TriangleSoup

/**
 * Spiral skin (plan.faces.sloped_top.technique = "spiral_skin"), a prototype: a concave top (a cup) laid as one spiral bead
 * over flat layers held back under it, in stages as the print rises.
 *
 *  - the cup ([find]): the object's top ([TopSurface]) round its one lowest point, a point the top rises from in every
 *    direction, read along rays from it every [STEP_MM]; a ray ends where the top creases (its facing turns by more than the
 *    crease between two points [CREASE_SPAN_MM] apart, as the curved islands' survey reads a crease), grows steeper than the
 *    slope limit, or ends (the object's edge). Anything else is refused, saying why: no lowest point (a flat or convex top),
 *    several, or a top that stops rising before its edge (a region that is not star-shaped about its lowest point);
 *  - the spiral ([Cup.spiral]): at total angle φ about the lowest point it lies at arc length w φ / 2π from it along the top
 *    (w the top surface line's width), on the top; so its turns are one line width apart along the slope everywhere, and
 *    level circles on a surface of revolution. It is laid where its middle lies in the cup's region;
 *  - the body under it ([Cup.hole]): no flat layer's top above the model's top less the skin's thickness t. The skin's bead
 *    is the gap from the body's top to the model's top (t to t plus a layer), on its own thickness;
 *  - stages ([Cup.spiral]): the cup's height cut into stages of the nozzle's height less the stage margin from its lowest
 *    point; each stretch of the spiral in one stage is laid after the first flat layer whose top is at or over the body's top
 *    under the whole stretch (IncrementalSlicer), the next stage carrying on from where it stopped.
 *
 * The slicer and the pre-print check (check.SkinCheck) find the cup alike, from the model and the config.
 */
object SpiralSkin {
    /**
     * The values a cup is found and laid with: the top surface line's width [lineMm], the skin's thickness [thicknessMm]
     * (plan.technique.spiral_skin.thickness), each stage's height [stageMm] (the nozzle's height less
     * plan.technique.spiral_skin.stage.margin), the steepest top [slopeDeg], the crease [creaseDeg]
     * (plan.technique.curved.island.crease), and the slicing resolution [tolMm] (a straight move stays that close to the
     * spiral and to the top).
     */
    class Params(val lineMm: Double, val thicknessMm: Double, val stageMm: Double, val slopeDeg: Double, val creaseDeg: Double, val tolMm: Double) {
        /** What the slicer's stages are keyed on. */
        val key: String get() = "$lineMm/$thicknessMm/$stageMm/$slopeDeg/$creaseDeg/$tolMm"
    }

    /** The most two neighboring rays lie apart at the cup's edge (mm). plymeld's choice: the curved islands' survey grid. */
    const val RAY_GAP_MM = 0.25
    /** A ray's step (mm). plymeld's choice: a fifth of [RAY_GAP_MM]. */
    const val STEP_MM = 0.05
    /** Two points of a ray a crease is read between (mm): the curved islands' survey grid (CurvedRegions). */
    const val CREASE_SPAN_MM = 0.25
    /** The grid the cup's lowest point is sought on (mm). plymeld's choice. */
    const val SEEK_CELL_MM = 0.5
    /** How far a ray's top may fall between two steps and still be rising (mm): the file's rounding, half a grid step. */
    const val RISE_SLACK_MM = plymeld.geom.Units.STEP_MM / 2
    /** Two heights of the top the lowest point is sought on that count as one (mm): the file's µm. */
    const val TIE_MM = plymeld.geom.Units.STEP_MM
    /** The comment that marks a stretch of the skin in the g-code (after `; `): this, then the stage's number. */
    const val MARK = "SPIRAL_SKIN: stage "

    /** A stretch of the spiral in one stage: its points (x, y, z, mm, as the top has them), in the order laid. */
    class Stretch(val stage: Int, val pts: DoubleArray) {
        val size: Int get() = pts.size / 3
    }

    /**
     * A cup: its lowest point ([cx], [cy], [z0], in the top's frame), and [n] rays from it, ray j at 2π j / n: the top's height
     * and the arc length along it from the lowest point every [STEP_MM] out ([heights], [arcs], ray j's sample k at j * [k] + k),
     * up to its sample [ends] (the last in the cup's region). [endWhy]: how many rays ended at a crease, at the slope limit,
     * at the top's edge.
     */
    class Cup internal constructor(val ts: TopSurface, val cx: Double, val cy: Double, val z0: Double, val n: Int, val k: Int,
                                   private val heights: FloatArray, private val arcs: FloatArray, val ends: IntArray, val endWhy: IntArray) {
        private fun h(j: Int, i: Int) = heights[j * k + i].toDouble()
        private fun a(j: Int, i: Int) = arcs[j * k + i].toDouble()
        /** Ray [j]'s direction (radians). */
        fun theta(j: Int): Double = 2 * Math.PI * j / n
        /** The arc length from the lowest point to the region's edge along ray [j]. */
        fun endArc(j: Int): Double = a(j, ends[j])
        /** The radius (mm, across XY) of the region's edge along ray [j]. */
        fun endR(j: Int): Double = ends[j] * STEP_MM
        /** The highest the top gets in the region (mm). */
        val zTop: Double by lazy { (0 until n).maxOf { h(it, ends[it]) } }
        /** The longest arc from the lowest point to the region's edge (mm). */
        val maxArc: Double by lazy { (0 until n).maxOf { endArc(it) } }

        /** The radius along ray [j] where the arc from the lowest point is [s] (its edge's, past it). */
        fun radiusAtArc(j: Int, s: Double): Double {
            val e = ends[j]
            if (s >= a(j, e)) return e * STEP_MM
            if (s <= 0) return 0.0
            var lo = 0; var hi = e
            while (hi - lo > 1) { val m = (lo + hi) ushr 1; if (a(j, m) <= s) lo = m else hi = m }
            val a0 = a(j, lo); val a1 = a(j, hi)
            return (lo + if (a1 > a0) (s - a0) / (a1 - a0) else 0.0) * STEP_MM
        }

        /** The radius along ray [j] where the top first reaches [level] (0 at or under the lowest point; the edge's above the edge's height). */
        fun radiusAtHeight(j: Int, level: Double): Double {
            val e = ends[j]
            if (level <= h(j, 0)) return 0.0
            if (level > h(j, e)) return e * STEP_MM
            var lo = 0; var hi = e
            while (hi - lo > 1) { val m = (lo + hi) ushr 1; if (h(j, m) < level) lo = m else hi = m }
            val h0 = h(j, lo); val h1 = h(j, hi)
            return (lo + if (h1 > h0) (level - h0) / (h1 - h0) else 1.0) * STEP_MM
        }

        /** Ray position of direction [theta] (radians): the ray before it and the share of the way to the next. */
        private fun rayOf(theta: Double): Pair<Int, Double> {
            val t = ((theta % (2 * Math.PI)) + 2 * Math.PI) % (2 * Math.PI)
            val jf = t * n / (2 * Math.PI)
            val j = Math.floor(jf).toInt().coerceIn(0, n - 1)
            return j to (jf - j)
        }

        /** The region's edge's arc length in direction [theta]: between its two rays'. */
        fun edgeArc(theta: Double): Double { val (j, f) = rayOf(theta); return (1 - f) * endArc(j) + f * endArc((j + 1) % n) }

        /** Whether (x, y) (mm) lies in the cup's region: within its edge's radius in its direction, plus [slackMm]. */
        fun inside(x: Double, y: Double, slackMm: Double = 0.0): Boolean {
            val dx = x - cx; val dy = y - cy
            val (j, f) = rayOf(Math.atan2(dy, dx))
            return Math.hypot(dx, dy) <= (1 - f) * endR(j) + f * endR((j + 1) % n) + slackMm
        }

        /** The arc length along the top from the lowest point out to (x, y) in its direction (mm): between its two rays'. */
        fun arcAt(x: Double, y: Double): Double {
            val dx = x - cx; val dy = y - cy
            val (j, f) = rayOf(Math.atan2(dy, dx))
            val r = Math.hypot(dx, dy)
            // past a ray's end, its edge's arc and the radius beyond it
            fun on(jj: Int): Double { val i = r / STEP_MM; val e = ends[jj]
                if (i >= e) return a(jj, e) + (i - e) * STEP_MM
                val i0 = Math.floor(i).toInt().coerceIn(0, e - 1); val g = i - i0
                return (1 - g) * a(jj, i0) + g * a(jj, i0 + 1) }
            return (1 - f) * on(j) + f * on((j + 1) % n)
        }

        /** A polygon (µm, counter-clockwise) through the point at radius [r] (mm) on each ray; null when every one is at the lowest point. */
        private fun star(r: (Int) -> Double): Polygon? {
            val xy = ArrayList<Long>(2 * n)
            for (j in 0 until n) {
                val rr = r(j)
                val x = Math.round((cx + rr * Math.cos(theta(j))) * 1000); val y = Math.round((cy + rr * Math.sin(theta(j))) * 1000)
                if (xy.size >= 2 && xy[xy.size - 2] == x && xy[xy.size - 1] == y) continue
                xy += x; xy += y
            }
            if (xy.size >= 4 && xy[0] == xy[xy.size - 2] && xy[1] == xy[xy.size - 1]) { xy.removeAt(xy.size - 1); xy.removeAt(xy.size - 1) }
            if (xy.size < 6) return null
            return Polygon(xy.toLongArray()).takeIf { it.isCcw() }
        }

        /** The cup's region: the polygon through its rays' ends (µm). */
        val outline: Polygon by lazy { star { endR(it) } ?: error("a cup with no area") }

        /**
         * Where a flat layer is held back for the skin: the cup's region where its top is under [level] (mm, the top's frame:
         * the layer's top plus the skin's thickness), as a polygon (µm); null where none is.
         */
        fun hole(level: Double): Polygon? = if (level <= z0) null else star { radiusAtHeight(it, level) }

        /** What the plan says of the cup: its lowest point, its edge, and how its rays ended. */
        fun words(bottomMm: Double): String = "a cup with its lowest point at (%.2f, %.2f), %.2f mm up, its region out to %.1f-%.1f mm round it and up to %.2f mm (its rays ending at a crease: %d, at the slope limit: %d, at the top's edge: %d)"
            .format(java.util.Locale.ROOT, cx, cy, z0 - bottomMm, (0 until n).minOf { endR(it) }, (0 until n).maxOf { endR(it) }, zTop - bottomMm, endWhy[0], endWhy[1], endWhy[2])

        /**
         * The spiral of lines [lineMm] apart along the top, laid where its middle lies in the region, cut where it leaves the region
         * and where it crosses a stage's bound (each [stageMm] up from the lowest point), each cut point both stretches'; each
         * straight move within [tolMm] of the spiral and of the top under it.
         */
        fun spiral(lineMm: Double, stageMm: Double, tolMm: Double): List<Stretch> {
            require(lineMm > 0 && stageMm > 0) { "the skin's line ($lineMm mm) and stage ($stageMm mm) must be above 0" }
            val phiMax = 2 * Math.PI * maxArc / lineMm
            val p = DoubleArray(3)
            // the spiral sampled: coarse steps of about a millimeter along it, halved where a straight move would stray
            val phis = ArrayList<Double>(); val pts = ArrayList<DoubleArray>(); val ins = ArrayList<Boolean>()
            fun add(phi: Double) { val inside = at(phi, lineMm, p); phis += phi; pts += p.copyOf(); ins += inside }
            add(0.0)
            var phi = 0.0
            while (phi < phiMax) {
                val r = Math.max(lineMm, Math.hypot(pts.last()[0] - cx, pts.last()[1] - cy))
                val next = Math.min(phiMax, phi + Math.min(Math.PI / 8, COARSE_MM / r))
                refine(phi, pts.last(), next, lineMm, tolMm, 0) { ph -> add(ph) }
                phi = next
            }
            // the stretches
            // the stage of a point at [z]: never back to a lower one along the bead (the top round a turn rises and falls by its
            // facets, and a level crossed back and forth would cut the bead into short stretches laid out of order)
            var reached = 0
            fun stage(z: Double) = maxOf(reached, Math.floor((z - z0) / stageMm + 1e-9).toInt()).also { reached = it }
            val out = ArrayList<Stretch>()
            var cur: ArrayList<Double>? = null; var curStage = 0
            fun open(st: Int, q: DoubleArray) { cur = arrayListOf(q[0], q[1], q[2]); curStage = st }
            fun put(q: DoubleArray) { cur!!.add(q[0]); cur!!.add(q[1]); cur!!.add(q[2]) }
            fun close() { cur?.let { c -> if (c.size >= 6) out += Stretch(curStage, c.toDoubleArray()) }; cur = null }
            for (i in 1 until phis.size) {
                val ia = ins[i - 1]; val ib = ins[i]
                if (!ia && !ib) continue
                val pa = pts[i - 1]; val pb = pts[i]
                if (ia && ib) {
                    if (cur == null) open(stage(pa[2]), pa)
                    val sb = stage(pb[2])
                    if (sb != curStage) {
                        val level = z0 + stageMm * maxOf(sb, curStage)
                        val q = cross(phis[i - 1], phis[i], lineMm) { pt, _ -> pt[2] - level }
                        put(q); close(); open(sb, q)
                    }
                    put(pb)
                } else if (ia) {
                    val q = cross(phis[i - 1], phis[i], lineMm) { _, ph -> if (insideAt(ph, lineMm)) -1.0 else 1.0 }
                    if (cur == null) open(stage(pa[2]), pa)
                    put(q); close()
                } else {
                    val q = cross(phis[i - 1], phis[i], lineMm) { _, ph -> if (insideAt(ph, lineMm)) -1.0 else 1.0 }
                    open(stage(pb[2]), q); put(pb)
                }
            }
            close()
            return out
        }

        /** The spiral's point at [phi] into [out] (x, y, z); whether its middle lies in the region. */
        fun at(phi: Double, lineMm: Double, out: DoubleArray): Boolean {
            val s = lineMm * phi / (2 * Math.PI)
            val (j, f) = rayOf(phi)
            val j1 = (j + 1) % n
            val r = (1 - f) * radiusAtArc(j, s) + f * radiusAtArc(j1, s)
            val th = phi % (2 * Math.PI)
            out[0] = cx + r * Math.cos(th); out[1] = cy + r * Math.sin(th)
            out[2] = ts.top(out[0], out[1]).let { if (it.isNaN()) z0 else it }
            return s <= (1 - f) * endArc(j) + f * endArc(j1)
        }

        /** Whether the spiral's point at angle [phi] lies in the region by its arc. */
        private fun insideAt(phi: Double, lineMm: Double): Boolean = at(phi, lineMm, DoubleArray(3))

        /**
         * Between [a] and [b] (angles) on the spiral, where [g] (of its point and angle) changes sign: bisected far below the
         * file's µm; the point (x, y, z).
         */
        private fun cross(a: Double, b: Double, lineMm: Double, g: (DoubleArray, Double) -> Double): DoubleArray {
            val q = DoubleArray(3)
            fun eval(phi: Double): Double { at(phi, lineMm, q); return g(q, phi) }
            var lo = a; var hi = b
            val glo = eval(lo)
            repeat(48) { val m = (lo + hi) / 2; if ((eval(m) > 0) == (glo > 0)) lo = m else hi = m }
            eval(hi)
            return doubleArrayOf(q[0], q[1], q[2])
        }

        /**
         * The points between [a] (angle; its point [pa]) and [b] added in order ([add], each by its angle, [b]'s last): halved
         * until the straight move between two lies within half [tolMm] of the spiral at its middle and of the top under it.
         */
        private fun refine(a: Double, pa: DoubleArray, b: Double, lineMm: Double, tolMm: Double, depth: Int, add: (Double) -> Unit) {
            val pb = DoubleArray(3); at(b, lineMm, pb)
            val m = (a + b) / 2
            val pm = DoubleArray(3); at(m, lineMm, pm)
            val mx = (pa[0] + pb[0]) / 2; val my = (pa[1] + pb[1]) / 2; val mz = (pa[2] + pb[2]) / 2
            val top = ts.top(mx, my)
            val ok = Math.hypot(mx - pm[0], my - pm[1]) <= tolMm / 2 && (top.isNaN() || Math.abs(mz - top) <= tolMm / 2) && Math.abs(mz - pm[2]) <= tolMm / 2
            if (ok || depth >= MAX_DEPTH) { add(b); return }
            refine(a, pa, m, lineMm, tolMm, depth + 1, add)
            refine(m, pm, b, lineMm, tolMm, depth + 1, add)
        }
    }

    /**
     * A stretch as laid: after the flat layer whose top is [afterTopUm] (µm above the object's bottom), its points [xy] (µm),
     * Z [zs] (µm above the object's bottom) and bead thickness [heights] (µm) per point.
     */
    class Laid(val stage: Int, val afterTopUm: Long, val xy: LongArray, val zs: LongArray, val heights: LongArray)

    /**
     * The flat layers' top under a point whose model top is [topMm] (above the object's bottom): the highest of [topsUm] (the
     * layers' tops, µm above the object's bottom, rising) at or under [topMm] less [thicknessMm] (a layer is held back where the
     * model's top is under its top plus the skin's thickness); 0 under them all.
     */
    fun bodyTopUm(topsUm: LongArray, topMm: Double, thicknessMm: Double): Long {
        val lim = Math.round((topMm - thicknessMm) * 1000)
        var lo = -1; var hi = topsUm.size
        while (hi - lo > 1) { val m = (lo + hi) ushr 1; if (topsUm[m] <= lim) lo = m else hi = m }
        return if (lo < 0) 0L else topsUm[lo]
    }

    /**
     * [cup]'s spiral laid with [p] over flat layers with tops [topsUm] (µm above the object's bottom [bottomMm], rising): each
     * stretch after the first layer whose top is at or over the body's top under all of it, each point's bead the gap from the
     * body's top to the model's top, kept within [minMm] and [maxMm] (the tool's thinnest and thickest layer).
     */
    fun lay(cup: Cup, p: Params, topsUm: LongArray, bottomMm: Double, minMm: Double, maxMm: Double): List<Laid> {
        // the bead in order: a stretch never laid before the one ahead of it
        var prev = 0L
        return cup.spiral(p.lineMm, p.stageMm, p.tolMm).map { s ->
            val m = s.size
            val xy = LongArray(2 * m); val zs = LongArray(m); val hs = LongArray(m)
            var after = 0L
            for (i in 0 until m) {
                val top = s.pts[3 * i + 2] - bottomMm
                xy[2 * i] = Math.round(s.pts[3 * i] * 1000); xy[2 * i + 1] = Math.round(s.pts[3 * i + 1] * 1000)
                zs[i] = Math.round(top * 1000)
                val body = bodyTopUm(topsUm, top, p.thicknessMm)
                after = maxOf(after, body)
                hs[i] = Math.round((zs[i] - body).toDouble().coerceIn(minMm * 1000, maxMm * 1000))
            }
            // laid once the layers under it are: never before the first layer
            prev = maxOf(prev, after, topsUm[0])
            Laid(s.stage, prev, xy, zs, hs)
        }
    }

    /**
     * The values for a spiral skin from object settings [st], or why there are none (IllegalArgumentException): the skin's
     * thickness and stage margin, the nozzle's height and angle, the crease, all set; the stage above 0; the slope limit within
     * the nozzle's angle.
     */
    fun params(st: plymeld.model.SliceSettings): Params {
        val t = st.spiralSkinThicknessUm ?: throw IllegalArgumentException("spiral skin needs plan.technique.spiral_skin.thickness (how far under the model's top the flat layers stop)")
        val margin = st.spiralSkinMarginUm ?: throw IllegalArgumentException("spiral skin needs plan.technique.spiral_skin.stage.margin")
        val h = st.nozzleHeightUm ?: throw IllegalArgumentException("spiral skin needs the nozzle's height (hardware.tool.<key>.head.nozzle.height): each stage spans it less the margin")
        val a = st.nozzleAngleDeg ?: throw IllegalArgumentException("spiral skin needs the nozzle's angle (hardware.tool.<key>.head.nozzle.angle): the skin is laid on no steeper top")
        val crease = st.islandCreaseDeg ?: throw IllegalArgumentException("spiral skin needs plan.technique.curved.island.crease (where the cup stops at a crease)")
        val slope = st.spiralSkinSlopeDeg ?: a
        require(slope <= a) { "spiral skin: plan.technique.spiral_skin.slope.max ($slope deg) is steeper than the nozzle's angle ($a deg); the nozzle's side would touch the skin" }
        require(t > 0) { "spiral skin: plan.technique.spiral_skin.thickness must be above 0" }
        val stage = h - margin
        require(margin >= 0 && stage > 0) { "spiral skin: a stage spans the nozzle's height (${h / 1000.0} mm) less plan.technique.spiral_skin.stage.margin (${margin / 1000.0} mm), which must be above 0 and no more than the nozzle's height" }
        return Params(st.topWidthUm / 1000.0, t / 1000.0, stage / 1000.0, slope, crease, st.resolutionUm / 1000.0)
    }

    /** The spiral's coarse step along it (mm), refined where a straight move strays. plymeld's choice. */
    private const val COARSE_MM = 1.0
    /** How many times a step of the spiral is halved at most. */
    private const val MAX_DEPTH = 14

    /**
     * The cup in the top of [soup] (an object's parts as one, in their frame), found with [p]; refused
     * (IllegalArgumentException, saying why) where the top has no one lowest point it rises from in every direction up to a crease,
     * the slope limit, or its edge.
     */
    fun find(soup: TriangleSoup, p: Params): Cup {
        val ts = TopSurface.of(soup, IncrementalSlicer.UP_NZ)
        val b = soup.bounds()
        val c = SEEK_CELL_MM
        val nx = maxOf(3, Math.ceil((b[3] - b[0]) / c).toInt()); val ny = maxOf(3, Math.ceil((b[4] - b[1]) / c).toInt())
        val g = DoubleArray(nx * ny) { q -> ts.top(b[0] + (q / ny + 0.5) * c, b[1] + (q % ny + 0.5) * c) }
        // the lowest points: a group of grid points of one height (within TIE_MM) with no lower point beside any, every
        // point round the group higher (a flat top's plateau reaches the footprint's edge or a fall, and is no pit)
        val group = IntArray(nx * ny) { -1 }
        val lows = ArrayList<Int>()
        for (i in 1 until nx - 1) for (j in 1 until ny - 1) {
            val start = i * ny + j
            val v = g[start]
            if (v.isNaN() || group[start] >= 0) continue
            var lower = false
            for (di in -1..1) for (dj in -1..1) { val w = g[(i + di) * ny + j + dj]; if (!w.isNaN() && w < v - TIE_MM) lower = true }
            if (lower) continue
            val stack = ArrayDeque<Int>(); stack += start; group[start] = start
            var pit = true
            while (stack.isNotEmpty()) {
                val q = stack.removeLast(); val qi = q / ny; val qj = q % ny
                for (di in -1..1) for (dj in -1..1) if (di != 0 || dj != 0) {
                    val ii = qi + di; val jj = qj + dj
                    if (ii < 0 || jj < 0 || ii >= nx || jj >= ny) { pit = false; continue }
                    val r = ii * ny + jj; val w = g[r]
                    when {
                        w.isNaN() -> pit = false
                        Math.abs(w - v) <= TIE_MM -> if (group[r] < 0) { group[r] = start; stack += r }
                        w < v -> pit = false
                    }
                }
            }
            if (pit) lows += start
        }
        require(lows.isNotEmpty()) { "spiral skin: the top has no lowest point it rises from in every direction (a flat or convex top, or none inside the footprint); spiral skin lays a cup" }
        fun at(q: Int) = "(%.2f, %.2f)".format(java.util.Locale.ROOT, b[0] + (q / ny + 0.5) * c, b[1] + (q % ny + 0.5) * c)
        require(lows.size == 1) { "spiral skin: the top has ${lows.size} lowest points it rises from in every direction (${lows.take(4).joinToString { at(it) }}${if (lows.size > 4) " ..." else ""}); the prototype lays one cup per object" }
        // the lowest point to the file's µm: a pattern search from the grid's
        var x = b[0] + (lows[0] / ny + 0.5) * c; var y = b[1] + (lows[0] % ny + 0.5) * c; var z = ts.top(x, y)
        var step = c / 2
        while (step > 1e-4) {
            var moved = false
            for (di in -1..1) for (dj in -1..1) if (di != 0 || dj != 0) {
                val zz = ts.top(x + di * step, y + dj * step)
                if (!zz.isNaN() && zz < z) { x += di * step; y += dj * step; z = zz; moved = true }
            }
            if (!moved) step /= 2
        }
        x = Math.round(x * 1000) / 1000.0; y = Math.round(y * 1000) / 1000.0; z = ts.top(x, y)
        // the rays: out to the footprint's farthest corner
        val rMax = listOf(b[0] to b[1], b[3] to b[1], b[0] to b[4], b[3] to b[4]).maxOf { (u, v) -> Math.hypot(u - x, v - y) }
        val n = maxOf(64, Math.ceil(2 * Math.PI * rMax / RAY_GAP_MM).toInt())
        val k = Math.ceil(rMax / STEP_MM).toInt() + 2
        val heights = FloatArray(n * k); val arcs = FloatArray(n * k); val ends = IntArray(n); val why = IntArray(3)
        val q = Math.round(CREASE_SPAN_MM / STEP_MM).toInt()
        val crease = Math.cos(Math.toRadians(p.creaseDeg))
        val stopped = arrayOfNulls<String>(n)
        Parallel.map(n) { j ->
            val th = 2 * Math.PI * j / n
            val dx = Math.cos(th); val dy = Math.sin(th)
            val nr = DoubleArray(3 * (q + 1)); val nt = DoubleArray(3)
            fun normalAt(i: Int, o: DoubleArray, off: Int): Boolean { if (!ts.normal(x + i * STEP_MM * dx, y + i * STEP_MM * dy, nt)) return false; o[off] = nt[0]; o[off + 1] = nt[1]; o[off + 2] = nt[2]; return true }
            heights[j * k] = z.toFloat(); arcs[j * k] = 0f
            var arc = 0.0; var prev = z; var end = 0; var reason = 2
            // the normals of the last q + 1 samples, by sample index mod (q + 1)
            normalAt(0, nr, 0)
            for (i in 1 until k) {
                val px = x + i * STEP_MM * dx; val py = y + i * STEP_MM * dy
                val h = ts.top(px, py)
                if (h.isNaN()) { reason = 2; break }
                if (ts.slopeDeg(px, py) > p.slopeDeg) { reason = 1; break }
                val slot = 3 * (i % (q + 1))
                if (!normalAt(i, nr, slot)) { reason = 2; break }
                if (i >= q) {
                    val back = 3 * ((i - q) % (q + 1))
                    val dot = nr[slot] * nr[back] + nr[slot + 1] * nr[back + 1] + nr[slot + 2] * nr[back + 2]
                    if (dot < crease) {
                        // the crease: the first sample since i - q turned that far from it; the region ends before it
                        var first = i
                        for (m in i - q + 1..i) { val s = 3 * (m % (q + 1)); if (nr[s] * nr[back] + nr[s + 1] * nr[back + 1] + nr[s + 2] * nr[back + 2] < crease) { first = m; break } }
                        end = minOf(end, first - 1).coerceAtLeast(0); reason = 0; break
                    }
                }
                if (h < prev - RISE_SLACK_MM) {
                    stopped[j] = "the top stops rising %.2f mm out from the lowest point in direction %.1f deg, at (%.2f, %.2f), before a crease, the slope limit or its edge"
                        .format(java.util.Locale.ROOT, i * STEP_MM, Math.toDegrees(th), px, py)
                    break
                }
                arc += Math.hypot(STEP_MM, h - prev)
                heights[j * k + i] = h.toFloat(); arcs[j * k + i] = arc.toFloat()
                prev = h; end = i
            }
            ends[j] = end
            synchronized(why) { why[reason]++ }
            Unit
        }
        stopped.firstOrNull { it != null }?.let { throw IllegalArgumentException("spiral skin: $it: the cup must rise from its lowest point in every direction up to its edge (star-shaped about it)") }
        require(ends.all { it >= 1 }) { "spiral skin: the top round its lowest point (%.2f, %.2f) is creased or steeper than %.1f deg right beside it".format(java.util.Locale.ROOT, x, y, p.slopeDeg) }
        return Cup(ts, x, y, z, n, k, heights, arcs, ends, why)
    }
}
