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
import plymeld.geom.Booleans
import plymeld.model.SliceSettings
import java.util.Locale

/**
 * How the spiral a round-ring top is laid as (SurfaceFill.spirals) ends at the edge, and begins at a hole: its last three
 * turns share the ground the edge leaves, none narrower than three quarters of a line or wider than one and a quarter, but in
 * the taper to its tip, no longer than `plan.layer.walls.transition_length` or the line is wide. Read from written files: discs whose edge is
 * round, or comes nearer at the back, elsewhere, or at two places, by a little or by most of what a line can give, and discs with a hole,
 * up to 50 mm across, in two layer heights. The controls: the same tops laid as rings, and the file with a line's plastic changed.
 */
class RingEndingTest : StringSpec({
    /** Where a top's edge comes nearer the middle: at the angles [at] (degrees counter-clockwise from the back), by [deep] mm. */
    class Kind(val name: String, val at: List<Double>, val deep: Double)
    val kinds = listOf(Kind("round", listOf(), 0.0), Kind("nearer at the back", listOf(0.0), 0.19), Kind("nearer at a side", listOf(100.0), 0.19),
        Kind("nearer at the back and the front", listOf(0.0, 180.0), 0.19), Kind("much nearer at the back", listOf(0.0), 0.3))
    class Case(val kind: Kind, val ro: Double, val ri: Double, val h: Double) {
        override fun toString() = "${kind.name}, radius $ro${if (ri > 0) ", hole $ri" else ""} mm, $h mm layers"
    }
    class Top(val c: Case, spiral: Boolean) {
        /** The outline: each place it comes nearer at is about a tenth of a radian to either side. */
        val region = Shapes.um(List(720) { i -> val q = 2 * Math.PI * i / 720
            val r = c.ro - (c.kind.at.maxOfOrNull { a -> c.kind.deep * Math.exp(-Math.pow(Math.IEEEremainder(q - Math.PI / 2 - Math.toRadians(a), 2 * Math.PI) / 0.1, 2.0)) } ?: 0.0)
            doubleArrayOf(Models.CX + r * Math.cos(q), Models.CY + r * Math.sin(q)) }).let { o ->
            if (c.ri == 0.0) listOf(o) else Booleans.difference(listOf(o), listOf(Shapes.um(Shapes.ellipse(Models.CX, Models.CY, c.ri, c.ri, 240)))) }
        val w = run {
            val rig = Slicing.Rig("rings", Slicing.TWO_TOOLS.values + listOf("plan.technique.flat.layer.height" to "${c.h} mm", "hardware.tool.t1.line.width.min" to (if (c.h < 0.1) "0.2 mm" else "0.3 mm")), twoTools = true, layerMm = c.h)
            Planner.ringSpirals = spiral
            try { Slicing.write(listOf(Shapes.slabs(listOf(0.0, 5 * c.h)) { region }), rig, "plan.layer.top.pattern" to "concentric-inside-out", "plan.layer.top.line.width" to "0.42 mm") }
            finally { Planner.ringSpirals = true }
        }
        val st = SliceSettings.of(w.setup); val line = st.topWidthUm / 1000.0
        val box = region.maxBy { Math.abs(it.signedAreaMm2()) }.bounds()
        val cx = (box[0] + box[2]) / 2000.0; val cy = (box[1] + box[3]) / 2000.0
        fun layer(g: String = w.g) = WallCoverage.read(g, st.filamentDiameterMm, st.flowRatio).layers.last { l -> l.segs.any { it.feature == "Top surface" } }
        val layer = layer()
        val spacing = plymeld.core.Walls.spacing(st.topWidthUm, Math.round(layer.h * 1000)) / 1000.0
        /** The longest line laid without stopping. */
        fun path(l: WallCoverage.Layer = layer): List<WallCoverage.Seg> { val ps = ArrayList<ArrayList<WallCoverage.Seg>>()
            for (m in l.segs) if (m.feature == "Top surface") { if (ps.isEmpty() || Math.hypot(m.x0 - ps.last().last().x1, m.y0 - ps.last().last().y1) > 1e-6) ps += ArrayList<WallCoverage.Seg>(); ps.last() += m }
            return ps.maxBy { p -> p.sumOf { it.length } } }
        private fun r(x: Double, y: Double) = Math.hypot(x - cx, y - cy)
        /** Moves running out more than round, past the first turn. */
        fun steps() = layer.segs.count { s -> s.feature == "Top surface" && maxOf(r(s.x0, s.y0), r(s.x1, s.y1)) > spacing && Math.abs(r(s.x1, s.y1) - r(s.x0, s.y0)) > Math.sqrt(0.5) * s.length && s.length > 0.05 }
        val isSpiral = path().let { p -> p.last().w < 0.6 * line && steps() == 0 }
        fun round(m: WallCoverage.Seg) = Math.abs(Math.IEEEremainder(Math.atan2(m.y1 - cy, m.x1 - cx) - Math.atan2(m.y0 - cy, m.x0 - cx), 2 * Math.PI)) / (2 * Math.PI)
        /** What is out of range on [p]: how far round the edge (mm) it is from its end back to the last move narrower than three quarters of a line [first], and the most and the least width (of a line) past that. */
        fun range(p: List<WallCoverage.Seg>): Triple<Double, Double, Double> {
            val far = p.last().let { Math.hypot(it.x1 - cx, it.y1 - cy) }; fun on(m: WallCoverage.Seg) = 2 * Math.PI * far * round(m)
            var along = 0.0; var taper = 0.0; var least = 9.0; var most = 0.0
            for (m in p.reversed()) { if (m.w < 0.75 * line - 0.003 && along <= 2 * line) taper = along + on(m) else { least = minOf(least, m.w / line); most = maxOf(most, m.w / line) }; along += on(m) }
            return Triple(taper, least, most)
        }
    }
    val cases = listOf(0.08, 0.2).flatMap { h -> kinds.flatMap { k -> listOf(9.0, 18.2, 24.9).map { Case(k, it, 0.0, h) } } + listOf(Case(kinds[0], 9.0, 3.0, h), Case(kinds[0], 24.9, 4.1, h), Case(kinds[3], 18.2, 3.0, h)) }
    val tops = cases.map { Top(it, true) }; val rings = cases.map { Top(it, false) }

    "every line of the spiral is three quarters of a line to one and a quarter wide but in the taper to its tip, no longer than the setting or the line is wide; control: with the widest line's plastic a tenth more it is not" {
        var caught = 0
        for (t in tops) withClue(t.c) {
            t.isSpiral shouldBe true
            val p = t.path(); val tol = 0.006 / t.line; val long = maxOf(t.st.transitionLengthUm / 1000.0, t.line)
            fun taper(q: List<WallCoverage.Seg>) = t.range(q).first
            // (a hole's end is the same, run from its tip)
            for (q in if (t.c.ri > 0) listOf(p, p.reversed()) else listOf(p)) taper(q).let { withClue("taper $it") { (it > 0 && it <= long + 1e-3) shouldBe true } }
            val mid = p.let { q -> if (t.c.ri == 0.0) q else { var a = 0.0; q.dropWhile { m -> a += m.length; a < long + 1e-3 } } }
            val (_, least, most) = t.range(mid)
            withClue("$least to $most") { (least >= 0.75 - tol && most <= 1.25 + tol) shouldBe true }
            val more = mid.map { m -> if (m.w < (most - 0.02) * t.line) m else WallCoverage.Seg(m.x0, m.y0, m.x1, m.y1, m.w * 1.1, m.feature, m.tool, m.path, m.s0, m.move) }
            if (t.range(more).third > 1.25 + tol) caught++
        }
        caught shouldBe tops.size
    }

    "the widths by turn before the end" {
        for (t in tops) {
            val p = t.path().reversed(); var turns = 0.0; val by = Array(4) { doubleArrayOf(9.0, 0.0) }; var under = 0.0; var over = 0.0; var along = 0.0
            for (m in p) { val k = turns.toInt(); if (along > 0.45 && k < 4) { by[k][0] = minOf(by[k][0], m.w / t.line); by[k][1] = maxOf(by[k][1], m.w / t.line) }
                if (m.w < 0.898 * t.line && along > 0.45) under += m.length; if (m.w > 1.102 * t.line) over += m.length; turns += t.round(m); along += m.length }
            val e = p[0]; val tip = Math.toDegrees(Math.atan2(e.y1 - t.cy, e.x1 - t.cx)) - 90
            println("${t.c}: ${by.joinToString { "%.2f-%.2f".format(Locale.ROOT, it[0], it[1]) }}; under 0.9 %.0f mm, over 1.1 %.0f mm; tip at %.0f degrees".format(Locale.ROOT, under, over, (tip + 360) % 360))
        }
    }

    "it leaves no more ground bare than rings, lays nothing twice, and takes no step; control: rings take steps, and with no line wider than a line ground is bare" {
        var caught = 0; val wrong = ArrayList<String>(); var most = 0.0
        for ((t, o) in tops.zip(rings)) withClue(t.c) {
            val c = Slicing.checked(t.w); c.problems.shouldBeEmpty(); c.laidTwice.spots shouldBe 0
            t.steps() shouldBe 0; o.steps() shouldBeGreaterThan 5
            fun bare(l: List<WallCoverage.Seg>) = Bare.rays(l, t.region, t.cx, t.cy, 1.0) { it.feature == "Top surface" }
            val a = bare(t.layer.segs); val b = bare(o.layer.segs)
            val z = bare(t.layer.segs.map { s -> if (s.feature != "Top surface" || s.w <= t.line + 0.002) s else WallCoverage.Seg(s.x0, s.y0, s.x1, s.y1, t.line, s.feature, s.tool, s.path, s.s0, s.move) })
            most = maxOf(most, a.widestMm)
            if (a.widestMm > b.widestMm + 2e-3 || a.mm2 > b.mm2 * 1.01 + 0.01) wrong += "${t.c}: $a, rings $b"
            if (z.mm2 > a.mm2 * 1.01 + 0.01) caught++
        }
        println("the widest bare: %.4f mm; the control caught $caught of ${tops.size}".format(Locale.ROOT, most))
        withClue(wrong.joinToString("\n")) { wrong.shouldBeEmpty() }
        caught shouldBeGreaterThan tops.size * 2 / 3
    }

    "on tops from 3 to 25 mm in radius, with their edge nearer at one place or two, by up to a line, every run of whole rings is a spiral in range or stays rings; how often" {
        val w = 420L; val tol = 12L
        for ((h, s) in listOf(0.08 to 403L, 0.2 to 377L)) for (hole in listOf(0.0, 2.0)) for (deep in listOf(0.0, 0.1, 0.19, 0.3, 0.42)) {
            var runs = 0; var rings = 0; var least = 9.0; var most = 0.0; val small = ArrayList<Double>()
            for (r in 0 until 12) for (at in listOf(listOf(0.0), listOf(70.0), listOf(0.0, 180.0), listOf(30.0, 200.0))) {
                val ro = 3.0 + 2.0 * r + 0.037 * r
                val o = Shapes.um(List(720) { i -> val q = 2 * Math.PI * i / 720
                    val d = ro - at.maxOf { a -> deep * Math.exp(-Math.pow(Math.IEEEremainder(q - Math.PI / 2 - Math.toRadians(a), 2 * Math.PI) / 0.1, 2.0)) }
                    doubleArrayOf(d * Math.cos(q), d * Math.sin(q)) })
                val region = if (hole == 0.0) listOf(o) else Booleans.difference(listOf(o), listOf(Shapes.um(Shapes.ellipse(0.0, 0.0, hole, hole, 240))))
                val made = plymeld.core.SurfaceFill.circles(region, s, 2 * w, w, plymeld.geom.Offset.offset(region, w / 2 - tol), 0.25, tol, 124)
                if (made.count { it.closed } < 2) continue
                val now = plymeld.core.SurfaceFill.spirals(made, region, s, 2 * s, w, 0.25, tol, 2 * w, w).filter { it.arc == null && !it.closed }
                runs++
                // a spiral is two pieces or three, the last ending at half a line; rings joined are one
                val last = now.lastOrNull()?.widths
                if (now.size < 2 || last == null || Math.abs(last.last() - w / 2) > 1) { rings++; small += ro; continue }
                fun ends(p: plymeld.core.SurfaceFill.Piece, fromStart: Boolean): List<Double> { var along = 0.0; val m = p.xy.size / 2; val ks = if (fromStart) (0 until m).toList() else (m - 1 downTo 0).toList()
                    return ks.filterIndexed { i, k -> if (i > 0) along += Math.hypot((p.xy[2 * k] - p.xy[2 * ks[i - 1]]).toDouble(), (p.xy[2 * k + 1] - p.xy[2 * ks[i - 1] + 1]).toDouble()); along > w * 1.1 }.map { p.widths!![it] / w.toDouble() } }
                for ((i, p) in now.withIndex()) { val q = if (i == now.size - 1) ends(p, false) else if (i == 0 && hole > 0) ends(p, true) else p.widths!!.map { it / w.toDouble() }
                    least = minOf(least, q.min()); most = maxOf(most, q.max()) }
            }
            println("$h mm layers, hole $hole, nearer by $deep mm: $rings of $runs as rings (radius ${small.distinct()}); widths %.3f to %.3f of a line".format(Locale.ROOT, least, most))
            // (points are left out of the line where that moves it, or its width, by no more than the slicing tolerance)
            withClue("$least to $most") { (least >= 0.75 - tol / 420.0 && most <= 1.25 + tol / 420.0) shouldBe true }
            (rings * 2 < runs) shouldBe true
        }
    }

    "the same input gives the same file, byte for byte" {
        for (k in listOf(3, 15)) Top(cases[k], true).w.g shouldBe tops[k].w.g
    }
})
