package plymeld.geom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.util.Random

/**
 * The kernel's fast paths against the plain ones, exactly: the split and the Booleans against [SlowKernel], the windings
 * measured once per connected group of chains, or per chain, against those measured at every piece, [PointLocator] and [Polygons.contains] against every edge
 * read in turn, [Polygon.simplified] against its rule written out. The inputs are random and made to be degenerate: soups
 * on grids a few units wide (vertices on edges, edges lying on each other, repeated vertices), rings moved by a few units
 * against themselves, outlines beside their own offsets, a long edge among short ones. Each comparison has its control: a
 * deliberately wrong fast path it rejects.
 */
class FastKernelTest : StringSpec({

    fun same(p: List<Polygon>, q: List<Polygon>) = p.size == q.size && p.indices.all { p[it].xy.contentEquals(q[it].xy) }
    fun same(p: Arrangement.Edges, q: Arrangement.Edges) = p.xy.contentEquals(q.xy) && p.tag.contentEquals(q.tag)

    fun soup(r: Random, span: Int): List<Polygon> = List(1 + r.nextInt(4)) {
        Polygon(LongArray(2 * (3 + r.nextInt(12))) { (r.nextInt(2 * span + 1) - span).toLong() })
    }
    /** A closed wavy ring of [n] vertices round (cx, cy), counter-clockwise. */
    fun ring(r: Random, n: Int, cx: Double, cy: Double, radius: Double): Polygon {
        val waves = 2 + r.nextInt(9); val depth = r.nextDouble() * 0.3; val phase = r.nextDouble() * 7
        return Polygon(LongArray(2 * n) { k ->
            val a = 2 * Math.PI * (k / 2) / n; val rr = radius * (1 + depth * Math.sin(waves * a + phase))
            Math.round(if (k % 2 == 0) cx + rr * Math.cos(a) else cy + rr * Math.sin(a))
        })
    }
    fun moved(ps: List<Polygon>, dx: Long, dy: Long) = ps.map { p -> Polygon(LongArray(p.xy.size) { k -> p.xy[k] + if (k % 2 == 0) dx else dy }) }

    /** Pairs of operands, [count] of them: every kind above in turn. */
    fun operands(count: Int): List<Pair<List<Polygon>, List<Polygon>>> {
        val r = Random(20)
        return List(count) { i ->
            when (i % 7) {
                0 -> soup(r, 6) to soup(r, 6)
                1 -> soup(r, 60) to soup(r, 60)
                2 -> soup(r, 50_000) to soup(r, 50_000)
                3 -> { val a = listOf(ring(r, 40 + r.nextInt(200), 0.0, 0.0, 9_000.0)); a to moved(a, (r.nextInt(7) - 3).toLong(), (r.nextInt(7) - 3).toLong()) }
                4 -> {
                    val a = List(1 + r.nextInt(5)) { ring(r, 30 + r.nextInt(150), r.nextDouble() * 40_000, r.nextDouble() * 40_000, 1_000 + r.nextDouble() * 9_000) }
                    a to Offset.offset(a, (r.nextInt(1_600) - 800).toLong())
                }
                5 -> {   // long edges at every slant across a field of small rings
                    val long = List(3) { val x = r.nextInt(200_000).toLong(); val y = r.nextInt(200_000).toLong(); Polygon(longArrayOf(-x, -y, y + 300, 200_000 - x, y, 200_000 - x)) }
                    long to List(25) { ring(r, 24, r.nextDouble() * 160_000 - 80_000, r.nextDouble() * 160_000 - 40_000, 400.0) }
                }
                else -> { val a = listOf(square(0, 0, 12), square(r.nextInt(13).toLong(), 0, 12)); a to listOf(square(0, r.nextInt(13).toLong(), 12), Polygon(longArrayOf(0, 0, 0, 12, 12, 12))) }
            }
        }
    }

    "the split is the plain one's, piece for piece" {
        var pieces = 0
        for ((i, ab) in operands(420).withIndex()) {
            val e = Arrangement.edgesOf(ab.first, ab.second)
            val fast = Arrangement.split(e)
            io.kotest.assertions.withClue("case $i: A=${ab.first} B=${ab.second}") { same(fast, SlowKernel.split(e)) shouldBe true }
            pieces += fast.size
        }
        pieces shouldBeGreaterThan 10_000
    }
    "control: edges left as they are are rejected" {
        val differ = operands(420).count { (a, b) -> val e = Arrangement.edgesOf(a, b); !same(e, SlowKernel.split(e)) }
        differ shouldBeGreaterThan 300
    }

    "every operation gives the plain one's polygons, vertex for vertex" {
        for ((i, ab) in operands(420).withIndex()) {
            for (op in Booleans.Op.entries) for (positive in listOf(false, true)) {
                io.kotest.assertions.withClue("case $i $op positive=$positive: A=${ab.first} B=${ab.second}") {
                    same(Booleans.op(ab.first, ab.second, op, positive), SlowKernel.op(ab.first, ab.second, op, positive)) shouldBe true
                }
            }
        }
    }

    fun List<Pair<List<Polygon>, List<Polygon>>>.agreeing(each: Boolean, chainsOf: (IntArray, IntArray, Int) -> IntArray) = count { (a, b) ->
        val x = Booleans.keptPieces(a, b, Booleans.Op.XOR, null, false, chainsOf, each); val y = Booleans.keptPieces(a, b, Booleans.Op.XOR, null, false, Booleans::eachPiece, each = true)
        x.from.toIntArray().contentEquals(y.from.toIntArray()) && x.to.toIntArray().contentEquals(y.to.toIntArray())
    }
    "the windings of a chain's first piece are those of all its pieces" {
        operands(420).agreeing(each = true, Booleans::chains) shouldBe 420
    }
    "the windings taken round the points chains meet at are those measured, from far fewer pieces" {
        operands(420).agreeing(each = false, Booleans::chains) shouldBe 420
        operands(420).agreeing(each = false, Booleans::eachPiece) shouldBe 420
        // a hatch of overlapping lines, as a fill's beads are: one connected group
        val hatch = List(60) { Polygon(longArrayOf(400L * it, 0, 400L * it + 420, 0, 400L * it + 20_420, 20_000, 400L * it + 20_000, 20_000)) }
        fun measured(each: Boolean) = Booleans.keptPieces(listOf(square(5_000, 5_000, 10_000)), hatch, Booleans.Op.DIFFERENCE, null, false, each = each).measured
        measured(each = false) shouldBe 1
        measured(each = true) shouldBeGreaterThan 200
    }
    "control: chains carried on through points where outlines meet are rejected" {
        val through = { from: IntArray, to: IntArray, points: Int ->
            // the last piece leaving each point, however many do
            val out = IntArray(points) { -1 }; for (i in from.indices) out[from[i]] = i
            val chain = IntArray(from.size) { -1 }
            for (i in from.indices) { var p = i; while (p >= 0 && chain[p] < 0) { chain[p] = i; p = out[to[p]] } }
            chain
        }
        operands(420).agreeing(each = true, through) shouldBeLessThan 300
    }

    /** The point's place against [p], every edge read in turn on points: inside, or on its boundary. */
    fun plainContains(p: Polygon, x: Long, y: Long): Boolean {
        var inside = false
        for (i in 0 until p.size) {
            val a = p.point(i); val b = p.point((i + 1) % p.size); val c = IntPoint(x, y)
            if (orientation(a, b, c) == 0 && Segments.onSegment(a, b, c)) return true
            if ((a.y > y) != (b.y > y)) {
                val at = java.math.BigDecimal(a.x) + java.math.BigDecimal((b.x - a.x) * (y - a.y)).divide(java.math.BigDecimal(b.y - a.y), 30, java.math.RoundingMode.HALF_EVEN)
                if (java.math.BigDecimal(x) < at) inside = !inside
            }
        }
        return inside
    }
    fun plainRegion(region: List<Polygon>, x: Long, y: Long) =
        Polygons.group(region).any { (o, hs) -> plainContains(o, x, y) && hs.none { plainContains(it, x, y) } }

    /** Regions with holes, and the points asked of each: its vertices, their neighbors, its edges' middles, and any others. */
    fun asked(): List<Pair<List<Polygon>, List<IntPoint>>> {
        val r = Random(21)
        return List(60) { i ->
            val region = when (i % 3) {
                0 -> Booleans.normalize(soup(r, 30))
                1 -> Booleans.difference(listOf(ring(r, 300, 0.0, 0.0, 9_000.0)), listOf(ring(r, 200, 500.0, 0.0, 5_000.0)))
                else -> Booleans.xor(List(4) { ring(r, 90, it * 6_000.0, 0.0, 4_000.0) }, listOf(square(-9_000, -500, 1_000), square(0, 0, 3_000)))
            }
            val points = ArrayList<IntPoint>()
            for (p in region) for (k in 0 until p.size) {
                val a = p.point(k); val b = p.point((k + 1) % p.size)
                points.add(a); points.add(IntPoint(a.x + 1, a.y)); points.add(IntPoint(a.x, a.y - 1)); points.add(IntPoint((a.x + b.x) / 2, (a.y + b.y) / 2))
            }
            val span = if (i % 3 == 0) 32 else 12_000
            repeat(300) { points.add(IntPoint((r.nextInt(2 * span) - span).toLong(), (r.nextInt(2 * span) - span).toLong())) }
            region to points
        }
    }
    fun wrongAnswers(answer: (List<Polygon>) -> (Long, Long) -> Boolean): Int = asked().sumOf { (region, points) ->
        val a = answer(region)
        points.count { a(it.x, it.y) != plainRegion(region, it.x, it.y) }
    }
    "a point's place is the plain reading's, asked of the polygons or of the locator" {
        wrongAnswers { region -> val l = PointLocator(region); { x, y -> l.contains(x, y) } } shouldBe 0
        wrongAnswers { region -> val g = Polygons.group(region); { x, y -> g.any { (o, hs) -> Polygons.contains(o, x, y) && hs.none { Polygons.contains(it, x, y) } } } } shouldBe 0
    }
    "control: a locator without the holes, and one that takes a box for its ring, are rejected" {
        wrongAnswers { region -> val l = PointLocator(region.filter { it.isCcw() }); { x, y -> l.contains(x, y) } } shouldBeGreaterThan 100
        wrongAnswers { region -> { x, y -> region.any { val b = it.bounds(); x in b[0]..b[2] && y in b[1]..b[3] } } } shouldBeGreaterThan 100
    }

    "a simplified ring drops the vertices that repeat the one before, then those in line with what is left beside them" {
        val r = Random(22)
        var dropped = 0
        repeat(3_000) {
            val p = Polygon(LongArray(2 * (3 + r.nextInt(12))) { r.nextInt(4).toLong() })
            val pts = (0 until p.size).map { p.point(it) }
            val once = pts.filterIndexed { i, v -> v != pts[(i + pts.size - 1) % pts.size] }
            val want = if (once.size < 3) emptyList() else once.filterIndexed { i, v -> orientation(once[(i + once.size - 1) % once.size], v, once[(i + 1) % once.size]) != 0 }
            val got = p.simplified()
            (0 until got.size).map { got.point(it) } shouldBe want
            if (want.size < pts.size) dropped++
        }
        dropped shouldBeGreaterThan 1_000
    }
})
