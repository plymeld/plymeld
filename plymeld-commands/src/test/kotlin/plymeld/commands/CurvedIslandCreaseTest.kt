package plymeld.commands

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.config.ConfigStack
import plymeld.core.decide.CurvedIsland
import plymeld.core.decide.CurvedRegions
import java.nio.file.Files

/**
 * Curved islands bounded at a crease of the top (plan.technique.curved.island.crease): an island grows over the top only across
 * smooth edges, the top beyond a crease prints in flat layers, and each side lays walls along the line between them.
 *
 * Two models ([CreaseModels]): the catalog's stand with a spherical cup, at half size (its cup meets a flat rim at a crease of
 * 33 deg, the rim a 45 deg side at another), its island locked on the cup off its middle; and a convex cap on a round block
 * (meeting the block's flat top at 30 deg). For each: the island stops at the crease (none of its cells past it; with the
 * crease angle above the edge's turn, the control, it takes the top beyond); the slice passes the pre-print check; the walls
 * run along both sides of the line between the island's layers and the flat ones, layer after layer. The cup is deeper than
 * the nozzle's height, so its island also stops inside it, where the cup lies deeper than that under its top
 * (CurvedIslandTrimTest): its region is a ring, and the line at the crease is the ring's outer edge. On the cup stand, where
 * the line runs inside the model, one wall a side (plan.technique.curved.island.boundary.walls), the stand's sloping side
 * keeping its three (control: the setting at 3 lays three a side). Controls on the cup's file, which the check must refuse:
 * a flat layer's walls along that line taken out (made travels), and an island layer's; on the dome's, where the island's
 * region's outline is the model's side, its outer wall there labeled an inner wall (inner walls count only where the line is
 * inside the model).
 */
class CurvedIslandCreaseTest : StringSpec({
    val session = SliceSession()
    // the test hardware's tool (TechniqueSamples.HARDWARE): a 0.4 mm bore, its layers 0.08 to 0.3 mm; a 45 deg, 4 mm cone
    fun params(creaseDeg: Double?) = CurvedRegions.Params(45.0, 4.0, 0.2, 0.08, creaseDeg = creaseDeg)
    fun soup(tris: List<DoubleArray>) = plymeld.mesh.TriangleSoup(FloatArray(tris.size * 9) { tris[it / 9][it % 9].toFloat() }, tris.size)

    class Sliced(val w: SliceSession.Written, val island: CurvedIsland)
    fun slice(name: String, tris: List<DoubleArray>, x: Double, y: Double, start: Double? = null, plan: String = ""): Sliced {
        val d = Files.createTempDirectory("plymeld-crease")
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("more.toml"), plan)
        Files.writeString(d.resolve("$name.stl"), TechniqueSamples.stl(tris))
        Files.writeString(d.resolve("isl.toml"), "[plan.object.\"$name.stl\"]\nisland.$name.x = \"$x mm\"\nisland.$name.y = \"$y mm\"\n" + (start?.let { "island.$name.start = \"$it mm\"\n" } ?: ""))
        val pr = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "more.toml", "isl.toml"), emptyList(), d), listOf(d.resolve("$name.stl")), null) { }
        val w = session.write(pr, d.resolve("$name.gcode"), { })
        val parts = w.plan.parts
        val isl = w.plan.layout.techniques.single().islands.single().placed(parts.minOf { it.bounds()[0] }, parts.minOf { it.bounds()[1] })
        return Sliced(w, isl)
    }
    fun problems(s: Sliced, text: String = s.w.text) =
        session.check(SliceSession.Written(s.w.pr, s.w.plan, s.w.setup, s.w.output, text, s.w.partTools, s.w.prediction, s.w.reused), { }).problems

    // the stand at half size, 20 mm tall: its cup's rim 30.0 mm round, the flat rim 1.5 mm wide, the side down to 41.5 mm round
    val scale = 0.5
    val rimR = CreaseModels.cupRimRadius(20.0, scale)
    val standR = rimR + 1.5 + 10.0
    val cupTris by lazy { CreaseModels.cupStand(20.0, scale) }
    // the island locked on the cup's slope, 20 mm off its middle
    val cup by lazy { slice("cup", cupTris, standR + 20.0, standR) }
    // a cap of a sphere 8 mm round at its base, meeting the flat top of a block 12 mm round and 6 mm tall at 30 deg
    val domeTris by lazy { CreaseModels.domedBlock(12.0, 6.0, 8.0, 30.0) }
    val dome by lazy { slice("dome", domeTris, 12.0 + 4.0, 12.0, 4.0) }

    /** The farthest of [isl]'s cells' centers from the model's axis at ([cx], [cy]) (mm, in its frame). */
    fun farthest(isl: CurvedIsland, cx: Double, cy: Double) = isl.cells.maxOf { c ->
        Math.hypot(isl.x0 + (c / isl.ny + 0.5) * isl.cellMm - cx, isl.y0 + (c % isl.ny + 0.5) * isl.cellMm - cy) }

    /** The outer ring of [s]'s island's region: the line at the crease round the cup (the region's inner ring is where the island stops inside the cup). */
    fun creaseRing(s: Sliced) = s.island.region().maxBy { r -> (0 until r.size).maxOf { r.x(it) } }

    "the cup stand's island stops at the crease round its cup; with the crease angle above the rim's turn (the control) it takes the stand's side too" {
        val parts = listOf(soup(cupTris))
        val lock = listOf(CurvedIsland.Lock("cup", standR + 20.0, standR))
        // in the survey's frame: the object's corner at 0, its axis standR from it
        val bounded = CurvedIsland.resolve(parts, lock, params(25.0), 0.2, 0.3).single()
        bounded.bounded shouldBe true
        farthest(bounded, standR, standR) shouldBeLessThan rimR + bounded.cellMm
        // (bounded still: deeper in the cup, and down the stand's side, the top lies more than the nozzle's height under it)
        val past = CurvedIsland.resolve(parts, lock, params(60.0), 0.2, 0.3).single()
        farthest(past, standR, standR) shouldBeGreaterThan rimR + 1.5 + 1.0
    }

    "the plan says an island is bounded at a crease: the locked island, and the decision's candidates; control: an island no crease bounds is not said to be" {
        withClue(cup.w.plan.decisions.joinToString("\n") { it.why }) { cup.w.plan.decisions.any { CurvedIsland.BOUNDED_WORDS in it.why } shouldBe true }
        // the same stand with no island locked: the decision weighs its cup's island, a crease bounding it
        val d = Files.createTempDirectory("plymeld-crease-decided")
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("cup.stl"), TechniqueSamples.stl(cupTris))
        val decided = Product(ConfigStack.load(listOf("hw.toml", "plan.toml"), emptyList(), d), listOf(d.resolve("cup.stl")), null) { }.decide()
        val islands = decided.decisions.filter { it.step.startsWith("curved islands") }
        withClue(islands.joinToString("\n") { it.why + "\n" + it.facts.joinToString("\n") }) {
            islands.any { i -> i.facts.any { "candidates" in it && CurvedIsland.BOUNDED_WORDS in it } } shouldBe true
        }
        // the control: the dome on its block, locked as below, with the crease angle above the dome's 30 deg turn: its island
        // takes the block's flat top too, out to the block's side, all of it within the nozzle's height under the dome's
        // peak, so nothing bounds it (the cup's island is bounded at any crease angle, deeper in the cup)
        val e = Files.createTempDirectory("plymeld-crease-unbounded")
        Files.writeString(e.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(e.resolve("plan.toml"), TechniqueSamples.PLAN + "\n[plan.technique.curved.island]\ncrease = \"40 deg\"\n")
        Files.writeString(e.resolve("dome.stl"), TechniqueSamples.stl(domeTris))
        Files.writeString(e.resolve("isl.toml"), "[plan.object.\"dome.stl\"]\nisland.dome.x = \"${12.0 + 4.0} mm\"\nisland.dome.y = \"12.0 mm\"\nisland.dome.start = \"4.0 mm\"\n")
        val unbounded = Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "isl.toml"), emptyList(), e), listOf(e.resolve("dome.stl")), null) { }.decide()
        val locked = unbounded.decisions.filter { "curved islands locked" in it.why }
        locked.size shouldBe 1
        locked.none { CurvedIsland.BOUNDED_WORDS in it.why } shouldBe true
    }

    "the cup stand slices with its island bounded at the crease and passes the pre-print check" {
        cup.island.bounded shouldBe true
        val marked = cup.w.text.lines().count { it.startsWith(plymeld.program.LayerStart.ISLAND_MARK) }
        marked shouldBeGreaterThan 10
        val p = problems(cup)
        withClue(p.joinToString("\n")) { p.shouldBeEmpty() }
    }

    "with the flat tops ironed, the cup stand passes the pre-print check: the cup's floor ironed in the flat layers, the island's own layers ironing theirs" {
        // the island started 0.15 mm over the cup's bottom (1 mm up), in the upper half of the flat layer from 1.0 to 1.2 mm:
        // that layer irons the cup's floor, which lies inside the island's ring, in flat layers (deeper than the nozzle's
        // height under the island's top), while the island's own layers start beside it; the check reads the ironing on both
        // sides (ironing laid over the island's ground at a flat layer's height would be off the flat layers' part of the
        // model)
        val start = 1.15
        val ironed = slice("cup", cupTris, standR + 20.0, standR, start = start, plan = "[plan]\nfaces.flat_top.technique = \"ironing\"\n")
        val p = problems(ironed)
        withClue(p.joinToString("\n")) { p.shouldBeEmpty() }
        var island = false; var ironing = false; var z = 0.0; var islandIroned = 0; var floorIroned = 0
        for (l in ironed.w.text.lineSequence()) {
            if (l.startsWith(";LAYER_CHANGE")) island = false
            if (l.startsWith(";Z:")) z = l.substring(3).toDouble()
            if (l.startsWith(plymeld.program.LayerStart.ISLAND_MARK)) island = true
            if (l.startsWith(";TYPE:")) ironing = l == ";TYPE:Ironing"
            if (ironing && l.startsWith("G1") && " E" in l) { if (island) islandIroned++ else if (z > start && z < start + 0.1) floorIroned++ }
        }
        // the case is there: the flat layer over the start irons its ring of the floor, and the island's layers their tops
        floorIroned shouldBeGreaterThan 0
        islandIroned shouldBeGreaterThan 0
    }

    "the walls run along both sides of the line between the island's layers and the flat ones, layer after layer" {
        val walls = WallsByLayer(cup.w.text)
        val axis = cup.w.plan.parts[0].bounds().let { b -> doubleArrayOf((b[0] + b[3]) / 2, (b[1] + b[4]) / 2) }
        // the line at the crease every half millimeter
        val ring = creaseRing(cup)
        val pts = (0 until ring.size).flatMap { i -> val q = (i + 1) % ring.size
            val ax = ring.x(i) / 1000.0; val ay = ring.y(i) / 1000.0; val bx = ring.x(q) / 1000.0; val by = ring.y(q) / 1000.0
            val n = maxOf(1, Math.ceil(Math.hypot(bx - ax, by - ay) / 0.5).toInt()); (0 until n).map { k -> doubleArrayOf(ax + (bx - ax) * k / n, ay + (by - ay) * k / n) } }
        pts.size shouldBeGreaterThan 300
        // layers from half a millimeter over the island's start to 9 mm: the line lies in the stand's solid there (its cup
        // narrower, its side wider)
        val lo = cup.island.startMm + 0.5
        var flatLayers = 0; var islandLayers = 0
        for (l in walls.layers) {
            val flat = !l.island
            if (flat && (l.z < lo || l.z > 9.0)) continue
            if (!flat && (l.zMid < lo || l.zMid > 9.0)) continue
            if (flat) flatLayers++ else islandLayers++
            for (pt in pts) {
                // a wall line on this layer's own side of the line: the flat layers' outside it, the island's inside it
                val r0 = Math.hypot(pt[0] - axis[0], pt[1] - axis[1])
                val near = l.walls.any { s -> val mx = (s[0] + s[2]) / 2; val my = (s[1] + s[3]) / 2
                    val side = Math.hypot(mx - axis[0], my - axis[1]) - r0
                    (if (flat) side > 0 else side < 0) && segDist(pt[0], pt[1], s) <= WALL_NEAR_MM }
                withClue("${if (flat) "flat layer at z ${l.z}" else "island layer ${l.index}"}: no wall on its side within $WALL_NEAR_MM mm of (${pt[0]}, ${pt[1]})") { near shouldBe true }
            }
        }
        flatLayers shouldBeGreaterThan 15
        islandLayers shouldBeGreaterThan 10
    }

    /**
     * On [s] (the cup stand), from half a millimeter over the island's start to 8 mm: [n] walls a side along the line at the
     * crease between the island's layers and the flat ones, at every 10 deg round it, on every layer; the stand's sloping side
     * keeps its three.
     */
    fun wallsAlongLine(s: Sliced, n: Int) {
        val walls = WallsByLayer(s.w.text)
        val axis = s.w.plan.parts[0].bounds().let { b -> doubleArrayOf((b[0] + b[3]) / 2, (b[1] + b[4]) / 2) }
        // the line's radius by direction: the region's outline's points, by angle
        val ring = creaseRing(s)
        fun angleOf(x: Double, y: Double) = Math.toDegrees(Math.atan2(y - axis[1], x - axis[0]))
        val line = (0 until ring.size).map { i -> val x = ring.x(i) / 1000.0; val y = ring.y(i) / 1000.0; angleOf(x, y) to Math.hypot(x - axis[0], y - axis[1]) }
        fun lineAt(a: Double) = line.minBy { Math.abs(Math.IEEEremainder(it.first - a, 360.0)) }.second
        /** How many wall lines lie one beside the next across [lo]..[hi] (mm from the axis) in direction [a] (deg): where the wall lines cross the ray from the axis, in groups 0.2 mm apart. */
        fun across(l: WallsByLayer.L, a: Double, lo: Double, hi: Double): Int {
            val dx = Math.cos(Math.toRadians(a)); val dy = Math.sin(Math.toRadians(a))
            val rs = l.walls.mapNotNull { s ->
                // the ray axis + r (dx, dy) against the segment s[0..1] + t (s[2..3] - s[0..1])
                val ex = s[2] - s[0]; val ey = s[3] - s[1]; val den = dx * ey - dy * ex
                if (Math.abs(den) < 1e-12) return@mapNotNull null
                val qx = s[0] - axis[0]; val qy = s[1] - axis[1]
                val r = (qx * ey - qy * ex) / den; val t = (qx * dy - qy * dx) / den
                if (t < 0 || t > 1 || r <= lo || r >= hi) null else r
            }.sorted()
            return if (rs.isEmpty()) 0 else 1 + (1 until rs.size).count { rs[it] - rs[it - 1] > 0.2 }
        }
        // layers from half a millimeter over the island's start to 8 mm: the line lies in the stand's solid there, the flat
        // layers' ring between it and the side over 3.5 mm wide (the windows below apart)
        val lo = s.island.startMm + 0.5
        var flatLayers = 0; var islandLayers = 0
        for (l in walls.layers) {
            val flat = !l.island
            val z = if (flat) l.z else l.zMid
            if (z < lo || z > 8.0) continue
            if (flat) flatLayers++ else islandLayers++
            for (a in (0 until 36).map { it * 10.0 - 175.0 }) {
                val r0 = lineAt(a)
                withClue("${if (flat) "flat layer at z ${l.z}" else "island layer ${l.index}"}, at $a deg: the walls along the line on its side") {
                    across(l, a, if (flat) r0 else r0 - 1.2, if (flat) r0 + 1.2 else r0) shouldBe n }
                // the stand's side at this height: 45 deg out to the bottom, standR across there
                if (flat) withClue("flat layer at z ${l.z}, at $a deg: the walls along the stand's side") { across(l, a, standR - l.z - 1.4, standR - l.z + 0.1) shouldBe 3 }
            }
        }
        flatLayers shouldBeGreaterThan 10
        islandLayers shouldBeGreaterThan 6
    }

    "one wall a side along the line between the island's layers and the flat ones (plan.technique.curved.island.boundary.walls); the stand's sloping side keeps its three" {
        wallsAlongLine(cup, 1)
    }

    "control: with plan.technique.curved.island.boundary.walls at 3, three walls a side along the line" {
        wallsAlongLine(slice("cup", cupTris, standR + 20.0, standR, plan = "[plan.technique.curved.island]\nboundary.walls = \"3\"\n"), 3)
    }

    "control: a flat layer's walls along the line taken out (made travels) are refused" {
        val k = WallsByLayer(cup.w.text).layers.first { !it.island && it.z >= 5.0 }.index
        val p = problems(cup, travelsNear(cup.w.text, k) { x, y -> cup.island.onBound(x, y, 0.6) })
        withClue(p.joinToString("\n")) { p.any { "flat layers" in it && "z 5.000" in it } shouldBe true }
    }

    "control: an island layer's walls along the line taken out (made travels) are refused" {
        val k = WallsByLayer(cup.w.text).layers.filter { it.island }.let { it[it.size / 2] }.index
        val p = problems(cup, travelsNear(cup.w.text, k) { x, y -> cup.island.onBound(x, y, 0.6) })
        withClue(p.joinToString("\n")) { p.any { "island 'cup'" in it } shouldBe true }
    }

    "a dome on a block: its island stops where the dome meets the block's top, and the slice passes the pre-print check" {
        val parts = listOf(soup(domeTris))
        // its start locked under the block's top, which then lies above it, beside the dome
        val lock = listOf(CurvedIsland.Lock("dome", 12.0 + 4.0, 12.0, 4.0))
        val bounded = CurvedIsland.resolve(parts, lock, params(25.0), 0.2, 0.3).single()
        bounded.bounded shouldBe true
        farthest(bounded, 12.0, 12.0) shouldBeLessThan 8.0 + bounded.cellMm
        // the control: a crease angle over the dome's 30 deg edge takes the block's flat top in too
        val past = CurvedIsland.resolve(parts, lock, params(40.0), 0.2, 0.3).single()
        farthest(past, 12.0, 12.0) shouldBeGreaterThan 8.0 + 1.0
        dome.island.bounded shouldBe true
        val p = problems(dome)
        withClue(p.joinToString("\n")) { p.shouldBeEmpty() }
    }

    "control: where the island's region's outline meets the model's side, an inner wall in place of the outer wall is refused" {
        // the dome's island layers above the block's top: its region's outline is the model's side there (the dome's base)
        val onLine = { x: Double, y: Double -> dome.island.onBound(x, y, 0.3) }
        val layers = WallsByLayer(dome.w.text).layers.filter { it.island }
        val atSide = layers.filter { l -> outerAlong(dome.w.text, l.index, onLine) > 10.0 }
        // asserted to exist: an island layer with its outer wall along the outline (the side), and layers walled there by inner
        // walls only (inside the model, the line), which pass
        atSide.shouldNotBeEmpty()
        layers.any { outerAlong(dome.w.text, it.index, onLine) == 0.0 } shouldBe true
        problems(dome).shouldBeEmpty()
        val k = atSide.first().index
        val p = problems(dome, innerNear(dome.w.text, k, onLine))
        withClue(p.joinToString("\n")) { p.any { "island 'dome'" in it && "no wall along" in it } shouldBe true }
    }

    // the stand at full size, 25 mm tall, flat layers 0.095 mm over the test tool's thinnest 0.08: the survey reads starts no
    // lower than the first layer's top (CurvedRegions.Params.minStartMm), and a start locked there is taken
    "an island locked by a point alone starts no lower than the first layer's top; one locked to start under it is refused at the plan, saying why" {
        val tris = CreaseModels.cupStand(25.0, 1.0, around = 48, cupRings = 12)
        val half = (tris.maxOf { maxOf(it[0], it[3], it[6]) } - tris.minOf { minOf(it[0], it[3], it[6]) }) / 2
        val d = Files.createTempDirectory("plymeld-crease-start")
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("more.toml"), "[plan]\ntechnique.flat.layer.height = \"0.095 mm\"\nmechanism.adhesion.first_layer.height = \"0.2 mm\"\n")
        Files.writeString(d.resolve("cup.stl"), TechniqueSamples.stl(tris))
        fun decide(start: String?): plymeld.core.decide.Plan {
            Files.writeString(d.resolve("isl.toml"), "[plan.object.\"cup.stl\"]\nisland.cup.x = \"${half + 30.0} mm\"\nisland.cup.y = \"$half mm\"\n" + (start?.let { "island.cup.start = \"$it\"\n" } ?: ""))
            return Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "more.toml", "isl.toml"), emptyList(), d), listOf(d.resolve("cup.stl")), null) { }.decide()
        }
        val isl = decide(null).layout.techniques.single().islands.single()
        println("locked by a point: $isl")
        withClue("its start ${isl.startMm} mm") { (isl.startMm >= 0.2 - 1e-9) shouldBe true }
        // its start locked at the first layer's top is taken; under it, refused
        decide("0.2 mm").layout.techniques.single().islands.single().startMm shouldBe (0.2 plusOrMinus 1e-9)
        val e = shouldThrowAny { decide("0.1 mm") }.message!!
        e shouldContain "is under the first layer's top (0.20 mm, plan.mechanism.adhesion.first_layer.height)"
    }
}) {
    companion object {
        /** A wall line this close to a point of the line between the island and the flat layers lies along it (mm): half the outer wall's 0.44 mm, and a little. */
        const val WALL_NEAR_MM = 0.35

        fun segDist(px: Double, py: Double, s: DoubleArray): Double {
            val dx = s[2] - s[0]; val dy = s[3] - s[1]; val l2 = dx * dx + dy * dy
            val t = if (l2 == 0.0) 0.0 else (((px - s[0]) * dx + (py - s[1]) * dy) / l2).coerceIn(0.0, 1.0)
            return Math.hypot(px - (s[0] + t * dx), py - (s[1] + t * dy))
        }

        /** The length (mm) of layer [k]'s outer wall lines of [text] whose middles lie where [near] says. */
        fun outerAlong(text: String, k: Int, near: (Double, Double) -> Boolean): Double {
            var layer = -1; var outer = false; var x = Double.NaN; var y = Double.NaN; var len = 0.0
            for (l in text.lines()) {
                if (l.startsWith(";LAYER_CHANGE")) layer++
                if (l.startsWith(";TYPE:")) outer = l == ";TYPE:Outer wall"
                if (!l.startsWith("G1 ") && !l.startsWith("G0 ")) continue
                val mx = Regex(" X(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: x
                val my = Regex(" Y(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: y
                if (layer == k && outer && " E" in l && !Regex(" E-").containsMatchIn(l) && !x.isNaN() && near((x + mx) / 2, (y + my) / 2)) len += Math.hypot(mx - x, my - y)
                x = mx; y = my
            }
            return len
        }

        /** The file [text] with layer [k]'s outer wall lines whose middles lie where [near] says labeled inner wall. */
        fun innerNear(text: String, k: Int, near: (Double, Double) -> Boolean): String {
            val out = ArrayList<String>()
            var layer = -1; var outer = false; var x = Double.NaN; var y = Double.NaN
            for (l in text.lines()) {
                if (l.startsWith(";LAYER_CHANGE")) layer++
                if (l.startsWith(";TYPE:")) outer = l == ";TYPE:Outer wall"
                val move = l.startsWith("G1 ") || l.startsWith("G0 ")
                val mx = Regex(" X(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: x
                val my = Regex(" Y(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: y
                if (move && layer == k && outer && " E" in l && !x.isNaN() && near((x + mx) / 2, (y + my) / 2)) {
                    out += ";TYPE:Inner wall"; out += l; out += ";TYPE:Outer wall"
                } else out += l
                if (move) { x = mx; y = my }
            }
            return out.joinToString("\n")
        }

        /** The file [text] with layer [k]'s wall lines whose ends both lie where [near] says made travels (no E). */
        fun travelsNear(text: String, k: Int, near: (Double, Double) -> Boolean): String {
            val lines = text.lines()
            val at = lines.indices.filter { lines[it].startsWith(";LAYER_CHANGE") }
            var inWall = false; var x = Double.NaN; var y = Double.NaN
            return lines.mapIndexed { i, l ->
                val mx = Regex(" X(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble(); val my = Regex(" Y(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble()
                val px = x; val py = y
                if (l.startsWith("G1 ") || l.startsWith("G0 ")) { x = mx ?: x; y = my ?: y }
                if (i < at[k] || i >= at.getOrElse(k + 1) { lines.size }) return@mapIndexed l
                if (l.startsWith(";TYPE:")) inWall = "wall" in l.lowercase()
                if (inWall && l.startsWith("G1 ") && " E" in l && mx != null && my != null && near(px, py) && near(mx, my)) l.replace(Regex(" E-?[0-9.]+"), "") else l
            }.joinToString("\n")
        }
    }

    /** A file's layers ([text]: plymeld's g-code), each its wall lines (x0, y0, x1, y1), its height and whether an island's. */
    class WallsByLayer(text: String) {
        class L(val index: Int, val z: Double, val island: Boolean, val walls: List<DoubleArray>, val zMid: Double)
        val layers: List<L>
        init {
            val out = ArrayList<L>()
            var walls = ArrayList<DoubleArray>(); var z = Double.NaN; var island = false; var inWall = false
            var x = Double.NaN; var y = Double.NaN; var zNow = Double.NaN; var zs = ArrayList<Double>()
            fun close() { if (!z.isNaN()) out += L(out.size, z, island, walls, zs.sorted().let { if (it.isEmpty()) z else it[it.size / 2] }) }
            for (l in text.lines()) {
                if (l.startsWith(";LAYER_CHANGE")) { if (!z.isNaN() || walls.isNotEmpty()) close(); walls = ArrayList(); island = false; zs = ArrayList(); z = Double.NaN; continue }
                if (l.startsWith(";Z:")) z = l.substring(3).trim().toDouble()
                if (l.startsWith(plymeld.program.LayerStart.ISLAND_MARK)) island = true
                if (l.startsWith(";TYPE:")) inWall = "wall" in l.lowercase()
                if (l.startsWith("G1 ") || l.startsWith("G0 ")) {
                    val mx = Regex(" X(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: x
                    val my = Regex(" Y(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: y
                    zNow = Regex(" Z(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: zNow
                    if (inWall && " E" in l && !Regex(" E-").containsMatchIn(l) && !x.isNaN()) { walls += doubleArrayOf(x, y, mx, my); zs += zNow }
                    x = mx; y = my
                }
            }
            if (!z.isNaN()) close()
            layers = out
        }
    }
}
