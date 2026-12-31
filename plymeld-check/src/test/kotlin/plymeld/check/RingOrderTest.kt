package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import plymeld.check.TechniqueRender.Coloring
import plymeld.check.TechniqueRender.Mark
import plymeld.check.TechniqueRender.Panel
import plymeld.check.TechniqueRender.View
import plymeld.check.TechniqueRender.Window
import plymeld.check.catalog.Shapes
import plymeld.check.catalog.Slicing
import plymeld.core.Feature
import plymeld.core.LayerPlanOut
import plymeld.core.Ordering
import plymeld.core.Planner
import plymeld.core.Scarf
import plymeld.core.SurfaceFill
import plymeld.core.ToolPath
import plymeld.gcode.KlipperWriter
import plymeld.gcode.StringRisk
import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.model.Context
import plymeld.model.SliceSettings
import plymeld.program.LayerStart
import plymeld.program.PrintObject
import plymeld.program.PrintProgram
import plymeld.program.Step
import java.io.StringWriter
import java.util.Locale

/**
 * The order a surface in round rings (concentric-inside-out) lays its arcs in (SurfaceFill.backAndForth): arc after arc back
 * and forth across a stretch of the surface, that stretch finished before the next, whole rings first, in one spiral. Four
 * regions built here: an oval, a rectangle with rounded ends, an oval with a hole toward one end (its arcs there split into two
 * groups and merge past it), and a circle, where every ring is whole. The control throughout is the same pieces in the order
 * they are made ([made]): ring by ring, every arc counter-clockwise, which stops every arc of an end in one corner and
 * crosses the surface between one arc and the next.
 */
class RingOrderTest : StringSpec({
    val mid = 100_000L
    val w = 500L; val s = 450L
    /** An ellipse of half-axes [a] and [b] (mm) round the middle, [dx] to its right. */
    fun oval(a: Double, b: Double, dx: Double = 0.0) = Shapes.um(Shapes.ellipse(100.0 + dx, 100.0, a, b, 360))
    val ovalRegion = listOf(oval(30.0, 20.0))
    // 60 by 40 mm: straight sides, half circles for ends
    val rounded = Booleans.unionPositive(listOf(oval(20.0, 20.0, -10.0), oval(20.0, 20.0, 10.0), Shapes.um(Shapes.rect(90.0, 80.0, 110.0, 120.0))))
    // the hole lies on the oval's long axis, between two rings' radii past its short half-axis and its end
    val holed = Booleans.difference(ovalRegion, listOf(oval(2.0, 2.0, 25.0)))
    val round = listOf(oval(20.0, 20.0))

    /** A region's whole rings (a spiral) and arcs as the planner makes them, in the order made: ring after ring, each arc counter-clockwise. */
    fun made(region: List<Polygon>) = Offset.offset(region, -200).let { on ->
        SurfaceFill.spirals(SurfaceFill.circles(on, s, 2 * w, w, Offset.offset(region, 50), 0.25, 12, 124), on, s, 2 * s, w, 0.25, 12, 2 * w, w) }
    fun laid(made: List<SurfaceFill.Piece>) = SurfaceFill.backAndForth(made, Planner.ANCHOR_SPACINGS * s)

    fun startOf(p: SurfaceFill.Piece) = p.xy[0] to p.xy[1]
    fun endOf(p: SurfaceFill.Piece) = if (p.closed) startOf(p) else p.xy[p.xy.size - 2] to p.xy[p.xy.size - 1]
    fun apart(a: Pair<Long, Long>, b: Pair<Long, Long>) = Math.hypot((b.first - a.first).toDouble(), (b.second - a.second).toDouble()) / 1000.0
    /** The travels between consecutive pieces (mm). */
    fun travels(ps: List<SurfaceFill.Piece>) = ps.zipWithNext { a, b -> apart(endOf(a), startOf(b)) }
    /** The travels that retract at the bundled PLA's retract.travel.min, 1 mm: not a step within a group ([Planner.ringSteps]). */
    fun retractions(ps: List<SurfaceFill.Piece>) = travels(ps).zip(ps.drop(1)).count { (d, p) -> d > 1.0 && !p.step }
    /** The arcs' stops by the quarter of the surface they lie in, seen from its middle. */
    fun stops(ps: List<SurfaceFill.Piece>): Map<String, Int> = ps.filter { it.arc != null }.map(::endOf)
        .groupingBy { (x, y) -> (if (y > mid) "back" else "front") + " " + (if (x > mid) "right" else "left") }.eachCount().toSortedMap()
    /** A piece whichever way it runs: its points and widths, from its lower end. */
    fun text(p: SurfaceFill.Piece): String {
        fun of(q: SurfaceFill.Piece) = "${q.xy.toList()} ${q.widths?.toList()} ${q.closed}"
        return if (p.closed) of(p) else minOf(of(p), of(p.reversed()))
    }
    fun radius(p: SurfaceFill.Piece) = (0 until p.xy.size / 2).map { Math.hypot((p.xy[2 * it] - mid).toDouble(), (p.xy[2 * it + 1] - mid).toDouble()) }.average()
    /** How an arc turns about the middle: > 0 counter-clockwise. */
    fun turn(p: SurfaceFill.Piece): Double = (0 until p.xy.size / 2 - 1).sumOf { k ->
        (p.xy[2 * k] - mid).toDouble() * (p.xy[2 * k + 3] - mid) - (p.xy[2 * k + 1] - mid).toDouble() * (p.xy[2 * k + 2] - mid) }
    /** The point halfway along an arc. */
    fun middle(p: SurfaceFill.Piece): Pair<Double, Double> {
        var left = Planner.polylineLength(p.xy) / 2
        for (k in 1 until p.xy.size / 2) {
            val x0 = p.xy[2 * k - 2].toDouble(); val y0 = p.xy[2 * k - 1].toDouble(); val x1 = p.xy[2 * k].toDouble(); val y1 = p.xy[2 * k + 1].toDouble()
            val d = Math.hypot(x1 - x0, y1 - y0)
            if (d >= left) return x0 + (x1 - x0) * left / d to y0 + (y1 - y0) * left / d
            left -= d
        }
        return endOf(p).let { (x, y) -> x.toDouble() to y.toDouble() }
    }
    /** The arcs laid before the one right inside them, read off the points alone: one that passes a spacing in from the arc's middle. */
    fun early(ps: List<SurfaceFill.Piece>): Int {
        val arcs = ps.filter { it.arc != null }
        val lines = arcs.map { ToolPath(Feature.TOP, it.xy, false, w, 200L) }
        return arcs.withIndex().count { (i, p) ->
            val (mx, my) = middle(p); val r = Math.hypot(mx - mid, my - mid)
            val ix = Math.round(mid + (mx - mid) * (r - s) / r); val iy = Math.round(mid + (my - mid) * (r - s) / r)
            lines.drop(i + 1).any { Planner.distToPath(it, ix, iy) < s / 4 }
        }
    }
    fun say(name: String, ps: List<SurfaceFill.Piece>) = println("%s: %d pieces, %d arcs; travel between them %.1f mm, longest %.1f mm, %d retractions; stops %s; %d early".format(Locale.ROOT,
        name, ps.size, ps.count { it.arc != null }, travels(ps).sum(), travels(ps).maxOrNull() ?: 0.0, retractions(ps), stops(ps), early(ps)))

    for ((name, region) in listOf("oval" to ovalRegion, "rectangle with rounded ends" to rounded, "oval with a hole" to holed)) {
        val before = made(region); val after = laid(before)

        "$name: every ring and arc is laid once, as it is made or end to start; control: a missing arc, and one without its widths, are told" {
            before.map(::text).sorted() shouldBe after.map(::text).sorted()
            before.map(::text).sorted() shouldNotBe after.drop(1).map(::text).sorted()
            val narrow = after.indexOfFirst { it.widths != null }
            before.map(::text).sorted() shouldNotBe after.mapIndexed { k, p -> if (k == narrow) SurfaceFill.Piece(p.xy, p.closed) else p }.map(::text).sorted()
        }

        "$name: an end's arcs stop at both its corners by turns; control: as made, all in one" {
            say("$name, as made", before); say("$name, back and forth", after)
            // as made, counter-clockwise: the right end's arcs stop at the back, the left end's at the front. A hole parts the
            // right end's arcs in two, one of them stopping at the hole's front side
            val b = stops(before); val a = stops(after)
            (b.getValue("back right") > 2 * (b["front right"] ?: 0)) shouldBe true
            (b.getValue("front left") > 2 * (b["back left"] ?: 0)) shouldBe true
            for (side in listOf("left", "right")) withClue("$side: $a") {
                (Math.abs(a.getValue("back $side") - a.getValue("front $side")) <= a.getValue("back $side") / 5 + 2) shouldBe true }
            // arc after arc, the direction alternates but where a new group begins
            val arcs = after.filter { it.arc != null }
            val same = arcs.zipWithNext().count { (p, q) -> (turn(p) > 0) == (turn(q) > 0) }
            withClue("$same of ${arcs.size - 1} run on the same way round") { (same * 5 < arcs.size) shouldBe true }
            before.filter { it.arc != null }.all { turn(it) > 0 } shouldBe true
        }

        "$name: from arc to arc a step along the edge, few retractions; control: as made, across the surface" {
            travels(after).sum() shouldBeLessThan travels(before).sum() / 5
            // where the edge runs nearly along the arcs the next one starts more than three spacings along it: a travel like any other
            withClue("${retractions(after)} of ${retractions(before)}") { (retractions(after) < retractions(before)) shouldBe true }
            after.zip(travels(listOf(after[0]) + after)).all { (p, d) -> !p.step || d <= Planner.ANCHOR_SPACINGS * s / 1000.0 } shouldBe true
            // the median travel of the control crosses the surface
            (travels(before).sorted()[travels(before).size / 2] > 20) shouldBe true
        }

        "$name: no arc is laid before the one right inside it; control: outside in, all are" {
            early(before) shouldBe 0
            early(after) shouldBe 0
            early(after.reversed()) shouldBeGreaterThan 10
        }

        "$name: the whole rings come first, as made; the same input gives the same order" {
            val whole = before.takeWhile { it.arc == null }
            whole.size shouldBeGreaterThan 0
            after.take(whole.size).zip(whole).all { (a, b) -> a === b } shouldBe true
            laid(made(region)).map { it.xy.toList() } shouldBe after.map { it.xy.toList() }
        }
    }

    "past a hole the arcs are two groups, each finished before the next, and one again past it; control: the oval without it has one" {
        /** The right end's arcs beside the hole (rings 23 to 27 mm out) by the side of it they lie on, in the order laid. */
        fun sides(ps: List<SurfaceFill.Piece>) = ps.filter { it.arc != null && it.xy[0] > mid && radius(it) in 23_500.0..26_500.0 }
            .map { p -> val y = middle(p).second - mid; if (y > 1_500) "back" else if (y < -1_500) "front" else "across" }
        fun runs(l: List<String>) = l.filterIndexed { k, v -> k == 0 || l[k - 1] != v }
        val now = runs(sides(laid(made(holed))))
        now.size shouldBe 2
        now.toSet() shouldBe setOf("back", "front")
        // the arcs past the hole come after both sides
        val arcs = laid(made(holed)).filter { it.arc != null && it.xy[0] > mid }
        val past = arcs.indexOfFirst { radius(it) > 27_500 }
        (past > arcs.indexOfLast { radius(it) in 23_500.0..26_500.0 }) shouldBe true
        // the controls: as made the two sides alternate, and without the hole there is one stretch
        runs(sides(made(holed))).size shouldBeGreaterThan 10
        runs(sides(laid(made(ovalRegion)))) shouldBe listOf("across")
    }

    "a circle's rings are whole: laid as made; control: an oval's are not" {
        val before = made(round); val after = laid(before)
        say("circle", after)
        (before.size == after.size && before.zip(after).all { (a, b) -> a === b }) shouldBe true
        made(ovalRegion).let { m -> m.zip(laid(m)).all { (a, b) -> a === b } } shouldBe false
    }

    // ---- through the planner and the writer ----

    fun settings(vararg v: Pair<String, Any>) = SliceSettings.of(testSetup("plan.mechanism.adhesion.prime.enabled" to false, "hardware.machine.tm.firmware.arcs" to false,
        "hardware.filament.test-pla.cooling.slowdown.enabled" to false, "plan.layer.top.pattern" to "concentric-inside-out", *v), Context(0))
    val h = 200L; val n = 10
    val wide = settings("plan.layer.top.line.width" to "0.5 mm")
    fun plan(region: List<Polygon>, st: SliceSettings) = Planner.plan(st, List(n) { region }, LongArray(n) { h * (it + 1) })
    fun write(layers: List<LayerPlanOut>, st: SliceSettings): Pair<String, StringRisk.Result> {
        val steps = ArrayList<Step>()
        for (l in layers) { steps += LayerStart(l.index, l.topZUm, h); for (p in l.paths) steps += Scarf.extrudes(p, l.topZUm, 0) }
        val writer = KlipperWriter(st, emptyMap(), "test")
        val g = StringWriter().also { writer.write(PrintProgram(steps, listOf(PrintObject("t", doubleArrayOf(0.0, 0.0, 1.0, 0.0, 1.0, 1.0), 0.5, 0.5))), it) }.toString()
        return g to writer.strings!!
    }
    /** [layers] with the last one's top surface as made: ring by ring, every arc counter-clockwise, from the back round. */
    fun asMade(layers: List<LayerPlanOut>, st: SliceSettings): List<LayerPlanOut> {
        val l = layers.last()
        val spacing = plymeld.core.Walls.spacing(st.topWidthUm, h)
        val (top, rest) = l.paths.partition { it.feature == Feature.TOP }
        fun piece(p: ToolPath) = SurfaceFill.Piece(p.xy, false, p.widths)
        // the spiral's pieces: each from the very point the last one ended at
        val rings = top.take(1 + top.zipWithNext().takeWhile { (a, b) -> endOf(piece(a)) == startOf(piece(b)) }.size)
        val arcs = top.drop(rings.size).map { (if (turn(piece(it)) > 0) it else it.reversed()).retracted() }.sortedWith(compareBy(
            { Math.round((radius(piece(it)) - spacing / 2.0) / spacing) },
            { p -> var a = Math.atan2((p.xy[1] - mid).toDouble(), (p.xy[0] - mid).toDouble()) - Math.PI / 2; if (a < 0) a += 2 * Math.PI; a }))
        return layers.dropLast(1) + LayerPlanOut(l.index, l.topZUm, l.heightUm, rest + rings + arcs, l.open)
    }

    "the file of an oval top: fewer retractions and less travel than its arcs as made; the same plastic" {
        val st = settings()
        val layers = plan(listOf(oval(15.0, 10.0)), st)
        val (g, now) = write(layers, st); val (g0, then) = write(asMade(layers, st), st)
        println("oval top's file, as made: ${then.words()}, travel %.0f mm; back and forth: ${now.words()}, travel %.0f mm".format(Locale.ROOT, then.travelMm, now.travelMm))
        (then.retractions - now.retractions) shouldBeGreaterThan 25
        (then.visibleRestarts - now.visibleRestarts) shouldBeGreaterThan 25
        (then.travelMm - now.travelMm > 500) shouldBe true
        val a = TechniqueRender.read(g); val b = TechniqueRender.read(g0)
        Math.abs(a.length("Top surface") - b.length("Top surface")) shouldBeLessThan 0.05
        // the bottom, in lines here, is as it is under any top; a bottom in rings goes the same way as a top
        val both = settings("plan.layer.bottom.pattern" to "concentric-inside-out")
        val bottom = plan(listOf(oval(15.0, 10.0)), both).first().paths.filter { it.feature == Feature.BOTTOM }.map { SurfaceFill.Piece(it.xy, false) }
        val arcs = bottom.drop(1 + bottom.zipWithNext().takeWhile { (a, b) -> endOf(a) == startOf(b) }.size)
        arcs.size shouldBeGreaterThan 10
        (arcs.zipWithNext().count { (p, q) -> (turn(p) > 0) != (turn(q) > 0) } > arcs.size * 4 / 5) shouldBe true
    }

    "a step longer than retract.travel.min is made without a retraction; controls: past three spacings, across an edge or a wall, or from another arc, with one" {
        val o = listOf(Polygon(longArrayOf(0, 0, 40_000, 0, 40_000, 20_000, 0, 20_000)))
        fun arc(x: Long, step: Boolean) = ToolPath(Feature.TOP, longArrayOf(x, 5_000, x, 15_000), false, w, h, retractBefore = !step, sequence = 0)
        fun stepped(a: ToolPath, b: ToolPath, outline: List<Polygon> = o, vararg more: ToolPath): Boolean {
            val l = (more.toList() + a + b).toMutableList(); Planner.ringSteps(l, outline); return !l.last().retractBefore }
        val from = arc(10_000, false)                                       // ends at (10, 15)
        fun back(x: Long, step: Boolean = true) = arc(x, step).reversed()   // starts at (x, 15)
        val three = Planner.ANCHOR_SPACINGS * plymeld.core.Walls.spacing(w, h)
        (three > 1_000) shouldBe true
        stepped(from, back(10_000 + three)) shouldBe true
        stepped(from, back(10_000 + three + 10)) shouldBe false
        stepped(from, back(11_000, step = false)) shouldBe false
        // an arc laid wider somewhere, over a spot beside it, has its ring's three spacings, not its widest move's
        fun swollen(x: Long) = ToolPath(Feature.TOP, back(x).xy, false, 2 * w, h, retractBefore = false, widths = longArrayOf(2 * w, w), sequence = 0)
        stepped(from, swollen(10_000 + three)) shouldBe true
        stepped(from, swollen(10_000 + three + 10)) shouldBe false
        // a notch down from the back edge between the two ends, then a wall there
        val notch = Polygon(longArrayOf(10_400, 20_000, 10_500, 14_000, 10_600, 20_000).let { longArrayOf(it[0], it[1], it[4], it[5], it[2], it[3]) }).let { if (it.isCcw()) it else it.reversed() }
        stepped(from, back(11_000)) shouldBe true
        stepped(from, back(11_000), Booleans.difference(o, listOf(notch))) shouldBe false
        stepped(from, back(11_000), o, ToolPath(Feature.INNER_WALL, longArrayOf(10_500, 14_000, 10_500, 19_000), false, w, h)) shouldBe false
        // through the planner: some of a wide-lined top's steps are longer than the travel that never retracts, and make none
        val top = plan(listOf(oval(15.0, 10.0)), wide).last().paths.filter { it.feature == Feature.TOP }
        val long = top.zipWithNext().count { (a, b) -> !b.retractBefore && Math.hypot((b.xy[0] - a.xy[a.xy.size - 2]).toDouble(), (b.xy[1] - a.xy[a.xy.size - 1]).toDouble()) > 1_000 }
        long shouldBeGreaterThan 3
    }

    /*
     * The arcs' steps and the lines in the ground a fill leaves bare (FillGaps) together, on tops and bottoms in rings of
     * plates with a hole near slanting or round edges: no layer keeps a hole, by the check's own reading, so no step without
     * a retraction crosses one; and the gaps' lines come after the rings, parting no step from its arc. The controls: without
     * the gaps' lines some layers keep a hole; with the arcs from a step on left out, steps are read as crossing bare ground.
     */
    "no step between arcs crosses a bare spot a line would fit, on plates whose rings leave some; controls: without the lines in them holes stay, and with the arcs from the step on left out it crosses bare ground" {
        val r = kotlin.random.Random(11)
        val plates = List(120) { c ->
            val size = r.nextDouble(6.0, 11.0); val turn = DoubleArray(3) { k -> 2 * Math.PI * k / 3 + r.nextDouble(-0.6, 0.6) }
            val plate = if (c % 2 == 0) Polygon(LongArray(6) { i -> Math.round(mid + 1000 * size * if (i % 2 == 0) Math.cos(turn[i / 2]) else Math.sin(turn[i / 2])) }) else oval(size, size * 0.7)
            val q = r.nextDouble(0.0, 2 * Math.PI); val hole = r.nextDouble(0.8, 2.0)
            val at = Shapes.um(Shapes.ellipse(100.0 + 2.5 * Math.cos(q), 100.0 + 2.5 * Math.sin(q), hole, hole, 96))
            Booleans.difference(listOf(if (plate.isCcw()) plate else plate.reversed()), listOf(at)) }
        val st = settings("plan.layer.bottom.pattern" to "concentric-inside-out")
        val floor = (st.minFeatureUm + 2 * st.resolutionUm) / 1000.0
        fun x(p: ToolPath, k: Int) = p.xy[2 * k] / 1000.0
        fun y(p: ToolPath, k: Int) = p.xy[2 * k + 1] / 1000.0
        /** Whether the travel from [a]'s end to [b]'s start passes a point at least half the floor from every line of [paths]. */
        fun bare(a: ToolPath, b: ToolPath, paths: List<ToolPath>): Boolean {
            val n = a.xy.size / 2 - 1; val x0 = x(a, n); val y0 = y(a, n); val dx = x(b, 0) - x0; val dy = y(b, 0) - y0; val m = Math.ceil(Math.hypot(dx, dy) / 0.02).toInt().coerceAtLeast(1)
            return (0..m).any { i -> val px = x0 + dx * i / m; val py = y0 + dy * i / m
                paths.all { p -> val c = p.xy.size / 2; (0 until if (p.closed) c else c - 1).all { k -> val j = (k + 1) % c
                    Bare.distance(px, py, x(p, k), y(p, k), x(p, j), y(p, j)) - (p.widths?.let { (it[k] + it[j]) / 2 } ?: p.widthUm) / 2000.0 >= floor / 2 } } } }
        var steps = 0; var lines = 0; var crossed = 0; var opened = 0; val wrong = ArrayList<String>()
        for ((c, plate) in plates.withIndex()) { val layers = Planner.plan(st, List(5) { plate }, LongArray(5) { h * (it + 1) })
            for (i in listOf(0, 4)) { val ps = layers[i].paths; val feature = if (i == 0) Feature.BOTTOM else Feature.TOP
                plymeld.core.check.ModelCheck.hole(plate, ps, st)?.let { wrong += "plate $c, layer $i: a hole ${it.toList()}" }
                val gaps = ps.filter { it.feature == feature && it.sequence < 0 }; val without = ps - gaps.toSet(); lines += gaps.size
                if (ps.indexOfFirst { it in gaps }.let { it >= 0 && ps.drop(it).any { p -> p.feature == feature && p.sequence >= 0 } }) wrong += "plate $c, layer $i: a gap's line among the rings"
                for ((a, b) in ps.zipWithNext()) if (a.feature == feature && b.feature == feature && !b.retractBefore && b.sequence >= 0) { steps++
                    if (bare(a, b, ps)) wrong += "plate $c, layer $i: a step over a bare spot at ${b.xy[0]}, ${b.xy[1]}"
                    if (bare(a, b, ps.subList(0, ps.indexOf(b)))) crossed++ }
                if (gaps.isNotEmpty() && plymeld.core.check.ModelCheck.hole(plate, without, st) != null) opened++ } }
        println("$steps steps without a retraction on ${plates.size} plates' bottoms and tops, $lines lines in gaps, ${wrong.size} wrong ${wrong.take(3)}; without those lines $opened layers with a hole; with the arcs from the step on left out $crossed steps over bare ground")
        withClue(wrong.joinToString("\n")) { wrong.shouldBeEmpty() }
        (steps > 1_000 && opened > 0 && crossed > 0) shouldBe true
    }

    "ordered for travel alone, an arc goes down before the one inside it (why the order is given, ToolPath.sequence)" {
        val ps = laid(made(holed)).map { ToolPath(Feature.TOP, if (it.closed) it.xy + longArrayOf(it.xy[0], it.xy[1]) else it.xy, false, w, h) }
        // from the oval's end, where a head may come from
        val byTravel = Ordering.order(ps, 130_000, mid).map { SurfaceFill.Piece(it.xy, false, arc = SurfaceFill.Arc(0, 0, 0.0, 0.0)) }
        early(byTravel) shouldBeGreaterThan 0
    }

    "the pre-print check passes on each region's print" {
        val holedMm = Booleans.difference(listOf(oval(15.0, 10.0)), listOf(oval(1.5, 1.5, 12.0)))
        val roundedMm = Booleans.unionPositive(listOf(oval(10.0, 10.0, -5.0), oval(10.0, 10.0, 5.0), Shapes.um(Shapes.rect(95.0, 90.0, 105.0, 110.0))))
        // lines so wide that a step between arcs is longer than retract.travel.min, and lines whose steps are shorter
        for (line in listOf("0.3 mm", "0.55 mm")) for ((name, region) in listOf("oval" to listOf(oval(15.0, 10.0)), "rounded" to roundedMm, "holed" to holedMm,
            "circle" to listOf(oval(8.0, 8.0)))) withClue("$name, lines of $line") {
            val c = Slicing.checked(Slicing.write(listOf(Shapes.slabs(listOf(0.0, 1.2)) { region }), Slicing.ONE_TOOL, "plan.layer.top.pattern" to "concentric-inside-out",
                "plan.layer.bottom.pattern" to "concentric-inside-out", "plan.layer.top.line.width" to line))
            c.problems.shouldBeEmpty()
            c.laidTwice.spots shouldBe 0
        }
    }

    "sample toolpath: an oval's top in round rings, its arcs back and forth beside the same top ring by ring, all one way" {
        val layers = plan(listOf(oval(7.5, 5.0)), wide)
        Planner.ringSpirals = false
        val joined = try { plan(listOf(oval(7.5, 5.0)), wide) } finally { Planner.ringSpirals = true }
        fun panel(ls: List<LayerPlanOut>, vararg words: String): Panel {
            val (g, _) = write(ls, wide)
            val p = TechniqueRender.read(g); val z = p.layerZs.size - 1
            val ms = p.layer(z).filter { it.feature == "Top surface" }
            val starts = ms.indices.filter { k -> k == 0 || Math.hypot(ms[k].x0 - ms[k - 1].x1, ms[k].y0 - ms[k - 1].y1) > 1e-6 }
            val hops = starts.drop(1).map { k -> doubleArrayOf(ms[k - 1].x1, ms[k - 1].y1, ms[k - 1].z1, ms[k].x0, ms[k].y0, ms[k].z0) }
            val mm = hops.sumOf { Math.hypot(it[3] - it[0], it[4] - it[1]) }
            return Panel(words.toList() + listOf("${starts.size} paths, colored in the order laid; a ring where each starts",
                "%.0f mm of travel from path to path".format(Locale.ROOT, mm)), p, { it.layer == z }, Coloring.ORDER,
                marks = starts.map { Mark(ms[it].x0, ms[it].y0, ms[it].z0) }, highlight = { it.feature == "Top surface" }, lines = hops)
        }
        TechniqueRender.render("An oval top in round rings (15 by 10 mm)", View.TOP, listOf(
            panel(layers, "concentric-inside-out", "a spiral, an end's arcs back and forth, then the other end's"),
            panel(asMade(joined, wide), "for comparison: ring by ring", "a step from ring to ring, each arc counter-clockwise"),
        ), reviewRender("technique_round_rings.png"), window = Window(92.0..108.0, 94.5..105.5), lineShare = 0.5, linesAre = "travels")
    }
})
