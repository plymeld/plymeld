package plymeld.commands

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import plymeld.config.ConfigStack
import plymeld.core.SpiralSkin
import plymeld.core.check.CurvedCheck
import plymeld.core.check.SkinCheck
import java.nio.file.Files
import java.nio.file.Path

/**
 * Spiral skin (plan.faces.sloped_top.technique = "spiral_skin", a prototype): the stand with a spherical cup ([CreaseModels.cupStand],
 * plymeld-check's Models.cupStand built here) at half size, its cup 30.0 mm round at the rim, 9 mm deep, on the test hardware
 * (TechniqueSamples: 0.2 mm flat layers, a 0.4 mm bore, layers 0.08 to 0.3 mm, a 45 deg cone 4 mm high, a 60 x 50 mm head),
 * the skin 0.1 mm thick (its bead then 0.1 to 0.3 mm, within the tool's layers). Each check against the analytic sphere or a
 * replay of the g-code, each with a control it must catch.
 */
class SpiralSkinTest : StringSpec({
    val session = SliceSession()
    val scale = 0.5
    val height = 20.0
    val rSphere = 218.3 / 2 * scale
    val floor = 2.0 * scale
    val rimR = CreaseModels.cupRimRadius(height, scale)
    val skinToml = "[plan.faces.sloped_top]\ntechnique = \"spiral_skin\"\n[plan.technique.spiral_skin]\nthickness = \"0.1 mm\"\n"

    fun slice(name: String, tris: List<DoubleArray>, toml: String): SliceSession.Written {
        val d = Files.createTempDirectory("plymeld-skin")
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("more.toml"), toml)
        Files.writeString(d.resolve("$name.stl"), TechniqueSamples.stl(tris))
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "more.toml"), emptyList(), d), listOf(d.resolve("$name.stl")), null) { }
        return session.write(pr, d.resolve("$name.gcode"), { })
    }
    fun problems(w: SliceSession.Written, text: String = w.text) =
        session.check(SliceSession.Written(w.pr, w.plan, w.setup, w.output, text, w.partTools, w.prediction, w.reused), { }).problems

    val cupTris by lazy { CreaseModels.cupStand(height, scale) }
    val skin by lazy { slice("cup", cupTris, skinToml) }
    val flat by lazy { slice("cup", cupTris, "[plan.faces.sloped_top]\ntechnique = \"as_laid\"\n") }

    /** The sphere's center in the g-code's frame: the stand's axis, the floor plus the sphere's radius up. */
    fun center(w: SliceSession.Written): DoubleArray {
        val ps = w.plan.parts
        val zBase = ps.minOf { it.bounds()[2] }
        return doubleArrayOf((ps.minOf { it.bounds()[0] } + ps.maxOf { it.bounds()[3] }) / 2, (ps.minOf { it.bounds()[1] } + ps.maxOf { it.bounds()[4] }) / 2,
            ps.minOf { it.bounds()[2] } - zBase + floor + rSphere)
    }
    /** The model's top over the cup by the analytic sphere (g-code frame). */
    fun sphereZ(c: DoubleArray, x: Double, y: Double) = c[2] - Math.sqrt(rSphere * rSphere - (x - c[0]) * (x - c[0]) - (y - c[1]) * (y - c[1]))

    // the slicing resolution (method.slicing.tolerance: the bore / 32) and the file's rounding, and the mesh's own departure from
    // the sphere: its facets' sag (a chord of 2 pi rimR / 256 round, of the ring spacing down the cup, each over its radius)
    val res = 0.4 / 32
    val sag = run { val round = 2 * Math.PI * rimR / 256; round * round / (8 * rimR) + 0.3 * 0.3 / (8 * rSphere) }
    val onTol = res + CurvedCheck.ON_SURFACE_MM + sag

    "on the surface: every skin point and the middle of every skin line within the slicing resolution of the sphere; control: the points shifted 0.1 mm off it fail" {
        val s = SkinRead.read(skin.text)
        s.stretches.shouldNotBeEmpty()
        val c = center(skin)
        fun worst(dz: Double): Double = s.stretches.maxOf { st -> (0 until st.size).maxOf { i ->
            val e = Math.abs(st.z(i) + dz - sphereZ(c, st.x(i), st.y(i)))
            if (i == 0) e else maxOf(e, Math.abs((st.z(i) + st.z(i - 1)) / 2 + dz - sphereZ(c, (st.x(i) + st.x(i - 1)) / 2, (st.y(i) + st.y(i - 1)) / 2))) } }
        withClue("the skin's worst departure from the sphere, against $onTol mm") { worst(0.0) shouldBeLessThan onTol }
        worst(0.1) shouldBeGreaterThan onTol
    }

    "spacing: along each of 36 directions from the cup's lowest point, its turns one line width apart along the slope, within 0.025 mm; control: the skin spread 20 % wider fails" {
        val s = SkinRead.read(skin.text)
        val c = center(skin)
        val w = plymeld.model.SliceSettings.of(skin.setup, plymeld.model.Context(0)).topWidthUm / 1000.0
        val tol = 0.025
        fun spacings(spread: Double): List<Double> = (0 until 36).flatMap { k ->
            val th = 2 * Math.PI * k / 36
            val arcs = s.crossings(c[0], c[1], th, spread).map { r -> rSphere * Math.asin(r / rSphere) }.sorted()
            arcs.zipWithNext { a, b -> b - a }
        }
        val got = spacings(1.0)
        withClue("${got.size} spacings") { got.size shouldBeGreaterThan 36 * 10 }
        withClue("the spacings ${got.minOrNull()} to ${got.maxOrNull()} against $w") { got.all { Math.abs(it - w) <= tol } shouldBe true }
        spacings(1.2).all { Math.abs(it - w) <= tol } shouldBe false
    }

    "one bead: on a surface of revolution one stretch per stage, the stages in order, each starting where the one before stopped; control: a stage's start moved 0.5 mm fails" {
        val s = SkinRead.read(skin.text)
        val tol = 2 * plymeld.geom.Units.STEP_MM
        fun joined(st: List<SkinRead.Stretch>) = st.zipWithNext().all { (a, b) ->
            b.stage == a.stage + 1 && Math.abs(b.x(0) - a.x(a.size - 1)) <= tol && Math.abs(b.y(0) - a.y(a.size - 1)) <= tol && Math.abs(b.z(0) - a.z(a.size - 1)) <= tol }
        s.stretches.map { it.stage } shouldBe s.stretches.indices.toList()
        withClue("${s.stretches.size} stretches") { s.stretches.size shouldBeGreaterThan 1 }
        joined(s.stretches) shouldBe true
        val moved = s.stretches.mapIndexed { i, st -> if (i == 1) st.shifted(0.5, 0.0) else st }
        joined(moved) shouldBe false
    }

    "clearance, replayed: at every skin move, nothing extruded before it under the head is the nozzle's height or more above the tip; control: the stages laid one stage late fail; a stage over the nozzle's height is refused at the plan" {
        val reach = plymeld.core.decide.Arrange.Reach(20.0, 40.0, 15.0, 35.0)
        val ok = SkinRead.headOver(skin.text, reach, late = false)
        withClue("the most plastic over the tip under the head at a skin move: $ok mm") { ok shouldBeLessThan 4.0 }
        val late = SkinRead.headOver(skin.text, reach, late = true)
        withClue("laid a stage late: $late mm") { late shouldBeGreaterThan 4.0 }
        val e = shouldThrowAny { slice("cup", cupTris, skinToml + "stage.margin = \"-0.5 mm\"\n") }
        e.message!! shouldContain "nozzle's height"
    }

    "the body under the skin: no flat layer's line in the cup above the sphere less the skin's thickness; control: with the hold-back off (the flat layers as laid) there are, and the check reports the plastic laid twice" {
        val c = center(skin)
        fun over(text: String): Int = SkinRead.flatLines(text).count { l ->
            val n = maxOf(1, Math.ceil(Math.hypot(l[3] - l[0], l[4] - l[1]) / 0.25).toInt())
            (0..n).any { q -> val t = q.toDouble() / n; val x = l[0] + (l[3] - l[0]) * t; val y = l[1] + (l[4] - l[1]) * t
                Math.hypot(x - c[0], y - c[1]) < rimR - 0.5 && l[2] > sphereZ(c, x, y) - 0.1 + onTol }
        }
        over(skin.text) shouldBe 0
        withClue("the flat layers as laid") { over(flat.text) shouldBeGreaterThan 0 }
        // the skin's blocks put into the as-laid file at the end of their layers: the check must find the two in one place
        val merged = SkinRead.withSkinOf(flat.text, skin.text)
        problems(skin, merged).any { it.contains("laid in the same place") } shouldBe true
    }

    "the pre-print check passes the skin; controls: a turn taken out is reported as bare top, a skin line raised 0.3 mm is refused" {
        withClue(problems(skin).joinToString("\n")) { problems(skin).shouldBeEmpty() }
        val bare = problems(skin, SkinRead.turnOut(skin.text, center(skin)))
        withClue(bare.joinToString("\n")) { bare.any { it.contains("bare") } shouldBe true }
        val raised = problems(skin, SkinRead.raised(skin.text, 0.3))
        withClue(raised.joinToString("\n")) { raised.any { it.contains("off the model's top") } shouldBe true }
    }

    "refused, saying why: a dome (a convex top) and a flat top locked to spiral skin; control: the cup is not" {
        val dome = shouldThrowAny { slice("dome", CreaseModels.domedBlock(20.0, 6.0, 15.0, 30.0), skinToml) }
        dome.message!! shouldContain "no lowest point"
        val block = CreaseModels.revolve(listOf(0.0 to 0.0, 15.0 to 0.0, 15.0 to 8.0, 0.0 to 8.0))
        val flatTop = shouldThrowAny { slice("block", block, skinToml) }
        flatTop.message!! shouldContain "no lowest point"
        skin.text shouldContain "; " + SpiralSkin.MARK
    }

    "the top shell under the skin counted from the model's top: in the cup every point of a layer within the shell's depth under the model's top covered by solid lines, no sparse infill, no gap wider than a solid line; controls: the solid lines laid as sparse, and taken out, fail" {
        val c = center(skin)
        val st = plymeld.model.SliceSettings.of(skin.setup, plymeld.model.Context(0))
        val depth = st.topLayers * st.layerHeightUm / 1000.0
        val solidW = st.solidWidthUm / 1000.0
        // the points of each layer in the cup (inside its rim by a solid line) whose model top is the skin's thickness to the
        // shell's depth above the layer's top: each within a solid line of a line that is not sparse, none within half a line of a sparse one
        fun faults(text: String): Pair<Int, Int> {
            var sparse = 0; var gaps = 0
            for (l in SkinRead.layers(text)) {
                var y = c[1] - rimR
                while (y <= c[1] + rimR) {
                    var x = c[0] - rimR
                    while (x <= c[0] + rimR) {
                        if (Math.hypot(x - c[0], y - c[1]) < rimR - solidW) {
                            val above = sphereZ(c, x, y) - l.z
                            if (above >= 0.1 + onTol && above <= depth - onTol) {
                                if (l.nearest(x, y, sparse = true) <= solidW / 2) sparse++
                                else if (l.nearest(x, y, sparse = false) > solidW) gaps++
                            }
                        }
                        x += 0.2
                    }
                    y += 0.2
                }
            }
            return sparse to gaps
        }
        val ok = faults(skin.text)
        withClue("points with sparse infill, points in a gap: $ok") { ok shouldBe (0 to 0) }
        // how many solid layers lie under the skin at the cup's bottom and at its steepest (two solid lines in from the rim)
        val ls = SkinRead.layers(skin.text)
        fun solidUnder(x: Double, y: Double) = ls.count { l -> val a = sphereZ(c, x, y) - l.z
            a >= 0.1 - 1e-6 && a <= depth + 0.3 && l.nearest(x, y, sparse = false) <= solidW / 2 && l.nearest(x, y, sparse = true) > solidW / 2 }
        println("spiral skin, half-size cup: solid layers under the skin: ${solidUnder(c[0], c[1])} at the bottom, ${solidUnder(c[0] + rimR - 2 * solidW, c[1])} at the steepest (top shell ${st.topLayers} layers, $depth mm)")
        // controls
        faults(skin.text.replace(";TYPE:Internal solid infill", ";TYPE:Sparse infill")).first shouldBeGreaterThan 0
        // the solid lines of the cup's layers taken out (printed as travel): gaps
        val bare = skin.text.lines().let { ls -> var solid = false
            ls.map { l -> if (l.startsWith(";TYPE:")) solid = l == ";TYPE:Internal solid infill"
                if (solid && l.startsWith("G1 ") && l.contains(" E")) l.split(" ").filter { !it.startsWith("E") }.joinToString(" ") else l } }.joinToString("\n")
        faults(bare).second shouldBeGreaterThan 0
    }

    "determinism: two slices byte-identical; control: the skin differs from the flat layers' file" {
        val again = slice("cup", cupTris, skinToml)
        again.text shouldBe skin.text
        skin.text shouldNotBe flat.text
    }

    "arcs: a fine-mesh cup in 0.095 mm layers, its walls written as arcs, passes the check; control: the arcs read as their chords (one straight line each) put a flat line inside the held-back hole at the cup's bottom" {
        // the half-size stand with edges about 0.84 mm long, flat layers 0.095 mm, the machine's arc moves on: the walls round
        // the hole the flat layers are held back by at the cup's bottom are written as G2 / G3
        val arcs = slice("fine", CreaseModels.cupStand(height, scale, edgeMm = 0.84),
            skinToml + "[plan.technique.flat]\nlayer.height = \"0.095 mm\"\n[hardware.machine.m]\nfirmware.arcs = \"true\"\n")
        val arcLines = arcs.text.lines().count { it.startsWith("G2 ") || it.startsWith("G3 ") }
        withClue("the file writes arcs") { arcLines shouldBeGreaterThan 0 }
        val ps = problems(arcs)
        withClue(ps.joinToString("\n")) { ps.shouldBeEmpty() }
        // control: each arc replaced by a straight line to its end (a reader that takes an arc for its chord): the chord of a
        // wall round the hole cuts inside it, where the model's top is under the layer plus the skin's thickness
        val chords = arcs.text.lines().joinToString("\n") { l ->
            if (l.startsWith("G2 ") || l.startsWith("G3 ")) "G1 " + l.substringAfter(' ').split(" ").filter { !it.startsWith("I") && !it.startsWith("J") }.joinToString(" ") else l }
        problems(arcs, chords).any { it.contains("it and the skin are laid in the same place") } shouldBe true
    }
})

/** A spiral skin read back from g-code: its stretches (by their marks), and the replays the tests make of it. */
object SkinRead {
    class Stretch(val stage: Int, val pts: DoubleArray, val firstLine: Int) {
        val size get() = pts.size / 3
        fun x(i: Int) = pts[3 * i]; fun y(i: Int) = pts[3 * i + 1]; fun z(i: Int) = pts[3 * i + 2]
        fun shifted(dx: Double, dy: Double) = Stretch(stage, DoubleArray(pts.size) { k -> pts[k] + when (k % 3) { 0 -> dx; 1 -> dy; else -> 0.0 } }, firstLine)
    }
    class Read(val stretches: List<Stretch>) {
        /** Where the skin crosses the ray from (cx, cy) at [th] (its radius, mm), the skin spread by [spread] about (cx, cy). */
        fun crossings(cx: Double, cy: Double, th: Double, spread: Double): List<Double> {
            val dx = Math.cos(th); val dy = Math.sin(th)
            val out = ArrayList<Double>()
            for (s in stretches) for (i in 1 until s.size) {
                val ax = cx + (s.x(i - 1) - cx) * spread; val ay = cy + (s.y(i - 1) - cy) * spread
                val bx = cx + (s.x(i) - cx) * spread; val by = cy + (s.y(i) - cy) * spread
                // side of the ray's line each end is on, and the crossing ahead of the center
                val sa = (ax - cx) * dy - (ay - cy) * dx; val sb = (bx - cx) * dy - (by - cy) * dx
                if ((sa > 0) == (sb > 0) || sa == sb) continue
                val t = sa / (sa - sb)
                val px = ax + (bx - ax) * t - cx; val py = ay + (by - ay) * t - cy
                val r = px * dx + py * dy
                if (r > 0) out += r
            }
            return out
        }
    }

    private fun move(l: String): DoubleArray? {
        val c = l.substringBefore(';').trim()
        if (!(c.startsWith("G1 ") || c.startsWith("G0 "))) return null
        val w = c.split(Regex("\\s+"))
        fun num(ch: Char) = w.drop(1).firstOrNull { it.isNotEmpty() && it[0] == ch }?.substring(1)?.toDoubleOrNull() ?: Double.NaN
        return doubleArrayOf(num('X'), num('Y'), num('Z'), num('E'))
    }

    fun read(text: String): Read {
        val lines = text.lines()
        val marked = SkinCheck.skinLines(lines)
        val out = ArrayList<Stretch>()
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN
        var cur: ArrayList<Double>? = null; var stage = -1; var first = -1
        fun close() { cur?.let { if (it.size >= 6) out += Stretch(stage, it.toDoubleArray(), first) }; cur = null }
        for ((i, raw) in lines.withIndex()) {
            val l = raw.trim()
            if (l.startsWith("; " + SpiralSkin.MARK)) { close(); stage = l.removePrefix("; " + SpiralSkin.MARK).trim().toInt(); first = i; continue }
            if (!marked[i]) { if (cur != null && l.startsWith(";TYPE:")) close() }
            val m = move(l) ?: continue
            val nx = if (m[0].isNaN()) x else m[0]; val ny = if (m[1].isNaN()) y else m[1]; val nz = if (m[2].isNaN()) z else m[2]
            if (marked[i] && !m[3].isNaN() && m[3] > 0 && (nx != x || ny != y)) {
                if (cur == null) cur = arrayListOf(x, y, z)
                cur!!.add(nx); cur!!.add(ny); cur!!.add(nz)
            }
            x = nx; y = ny; z = nz
        }
        close()
        return Read(out)
    }

    /** A flat layer's lines (not the skin's) at its height [z]: sparse infill's and the rest's, by cell for the nearest. */
    class Layer(val z: Double, private val segs: List<DoubleArray>, private val isSparse: BooleanArray) {
        private val grid = HashMap<Long, MutableList<Int>>().also { g ->
            for ((k, s) in segs.withIndex()) for (i in Math.floor(minOf(s[0], s[2])).toInt()..Math.floor(maxOf(s[0], s[2])).toInt())
                for (j in Math.floor(minOf(s[1], s[3])).toInt()..Math.floor(maxOf(s[1], s[3])).toInt()) g.getOrPut(i * 100_003L + j) { ArrayList() } += k }
        /** The distance from (x, y) to the nearest line, of sparse infill or not, within about 2 mm (else +inf). */
        fun nearest(x: Double, y: Double, sparse: Boolean): Double {
            var best = Double.POSITIVE_INFINITY
            val i0 = Math.floor(x).toInt(); val j0 = Math.floor(y).toInt()
            for (i in i0 - 2..i0 + 2) for (j in j0 - 2..j0 + 2) grid[i * 100_003L + j]?.forEach { k -> if (isSparse[k] == sparse) {
                val s = segs[k]; val dx = s[2] - s[0]; val dy = s[3] - s[1]; val l2 = dx * dx + dy * dy
                val t = if (l2 == 0.0) 0.0 else (((x - s[0]) * dx + (y - s[1]) * dy) / l2).coerceIn(0.0, 1.0)
                best = minOf(best, Math.hypot(s[0] + t * dx - x, s[1] + t * dy - y)) } }
            return best
        }
    }

    /** The flat layers of [text]: each layer's printing lines but the skin's, at the height most of them are at. */
    fun layers(text: String): List<Layer> {
        val lines = text.lines()
        val marked = SkinCheck.skinLines(lines)
        val out = ArrayList<Layer>()
        var segs = ArrayList<DoubleArray>(); var sp = ArrayList<Boolean>(); val zs = HashMap<Long, Int>()
        fun close() { if (segs.isNotEmpty()) out += Layer(zs.maxBy { it.value }.key / 1000.0, segs, sp.toBooleanArray()); segs = ArrayList(); sp = ArrayList(); zs.clear() }
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var feature = ""
        for ((i, raw) in lines.withIndex()) {
            val l = raw.trim()
            if (l.startsWith(";LAYER_CHANGE")) close()
            if (l.startsWith(";TYPE:")) feature = l.removePrefix(";TYPE:")
            val m = move(l) ?: continue
            val nx = if (m[0].isNaN()) x else m[0]; val ny = if (m[1].isNaN()) y else m[1]; val nz = if (m[2].isNaN()) z else m[2]
            if (!marked[i] && !m[3].isNaN() && m[3] > 0 && !x.isNaN() && (nx != x || ny != y)) {
                segs += doubleArrayOf(x, y, nx, ny); sp += feature == "Sparse infill"
                zs.merge(Math.round(nz * 1000), 1, Int::plus)
            }
            x = nx; y = ny; z = nz
        }
        close()
        return out
    }

    /** The printing lines that are not the skin's, (x0, y0, z0, x1, y1, z1). */
    fun flatLines(text: String): List<DoubleArray> {
        val lines = text.lines()
        val marked = SkinCheck.skinLines(lines)
        val out = ArrayList<DoubleArray>()
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN
        for ((i, raw) in lines.withIndex()) {
            val m = move(raw.trim()) ?: continue
            val nx = if (m[0].isNaN()) x else m[0]; val ny = if (m[1].isNaN()) y else m[1]; val nz = if (m[2].isNaN()) z else m[2]
            if (!marked[i] && !m[3].isNaN() && m[3] > 0 && !x.isNaN() && (nx != x || ny != y)) out += doubleArrayOf(x, y, z, nx, ny, nz)
            x = nx; y = ny; z = nz
        }
        return out
    }

    /**
     * The g-code replayed: at each skin move, the most the plastic extruded before it within the head's rectangle [reach] about
     * the nozzle (cells of 0.25 mm, every line walked in eighth-mm steps) stands above the tip. [late]: each stage's lines laid
     * where the next stage's are (the last stage after the last layer), a stage late.
     */
    fun headOver(text: String, reach: plymeld.core.decide.Arrange.Reach, late: Boolean): Double {
        val lines = text.lines()
        val marked = SkinCheck.skinLines(lines)
        // the moves in the order printed: (x0, y0, z0, x1, y1, z1, skin stage or -1), by layer
        class Seg(val a: DoubleArray, val stage: Int)
        val layers = ArrayList<ArrayList<Seg>>(); layers.add(ArrayList())
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var stage = -1
        for ((i, raw) in lines.withIndex()) {
            val l = raw.trim()
            if (l.startsWith(";LAYER_CHANGE")) layers.add(ArrayList())
            if (l.startsWith("; " + SpiralSkin.MARK)) stage = l.removePrefix("; " + SpiralSkin.MARK).trim().toInt()
            val m = move(l) ?: continue
            val nx = if (m[0].isNaN()) x else m[0]; val ny = if (m[1].isNaN()) y else m[1]; val nz = if (m[2].isNaN()) z else m[2]
            if (!m[3].isNaN() && m[3] > 0 && !x.isNaN() && (nx != x || ny != y)) layers.last() += Seg(doubleArrayOf(x, y, z, nx, ny, nz), if (marked[i]) stage else -1)
            x = nx; y = ny; z = nz
        }
        val order: List<Seg> = if (!late) layers.flatten() else {
            // each stage moved to the layer where the stage after it is laid
            val layerOf = HashMap<Int, Int>()
            for ((k, ls) in layers.withIndex()) for (s in ls) if (s.stage >= 0) layerOf.putIfAbsent(s.stage, k)
            val last = layers.size - 1
            layers.indices.flatMap { k -> layers[k].filter { it.stage < 0 } +
                layers.flatten().filter { s -> s.stage >= 0 && (layerOf[s.stage + 1] ?: last) == k } }
        }
        val all = order.flatMap { listOf(it.a[0], it.a[3]) }; val allY = order.flatMap { listOf(it.a[1], it.a[4]) }
        val c = 0.25
        val x0 = all.min() - 1; val y0 = allY.min() - 1
        val nx = ((all.max() + 1 - x0) / c).toInt() + 1; val ny = ((allY.max() + 1 - y0) / c).toInt() + 1
        val g = DoubleArray(nx * ny) { Double.NEGATIVE_INFINITY }
        var worst = Double.NEGATIVE_INFINITY
        for (s in order) {
            if (s.stage >= 0) for (end in 0..1) {
                val px = s.a[3 * end]; val py = s.a[3 * end + 1]; val pz = s.a[3 * end + 2]
                val i0 = ((px - reach.minusX - x0) / c).toInt().coerceAtLeast(0); val i1 = ((px + reach.plusX - x0) / c).toInt().coerceAtMost(nx - 1)
                val j0 = ((py - reach.minusY - y0) / c).toInt().coerceAtLeast(0); val j1 = ((py + reach.plusY - y0) / c).toInt().coerceAtMost(ny - 1)
                var top = Double.NEGATIVE_INFINITY
                for (i in i0..i1) for (j in j0..j1) top = maxOf(top, g[i * ny + j])
                worst = maxOf(worst, top - pz)
            }
            val n = maxOf(1, Math.ceil(Math.hypot(s.a[3] - s.a[0], s.a[4] - s.a[1]) / 0.125).toInt())
            for (q in 0..n) { val t = q.toDouble() / n
                val i = ((s.a[0] + (s.a[3] - s.a[0]) * t - x0) / c).toInt(); val j = ((s.a[1] + (s.a[4] - s.a[1]) * t - y0) / c).toInt()
                g[i * ny + j] = maxOf(g[i * ny + j], s.a[2] + (s.a[5] - s.a[2]) * t) }
        }
        return worst
    }

    /** [flat] (a file of flat layers as laid) with [skin]'s skin blocks put in at the end of the same layers. */
    fun withSkinOf(flat: String, skin: String): String {
        val sl = skin.lines(); val marked = SkinCheck.skinLines(sl)
        val blocks = HashMap<Int, MutableList<String>>()
        var layer = -1
        for ((i, l) in sl.withIndex()) {
            if (l.trim().startsWith(";LAYER_CHANGE")) layer++
            if (marked[i]) blocks.getOrPut(layer) { ArrayList() } += l
        }
        val out = ArrayList<String>(); layer = -1
        for (l in flat.lines()) {
            if (l.trim().startsWith(";LAYER_CHANGE")) { blocks[layer]?.let { out.addAll(it) }; layer++ }
            out += l
        }
        return out.joinToString("\n")
    }

    /** [text] with one turn of its skin (about (c[0], c[1]), the fourth turn from its lowest point) printed as travel: its E taken off. */
    fun turnOut(text: String, c: DoubleArray): String {
        val lines = text.lines().toMutableList()
        val marked = SkinCheck.skinLines(lines)
        var x = Double.NaN; var y = Double.NaN
        var turns = 0.0; var prevA = Double.NaN
        for (i in lines.indices) {
            val m = move(lines[i].trim()) ?: continue
            val nx = if (m[0].isNaN()) x else m[0]; val ny = if (m[1].isNaN()) y else m[1]
            if (marked[i] && !m[3].isNaN() && m[3] > 0) {
                val a = Math.atan2(ny - c[1], nx - c[0])
                if (!prevA.isNaN()) { var d = a - prevA; if (d > Math.PI) d -= 2 * Math.PI; if (d < -Math.PI) d += 2 * Math.PI; turns += d / (2 * Math.PI) }
                prevA = a
                if (turns >= 3.0 && turns < 4.0) lines[i] = lines[i].substringBefore(';').trim().split(Regex("\\s+")).filter { !it.startsWith("E") }.joinToString(" ")
            }
            x = nx; y = ny
        }
        return lines.joinToString("\n")
    }

    /** [text] with its first skin line in the middle of the skin raised by [dz]. */
    fun raised(text: String, dz: Double): String {
        val lines = text.lines().toMutableList()
        val marked = SkinCheck.skinLines(lines)
        val skinMoves = lines.indices.filter { marked[it] && (move(lines[it].trim())?.let { m -> !m[3].isNaN() && m[3] > 0 && !m[2].isNaN() } == true) }
        val i = skinMoves[skinMoves.size / 2]
        val w = lines[i].substringBefore(';').trim().split(Regex("\\s+")).map { if (it.startsWith("Z")) "Z" + String.format(java.util.Locale.ROOT, "%.3f", it.substring(1).toDouble() + dz) else it }
        lines[i] = w.joinToString(" ")
        return lines.joinToString("\n")
    }
}
