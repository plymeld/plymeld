package plymeld.check

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import plymeld.check.catalog.Catalog
import plymeld.check.catalog.Models
import plymeld.check.catalog.Shapes
import plymeld.check.catalog.Slicing
import plymeld.geom.Booleans
import plymeld.geom.Polygon
import plymeld.mesh.Slicer
import plymeld.model.SliceSettings
import java.util.Locale

/**
 * What the walls and solid fills leave bare is filled (FillGaps): the triangle in a corner a line fill crosses, the
 * wedge its lines leave along an edge, the strip between two fills, the round middle of a piece laid in
 * loops. A long one gets a line of its own; one too short for that, the end of a path beside it running on, or the hidden
 * line beside it swelling over it. Each model's file passes the pre-print check's hole rule; with the lines over one such spot left out, a
 * line swelling over it laid straight (control), the
 * check refuses it there, and the tests' own reading ([Bare]) finds a circle wider than the narrowest place a line is laid
 * in, which as written it does not. The lines over the spot lay the plastic it takes: a line hardly longer than a point
 * would cover it by its round ends, and lay next to nothing.
 *
 * A spot is read whole, wherever it lies: over plates and lobes of many shapes, planned from their outlines, the pre-print
 * check's own reading of the planned lines (ModelCheck.hole: its circle, its limit) finds no hole. Control: with the ground read only to
 * a line's width round the fills and in from the outline, as a spot lying across that edge is a sliver to it, some are left.
 *
 * Beside a sparse infill too, whose own gaps are left: where a sparse line and a solid fill's or an internal bridge's end near each
 * other in a corner, what lies past a pinch between them is filled, by the check's own reading of thousands of such corners at
 * several layer heights (control: told apart by circles a cell of the check's grid from each other, some are left); and so are
 * layers of whole parts that hold internal bridges, internal solid, and an infill several layers share, at uneven heights.
 *
 * Ground that is a sparse infill's is left: a part with no infill stays hollow.
 */
class FillGapsTest : StringSpec({
    val hole = Regex("layer at z ([0-9.]+): a hole inside the walls ([0-9.]+) mm wide \\(.*?, at ([0-9.]+), ([0-9.]+)\\), beside (.*?), where")
    val solid = setOf("Top surface", "Bottom surface", "Internal solid infill")
    fun holes(w: Slicing.Written, g: String) = Slicing.problems(w, g).mapNotNull { hole.find(it) }

    /**
     * [g] without the lines laid over a spot (a control): on the layer at [z], of [features], every stretch of moves of
     * another width than [own] (the fill's) with a bead over ([x], [y]), taken out whole, and every move of that width whose
     * middle passes within [rMm] of it; but a stretch between two such moves of its path is that line swelling over the spot, and is laid
     * straight, as wide as the rest of it. A travel takes the others' place; what is left of their path is declared as wide as the
     * widest of it (a path's declared width is the check's scale for its moves). [wide]: a move's width from its filament per mm.
     */
    fun without(g: String, z: Double, x: Double, y: Double, features: Set<String>, own: Double, rMm: Double, wide: (Double) -> Double): String {
        class Move(val line: Int, val mark: Int, val stretch: Int, val far: Double, val len: Double, val w: Double, val path: Int, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val e: Double)
        val out = g.lines().toMutableList(); val moves = ArrayList<Move>()
        var px = 0.0; var py = 0.0; var feature = ""; var at = 0.0; var mark = -1; var stretch = 0; var on = false; var path = 0
        for ((i, l) in out.withIndex()) {
            if (l.startsWith(";Z:")) at = l.substringAfter(':').trim().toDouble()
            if (l.startsWith(";TYPE:")) feature = l.substringAfter(':').trim()
            if (l.startsWith(";WIDTH:")) { mark = i; on = false }
            val ws = l.substringBefore(';').trim().split(' ')
            if (ws[0] !in setOf("G0", "G1", "G2", "G3")) continue
            fun num(c: Char) = ws.firstOrNull { it.length > 1 && it[0] == c }?.substring(1)?.toDoubleOrNull()
            val nx = num('X') ?: px; val ny = num('Y') ?: py; val e = num('E') ?: 0.0; val len = Math.hypot(nx - px, ny - py)
            if (e <= 0 || len == 0.0) { on = false; path++ }
            else if (feature in features && Math.abs(at - z) < 1e-6) {
                val w = wide(e / len); val other = Math.abs(w - own) > 0.01
                if (!other || !on) stretch++
                on = other
                moves += Move(i, mark, if (other) stretch else -1, Bare.distance(x, y, px, py, nx, ny), len, w, path, px, py, nx, ny, e / len)
            }
            px = nx; py = ny
        }
        val over = moves.filter { it.stretch >= 0 && it.far <= it.w / 2 }.map { it.stretch }.toSet()
        val straight = HashSet<Int>()
        for (k in over) {
            val a = moves.indexOfFirst { it.stretch == k }; val b = moves.indexOfLast { it.stretch == k }
            val before = moves.getOrNull(a - 1)?.takeIf { it.path == moves[a].path && it.stretch < 0 } ?: continue
            if (moves.getOrNull(b + 1)?.let { it.path == moves[a].path && it.stretch < 0 } != true) continue
            straight += k
            for (i in a until b) out[moves[i].line] = ""
            out[moves[b].line] = String.format(Locale.ROOT, "G1 X%.3f Y%.3f E%.5f", moves[b].x1, moves[b].y1, before.e * Math.hypot(moves[b].x1 - moves[a].x0, moves[b].y1 - moves[a].y0))
        }
        val gone = moves.filter { it.stretch in over && it.stretch !in straight || it.stretch < 0 && it.far <= rMm }.toSet()
        for (m in gone) out[m.line] = out[m.line].substringBefore(';').trim().split(' ').filter { it[0] !in "EIJ" }.joinToString(" ").replaceFirst(Regex("^G[23]"), "G1")
        for ((k, ms) in moves.groupBy { it.mark }) if (ms.any { it in gone || it.stretch in straight }) ms.filter { it !in gone && it.stretch !in straight && it.len >= 0.05 }.maxOfOrNull { it.w }?.let { out[k] = ";WIDTH:" + String.format(Locale.ROOT, "%.3f", it) }
        return out.joinToString("\n")
    }

    /** A spot a fill leaves: what it is, the catalog's model, its layer's top, its middle, and how wide a circle fits there without the line. */
    class Left(val what: String, val model: String, val z: Double, val x: Double, val y: Double, val widthMm: Double)
    for (c in listOf(Left("a corner", "exposed wedge", 0.28, 59.04, 108.99, 0.25), Left("an edge", "speck beside a part", 0.6, 98.04, 99.06, 0.25),
        Left("between two fills", "ridge, flat", 0.84, 68.61, 105.46, 0.67), Left("a round middle", "round posts", 1.0, 95.49, 100.01, 0.42)))
        "${c.what}: the ground the solid fills leave gets a line, with the plastic it takes; control: without it the check refuses the file there (${c.model})" {
            val w = Catalog.byName(c.model).let { e -> if (e.rig.twoTools) Catalog.write(e) else Slicing.write(e.parts(), if (e.rig === Slicing.RIDGE) Slicing.RIDGE_TWO else Slicing.TWO_TOOLS) }; val s = SliceSettings.of(w.setup)
            // (each on the two-tool machine, whose files the tests' reader reads)
            val floor = (s.minFeatureUm + 2 * s.resolutionUm) / 1000.0
            holes(w, w.g).map { it.value } shouldBe emptyList()
            val all = WallCoverage.read(w.g, s.filamentDiameterMm, s.flowRatio).layers; val h = all.single { Math.abs(it.z - c.z) < 1e-6 }.h
            val own = (if (all[0].z == c.z) s.firstLayerWidthUm else maxOf(s.solidWidthUm, s.topWidthUm)) / 1000.0
            fun wide(e: Double) = e * Math.PI * s.filamentDiameterMm * s.filamentDiameterMm / 4 / s.flowRatio / h + h * (1 - Math.PI / 4)
            val bare = without(w.g, c.z, c.x, c.y, solid, own, c.widthMm / 2, ::wide)
            val found = holes(w, bare).filter { Math.abs(it.groupValues[1].toDouble() - c.z) < 1e-6 }
            withClue("without the lines over it") { found.size shouldBe 1 }
            val (_, width, x, y, beside) = found.single().destructured
            val zBase = w.plan.parts.minOf { it.bounds()[2] }
            fun layer(g: String) = WallCoverage.read(g, s.filamentDiameterMm, s.flowRatio).layers.single { Math.abs(it.z - c.z) < 1e-6 }
            fun own(l: WallCoverage.Layer): Bare.Spot {
                val section = w.plan.parts.flatMap { Slicer.slice(it, doubleArrayOf(l.z - l.h / 2 + zBase))[0].loops }
                return Bare.widest(l.segs, section, doubleArrayOf(c.x - 0.3, c.y - 0.3, c.x + 0.3, c.y + 0.3))
            }
            val with = layer(w.g); val without = own(layer(bare)); val laid = own(with)
            // the plastic of the lines over the spot, against the largest disc the tests' reading finds bare without them
            val plastic = with.segs.filter { q -> q.feature in solid && Bare.distance(without.x, without.y, q.x0, q.y0, q.x1, q.y1) <= q.w / 2 }.sumOf { it.length * it.w }
            val disc = Math.PI * without.widthMm * without.widthMm / 4
            println(String.format(Locale.ROOT, "%s: without its lines the check reads %s mm at %s, %s beside %s, the tests' own reading %s; as written %.3f mm; the lines over it lay %.3f mm2, the disc takes %.3f",
                c.model, width, x, y, beside, without, laid.widthMm, plastic, disc))
            (without.widthMm > floor) shouldBe true
            (laid.widthMm <= floor) shouldBe true
            (plastic >= 0.9 * disc) shouldBe true
        }

    "no hidden line filling a gap is shorter than two of its widths, a start of its own for a speck of plastic; control: the tops' own are there to read" {
        val hidden = setOf("Internal solid infill", "Bottom surface", "Internal Bridge")
        /** The paths of [features] in [g] shorter than two of their declared widths, a path the moves laid without a stop. */
        fun short(g: String, features: Set<String>): Int {
            var feature = ""; var width = 0.0; var len = 0.0; var x = 0.0; var y = 0.0; var n = 0
            fun end() { if (len > 0 && feature in features && len < 2 * width) n++; len = 0.0 }
            for (l in g.lineSequence()) {
                Regex("^(?:;TYPE:|; FEATURE: )(.*)").find(l)?.let { end(); feature = it.groupValues[1].trim() }
                Regex("^(?:;WIDTH:|; LINE_WIDTH: )(.*)").find(l)?.let { end(); width = it.groupValues[1].trim().toDouble() }
                val ws = l.substringBefore(';').trim().split(' ')
                if (ws[0] !in setOf("G0", "G1", "G2", "G3")) continue
                fun num(c: Char) = ws.firstOrNull { it.length > 1 && it[0] == c }?.substring(1)?.toDoubleOrNull()
                val nx = num('X') ?: x; val ny = num('Y') ?: y; val e = num('E') ?: 0.0; val d = Math.hypot(nx - x, ny - y)
                if (e > 0 && d > 0) len += d else if (d > 0 || e < 0) end()
                x = nx; y = ny
            }
            end(); return n
        }
        var tops = 0
        for (name in listOf("tip inside a second part", "web 1.0 mm", "ridge, dipped", "round posts", "domed top")) {
            val w = Catalog.write(Catalog.byName(name)); val n = short(w.g, hidden); tops += short(w.g, setOf("Top surface"))
            withClue(name) { n shouldBe 0 }
        }
        println("short paths of the tops: $tops")
        (tops > 0) shouldBe true
    }

    "beside ground another plan lays, a layer's gaps are filled up to it and not past it; controls: with no such ground both sides are, and without the lines in the gaps one is bare" {
        // discs cut in two pieces along a slanting chord, touching there: the right one another plan's
        val s = SliceSettings.of(testSetup()); val n = 8
        fun half(right: Boolean, r: Double, deg: Double): plymeld.geom.Polygon { val a0 = Math.toRadians(deg); val a1 = Math.toRadians(deg + 170.0); val k = 48
            val (from, to) = if (right) a1 - 2 * Math.PI to a0 else a0 to a1
            return plymeld.geom.Polygon(LongArray(2 * (k + 1)) { i -> val a = from + (to - from) * (i / 2) / k; Math.round(10_000 + r * if (i % 2 == 0) Math.cos(a) else Math.sin(a)) }) }
        val tops = LongArray(n) { 200L * (it + 1) }; var gaps = 0; var opened = 0; var beyond = 0
        for ((r, deg) in listOf(6_000.0 to 80.0, 5_000.0 to 60.0, 4_300.0 to 100.0)) {
        val left = half(false, r, deg); val right = half(true, r, deg); val model = List(n) { listOf(left, right) }
        val walls = plymeld.core.Planner.walls(s, model, tops); val regions = plymeld.core.Planner.regions(s, walls)
        fun plan(omit: List<List<plymeld.geom.Polygon>>?) = plymeld.core.Planner.paths(s, model, walls, regions, tops, omit = omit)
        fun over(p: plymeld.core.ToolPath): List<Pair<Long, Long>> = (0 until p.xy.size / 2 - 1).flatMap { k -> (0..8).map { q -> p.xy[2 * k] + (p.xy[2 * k + 2] - p.xy[2 * k]) * q / 8 to p.xy[2 * k + 1] + (p.xy[2 * k + 3] - p.xy[2 * k + 1]) * q / 8 } }
        val deep = plymeld.geom.Offset.offset(listOf(right), -s.resolutionUm)
        fun inRight(p: plymeld.core.ToolPath) = over(p).any { (x, y) -> deep.any { plymeld.geom.Polygons.contains(it, x, y) } }
        /** The lines whose width is a gap's, not a fill's. */
        fun gap(p: plymeld.core.ToolPath) = p.widths != null && p.feature in setOf(plymeld.core.Feature.TOP, plymeld.core.Feature.SOLID, plymeld.core.Feature.BOTTOM)
        val omitted = plan(List(n) { listOf(right) }); val whole = plan(null)
        val limit = (s.minFeatureUm + 2 * s.resolutionUm) / 1000.0 + 2 * 0.025
        fun bare(ps: List<plymeld.core.ToolPath>): Double = Bare.widest(ps.flatMap { p -> val m = p.xy.size / 2; (0 until (if (p.closed) m else m - 1)).map { k -> val j = (k + 1) % m
            WallCoverage.Seg(p.xy[2 * k] / 1000.0, p.xy[2 * k + 1] / 1000.0, p.xy[2 * j] / 1000.0, p.xy[2 * j + 1] / 1000.0, (p.widths?.let { (it[k] + it[j]) / 2.0 } ?: p.widthUm.toDouble()) / 1000.0, "", 0, 0, 0.0, 0) } },
            listOf(left), left.bounds().let { b -> DoubleArray(4) { b[it] / 1000.0 } }).widthMm
        for (l in omitted.filter { l -> l.paths.any(::gap) }) withClue("layer ${l.index}") {
            l.paths.none(::inRight) shouldBe true
            gaps += l.paths.count(::gap)
            (bare(l.paths) <= limit) shouldBe true
            if (bare(l.paths.filterNot(::gap)) > limit) opened++
        }
        beyond += whole.sumOf { l -> l.paths.count { gap(it) && inRight(it) } }
        }
        println("lines in gaps beside omitted ground: $gaps, on layers bare without them: $opened; with nothing omitted, $beyond past it")
        (gaps > 0 && opened > 0 && beyond > 0) shouldBe true
    }

    /** How many layers of [plans] (an outline and its filaments' areas each) the check would refuse for a hole, planned with the spots read [whole] or not. */
    fun refused(s: SliceSettings, heightUm: Long, plans: List<Pair<List<Polygon>, List<List<Polygon>>>>, whole: Boolean): List<Pair<Int, Int>> {
        plymeld.core.Planner.gapSpotsWhole = whole
        try {
            // the first layer, an inner one, and the top, all solid
            val tops = LongArray(5) { heightUm * (it + 1) }
            return plans.flatMapIndexed { c, (outline, areas) ->
                val models = areas.map { a -> tops.map { a } }
                val layers = if (models.size == 1) plymeld.core.Planner.walls(s, models[0], tops).let { w -> listOf(plymeld.core.Planner.paths(s, models[0], w, plymeld.core.Planner.regions(s, w), tops)) }
                    else plymeld.core.MultiFilament.plan(s, models, areas.indices.map { "spool ${it + 1}" }, areas.indices.toList(), tops, "spool 1").filaments.map { it.layers }
                listOf(0, 2, 4).filter { i -> plymeld.core.check.ModelCheck.hole(outline, layers.flatMap { it[i].paths }, s) != null }.map { c to it } }
        } finally { plymeld.core.Planner.gapSpotsWhole = true }
    }
    fun ellipse(x: Double, y: Double, a: Double, b: Double, n: Int = 144) = Polygon(LongArray(2 * n) { i -> val q = 2 * Math.PI * (i / 2) / n; Math.round(20000 + 1000 * (if (i % 2 == 0) x + a * Math.cos(q) else y + b * Math.sin(q))) })
    /** 0.44 mm lines, every layer solid. */
    val more = listOf<Pair<String, Any>>("plan.layer.walls.inner.line.width" to "0.44 mm", "plan.layer.walls.outer.line.width" to "0.44 mm", "plan.layer.solid.line.width" to "0.44 mm",
        "plan.layer.top.thickness" to "3 mm", "plan.support.enabled" to false)
    fun solid(walls: String) = SliceSettings.of(testSetup(*more.toTypedArray(), "plan.layer.walls.thickness" to walls))

    "a spot across the edge of the ground near a fill is filled whole: no plate with a round hole near its slanting edges keeps a hole; control: read to that edge, some do" {
        val r = kotlin.random.Random(7)
        val plates = List(250) { c ->
            val turn = DoubleArray(3) { k -> 2 * Math.PI * k / 3 + r.nextDouble(-0.6, 0.6) }; val size = r.nextDouble(6.0, 11.0)
            val radius = r.nextDouble(0.8, 3.0); val x = r.nextDouble(-2.5, 2.5); val y = r.nextDouble(-2.5, 2.5)
            val plate = if (c % 2 == 0) Polygon(LongArray(6) { i -> Math.round(20000 + 1000 * size * if (i % 2 == 0) Math.cos(turn[i / 2]) else Math.sin(turn[i / 2])) }) else ellipse(0.0, 0.0, size / 1.6, size / 1.6, 96)
            val holes = listOf(ellipse(x, y, radius, radius, 96)) + if (c % 2 == 0) emptyList() else listOf(ellipse(-x, r.nextDouble(-2.5, 2.5), 1.0, 1.0, 96))
            Booleans.difference(listOf(plate), Booleans.unionPositive(holes)).let { it to listOf(it) } }.filter { it.first.isNotEmpty() }
        // two walls and three
        fun all(whole: Boolean) = listOf("0.8 mm", "1.2 mm").flatMap { refused(solid(it), 80, plates, whole) }
        val whole = all(true); val cut = all(false)
        println("plates with a hole (plate, layer), of ${plates.size}: $whole; read to the edge (control) $cut")
        whole shouldBe emptyList()
        cut.isNotEmpty() shouldBe true
    }

    "a pocket where two lobes of a part meet at a notch over another filament's inlay is filled, though it lies as near the outline as its outer wall; control: read to the outer wall's edge, some are left" {
        val r = kotlin.random.Random(3)
        val lobes = List(120) {
            val r1 = r.nextDouble(4.0, 7.0); val r2 = r.nextDouble(3.0, 6.0); val half = r.nextDouble(1.5, 0.9 * minOf(r1, r2)); val deep = r.nextDouble(-0.1, 0.5)
            val b = r.nextDouble(1.0, 2.5); val a = r.nextDouble(0.8, 1.3)
            val body = Booleans.unionPositive(listOf(ellipse(-Math.sqrt(r1 * r1 - half * half), -half, r1, r1), ellipse(Math.sqrt(r2 * r2 - half * half), -half, r2, r2)))
            val inlay = listOf(ellipse(r.nextDouble(-0.5, 0.5), -deep - b, a, b))
            body to listOf(Booleans.difference(body, inlay), Booleans.intersection(inlay, body)) }
        val s = solid("1.2 mm")
        val whole = refused(s, 80, lobes, true); val cut = refused(s, 80, lobes, false)
        // two of the shapes written, a hole on the first layer behind the notch's tip: the whole check passes each file, and refuses each control's
        // (the inlay the first part, its ground taken out of the lobes')
        fun prism(p: Polygon) = Shapes.prism((0 until p.size).map { doubleArrayOf(p.x(it) / 1000.0 + 80, p.y(it) / 1000.0 + 80) }, 0.0, 0.52)
        fun files(whole: Boolean): List<plymeld.core.check.ModelCheck.Result> { plymeld.core.Planner.gapSpotsWhole = whole
            try { return listOf(81, 118).map { c -> val (body, areas) = lobes[c]
                Slicing.sliceCheck(Slicing.write(listOf(prism(areas[1].single()), prism(body.single())), Slicing.WALLS, "job.part_overlap" to "lower_filament", *more.toTypedArray(), "plan.layer.walls.thickness" to "1.2 mm")) } } finally { plymeld.core.Planner.gapSpotsWhole = true } }
        val written = files(true); val without = files(false)
        println("written: ${written.map { it.problems }}, laid twice ${written.map { it.laidTwice.areaMm2 }} mm2; read to the edge (control) ${without.map { it.problems }}, ${without.map { it.laidTwice.areaMm2 }} mm2")
        written.flatMap { it.problems } shouldBe emptyList()
        without.map { w -> w.problems.count { "a hole inside the walls" in it } } shouldBe listOf(1, 1)
        println("lobes with a hole (shape, layer), of ${lobes.size}: $whole; read to the edge (control) $cut")
        whole shouldBe emptyList()
        cut.isNotEmpty() shouldBe true
    }

    "a corner where a sparse line's end and a solid fill's or an internal bridge's leave a pinch is filled past it, at every layer height; controls: with circles a cell of the check's grid apart some are left, with no gap filled many" {
        val s = solid("1.2 mm"); val o = 20_000L; val w = 440L
        fun box(x0: Long, y0: Long, x1: Long, y1: Long) = Polygon(longArrayOf(x0, y0, x1, y0, x1, y1, x0, y1))
        val n = 6000
        val cell = 25L // (the check's grid, HoleCheck.CELL_MM)
        /** The rooms refused, their gaps told apart by circles [step] apart (null: none filled), or as every layer's are ([default]). */
        fun refused(step: Long?, default: Boolean = false): List<Int> { val r = kotlin.random.Random(9)
            return (0 until n).filter { c ->
                // a room inside one wall: a sparse line ending in it from the left, a line of a solid fill from the right
                val wide = r.nextLong(1700, 2600); val tall = r.nextLong(1500, 2000); val h = listOf(80L, 112L, 200L)[c % 3]
                val kind = if (c % 2 == 0) plymeld.core.Feature.SOLID else plymeld.core.Feature.INTERNAL_BRIDGE
                val y = o + r.nextLong(560, 1000); val x = o + r.nextLong(300, wide - 700); val y0 = y + r.nextLong(-80, 80)
                val fx = o + r.nextLong(700, wide - 500); val fy = o + r.nextLong(600, 1200); val a = r.nextDouble(-0.6, 1.8); val fw = r.nextLong(300, w)
                val room = listOf(box(o, o, o + wide, o + tall))
                val paths = mutableListOf(plymeld.core.ToolPath(plymeld.core.Feature.OUTER_WALL, box(o + w / 2, o + w / 2, o + wide - w / 2, o + tall - w / 2).xy, true, w, h),
                    plymeld.core.ToolPath(plymeld.core.Feature.SPARSE, longArrayOf(o + 500, y0, x, y), false, w, h),
                    plymeld.core.ToolPath(kind, longArrayOf(fx, fy, fx + Math.round(900 * Math.cos(a)), fy + Math.round(900 * Math.sin(a))), false, fw, h))
                val sparse = listOf(box(o + w, o + w, maxOf(x + w / 2, o + 700), o + 1240)); val fill = Booleans.difference(listOf(box(o + w, o + w, o + wide - w, o + tall - w)), sparse)
                val fills = listOf(plymeld.core.FillGaps.Fill(kind, fill, w))
                if (default) plymeld.core.FillGaps.lay(paths, fills, sparse, emptyList(), room, s, h, false)
                else if (step != null) plymeld.core.FillGaps.lay(paths, fills, sparse, emptyList(), room, s, h, false, circleStepUm = step)
                plymeld.core.check.ModelCheck.hole(room, paths, s) != null } }
        val filled = refused(null, default = true); val apart = refused(cell); val none = refused(null)
        println("of $n corners refused: $filled; circles a cell apart (control) $apart; nothing filled (control) ${none.size}")
        filled shouldBe emptyList()
        apart.isNotEmpty() shouldBe true
        (none.size > 500) shouldBe true
    }

    "no layer of a part with sloping sides keeps a hole where internal bridges, internal solid, and an infill several layers share meet at uneven heights; control: without the lines in the gaps some do" {
        val s = SliceSettings.of(testSetup(*(more + listOf("plan.layer.top.thickness" to "0.4 mm", "plan.layer.bottom.thickness" to "0.08 mm", "plan.layer.walls.thickness" to "1.2 mm", "plan.layer.infill.density" to "15%",
            "plan.technique.flat.layer.height" to "0.08 mm", "plan.technique.flat.core.layers" to 3)).toTypedArray()))
        val heights = List(12) { if (it == 0) 280L else listOf(80L, 80L, 80L, 92L, 80L, 71L)[it % 6] }; val tops = heights.runningReduce(Long::plus).toLongArray()
        val r = kotlin.random.Random(5); val kinds = java.util.TreeMap<String, Int>(); val left = ArrayList<Pair<Int, Int>>(); var without = 0
        repeat(25) { c ->
            // nine lobes, each narrowing upward at its own slope
            val lobes = List(9) { val x = r.nextDouble(-14.0, 14.0); val y = r.nextDouble(-14.0, 14.0); val a = r.nextDouble(3.0, 7.0); val b = a * r.nextDouble(0.4, 1.0); val slope = r.nextDouble(-0.05, 0.3);
                { i: Int -> ellipse(x, y, maxOf(0.5, a - slope * i), maxOf(0.5, b - slope * i)) } }
            val model = List(12) { i -> Booleans.unionPositive(lobes.map { it(i) }) }
            val walls = plymeld.core.Planner.walls(s, model, tops)
            for ((i, l) in plymeld.core.Planner.paths(s, model, walls, plymeld.core.Planner.regions(s, walls), tops).withIndex()) {
                if (i == 0) continue
                val fills = l.paths.map { it.feature }.filter { it in setOf(plymeld.core.Feature.SPARSE, plymeld.core.Feature.SOLID, plymeld.core.Feature.INTERNAL_BRIDGE) }.map { it.label }.toSortedSet()
                kinds.merge(fills.joinToString(" + "), 1, Int::plus)
                fun hole(ps: List<plymeld.core.ToolPath>) = plymeld.core.check.ModelCheck.hole(model[i], ps, s) != null
                if (hole(l.paths)) left += c to i
                if (hole(l.paths.filterNot { it.widths != null && (it.feature == plymeld.core.Feature.SOLID || it.feature == plymeld.core.Feature.INTERNAL_BRIDGE) })) without++
            }
        }
        println("layers by their hidden fills: $kinds; with a hole (part, layer) $left; without the fills' lines of a gap's width (control) $without")
        kinds.keys.any { "Internal Bridge" in it && "Sparse infill" in it } shouldBe true
        kinds.keys.any { "Internal solid infill" in it && "Sparse infill" in it } shouldBe true
        left shouldBe emptyList()
        (without > 0) shouldBe true
    }

    "a part with no infill stays hollow: nothing is laid in the ground an infill would fill" {
        val block = Shapes.box(Models.CX - 8, Models.CY - 8, 0.0, Models.CX + 8, Models.CY + 8, 6.0)
        fun inside(density: String): Int {
            val w = Slicing.write(listOf(block), Slicing.TWO_TOOLS, "plan.layer.infill.density" to density)
            val s = SliceSettings.of(w.setup)
            val l = WallCoverage.read(w.g, s.filamentDiameterMm, s.flowRatio).layers.let { it[it.size / 2] }
            return l.segs.count { Bare.distance(Models.CX, Models.CY, it.x0, it.y0, it.x1, it.y1) < 5 }
        }
        inside("0%") shouldBe 0
        // control: with infill the same ground holds lines
        (inside("20%") > 0) shouldBe true
    }
})
