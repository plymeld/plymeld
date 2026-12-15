package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.core.LayerSupport
import plymeld.core.Supports
import plymeld.core.TreeSupports
import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/** Axis-aligned square, mm -> µm, counter-clockwise. */
private fun sq(x0: Double, y0: Double, x1: Double, y1: Double): Polygon {
    fun u(v: Double) = Math.round(v * 1000)
    return Polygon(longArrayOf(u(x0), u(y0), u(x1), u(y0), u(x1), u(y1), u(x0), u(y1)))
}

private fun areaMm2(set: List<Polygon>) = set.sumOf { it.signedAreaMm2() }

class TreeSupportsTest : StringSpec({
    val h = 200L                                        // 0.2 mm layers
    val n = 100                                         // 20 mm tall
    val heights = LongArray(n) { h }
    // 45° at 0.2 mm layers: each layer may step out one layer height
    fun params(plateOnly: Boolean) = Supports.Params(overhangStepUm = h, xyGapUm = 300, topGapLayers = 1, interfaceTopLayers = 2,
        interfaceBottomLayers = 0, onPlateOnly = plateOnly, lineWidthUm = 420)
    // TEST VALUES: 45°, tip 0.8, branch 5, 5°, 5 mm
    val tree = TreeSupports.Params(branchAngleDeg = 45.0, tipDiameterUm = 800, branchDiameterUm = 5000, diameterAngleDeg = 5.0, branchDistanceUm = 5000)

    // a 4 x 4 pillar carrying a 30 x 30 slab from layer 80 up
    val pillar = sq(-2.0, -2.0, 2.0, 2.0)
    val slab = sq(-15.0, -15.0, 15.0, 15.0)
    val tShape = List(n) { j -> if (j < 80) listOf(pillar) else listOf(slab) }

    "T shape: branches stand on the plate, never cut into the pillar, and a roof sits under the slab" {
        val s = TreeSupports.generate(tShape, heights, params(plateOnly = true), tree)
        val all = { j: Int -> s[j].walls + s[j].base + s[j].interfaceTop + s[j].interfaceBottom }
        // something reaches the plate (the only thing a branch can stand on here)
        areaMm2(Booleans.unionPositive(s[0].walls)) shouldBeGreaterThan 1.0
        // never inside the pillar grown by the XY gap, on any layer
        for (j in 0 until 80) areaMm2(Booleans.intersection(Booleans.unionPositive(all(j)), Offset.offset(listOf(pillar), 300))) shouldBe 0.0
        // gap layer 79 is empty; the roof covers the overhang on 77..78
        all(79).isEmpty() shouldBe true
        areaMm2(s[78].interfaceTop) shouldBeGreaterThan 800.0            // slab 900 minus the pillar and its gap
        areaMm2(s[77].interfaceTop) shouldBeGreaterThan 800.0
        s[76].interfaceTop.isEmpty() shouldBe true
    }

    "plymeld's lean: a branch shifts the overhang step per layer; one layer height at 0.2 mm is the 45 deg lean; control: no step differs" {
        fun plate(t: TreeSupports.Params) = TreeSupports.generate(tShape, heights, params(plateOnly = true), t).map { areaMm2(Booleans.unionPositive(it.walls + it.base)) }
        val byStep = TreeSupports.Params(branchAngleDeg = null, tipDiameterUm = 800, branchDiameterUm = 5000, diameterAngleDeg = 5.0, branchDistanceUm = 5000, leanStepUm = h)
        plate(byStep) shouldBe plate(tree)
        val still = TreeSupports.Params(branchAngleDeg = null, tipDiameterUm = 800, branchDiameterUm = 5000, diameterAngleDeg = 5.0, branchDistanceUm = 5000, leanStepUm = 0)
        (plate(still) != plate(tree)) shouldBe true
    }

    // the same slab over a 20 x 20 block up to layer 40: branches above the block cannot reach the plate
    val onBlock = List(n) { j -> if (j < 40) listOf(sq(-10.0, -10.0, 10.0, 10.0)) else if (j < 80) listOf(pillar) else listOf(slab) }

    "branches that cannot dodge the object rest on it; plate only removes them" {
        val rest = TreeSupports.generate(onBlock, heights, params(plateOnly = false), tree)
        val only = TreeSupports.generate(onBlock, heights, params(plateOnly = true), tree)
        // just above the block top, branches stand over the block (inside its outline) only when allowed
        val overBlock = listOf(Offset.offset(listOf(sq(-10.0, -10.0, 10.0, 10.0)), -1000).first())
        areaMm2(Booleans.intersection(Booleans.unionPositive(rest[40].walls), overBlock)) shouldBeGreaterThan 1.0
        areaMm2(Booleans.intersection(Booleans.unionPositive(only[40].walls), overBlock)) shouldBe 0.0
        // control: plate-only still supports the slab's outer ring, from the plate
        areaMm2(Booleans.unionPositive(only[0].walls)) shouldBeGreaterThan 1.0
    }

    /**
     * The layers of [s]' top-interface pieces above the first layer that reach nothing on the layer below within the
     * overhang step (h): no support line's loop or interface there, and no model.
     */
    fun freeRoofs(s: List<LayerSupport>, outlines: List<List<Polygon>>): List<Int> = (1 until s.size).flatMap { j ->
        val laid = s[j - 1].walls.let { if (it.isEmpty()) it else Offset.offset(it, 210) } + s[j - 1].interfaceTop + s[j - 1].interfaceBottom + outlines[j - 1]
        val under = if (laid.isEmpty()) laid else Offset.offset(laid, h, Offset.Join.ROUND)
        Polygons.group(s[j].interfaceTop).filter { (o, hs) -> under.isEmpty() || Booleans.intersection(listOf(o) + hs, under).isEmpty() }.map { j }
    }

    // a block with a tunnel open to the bed: a hole 2.5 x 3 mm straight up to layer 30, then to layer 49 moving 0.3 mm in
    // y per layer, a step beyond what a layer holds (0.2 mm), so its ceiling is a stack of slivers 0.1 mm wide, each
    // over the tunnel's air and further from its wall than a step; then straight up to layer 59, closed at layer 60.
    // The tunnel lies between lattice columns (x 6.5 to 9), so no sliver gets a tip of its own; the cap gets one, in the
    // shaft's air
    val block = sq(1.0, 1.0, 19.0, 19.0)
    fun tunnelAt(j: Int): Polygon {
        val y0 = 2.0 + 0.3 * (j.coerceIn(30, 50) - 30)
        return sq(6.5, y0, 9.0, y0 + 3.0).let { q -> Polygon(LongArray(q.size * 2) { i -> val k = q.size - 1 - i / 2; if (i % 2 == 0) q.x(k) else q.y(k) }) }
    }
    val tunnel = List(n) { j -> if (j < 60) listOf(block, tunnelAt(j)) else listOf(block) }

    "a face nothing holds up gets no roof: a rising tunnel's ceiling slivers get none over its air, its cap keeps the roof its tip holds; control: a roof piece over air is found" {
        tunnelAt(40).isCcw() shouldBe false
        val s = TreeSupports.generate(tunnel, heights, params(plateOnly = false), tree)
        freeRoofs(s, tunnel) shouldBe emptyList()
        // the cap (layer 60, over the tunnel's last opening) keeps its roof on layers 57 and 58, under the gap layer 59
        areaMm2(s[58].interfaceTop) shouldBeGreaterThan 2.0
        areaMm2(s[57].interfaceTop) shouldBeGreaterThan 2.0
        // control: a piece of roof put back in the tunnel's air, over nothing, is found
        val air = sq(7.5, 7.0, 8.0, 7.5)
        Booleans.intersection(listOf(air), s[44].walls + s[44].base + s[44].interfaceTop + tunnel[44]).isEmpty() shouldBe true
        val back = s.mapIndexed { j, l -> if (j == 45) LayerSupport(l.base, l.interfaceTop + air, l.interfaceBottom, l.walls) else l }
        freeRoofs(back, tunnel) shouldBe listOf(45)
    }

    // 0.08 mm layers, a 0.14 mm step (about 30 deg), 0.42 mm lines, a column two lines wide; 0.84 mm tips on a 2 mm lattice
    val fh = 80L
    val fn = 60
    val fineTops = LongArray(fn) { (it + 1) * fh }
    val fine = Supports.Params(overhangStepUm = 140, xyGapUm = 420, topGapLayers = 1, interfaceTopLayers = 2, interfaceBottomLayers = 2,
        onPlateOnly = false, lineWidthUm = 420, minWidthUm = 840)
    val fineTree = TreeSupports.Params(branchAngleDeg = null, tipDiameterUm = 840, branchDiameterUm = 3000, diameterAngleDeg = 5.0, branchDistanceUm = 2000, leanStepUm = 140)
    fun fineGen(model: List<List<Polygon>>) = TreeSupports.generate(model, LongArray(fn) { fh }, fine, fineTree, fineTops)

    "a sloped face with tips keeps the roof under every sliver, those between its tips included; control: a face no tip reaches gets none" {
        // the face advances 0.23 mm a layer from layer 20 to 39: slivers 0.09 mm wide, each too narrow for a tip of its
        // own; the lattice's column x = 22 falls inside the sliver of layer 28 only, so that sliver alone gets tips
        fun edge(j: Int) = 20.0 + 0.23 * (j - 19).coerceIn(0, 20)
        val wide = List(fn) { j -> listOf(sq(0.0, 0.0, edge(j), 20.0)) }
        val s = fineGen(wide)
        (0 until fn).any { s[it].walls.isNotEmpty() } shouldBe true
        // each sliver's roof on the two layers under its gap layer, less the wall grown by the side gap: all of it laid
        val strips = Supports.overhangs(wide, fine, fineTops)
        for (j in 17..37) {
            val over = (j + 2..j + 3).flatMap { strips[it] }
            val roof = Booleans.difference(Booleans.unionPositive(over), Offset.offset(wide[j], 420))
            areaMm2(s[j].interfaceTop) shouldBe (areaMm2(roof) plusOrMinus 1e-6)
        }
        (19..37).all { s[it].interfaceTop.isNotEmpty() } shouldBe true
        // control: the same face 1 mm deep, between the lattice's rows, has no tip under any sliver, and no roof
        val narrow = List(fn) { j -> listOf(sq(0.0, 10.5, edge(j), 11.5)) }
        fineGen(narrow).all { it.interfaceTop.isEmpty() && it.walls.isEmpty() } shouldBe true
    }

    "a lattice point inside the object on the tip layer holds no tip, and the overhang beside it gets its own; controls: a straight wall's nub gets the lattice's tip, no nub gets none" {
        // a ledge 1.2 x 2 mm out from a wall, from layer 30 to 34; its overhang (x 19.94 to 21) holds the lattice point
        // (20, 10), which on the tip layer (26) lies inside the wall: the wall is undercut, 20.4 up to layer 26 and 19.8 above
        val nub = sq(19.8, 9.0, 21.0, 11.0)
        fun model(low: Double, withNub: Boolean) = List(fn) { j ->
            val wall = sq(0.0, 0.0, if (j <= 26) low else 19.8, 20.0)
            if (withNub && j in 30..34) Booleans.union(listOf(wall), listOf(nub)) else listOf(wall)
        }
        val under = sq(20.4, 7.0, 24.0, 13.0)
        fun branches(model: List<List<Polygon>>) = fineGen(model).subList(0, 27).sumOf { l -> if (l.walls.isEmpty()) 0.0 else areaMm2(Booleans.intersection(l.walls, listOf(under))) }
        Polygons.contains(model(20.4, true)[26][0], 20000, 10000) shouldBe true
        branches(model(20.4, true)) shouldBeGreaterThan 1.0
        branches(model(19.8, true)) shouldBeGreaterThan 1.0
        branches(model(20.4, false)) shouldBe 0.0
    }

    "control: a straight column needs no support" {
        val column = List(n) { listOf(pillar) }
        TreeSupports.generate(column, heights, params(plateOnly = false), tree).all { it.walls.isEmpty() && it.base.isEmpty() && it.interfaceTop.isEmpty() } shouldBe true
    }
})
