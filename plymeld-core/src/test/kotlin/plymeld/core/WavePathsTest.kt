package plymeld.core

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import plymeld.geom.Polygon
import plymeld.geom.Polygons

/**
 * A wave overhang's paths ([WavePaths]) on small regions beside a straight anchor: no front lays more plastic than the
 * strip it covers, and consecutive fronts are one path back and forth where their ends meet. Strips and plastic are worked
 * out here from the paths' own coordinates; the control is the fronts at the fixed spacing, each bead whole
 * ([WaveFronts.grow] and [WaveFronts.beads], as a waved bridge takes them).
 */
class WavePathsTest : StringSpec({
    val spacing = 350L; val overlap = 100L; val bead = 400L
    fun params(joined: Boolean) = WaveFronts.Params(spacing, overlap, 700, 0.01, beadUm = bead, joined = joined)
    fun poly(vararg mm: Double) = Polygon(LongArray(mm.size) { Math.round(mm[it] * 1000) })
    // the anchor's front edge is y = 0; every region hangs off it toward +y
    val anchor = listOf(poly(0.0, -10.0, 20.0, -10.0, 20.0, 0.0, 0.0, 0.0))
    fun shelf(reach: Double) = listOf(poly(0.0, 0.0, 20.0, 0.0, 20.0, reach, 0.0, reach))

    /** A bead's segments: x0 y0 x1 y1 (mm), its share of the bead's section. */
    class Seg(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val share: Double) { val len get() = Math.hypot(x1 - x0, y1 - y0) }
    fun segs(b: WaveFronts.Bead): List<Seg> {
        val n = b.xy.size / 2
        return (0 until (if (b.closed) n else n - 1)).map { k -> val j = (k + 1) % n
            Seg(b.xy[2 * k] / 1000.0, b.xy[2 * k + 1] / 1000.0, b.xy[2 * j] / 1000.0, b.xy[2 * j + 1] / 1000.0, b.shares?.get(k) ?: 1.0) }
    }
    /** The fronts across a rectangular shelf, from the anchor out: each one's plastic over the strip it covers, 1 = the bead's section on one spacing. */
    fun perArea(beads: List<WaveFronts.Bead>): List<Double> {
        val rows = beads.flatMap(::segs).filter { Math.abs(it.x1 - it.x0) > 10 }.sortedBy { it.y0 + it.y1 }
        var edge = -overlap / 1000.0
        return rows.map { s -> val e = (s.y0 + s.y1) / 2 + bead / 2000.0; val strip = e - edge; edge = e; s.share * (spacing / 1000.0) / strip }
    }

    "a shelf the spacing does not divide: every front past the first lays the same plastic per area, the last on the edge (control: a whole bead on what is left)" {
        for (reach in listOf(4.0, 5.75, 6.0, 7.9, 12.1)) for (joined in listOf(true, false)) withClue("$reach mm, joined $joined") {
            val laid = WavePaths.lay(shelf(reach), anchor, params(joined))
            val per = perArea(laid.beads)
            // ceil of the distance from the first front's edge to the shelf's over the spacing, and the first front
            per.size shouldBe Math.ceil((reach - 0.3) / 0.35 - 1e-9).toInt() + 1
            // the first front's strip is the bead's width, wider than a spacing: a whole bead there
            per[0] shouldBe (0.875 plusOrMinus 0.01)
            for (v in per.drop(1)) v shouldBe (1.0 plusOrMinus 0.015)
            laid.beads.flatMap(::segs).maxOf { maxOf(it.y0, it.y1) } shouldBe (reach - 0.2 plusOrMinus 0.002)
        }
        val fixed = WaveFronts.beads(WaveFronts.grow(shelf(6.0), anchor, params(false)), anchor, bead).flatten()
        withClue("control: the last of the fixed-spacing fronts") { perArea(fixed).last() shouldBeGreaterThan 2.0 }
    }

    "a shelf the spacing divides keeps the spacing" {
        val laid = WavePaths.lay(shelf(0.3 + 10 * 0.35), anchor, params(false))
        laid.beads.size shouldBe 11
        laid.beads.all { it.shares == null }.shouldBeTrue()
    }

    "joined: one path, consecutive fronts in alternating directions, the links beside the edge with the half bead's plastic (control: separate, a path per front)" {
        val one = WavePaths.lay(shelf(6.0), anchor, params(true)).beads
        val each = WavePaths.lay(shelf(6.0), anchor, params(false)).beads
        each.size shouldBe 18
        one.size shouldBe 1
        val ss = segs(one[0])
        val fronts = ss.filter { Math.abs(it.x1 - it.x0) > 10 }
        fronts.size shouldBe each.size
        fronts.zipWithNext().all { (a, b) -> (a.x1 > a.x0) != (b.x1 > b.x0) }.shouldBeTrue()
        val links = ss - fronts.toSet()
        links.size shouldBe fronts.size - 1
        for (l in links) {
            // along the edge, half a bead in, one step long
            minOf(l.x0, 20.0 - l.x0) shouldBe (0.2 plusOrMinus 0.002); l.x1 shouldBe (l.x0 plusOrMinus 0.002)
            l.len shouldBeLessThan 0.352
            l.share shouldBe (0.2 / 0.35 plusOrMinus 1e-6)
        }
        // the whole path's plastic is the shelf's and its overlap's, as the beads' section on a spacing lays it, less what no
        // link lies on: the first front's strip is a bead wide, its plastic a spacing's, and on each side every other step has
        // its half bead beside the edge from the beads' ends alone, as every step has when the fronts are separate
        ss.sumOf { it.len * it.share } * 0.35 shouldBe (20.0 * (6.1 - 0.05) - 0.2 * 6.1 plusOrMinus 0.4)
    }

    "fronts that split round a slot: the path ends there, each side goes on as its own, laid after what it leans on" {
        val slot = listOf(poly(0.0, 0.0, 20.0, 0.0, 20.0, 8.0, 12.0, 8.0, 12.0, 4.0, 8.0, 4.0, 8.0, 8.0, 0.0, 8.0))
        val laid = WavePaths.lay(slot, anchor, params(true)).beads
        laid.size shouldBe 3
        segs(laid[0]).maxOf { it.y1 } shouldBeLessThan 4.4
        // one side whole, then the other
        val sides = laid.drop(1).map { b -> segs(b).let { ss -> (ss.maxOf { maxOf(it.x0, it.x1) } < 8.0) to (ss.minOf { minOf(it.x0, it.x1) } > 12.0) } }
        sides.toSet() shouldBe setOf(true to false, false to true)
        // no path crosses the slot
        laid.flatMap(::segs).filter { val mx = (it.x0 + it.x1) / 2; val my = (it.y0 + it.y1) / 2; mx in 8.01..11.99 && my > 4.0 }.shouldBeEmpty()
    }

    "an outline leaning past 45 degrees: fronts whose ends are too far apart for a link are paths of their own (control: leaning less, one path)" {
        // each side runs in by [inPer] for each mm out
        fun trapezoid(inPer: Double) = listOf(poly(0.0, 0.0, 20.0, 0.0, 20.0 - 3 * inPer, 3.0, 3 * inPer, 3.0))
        val leaning = WavePaths.lay(trapezoid(2.0), anchor, params(true)).beads
        leaning.size shouldBeGreaterThan 5
        val link = WavePaths.linkShare(params(true))
        leaning.flatMap(::segs).filter { it.share == link }.all { it.len * 1000 <= WavePaths.linkMaxUm(params(true)) + 1 }.shouldBeTrue()
        WavePaths.lay(trapezoid(0.5), anchor, params(true)).beads.size shouldBe 1
    }

    "rings round a post stay rings, each its own path" {
        fun circle(r: Double) = Polygon(LongArray(2 * 64) { k -> val a = 2 * Math.PI * (k / 2) / 64; Math.round(1000 * r * (if (k % 2 == 0) Math.cos(a) else Math.sin(a))) })
        val ring = listOf(circle(6.0), Polygon(circle(3.0).xy.toList().chunked(2).reversed().flatten().toLongArray()))
        val laid = WavePaths.lay(ring, listOf(circle(3.0)), params(true)).beads
        laid.size shouldBeGreaterThan 5
        laid.all { it.closed }.shouldBeTrue()
    }

    "a slanted edge: a bead is thinner only where its strip is, no more plastic than the region holds, no bead turning back on itself, every link inside" {
        // the free edge runs from 3 to 6 mm out; and a shelf round a hole, its fronts splitting and merging
        val wedge = listOf(poly(0.0, 0.0, 20.0, 0.0, 20.0, 6.0, 0.0, 3.0))
        val hole = Polygon(LongArray(2 * 48) { k -> val a = -2 * Math.PI * (k / 2) / 48; Math.round(1000 * ((if (k % 2 == 0) 10.0 else 4.6) + 2.0 * (if (k % 2 == 0) Math.cos(a) else Math.sin(a)))) })
        for ((name, region) in listOf("wedge" to wedge, "hole" to shelf(9.0) + hole)) for (joined in listOf(true, false)) withClue("$name, joined $joined") {
            val area = region.sumOf { it.signedAreaMm2() }
            val laid = WavePaths.lay(region, anchor, params(joined)).beads
            val ss = laid.flatMap(::segs)
            ss.all { it.share in 0.05..1.0 }.shouldBeTrue()
            ss.filter { it.share < 0.9 }.shouldNotBeEmpty(); ss.filter { it.share == 1.0 }.shouldNotBeEmpty()
            val plastic = ss.sumOf { it.len * it.share } * 0.35
            plastic shouldBeLessThan (area + 20 * 0.1) * 1.01
            plastic shouldBeGreaterThan (area + 20 * 0.1) * 0.9
            for (b in laid) for ((a, c) in segs(b).zipWithNext()) {
                val turn = ((a.x1 - a.x0) * (c.x1 - c.x0) + (a.y1 - a.y0) * (c.y1 - c.y0)) / (a.len * c.len)
                withClue("a turn back at (${a.x1}, ${a.y1})") { turn shouldBeGreaterThan -0.95 }
            }
            for (b in laid) for (k in 0 until b.xy.size / 2) Polygons.contains(region[0], b.xy[2 * k], b.xy[2 * k + 1]).shouldBeTrue()
        }
        WavePaths.lay(shelf(9.0) + hole, anchor, params(true)).beads.size shouldBeLessThan WavePaths.lay(shelf(9.0) + hole, anchor, params(false)).beads.size / 3
    }

    "a path's shares stay on their segments: run the other way, split at added points, started elsewhere on a loop" {
        fun path(closed: Boolean, shares: DoubleArray?) = ToolPath(Feature.WAVE, longArrayOf(0, 0, 1000, 0, 1000, 1000, 0, 1000), closed, 400, 200, ePerMmOverride = 0.0665, flowShares = shares)
        val open = path(false, doubleArrayOf(1.0, 0.5, 0.25))
        open.reversed().flowShares!!.toList() shouldBe listOf(0.25, 0.5, 1.0)
        open.flowSharesOn(longArrayOf(0, 0, 300, 0, 1000, 0, 1000, 400, 1000, 700, 1000, 1000, 0, 1000))!!.toList() shouldBe listOf(1.0, 1.0, 0.5, 0.5, 0.5, 0.25)
        val loop = path(true, doubleArrayOf(1.0, 0.5, 0.25, 0.75))
        // from the middle of the second edge: the rest of it, the edges after it, its beginning last
        loop.startingNear(1000, 500).flowShares!!.toList() shouldBe listOf(0.5, 0.25, 0.75, 1.0, 0.5)
        path(false, null).reversed().flowShares shouldBe null
    }

    "a piece's paths are the same whatever else the overhang holds, and the same every time" {
        val right = listOf(poly(12.0, 0.0, 20.0, 0.0, 20.0, 5.0, 12.0, 5.0)); val left = listOf(poly(0.0, 0.0, 9.0, 0.0, 9.0, 4.0, 0.0, 4.0))
        fun text(bs: List<WaveFronts.Bead>) = bs.map { b -> b.xy.toList().toString() + b.closed + b.shares?.toList() }
        val both = text(WavePaths.lay(left + right, anchor, params(true)).beads)
        both.toSet() shouldBe (text(WavePaths.lay(left, anchor, params(true)).beads) + text(WavePaths.lay(right, anchor, params(true)).beads)).toSet()
        text(WavePaths.lay(left + right, anchor, params(true)).beads) shouldBe both
    }
})
