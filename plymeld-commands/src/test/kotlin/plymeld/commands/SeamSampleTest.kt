package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.commands.TechniqueSamples.cylinder
import plymeld.commands.TechniqueSamples.prism
import plymeld.commands.TechniqueSamples.runStarts
import plymeld.commands.TechniqueSamples.slice
import plymeld.commands.TechniqueSamples.stl
import plymeld.check.TechniqueRender
import plymeld.check.TechniqueRender.Mark
import plymeld.check.TechniqueRender.Panel
import plymeld.check.TechniqueRender.View
import plymeld.check.reviewRender
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Sample toolpaths of the seam styles (curve techniques), drawn into docs/renders/technique_*.png. Each test first
 * asserts from the g-code what its picture shows:
 *  - corner seams against back seams on an L-shaped prism (20 x 20 mm, an 8 mm wide arm each way, 5 mm high): with
 *    `plan.seam = "corners"` (scarf seams off) every layer's outer wall starts within 0.6 mm of the L's inside corner; with `"back"`
 *    within 0.3 mm of the back (the largest Y the outer wall reaches);
 *  - scarf seams against a plain seam on a round post (radius 10 mm, 5 mm high, no corner): with the bundled
 *    scarf seams on (`plan.technique.scarf_seam.enabled = "true"`, `plan.seam = "corners"`) each layer above the first has outer wall moves that change Z (the ramp), 7 to 13 mm of them
 *    for the bundled 10 mm scarf length, and its loop's last move feeds under half the layer's median plastic per mm (the
 *    end re-printed thinning); with them off no outer wall move changes Z, and the plain seams lie in the window
 *    the picture draws round the scarf seams;
 *  - the flow along that post's scarf at constant flow (`plan.technique.scarf_seam.ramp`, bundled) and at constant speed, drawn
 *    as a chart: on a layer half way up, every step of the ramp carries, by its plastic and feed, the full-height line's flow at
 *    the scarf's speed; at constant speed its first step carries under a third of it (the control), and every other
 *    move of the wall is the same in both;
 *  - least-visible seams against back seams on a round post (radius 10 mm, 5 mm high, no corner) looked at from its left
 *    (`plan.view_from = "left"`, the model's small-x side): with `plan.seam = "least_visible"` every layer's outer wall
 *    starts on the right, turned away from the viewer (within 45 degrees of +X round the post's axis); with `"back"` at
 *    the back.
 * The models' sizes are the tests' own (plymeld's choice).
 */
class SeamSampleTest : StringSpec({
    val d = TechniqueSamples.dir()

    "corner seams against back seams: where each layer's outer wall starts on an L" {
        Files.writeString(d.resolve("ell.stl"), stl(prism(listOf(0.0 to 0.0, 20.0 to 0.0, 20.0 to 8.0, 8.0 to 8.0, 8.0 to 20.0, 0.0 to 20.0), 0.0, 5.0)))
        val corner = slice(d, listOf("ell.stl"), "[plan]\nseam = \"corners\"\ntechnique.scarf_seam.enabled = \"false\"\n", "seam_corner.gcode")
        val back = slice(d, listOf("ell.stl"), "[plan]\nseam = \"back\"\ntechnique.scarf_seam.enabled = \"false\"\n", "seam_back.gcode")
        fun starts(p: TechniqueRender.Toolpath) = runStarts(p, "Outer wall").filter { it.layer >= 1 }
        // the inside corner from the outer wall's own box (its center line lies inset; the inside corner's center line sits at the box's corner + 8 each way)
        fun box(p: TechniqueRender.Toolpath): DoubleArray { val w = p.moves.filter { it.feature == "Outer wall" && it.layer >= 1 }
            return doubleArrayOf(w.minOf { minOf(it.x0, it.x1) }, w.minOf { minOf(it.y0, it.y1) }, w.maxOf { maxOf(it.x0, it.x1) }, w.maxOf { maxOf(it.y0, it.y1) }) }
        val bc = box(corner); val inside = bc[0] + 8 to bc[1] + 8
        val cs = starts(corner); val bs = starts(back)
        (cs.size >= 20) shouldBe true
        withClue("corner seams at the inside corner") { cs.maxOf { hypot(it.x0 - inside.first, it.y0 - inside.second) } shouldBeLessThan 0.6 }
        val bb = box(back)
        withClue("back seams at the back") { bs.maxOf { bb[3] - it.y0 } shouldBeLessThan 0.3 }
        // control: the two styles put the seam in different places
        withClue("back seams not at the inside corner") { bs.minOf { hypot(it.x0 - (bb[0] + 8), it.y0 - (bb[1] + 8)) } shouldBeGreaterThan 2.0 }
        val kc = corner.nearestLayer(2.5); val kb = back.nearestLayer(2.5)
        fun marks(ss: List<TechniqueRender.Move>) = ss.map { Mark(it.x0, it.y0, it.z0) }
        TechniqueRender.render("Seam placement: an L-shaped prism, its layer 2.5 mm up and every layer's seam", View.TOP, listOf(
            Panel(listOf("corner seam", "plan.seam = \"corners\", scarf seams off",
                "${cs.size} layers' outer walls start at the inside corner (ringed)"), corner, { it.layer == kc }, marks = marks(cs)),
            Panel(listOf("back seam", "plan.seam = \"back\", scarf seams off", "${bs.size} layers' outer walls start at the back (ringed)"), back, { it.layer == kb }, marks = marks(bs)),
        ), reviewRender("technique_corner_seam.png"))
    }

    "scarf seams against a plain seam: a round post's outer wall unrolled" {
        Files.writeString(d.resolve("post.stl"), stl(cylinder(0.0, 0.0, 10.0, 5.0)))
        val plain = slice(d, listOf("post.stl"), "[plan]\nseam = \"corners\"\ntechnique.scarf_seam.enabled = \"false\"\n", "scarf_plain.gcode")
        val scarf = slice(d, listOf("post.stl"), "[plan]\nseam = \"corners\"\ntechnique.scarf_seam.enabled = \"true\"\n", "scarf_on.gcode")
        fun ramps(p: TechniqueRender.Toolpath) = p.moves.filter { it.feature == "Outer wall" && it.layer >= 1 && abs(it.z1 - it.z0) > 1e-4 }
        val perLayer = ramps(scarf).groupBy { it.layer }.mapValues { (_, ms) -> ms.sumOf { it.length } }
        withClue("a ramp on every layer above the first: $perLayer") { perLayer.size shouldBe scarf.layerZs.size - 1 }
        withClue("each ramp 7 to 13 mm long: $perLayer") { perLayer.values.all { it in 7.0..13.0 } shouldBe true }
        ramps(plain).size shouldBe 0
        // the loop's end re-prints the ramp thinning: its last outer wall move feeds under half the layer's median plastic per mm
        for ((k, _) in perLayer) {
            val w = scarf.layer(k).filter { it.feature == "Outer wall" }
            val median = w.map { it.ePerMm }.sorted()[w.size / 2]
            withClue("layer $k: the last outer wall move ${w.last().ePerMm} against the median $median") { (w.last().ePerMm < 0.5 * median) shouldBe true }
        }
        // the post's axis, from the outer wall's own box
        fun axis(p: TechniqueRender.Toolpath): Pair<Double, Double> { val w = p.moves.filter { it.feature == "Outer wall" }
            return (w.minOf { it.x0 } + w.maxOf { it.x0 }) / 2 to (w.minOf { it.y0 } + w.maxOf { it.y0 }) / 2 }
        val ax = axis(scarf)
        withClue("both files place the post alike (one axis for the unrolled view)") { hypot(axis(plain).first - ax.first, axis(plain).second - ax.second) shouldBeLessThan 0.05 }
        // the view faces the seam: the ramps' mean direction from the axis; 70 degrees either side of it (plymeld's choice) drawn
        val facing = ramps(scarf).let { rs -> Math.atan2(rs.sumOf { (it.y0 + it.y1) / 2 - ax.second }, rs.sumOf { (it.x0 + it.x1) / 2 - ax.first }) }
        fun near(m: TechniqueRender.Move): Boolean {
            val a = Math.atan2((m.y0 + m.y1) / 2 - ax.second, (m.x0 + m.x1) / 2 - ax.first) - facing
            return abs(Math.atan2(Math.sin(a), Math.cos(a))) < Math.toRadians(70.0)
        }
        val inBand: (TechniqueRender.Move) -> Boolean = { it.feature == "Outer wall" && it.layerZ in 2.0..2.81 }
        val plainSeams = runStarts(plain, "Outer wall").filter { inBand(it) }
        withClue("the plain seams in the window, where the scarf seams start") { plainSeams.all { near(it) } shouldBe true }
        TechniqueRender.render("Scarf seam: a round post's outer wall near the seam, layers z 2.0 to 2.8, by plastic per mm", View.UNROLLED, listOf(
            Panel(listOf("plain seam", "plan.seam = \"corners\", scarf seams off (no corner: aligned with the layer below)",
                "each loop's ends butted where it starts (ringed); no move changes Z"), plain, { inBand(it) && near(it) }, marks = plainSeams.map { Mark(it.x0, it.y0, it.z0) }, coloring = TechniqueRender.Coloring.FLOW, plasticHeight = true),
            Panel(listOf("scarf seam (bundled)", "plan.seam = \"corners\", scarf_seam.enabled = \"true\" (where = smooth, length 10 mm, start 0.25)",
                "a ramp of " + perLayer.values.take(1).joinToString { "%.1f mm".format(Locale.ROOT, it) } + " a layer from a quarter of the layer up, re-printed thinning at the loop's end"),
                scarf, { inBand(it) && near(it) }, TechniqueRender.Coloring.FLOW, plasticHeight = true),
        ), reviewRender("technique_scarf_seam.png"), zScale = 10.0, center = ax, facing = facing)
    }

    "the flow along a scarf's ramp: at constant flow against at constant speed" {
        Files.writeString(d.resolve("post_flow.stl"), stl(cylinder(0.0, 0.0, 10.0, 5.0)))
        fun file(ramp: String) = slice(d, listOf("post_flow.stl"), "[plan]\nseam = \"corners\"\ntechnique.scarf_seam.enabled = \"true\"\ntechnique.scarf_seam.ramp = \"$ramp\"\n" +
            // (no slow-down for a small layer's minimum time, which would slow the inner wall before the ramp and not the ramp)
            "[hardware.filament.pla-generic]\ncooling.slowdown.enabled = \"false\"\n", "scarf_$ramp.gcode")
        val flow = file("constant_flow"); val speed = file("constant_speed")
        val k = flow.nearestLayer(2.5)
        /** A layer's outer wall: its moves, how many are its ramp's, and the last inner wall move printed before it. */
        class Wall(val ms: List<TechniqueRender.Move>, val ramp: Int, val before: TechniqueRender.Move, val diameter: Double) {
            fun mm3(m: TechniqueRender.Move) = m.ePerMm * m.speed * Math.PI * diameter * diameter / 4
            val full = ms[ramp]
        }
        fun wall(p: TechniqueRender.Toolpath): Wall {
            val l = p.layer(k); val ms = l.filter { it.feature == "Outer wall" }
            return Wall(ms, ms.indexOfLast { abs(it.z1 - it.z0) > 1e-4 } + 1, l.last { it.feature == "Inner wall" && it.index < ms.first().index }, p.filamentDiameter)
        }
        val a = wall(flow); val b = wall(speed)
        // the scarf's speed: the closing pass's, the last move's
        val scarfSpeed = a.ms.last().speed
        val want = a.mm3(a.full) * scarfSpeed / a.full.speed
        val fa = a.ms.take(a.ramp).map(a::mm3); val fb = b.ms.take(b.ramp).map(b::mm3)
        fun said(v: List<Double>) = v.joinToString(" ") { "%.2f".format(Locale.ROOT, it) }
        println("layer $k: inner wall before %.2f mm3/s; the full-height line at %.0f mm/s %.2f; the rest at %.0f mm/s %.2f".format(Locale.ROOT, a.mm3(a.before), scarfSpeed, want, a.full.speed, a.mm3(a.full)))
        println("constant_flow: mm/s ${said(a.ms.take(a.ramp).map { it.speed })}; mm3/s ${said(fa)}")
        println("constant_speed: mm/s ${said(b.ms.take(b.ramp).map { it.speed })}; mm3/s ${said(fb)}")
        withClue("constant flow: ${said(fa)} against $want") { fa.all { abs(it / want - 1) < 0.02 } shouldBe true }
        withClue("constant speed (control) starts under a third of it: ${said(fb)}") { fb.first() shouldBeLessThan want / 3 }
        a.ms.size shouldBe b.ms.size
        withClue("only the ramp's feeds differ") { a.ms.indices.all { i -> val x = a.ms[i]; val y = b.ms[i]; x.x1 == y.x1 && x.y1 == y.y1 && x.e == y.e && (i < a.ramp || x.speed == y.speed) } shouldBe true }
        val out = reviewRender("technique_scarf_seam_flow.png")
        rampChart(out, a.mm3(a.before), want, listOf(
            Triple("constant_flow", Color(0x25, 0x7D, 0xE0), a.ms.take(a.ramp).map { it.length to a.mm3(it) }),
            Triple("constant_speed", Color(0xF4, 0x72, 0x30), b.ms.take(b.ramp).map { it.length to b.mm3(it) })), a.mm3(a.full))
        withClue("the picture is written") { Files.size(out) shouldBeGreaterThan 5_000L }
    }

    "least-visible seams against back seams: a round post looked at from its left" {
        Files.writeString(d.resolve("post_view.stl"), stl(cylinder(0.0, 0.0, 10.0, 5.0)))
        val view = "[plan]\nview_from = \"left\"\n"
        val back = slice(d, listOf("post_view.stl"), view + "seam = \"back\"\ntechnique.scarf_seam.enabled = \"false\"\n", "seam_view_back.gcode")
        val least = slice(d, listOf("post_view.stl"), view + "seam = \"least_visible\"\ntechnique.scarf_seam.enabled = \"false\"\n", "seam_view_least.gcode")
        fun starts(p: TechniqueRender.Toolpath) = runStarts(p, "Outer wall").filter { it.layer >= 1 }
        fun box(p: TechniqueRender.Toolpath): DoubleArray { val w = p.moves.filter { it.feature == "Outer wall" && it.layer >= 1 }
            return doubleArrayOf(w.minOf { minOf(it.x0, it.x1) }, w.minOf { minOf(it.y0, it.y1) }, w.maxOf { maxOf(it.x0, it.x1) }, w.maxOf { maxOf(it.y0, it.y1) }) }
        val ls = starts(least); val bs = starts(back)
        (ls.size >= 20) shouldBe true
        val bl = box(least); val bb = box(back)
        /** Each seam's direction from the post's axis, degrees from +X (the right; the viewer is at -X, the left). */
        fun angles(ss: List<TechniqueRender.Move>, b: DoubleArray) = ss.map { Math.toDegrees(Math.atan2(it.y0 - (b[1] + b[3]) / 2, it.x0 - (b[0] + b[2]) / 2)) }
        val la = angles(ls, bl); val ba = angles(bs, bb)
        withClue("least-visible seams on the right half, turned away from the viewer on the left: ${la.map { "%.0f".format(Locale.ROOT, it) }}") { la.maxOf { abs(it) } shouldBeLessThan 45.0 }
        withClue("back seams at the back") { bs.maxOf { bb[3] - it.y0 } shouldBeLessThan 0.3 }
        // control: the back seams a quarter turn from the right
        withClue("back seams not on the right: ${ba.map { "%.0f".format(Locale.ROOT, it) }}") { ba.minOf { abs(it) } shouldBeGreaterThan 80.0 }
        val kl = least.nearestLayer(2.5); val kb = back.nearestLayer(2.5)
        fun marks(ss: List<TechniqueRender.Move>) = ss.map { Mark(it.x0, it.y0, it.z0) }
        TechniqueRender.render("Least-visible seam: a round post looked at from its left (plan.view_from = \"left\"), its layer 2.5 mm up and every layer's seam", View.TOP, listOf(
            Panel(listOf("back seam", "plan.seam = \"back\", scarf seams off", "${bs.size} layers' outer walls start at the back (ringed)"), back, { it.layer == kb }, marks = marks(bs)),
            Panel(listOf("least-visible seam", "plan.seam = \"least_visible\", scarf seams off, plan.view_from = \"left\"",
                "${ls.size} layers' outer walls start on the back right, turned away from the viewer (ringed)"), least, { it.layer == kl }, marks = marks(ls)),
        ), reviewRender("technique_least_visible_seam.png"))
    }
})

/**
 * A chart of the plastic a second (mm³/s) along a scarf's ramp into [out] (PNG): the inner wall before it at [before], each
 * of [series] (its value of plan.technique.scarf_seam.ramp, its color, its steps as length mm to mm³/s), and the loop after
 * the ramp at [after]; a dashed line at [full], the full-height line's at the scarf's speed.
 */
private fun rampChart(out: Path, before: Double, full: Double, series: List<Triple<String, Color, List<Pair<Double, Double>>>>, after: Double) {
    val w = 900; val h = 460; val x0 = 70; val x1 = w - 30; val y0 = h - 60; val y1 = 100
    val rampMm = series.maxOf { s -> s.third.sumOf { it.first } }; val pad = 3.0      // the walls either side, mm drawn
    val step = listOf(1.0, 2.0, 5.0, 10.0).first { it * 6 >= maxOf(before, after) }
    val top = Math.ceil(maxOf(before, after) * 1.05 / step) * step
    fun sx(mm: Double) = x0 + (mm + pad) / (rampMm + 2 * pad) * (x1 - x0)
    fun sy(v: Double) = y0 - v / top * (y0 - y1)
    val ink = Color(0x22, 0x22, 0x22); val muted = Color(0x6B, 0x6B, 0x6B)
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    fun text(s: String, x: Double, y: Double, size: Int = 12, bold: Boolean = false, color: Color = ink, end: Boolean = false, middle: Boolean = false) {
        g.font = Font(Font.SANS_SERIF, if (bold) Font.BOLD else Font.PLAIN, size); g.color = color
        val tw = g.fontMetrics.stringWidth(s)
        g.drawString(s, (x - (if (end) tw.toDouble() else if (middle) tw / 2.0 else 0.0)).toFloat(), y.toFloat())
    }
    g.color = Color.WHITE; g.fillRect(0, 0, w, h)
    text("Scarf seam: the plastic a second along its ramp", 16.0, 24.0, 16, bold = true)
    text("a round post's outer wall, one layer (not slowed for its minimum time), from the g-code: each move's plastic per mm times its speed (mm³/s)", 16.0, 44.0, color = muted)
    var lx = 16.0
    for ((name, c, _) in series) {
        g.color = c; g.stroke = BasicStroke(2f); g.draw(Line2D.Double(lx, 66.0, lx + 22, 66.0))
        val label = "plan.technique.scarf_seam.ramp = \"$name\""
        text(label, lx + 28, 70.0); lx += 28 + g.fontMetrics.stringWidth(label) + 26
    }
    var v = 0.0
    while (v <= top + 1e-9) {
        g.color = Color(0xE4, 0xE4, 0xE4); g.stroke = BasicStroke(1f); g.draw(Line2D.Double(x0.toDouble(), sy(v), x1.toDouble(), sy(v)))
        text("%.0f".format(Locale.ROOT, v), x0 - 8.0, sy(v) + 4, color = muted, end = true); v += step
    }
    var mm = 0
    while (mm <= rampMm + 0.5) { text("$mm", sx(mm.toDouble()), y0 + 18.0, color = muted, middle = true); mm += 2 }
    text("mm along the loop from the seam", (x0 + x1) / 2.0, y0 + 40.0, color = muted, middle = true)
    // the full-height line's flow at the scarf's speed
    g.color = muted; g.stroke = BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, floatArrayOf(5f, 4f), 0f)
    g.draw(Line2D.Double(sx(-pad), sy(full), sx(rampMm + pad), sy(full)))
    // what both share: the inner wall before, the loop after
    g.color = ink; g.stroke = BasicStroke(2f)
    g.draw(Line2D.Double(sx(-pad), sy(before), sx(-0.05), sy(before))); g.draw(Line2D.Double(sx(rampMm + 0.05), sy(after), sx(rampMm + pad), sy(after)))
    text("the inner wall before", sx(-pad) + 2, sy(before) - 8); text("the rest of the loop", sx(rampMm + pad), sy(after) - 8, end = true)
    for ((_, c, steps) in series) {
        val path = Path2D.Double(); var at = 0.0
        for ((i, s) in steps.withIndex()) { if (i == 0) path.moveTo(sx(at), sy(s.second)) else path.lineTo(sx(at), sy(s.second)); at += s.first; path.lineTo(sx(at), sy(s.second)) }
        g.color = c; g.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND); g.draw(path)
    }
    text("the full-height line at the scarf's speed", sx(rampMm / 2), sy(full) - 8, color = muted, middle = true)
    g.dispose()
    out.parent?.let { Files.createDirectories(it) }
    ImageIO.write(img, "png", out.toFile())
}
