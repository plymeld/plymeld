package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Models
import plymeld.check.catalog.Shapes
import plymeld.check.catalog.Slicing
import plymeld.core.Planner
import plymeld.core.SurfaceFill
import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.model.SliceSettings
import java.util.Locale

/**
 * A top in round rings (concentric-inside-out) lays whole rings side by side as one spiral (SurfaceFill.spirals): no ring is
 * closed on its own start with a step out to the next, every step at the back, a straight line from the middle to the edge.
 * Read from written files: discs and round holes, as smooth cylinders and coarse ones, in two layer heights (the top layer's
 * own is what is left of the height), two line widths, and with two narrowest lines of the tool (the floor of what is a hole
 * follows from it). It leaves no more ground bare than the rings, its two ends included, and its first turns are as round as
 * the rest. The control is the same top with its rings joined by steps ([Planner.ringSpirals] false).
 */
class RingSpiralTest : StringSpec({
    /** A top [ro] mm in radius with a round hole [ri] in it (0: none), [sides] to the circle. */
    class Case(val ro: Double, val ri: Double, val sides: Int, val h: Double, val line: String, val narrowest: String) {
        override fun toString() = "radius $ro${if (ri > 0) ", hole $ri" else ""} mm, $sides sides, $h mm layers, lines of $line, narrowest $narrowest"
    }
    /** A move of the top surface about the middle: how far out it starts and ends, the angle it starts at, its width. */
    class Move(val s: WallCoverage.Seg) {
        val r0 = Math.hypot(s.x0 - Models.CX, s.y0 - Models.CY); val r1 = Math.hypot(s.x1 - Models.CX, s.y1 - Models.CY)
        /** Whether it runs out, or in, more than round. */
        val radial get() = Math.abs(r1 - r0) > Math.sqrt(0.5) * s.length
    }
    class Top(val c: Case, spiral: Boolean) {
        val region = Shapes.um(Shapes.ellipse(Models.CX, Models.CY, c.ro, c.ro, c.sides)).let { o ->
            if (c.ri == 0.0) listOf(o) else Booleans.difference(listOf(o), listOf(Shapes.um(Shapes.ellipse(Models.CX, Models.CY, c.ri, c.ri, c.sides)))) }
        val w = run {
            val rig = Slicing.Rig("rings", Slicing.TWO_TOOLS.values + listOf("plan.technique.flat.layer.height" to "${c.h} mm", "hardware.tool.t1.line.width.min" to c.narrowest), twoTools = true, layerMm = c.h)
            Planner.ringSpirals = spiral
            try { Slicing.write(listOf(Shapes.slabs(listOf(0.0, 5 * c.h)) { region }), rig, "plan.layer.top.pattern" to "concentric-inside-out", "plan.layer.top.line.width" to c.line) }
            finally { Planner.ringSpirals = true }
        }
        val st = SliceSettings.of(w.setup)
        val line = st.topWidthUm / 1000.0
        val spacing get() = plymeld.core.Walls.spacing(st.topWidthUm, Math.round(layer.h * 1000)) / 1000.0
        val floor = (st.minFeatureUm + 2 * st.resolutionUm) / 1000.0
        val layer = WallCoverage.read(w.g, st.filamentDiameterMm, st.flowRatio).layers.last { l -> l.segs.any { it.feature == "Top surface" } }
        val moves = layer.segs.filter { it.feature == "Top surface" }.map { Move(it) }
        /** The top's paths, each laid without stopping. */
        val paths = ArrayList<ArrayList<Move>>().also { ps -> for (m in moves) {
            if (ps.isEmpty() || Math.hypot(m.s.x0 - ps.last().last().s.x1, m.s.y0 - ps.last().last().s.y1) > 1e-6) ps += ArrayList<Move>(); ps.last() += m } }
        /** The steps from ring to ring: moves running out more than round, past the spiral's first turn out of the middle (one under 50 um long runs where its ends' microns have it). */
        val steps = moves.filter { it.radial && it.s.length > 0.05 && maxOf(it.r0, it.r1) > spacing }
        /** What two lines side by side take of each other: a move's width less its plastic's (mm). */
        val share get() = layer.h * (1 - Math.PI / 4)
        /** The moves' plastic over the layer's height (mm2). */
        fun plastic(ms: List<Move>) = ms.sumOf { it.s.length * (it.s.w - share) }
        private val walls = layer.segs.filter { it.feature == "Inner wall" }.map { Move(it) }
        private fun side(ms: List<Move>, out: Boolean) = ms.sumOf { (it.r0 + it.r1) / 2 * it.s.length } / ms.sumOf { it.s.length } + (if (out) 1 else -1) * (ms[0].s.w - share) / 2
        /** Where the ground between the walls ends, and starts (0: at the middle): the walls' beads' own sides, less half that share. */
        val outside = side(walls.filter { it.r0 > (c.ro + c.ri) / 2 }, false)
        val inside = if (c.ri == 0.0) 0.0 else side(walls.filter { it.r0 < (c.ro + c.ri) / 2 }, true)
        val ground = Math.PI * (outside * outside - inside * inside)
    }
    val cases = (listOf(4.0 to 0.0, 9.0 to 0.0, 9.2 to 0.0, 2.2 to 0.0, 1.6 to 0.0, 9.0 to 3.0, 9.1 to 3.15).flatMap { (ro, ri) ->
        listOf(0.08, 0.2).flatMap { h -> listOf("0.42 mm", "0.6 mm").map { l -> Case(ro, ri, 240, h, l, "0.2 mm") } } }) +
        listOf(Case(6.13, 0.0, 40, 0.2, "0.42 mm", "0.3 mm"), Case(9.2, 0.0, 40, 0.08, "0.6 mm", "0.2 mm"), Case(9.1, 3.15, 40, 0.08, "0.6 mm", "0.2 mm"),
            Case(14.0, 2.0, 40, 0.2, "0.6 mm", "0.3 mm"), Case(14.0, 2.0, 240, 0.08, "0.6 mm", "0.3 mm"),
            // several centimeters across, where what a tip leaves is longest
            Case(18.1, 0.0, 240, 0.08, "0.42 mm", "0.2 mm"), Case(24.9, 4.0, 240, 0.08, "0.42 mm", "0.2 mm"), Case(24.9, 0.0, 360, 0.2, "0.42 mm", "0.2 mm"))
    val laid = cases.map { Top(it, true) }
    val joined = cases.map { Top(it, false) }
    /** The tops whose whole rings became one spiral, and the same in rings; the rest have too few rings for its ends. */
    val on = cases.indices.filter { laid[it].steps.isEmpty() && laid[it].paths.size == 1 && laid[it].paths[0].any { m -> Math.abs(m.s.w - laid[it].line) > 0.02 } }
    val tops = on.map { laid[it] }
    val rings = on.map { joined[it] }

    "a top with rings enough for a spiral's ends is one, every other is laid as its rings are" {
        for (k in cases.indices) withClue(cases[k]) {
            val t = laid[k]; val wide = (t.outside - t.inside) / t.spacing
            if (k in on) { (wide > 2.5) shouldBe true } else {
                println("as rings: ${cases[k]}, %.1f rings".format(Locale.ROOT, wide))
                (wide < if (t.c.ri > 0) 7.0 else 4.0) shouldBe true
                t.moves.map { listOf(it.s.x0, it.s.y0, it.s.x1, it.s.y1, it.s.w) } shouldBe joined[k].moves.map { listOf(it.s.x0, it.s.y0, it.s.x1, it.s.y1, it.s.w) }
            }
        }
        on.size shouldBeGreaterThan cases.size * 2 / 3
    }

    "a run of whole rings is one path with no step in it, from the middle or the hole out to its end at the back; control: the rings joined take a step each, all at the back" {
        for ((t, o) in tops.zip(rings)) withClue(t.c) {
            val long = t.paths
            long.size shouldBe 1
            t.steps.size shouldBe 0
            // it goes round and out by a spacing a turn, never back in but to follow a wall (the slicing tolerance, and the wall's own unevenness)
            (long[0].last().r1 > long[0].first().r0 + t.spacing) shouldBe true
            // the joined rings': one at the back, within a line's width of the radius there, from each to the next
            val rings = ((o.outside - o.inside) / o.spacing).toInt()
            withClue("$rings rings") { o.steps.count { Math.abs(it.s.x0 - Models.CX) < o.line && it.s.y0 > Models.CY } shouldBeGreaterThan maxOf(0, rings - 3) }
        }
        println("steps of the joined rings: ${rings.map { it.steps.size }}")
    }

    "the full line goes out by half a spacing every half turn; control: the joined rings by none, or a whole one" {
        /** How far from half a spacing the longest path's full line goes out over half a turn, at the most: from the second turn on, or from the fourth at a hole, to three before the edge. */
        fun off(t: Top): Double {
            val p = t.paths.maxBy { it.size }.filter { it.r0 > (if (t.c.ri > 0) t.inside + 3.2 * t.spacing else t.spacing) && it.r0 < t.outside - 3.2 * t.spacing }
            val at = DoubleArray(p.size); fun angle(m: Move) = Math.atan2(m.s.y0 - Models.CY, m.s.x0 - Models.CX)
            for (k in 1 until p.size) at[k] = at[k - 1] + Math.IEEEremainder(angle(p[k]) - angle(p[k - 1]), 2 * Math.PI)
            var worst = Double.NaN; var q = 0
            for (k in p.indices) {
                while (q < p.size && at[q] < at[k] + Math.PI) q++
                if (q == p.size) break
                val u = (at[k] + Math.PI - at[q - 1]) / (at[q] - at[q - 1]); val r = p[q - 1].r0 + (p[q].r0 - p[q - 1].r0) * u
                val o = Math.abs(r - p[k].r0 - t.spacing / 2)
                if (worst.isNaN() || o > worst) worst = o
            }
            return worst
        }
        for ((t, o) in tops.zip(rings).filter { it.first.c.ro > 3 }) withClue(t.c) {
            // (the points lie on it to the file's microns; between two of them the chord runs up to 10 um inside)
            (off(t) <= 0.012) shouldBe true
            (off(o) > 0.4 * o.spacing) shouldBe true
        }
    }

    "no spot is laid twice, and none is left that a line would fit; control: with a stretch of the narrowing turn left out the check refuses the hole" {
        var widest = 0.0; var refused = 0
        for (t in tops) withClue(t.c) {
            val c = Slicing.checked(t.w)
            c.problems.shouldBeEmpty()
            c.laidTwice.spots shouldBe 0
            // round the spiral's end, where the wedge past it is widest, by the tests' own geometry
            val end = t.paths.maxBy { it.size }.last().s
            val bare = Bare.widest(t.layer.segs, t.region, doubleArrayOf(end.x1 - 1.0, end.y1 - 0.5, end.x1 + 0.5, end.y1 + 0.5))
            widest = maxOf(widest, bare.widthMm / t.floor)
            withClue("bare $bare, floor ${t.floor}") { (bare.widthMm <= t.floor) shouldBe true }
            // two widths of the line taken out from where it is a twentieth narrower on
            val narrow = t.paths.maxBy { it.size }.filter { it.s.w < t.line - 0.02 && it.r0 > (t.outside + t.inside) / 2 }.map { it.s }
            narrow.size shouldBeGreaterThan 3
            val from = narrow.indexOfFirst { it.w <= 0.95 * t.line }; var along = 0.0
            val out = narrow.drop(from).takeWhile { m -> (along <= 2 * t.line).also { along += m.length } }
            val without = out.fold(t.w.g) { g, m -> Bare.withoutLinesOver(g, t.layer.z, (m.x0 + m.x1) / 2, (m.y0 + m.y1) / 2, 0.02, setOf("Top surface")) }
            if (Slicing.checked(t.w, without).problems.isNotEmpty()) refused++
        }
        println("the widest spot left at a spiral's end: %.2f of the floor; the control refused on $refused of ${tops.size}".format(Locale.ROOT, widest))
        // (all but a coarse cylinder in thick layers, whose wall and next turn lie over so much of the line that what is left is about the floor)
        (refused >= tops.size - 1) shouldBe true
    }

    "the spiral leaves no ground bare that the rings do not, wider or more; control: with the turns beside its tips no wider than a line it does" {
        var now = 0.0; var then = 0.0; var were = 0.0; var over = 0.0; var overThen = 0.0; var widest = 0.0; var step = 0.0; var caught = 0
        for ((t, o) in tops.zip(rings)) withClue(t.c) {
            fun read(x: Top, segs: List<WallCoverage.Seg>) = Bare.rays(segs, x.region, Models.CX, Models.CY, 2 * x.spacing) { it.feature == "Top surface" }
            // the moves wider than a line put back to one, their side away from the tip where it was
            val back = t.layer.segs.map { s -> if (s.feature != "Top surface" || s.w <= t.line + 0.002) s else { val m = Move(s); val r = (m.r0 + m.r1) / 2; val by = (s.w - t.line) / 2 * (if (r > (t.outside + t.inside) / 2) -1 else 1)
                fun x(v: Double) = Models.CX + (v - Models.CX) * (r + by) / r
                fun y(v: Double) = Models.CY + (v - Models.CY) * (r + by) / r
                WallCoverage.Seg(x(s.x0), y(s.y0), x(s.x1), y(s.y1), t.line, s.feature, s.tool, s.path, s.s0, s.move) } }
            val a = read(t, t.layer.segs); val b = read(o, o.layer.segs); val c = read(t, back)
            now = maxOf(now, a.widestMm); then = maxOf(then, b.widestMm); were = maxOf(were, c.widestMm); over = maxOf(over, a.overMm); overThen = maxOf(overThen, b.overMm)
            withClue("spiral $a; rings $b; no wider than a line $c") {
                (a.widestMm <= b.widestMm + 1e-3) shouldBe true
                (a.mm2 <= b.mm2 * 1.01 + 0.01) shouldBe true
                if (c.widestMm > b.widestMm + 1e-3) caught++ }
            // the width goes from move to move by no more than twice the tolerance (each move is laid at its ends' mean), and to no more than a line may be
            // (a move's width is read from its filament, written to a hundred-thousandth of a millimeter)
            val long = t.paths.maxBy { it.size }.map { it.s }; val p = long.map { it.w }
            fun read(s: WallCoverage.Seg) = 1e-5 * Math.PI * t.st.filamentDiameterMm * t.st.filamentDiameterMm / 4 / (t.layer.h * s.length)
            withClue("widest ${p.max()}, step ${p.zipWithNext { x, y -> Math.abs(x - y) }.max()}") {
                (p.max() <= t.st.maxBeadFor(t.st.innerWallWidthUm) / 1000.0 + 0.002) shouldBe true
                long.zipWithNext { x, y -> Math.abs(x.w - y.w) - read(x) - read(y) }.max().let { withClue("$it") { (it <= 2 * t.st.resolutionUm / 1000.0 + 0.002) shouldBe true } } }
            widest = maxOf(widest, p.max() / t.line); step = maxOf(step, p.zipWithNext { x, y -> Math.abs(x - y) }.max())
        }
        println("bare, the widest: spiral %.4f mm, rings %.4f, the control %.4f (caught $caught of ${tops.size}); lines over the next %.3f mm, rings' %.3f; the widest %.2f of a line; width from move to move by up to %.3f mm".format(Locale.ROOT, now, then, were, over, overThen, widest, step))
        // (all but where the rings leave as much themselves, a band along the wall too narrow for one more, most on small tops)
        caught shouldBeGreaterThan tops.size * 8 / 10
    }

    "where a line may be a quarter wider the top is a spiral, whatever more it may be; where it may not, the rings are laid with their steps" {
        for (ri in listOf(0.0, 3.0)) for (h in listOf(0.08, 0.2)) {
            val region = Shapes.um(Shapes.ellipse(Models.CX, Models.CY, 9.0, 9.0, 240)).let { o -> if (ri == 0.0) listOf(o) else Booleans.difference(listOf(o), listOf(Shapes.um(Shapes.ellipse(Models.CX, Models.CY, ri, ri, 240)))) }
            fun top(max: String): List<Move> {
                val w = Slicing.write(listOf(Shapes.slabs(listOf(0.0, 5 * h)) { region }), Slicing.Rig("rings", Slicing.TWO_TOOLS.values + listOf("plan.technique.flat.layer.height" to "$h mm", "hardware.tool.t1.line.width.min" to "0.2 mm"), twoTools = true, layerMm = h),
                    "plan.layer.top.pattern" to "concentric-inside-out", "plan.layer.top.line.width" to "0.42 mm", "plan.layer.walls.line.width.max" to max)
                Slicing.checked(w).problems.shouldBeEmpty()
                val st = SliceSettings.of(w.setup)
                return WallCoverage.read(w.g, st.filamentDiameterMm, st.flowRatio).layers.last { l -> l.segs.any { it.feature == "Top surface" } }.segs.filter { it.feature == "Top surface" }.map { Move(it) }
            }
            fun steps(ms: List<Move>) = ms.count { Math.abs(it.r1 - it.r0) > 0.2 }
            fun read(ms: List<Move>) = ms.map { listOf(it.s.x0, it.s.y0, it.s.x1, it.s.y1, it.s.w) }
            val any = top("0.84 mm"); val just = top("0.525 mm"); val less = top("0.52 mm")
            withClue("hole $ri, $h mm layers: widest ${any.maxOf { it.s.w }}, ${just.maxOf { it.s.w }}, ${less.maxOf { it.s.w }}") {
                read(just) shouldBe read(any)
                steps(any) shouldBe 0
                (any.maxOf { it.s.w } in 0.51..0.527) shouldBe true
                steps(less) shouldBeGreaterThan 5
                (less.maxOf { it.s.w } <= 0.422) shouldBe true
            }
        }
    }

    "the top's plastic is its ground's, and the joined rings' less their steps, to what a line may lay over the wall; control: with one turn laid again it is not" {
        var most = 0.0; var excess = 0.0; var before = 0.0
        for ((t, o) in tops.zip(rings)) withClue(t.c) {
            // along each wall a full line may lie the end overlap of its width over the wall's bead, and a turn's last ground
            // may be left bare to the floor
            val along = 2 * Math.PI * (t.outside + t.inside); val over = along * t.st.infillWallOverlap * t.line; val under = along * t.floor / 2
            val now = t.plastic(t.moves); val then = o.plastic(o.moves) - o.plastic(o.steps)
            withClue("spiral %.3f, ground %.3f, joined %.3f less steps %.3f, over %.3f, under %.3f mm2".format(Locale.ROOT, now, t.ground, o.plastic(o.moves), then, over, under)) {
                (now - t.ground in -under..over) shouldBe true
                // (a band next to the wall narrower than the floor, too narrow for a ring, the rings leave bare; the spiral takes it)
                (now - then in -over..over + 2 * under) shouldBe true
                // the control: a turn laid again, half way out
                (now + Math.PI * (t.outside + t.inside) * t.spacing - t.ground in -under..over) shouldBe false
            }
            if (t.c.ro > 8) { most = maxOf(most, Math.abs(now / t.ground - 1)); excess = maxOf(excess, now / then - 1); before = maxOf(before, o.plastic(o.moves) / o.ground - 1) }
        }
        println("on tops over 8 mm in radius: the spiral's plastic within %.1f %% of its ground, up to %.1f %% over the rings' less steps; the joined rings' up to %.1f %% over".format(Locale.ROOT, 100 * most, 100 * excess, 100 * before))
    }

    "the plastic reaches the walls all round, and no further over them than a line may; control: without its narrowing turns it does not" {
        for (t in tops) withClue(t.c) {
            /** How far past the wall's bead's side the top's plastic goes on the ray at [at], at the outer wall, or at the hole's. */
            fun past(ms: List<Move>, at: Double, out: Boolean): Double {
                val wall = if (out) t.outside else t.inside
                // the bead's side on the ray, from the move the ray crosses or whose end is nearest it
                val r = ms.filter { m -> Math.abs(Math.IEEEremainder(Math.atan2((m.s.y0 + m.s.y1) / 2 - Models.CY, (m.s.x0 + m.s.x1) / 2 - Models.CX) - at, 2 * Math.PI)) * m.r0 <= m.s.length / 2 + 0.05 }
                if (r.isEmpty()) return -9.0
                return if (out) r.maxOf { (it.r0 + it.r1) / 2 + it.s.w / 2 } - wall else wall - r.minOf { (it.r0 + it.r1) / 2 - it.s.w / 2 }
            }
            val full = t.moves.filter { it.s.w > t.line - 0.01 }
            for (out in if (t.c.ri > 0) listOf(true, false) else listOf(true)) {
                val on = (0 until 90).map { 2 * Math.PI * (it + 0.5) / 90 }
                val now = on.map { past(t.moves, it, out) }; val without = on.map { past(full, it, out) }
                withClue("${if (out) "outer" else "hole's"} wall: %.3f to %.3f".format(Locale.ROOT, now.min(), now.max())) {
                    // (a coarse circle's wall runs nearer than its mean at its sides' middles)
                    (now.min() >= -t.floor - t.share / 2 - t.c.ro * (1 - Math.cos(Math.PI / t.c.sides))) shouldBe true
                    (now.max() <= t.st.infillWallOverlap * t.line + t.share + 2 * t.st.resolutionUm / 1000.0) shouldBe true
                    (without.min() < -t.floor - t.share / 2 - t.c.ro * (1 - Math.cos(Math.PI / t.c.sides))) shouldBe true
                }
            }
        }
    }

    "a run too short for a spiral's ends stays rings, one of four or more is a spiral; the same input gives the same lines" {
        val w = 420L; val s = 403L
        val kinds = sortedMapOf<Int, MutableSet<Boolean>>()
        for (r in 300L..2_400L step 7) {
            val region = listOf(Shapes.um(Shapes.ellipse(0.0, 0.0, r / 1000.0, r / 1000.0, 240)))
            fun rings() = SurfaceFill.circles(region, s, 2 * w, w, Offset.offset(region, 193 + 105 - 12), 0.25, 12, 124)
            fun laid() = SurfaceFill.spirals(rings(), region, s, 2 * s, w, 0.25, 12, 2 * w, w)
            val made = rings(); val now = laid(); val whole = made.count { it.closed }
            if (whole > 0) kinds.getOrPut(minOf(whole, 5)) { HashSet() } += now.none { it.closed } && now.first().widths != null
            withClue("$r um") {
                if (whole == 1) { now.map { it.xy.toList() } shouldBe made.map { it.xy.toList() } }
                now.map { it.xy.toList() to it.widths?.toList() } shouldBe laid().map { it.xy.toList() to it.widths?.toList() }
                // each piece of a spiral goes on from the point the one before it ended at
                now.zipWithNext().filter { (_, b) -> b.step && b.arc == null }.all { (a, b) -> a.xy[a.xy.size - 2] == b.xy[0] && a.xy[a.xy.size - 1] == b.xy[1] } shouldBe true
            }
        }
        println("spirals by the number of rings: $kinds")
        withClue("$kinds") { (kinds.getValue(1) == setOf(false) && false in kinds.getValue(2) && kinds.getValue(4) == setOf(true) && kinds.getValue(5) == setOf(true)) shouldBe true }
    }

    "a spiral follows a wall that runs in and out as its edge, a ring narrowed along it no step away; control: where no line may be wider than a line, a step stays" {
        val w = 420L; val s = 403L
        /** A disc whose edge waves [deep] um in and out, five times round. */
        fun waved(r: Double, deep: Double) = listOf(Polygon(LongArray(720) { i -> val a = 2 * Math.PI * (i / 2) / 360; val q = r + deep / 2 * Math.cos(5 * a); Math.round(q * if (i % 2 == 0) Math.cos(a) else Math.sin(a)) }))
        fun steps(region: List<Polygon>, most: Long = 2 * w): Pair<Int, Int> {
            val made = SurfaceFill.circles(region, s, 2 * w, w, Offset.offset(region, 193 + 105 - 12), 0.25, 12, 124)
            val now = SurfaceFill.spirals(made, region, s, 2 * s, w, 0.25, 12, most, w).filter { it.arc == null }
            val steps = now.sumOf { p -> (1 until p.xy.size / 2).count { k ->
                val a = Math.hypot(p.xy[2 * k - 2].toDouble(), p.xy[2 * k - 1].toDouble()); val b = Math.hypot(p.xy[2 * k].toDouble(), p.xy[2 * k + 1].toDouble())
                val l = Math.hypot((p.xy[2 * k] - p.xy[2 * k - 2]).toDouble(), (p.xy[2 * k + 1] - p.xy[2 * k - 1]).toDouble())
                maxOf(a, b) > 1.5 * s && Math.abs(b - a) > 0.5 * l && l > 60 } }
            return steps to made.count { it.closed && it.widths != null }
        }
        val even = (0 until 40).map { steps(waved(5_000.0 + 10 * it, 20.0)) }; val uneven = (0 until 40).map { steps(waved(5_000.0 + 10 * it, 150.0)) }
        val without = (0 until 40).map { steps(waved(5_000.0 + 10 * it, 150.0), w) }
        println("narrowed last rings: even walls ${even.count { it.second > 0 }}, steps ${even.sumOf { it.first }}; uneven ${uneven.count { it.second > 0 }}, steps ${uneven.sumOf { it.first }}, no line wider ${without.sumOf { it.first }}")
        even.sumOf { it.first } shouldBe 0
        even.count { it.second > 0 } shouldBeGreaterThan 0
        uneven.count { it.second > 0 } shouldBeGreaterThan 0
        uneven.sumOf { it.first } shouldBe 0
        without.sumOf { it.first } shouldBeGreaterThan 0
    }

    "with arcs on too, the spiral is written as lines that stay by it to the chord tolerance, from the middle out; control: arcs fitted to them, run in the firmware's pieces, make the first turns a square" {
        for ((h, l) in listOf(0.08 to "0.42 mm", 0.2 to "0.42 mm", 0.2 to "0.6 mm")) {
            val w = Slicing.write(listOf(Shapes.slabs(listOf(0.0, 5 * h)) { listOf(Shapes.um(Shapes.ellipse(Models.CX, Models.CY, 9.0, 9.0, 240))) }), Slicing.Rig("arcs", Slicing.TWO_TOOLS.values + ("plan.technique.flat.layer.height" to "$h mm"), twoTools = true, layerMm = h),
                "plan.layer.top.pattern" to "concentric-inside-out", "plan.layer.top.line.width" to l, "hardware.machine.tm.firmware.arcs" to true)
            Slicing.checked(w).problems.shouldBeEmpty()
            var top = false; var arcs = 0; var elsewhere = 0
            for (x in w.g.lines()) { if (x.startsWith(";TYPE:") || x.startsWith("; FEATURE:")) top = x.endsWith("Top surface"); if (x.startsWith("G2 ") || x.startsWith("G3 ")) { if (top) arcs++ else elsewhere++ } }
            // (the walls of the same file have theirs: arcs are on)
            withClue("$arcs arcs on the top, $elsewhere elsewhere") { (arcs == 0 && elsewhere > 0) shouldBe true }
            val st = SliceSettings.of(w.setup)
            val layer = WallCoverage.read(w.g, st.filamentDiameterMm, st.flowRatio).layers.last { a -> a.segs.any { it.feature == "Top surface" } }
            val spacing = plymeld.core.Walls.spacing(st.topWidthUm, Math.round(layer.h * 1000)) / 1000.0
            val p = layer.segs.filter { it.feature == "Top surface" }.let { s -> (listOf(s[0].x0 to s[0].y0) + s.map { it.x1 to it.y1 }).map { (x, y) -> doubleArrayOf(x - Models.CX, y - Models.CY) } }.takeWhile { Math.hypot(it[0], it[1]) < 6.0 }
            /** How far [q]'s chords stray from the spiral a spacing wider each turn (mm), and its fewest chords to a turn from half a millimeter to two out. */
            val start = Math.atan2(p[p.size / 2][1], p[p.size / 2][0]) - 2 * Math.PI * Math.hypot(p[p.size / 2][0], p[p.size / 2][1]) / spacing
            fun off(q: List<DoubleArray>): Pair<Double, Double> {
                var worst = 0.0; var n = 0; var round = 0.0
                for ((a, b) in q.zipWithNext()) {
                    for (k in 0..8) { val x = a[0] + (b[0] - a[0]) * k / 8; val y = a[1] + (b[1] - a[1]) * k / 8
                        val r = Math.hypot(x, y); val out = spacing * Math.IEEEremainder(r / spacing - (Math.atan2(y, x) - start) / (2 * Math.PI), 1.0)
                        // square to the spiral, which near the middle runs out as much as round
                        worst = maxOf(worst, Math.abs(out) * r / Math.hypot(r, spacing / (2 * Math.PI))) }
                    if (Math.hypot(a[0], a[1]) in 0.5..2.0) { n++; round += Math.abs(Math.IEEEremainder(Math.atan2(b[1], b[0]) - Math.atan2(a[1], a[0]), 2 * Math.PI)) / (2 * Math.PI) }
                }
                return worst to n / round
            }
            // arcs fitted to the same points to the slicing tolerance, each run in pieces a millimeter long at the least, one at the least
            val q = ArrayList<DoubleArray>(); q += p[0]
            for (m in plymeld.gcode.ArcFit.fit(DoubleArray(2 * p.size) { p[it / 2][it % 2] }, st.resolutionUm / 1000.0)) {
                if (m is plymeld.gcode.ArcFit.Arc) { val a = q.last(); val from = Math.atan2(a[1] - m.cy, a[0] - m.cx); val r = Math.hypot(a[0] - m.cx, a[1] - m.cy); val pieces = maxOf(1, (m.length / 1.0).toInt())
                    for (k in 1 until pieces) { val t = from + (if (m.cw) -1 else 1) * m.length / r * k / pieces; q += doubleArrayOf(m.cx + r * Math.cos(t), m.cy + r * Math.sin(t)) } }
                q += doubleArrayOf(m.x, m.y)
            }
            val now = off(p); val then = off(q)
            println("the middle, $h mm layers, lines of $l: off the spiral by %.4f mm, %.1f chords a turn; as arcs in the firmware's pieces %.4f mm, %.1f".format(Locale.ROOT, now.first, now.second, then.first, then.second))
            // (10 um to a chord, and the file's microns, the spiral's own angle read from one of its points among them)
            withClue("$now, $then") { (now.first <= 0.0125 && now.second > 16 && then.first > 0.1 && then.second < 10) shouldBe true }
        }
    }
})
