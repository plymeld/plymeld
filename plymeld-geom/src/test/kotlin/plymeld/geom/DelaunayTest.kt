package plymeld.geom

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.math.BigInteger

/**
 * [Delaunay] against references independent of it, on many inputs, the degenerate ones among them: no point, one, two,
 * collinear points, duplicates and points a micrometre apart, grids and circles (four or more points on one circle),
 * outlines with holes sampled as [Skeleton] samples them, and coordinates near the predicates' range.
 *
 * Three references:
 *  - **The Delaunay property, by brute force**: every real triangle (no super-triangle vertex) is counter-clockwise, and
 *    no input point lies strictly inside its circumcircle, every point tested against every triangle with this file's
 *    own in-circle determinant (exact where the double one is too close to zero to trust).
 *  - **Coverage**: all the triangles, counter-clockwise, add up to the super-triangle's area (exact integers), so they
 *    tile it without overlap; every distinct input location is a vertex exactly once; and the real triangles add up to
 *    the convex hull's area (Andrew's monotone chain), short of it only in the cases [DelaunayCases.hullShort] names.
 *  - **The output, slot by slot**: a hash of the whole output (the slot count, and each slot's liveness, vertices and
 *    neighbors) pinned per case. The hashes were captured once from the boxed implementation this flat one replaced,
 *    before it was rewritten, so a change of the triangulation's numbering or neighbor order is caught as well as a
 *    change of its triangles: [Skeleton] and the narrow-island beads walk the slots in order, and their output follows
 *    it.
 *
 * Each reference has a control it must catch: one edge flipped (the property), one triangle dropped (coverage), one
 * neighbor changed (the hash). And the memory the triangulation allocates is bounded per point, with a control that
 * boxes the points.
 */
class DelaunayTest : StringSpec({
    val cases = DelaunayCases.all()

    "the cases cover the degenerate inputs" {
        // absence probed: the generator is required to produce each kind
        for (kind in listOf("empty", "one point", "collinear", "duplicates", "near-duplicates", "grid", "circle", "hole", "large"))
            cases.any { kind in it.name } shouldBe true
    }

    "every real triangle is counter-clockwise and has no input point inside its circumcircle" {
        for (c in cases) {
            val dt = Delaunay(c.xs, c.ys)
            val tris = realTriangles(dt)
            withClue(c.name) {
                clockwise(tris, c.xs, c.ys) shouldBe 0
                circleViolations(tris, c.xs, c.ys) shouldBe 0
            }
        }
    }

    "the triangles tile the super-triangle, every distinct point a vertex once; the real ones cover the convex hull" {
        val failures = ArrayList<String>()
        for (c in cases) {
            val dt = Delaunay(c.xs, c.ys)
            val all = allTriangles(dt)
            val px = dt.px; val py = dt.py; val n = c.xs.size
            if (clockwise(all, px, py) != 0) failures += "${c.name}: a triangle not counter-clockwise"
            if (twiceArea(all, px, py) != orient(px, py, n, n + 1, n + 2)) failures += "${c.name}: the triangles do not tile the super-triangle"
            if (unusedOrRepeated(all.filter { it < n }.toIntArray(), c.xs, c.ys) != 0) failures += "${c.name}: a point unused or used twice"
            val real = twiceArea(realTriangles(dt), c.xs, c.ys); val hull = twiceHullArea(c.xs, c.ys)
            val short = c.name in DelaunayCases.hullShort
            if (if (short) real >= hull else real != hull) failures += "${c.name}: real triangles $real, hull $hull (twice the area, µm²)"
        }
        failures shouldBe emptyList()
    }

    "neighbors are mutual: the triangle across each edge has the same edge reversed, and names this one back" {
        for (c in cases) {
            val dt = Delaunay(c.xs, c.ys)
            var bad = 0
            for (t in 0 until dt.triangleCount) {
                if (!dt.isAlive(t)) continue
                for (i in 0 until 3) {
                    val o = dt.nb(t, i)
                    if (o < 0) continue
                    val a = dt.v(t, (i + 1) % 3); val b = dt.v(t, (i + 2) % 3)
                    val j = (0 until 3).firstOrNull { dt.v(o, (it + 1) % 3) == b && dt.v(o, (it + 2) % 3) == a }
                    if (!dt.isAlive(o) || j == null || dt.nb(o, j) != t) bad++
                }
            }
            withClue(c.name) { bad shouldBe 0 }
        }
    }

    "the output is the boxed implementation's, slot for slot" {
        val pinned = DelaunayCases.pinnedHashes
        pinned.size shouldBe cases.size
        for (c in cases) withClue(c.name) { hex(outputHash(Delaunay(c.xs, c.ys))) shouldBe pinned[c.name] }
    }

    "the triangulation allocates at most 300 bytes a point" {
        // Measured here: 114 bytes a point flat, 2,893 with the hash sets, maps and boxed lists it replaced (that one run
        // against this test and seen to fail it); on the 3DBenchy's 240 layers sampled every 100 µm (474,545 points), about
        // 130 against 1,890. The bound is plymeld's choice between the two.
        val mx = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val tid = Thread.currentThread().threadId()
        fun allocated(f: () -> Unit): Long { val b0 = mx.getThreadAllocatedBytes(tid); f(); return mx.getThreadAllocatedBytes(tid) - b0 }
        // points in general position: four on one circle (a grid's squares, an axis-parallel outline's samples) take the
        // exact in-circle test, whose big integers allocate for any layout, so those inputs would measure the predicate
        val r = java.util.Random(13)
        val xs = LongArray(20_000) { (r.nextDouble() * 200_000).toLong() }; val ys = LongArray(20_000) { (r.nextDouble() * 200_000).toLong() }
        val points = xs.size
        val flat = allocated { Delaunay(xs, ys) }
        println("Delaunay: ${flat / points} bytes allocated a point over $points points")
        (flat <= 300L * points) shouldBe true
        // the meter sees the triangulation's own copies of the coordinates (16 bytes a point) ...
        (flat >= 16L * points) shouldBe true
        // ... and control: it sees an allocation of 8 MB as at least that
        var sink = 0L
        (allocated { sink += LongArray(1_000_000).size } >= 8_000_000L) shouldBe true
        sink shouldBe 1_000_000L
    }

    "controls: an edge flipped breaks the property, a triangle dropped breaks coverage, a neighbor changed breaks the hash" {
        val c = cases.first { it.name == "random 100" }
        val dt = Delaunay(c.xs, c.ys)
        val tris = realTriangles(dt)
        // flip the first interior edge whose quadrilateral is convex: same area, same vertices, no longer Delaunay
        val flipped = flipOneEdge(tris, c.xs, c.ys)
        clockwise(flipped, c.xs, c.ys) shouldBe 0
        twiceArea(flipped, c.xs, c.ys) shouldBe twiceHullArea(c.xs, c.ys)
        (circleViolations(flipped, c.xs, c.ys) > 0) shouldBe true
        // drop one triangle
        val dropped = tris.copyOf(tris.size - 3)
        (twiceArea(dropped, c.xs, c.ys) == twiceHullArea(c.xs, c.ys)) shouldBe false
        // one neighbor changed in the hashed output
        (outputHash(dt, tamper = true) == outputHash(dt)) shouldBe false
    }
}) {
    companion object {
        /** The real triangles (alive, no super-triangle vertex) as vertex triples, 3 ints a triangle. */
        fun realTriangles(dt: Delaunay): IntArray {
            val out = ArrayList<Int>()
            for (t in 0 until dt.triangleCount) {
                if (!dt.isAlive(t) || dt.isSuper(t)) continue
                for (i in 0 until 3) out.add(dt.v(t, i))
            }
            return out.toIntArray()
        }

        /** Every alive triangle, the super-triangle's included, as vertex triples. */
        fun allTriangles(dt: Delaunay): IntArray {
            val out = ArrayList<Int>()
            for (t in 0 until dt.triangleCount) if (dt.isAlive(t)) for (i in 0 until 3) out.add(dt.v(t, i))
            return out.toIntArray()
        }

        fun orient(xs: LongArray, ys: LongArray, a: Int, b: Int, c: Int): Long =
            Math.subtractExact(
                Math.multiplyExact(xs[b] - xs[a], ys[c] - ys[a]),
                Math.multiplyExact(ys[b] - ys[a], xs[c] - xs[a]),
            )

        /** Triangles that are clockwise or flat. */
        fun clockwise(tris: IntArray, xs: LongArray, ys: LongArray): Int =
            (0 until tris.size / 3).count { orient(xs, ys, tris[3 * it], tris[3 * it + 1], tris[3 * it + 2]) <= 0 }

        /**
         * The sign of the in-circle determinant: > 0 when d lies strictly inside the circumcircle of the counter-clockwise
         * triangle (a, b, c). Doubles where the result is far from zero (a margin of 1e-10 of the terms' magnitudes, far
         * wider than their rounding), exact integers otherwise.
         */
        fun inCircle(xs: LongArray, ys: LongArray, a: Int, b: Int, c: Int, d: Int): Int {
            val m = arrayOf(a, b, c).map { longArrayOf(xs[it] - xs[d], ys[it] - ys[d]) }
            val f = m.map { (x, y) -> doubleArrayOf(x.toDouble(), y.toDouble(), x.toDouble() * x + y.toDouble() * y) }
            fun minor(i: Int, j: Int) = f[i][0] * f[j][1] - f[i][1] * f[j][0]
            val det = f[0][2] * minor(1, 2) + f[1][2] * minor(2, 0) + f[2][2] * minor(0, 1)
            val mag = f.sumOf { it[2] } * f.sumOf { it[2] }
            if (Math.abs(det) > 1e-10 * mag) return if (det > 0) 1 else -1
            val g = m.map { (x, y) -> val bx = BigInteger.valueOf(x); val by = BigInteger.valueOf(y); arrayOf(bx, by, bx * bx + by * by) }
            fun bigMinor(i: Int, j: Int) = g[i][0] * g[j][1] - g[i][1] * g[j][0]
            return (g[0][2] * bigMinor(1, 2) + g[1][2] * bigMinor(2, 0) + g[2][2] * bigMinor(0, 1)).signum()
        }

        /** (triangle, point) pairs with the point strictly inside the triangle's circumcircle: every point, every triangle. */
        fun circleViolations(tris: IntArray, xs: LongArray, ys: LongArray): Int {
            var bad = 0
            for (t in 0 until tris.size / 3) {
                val a = tris[3 * t]; val b = tris[3 * t + 1]; val c = tris[3 * t + 2]
                // a cheap bound first: the circumcircle's box, from the circumcenter in doubles, widened
                val ax = xs[a].toDouble(); val ay = ys[a].toDouble()
                val bx = xs[b] - ax; val by = ys[b] - ay; val qx = xs[c] - ax; val qy = ys[c] - ay
                val den = 2 * (bx * qy - by * qx)
                val ux = (qy * (bx * bx + by * by) - by * (qx * qx + qy * qy)) / den
                val uy = (bx * (qx * qx + qy * qy) - qx * (bx * bx + by * by)) / den
                val r = Math.hypot(ux, uy) * (1 + 1e-9) + 2
                for (p in xs.indices) {
                    if (Math.abs(xs[p] - (ax + ux)) > r || Math.abs(ys[p] - (ay + uy)) > r) continue
                    if (inCircle(xs, ys, a, b, c, p) > 0) bad++
                }
            }
            return bad
        }

        /** Twice the triangles' total area (exact). */
        fun twiceArea(tris: IntArray, xs: LongArray, ys: LongArray): Long =
            (0 until tris.size / 3).sumOf { orient(xs, ys, tris[3 * it], tris[3 * it + 1], tris[3 * it + 2]) }

        /** Twice the convex hull's area (exact): Andrew's monotone chain over the distinct points. */
        fun twiceHullArea(xs: LongArray, ys: LongArray): Long {
            val pts = xs.indices.map { xs[it] to ys[it] }.distinct().sortedWith(compareBy({ it.first }, { it.second }))
            if (pts.size < 3) return 0
            fun cross(o: Pair<Long, Long>, a: Pair<Long, Long>, b: Pair<Long, Long>) =
                (a.first - o.first) * (b.second - o.second) - (a.second - o.second) * (b.first - o.first)
            val hull = ArrayList<Pair<Long, Long>>()
            for (pass in 0 until 2) {
                val start = hull.size
                for (p in if (pass == 0) pts else pts.asReversed()) {
                    while (hull.size >= start + 2 && cross(hull[hull.size - 2], hull[hull.size - 1], p) <= 0) hull.removeAt(hull.size - 1)
                    hull.add(p)
                }
                hull.removeAt(hull.size - 1)
            }
            var s = 0L
            for (i in hull.indices) { val p = hull[i]; val q = hull[(i + 1) % hull.size]; s += p.first * q.second - q.first * p.second }
            return s
        }

        /** Distinct input locations that no real triangle uses, plus locations used under more than one input index. */
        fun unusedOrRepeated(tris: IntArray, xs: LongArray, ys: LongArray): Int {
            val idsAt = HashMap<Pair<Long, Long>, MutableSet<Int>>()
            for (v in tris) idsAt.getOrPut(xs[v] to ys[v]) { HashSet() }.add(v)
            val distinct = xs.indices.map { xs[it] to ys[it] }.toSet()
            return distinct.count { it !in idsAt } + idsAt.values.count { it.size > 1 }
        }

        /** The triangles with the first interior edge whose quadrilateral is convex flipped to its other diagonal. */
        fun flipOneEdge(tris: IntArray, xs: LongArray, ys: LongArray): IntArray {
            val m = tris.size / 3
            for (t in 0 until m) for (i in 0 until 3) {
                val a = tris[3 * t + (i + 1) % 3]; val b = tris[3 * t + (i + 2) % 3]; val c = tris[3 * t + i]
                for (u in t + 1 until m) for (j in 0 until 3) {
                    if (tris[3 * u + (j + 1) % 3] != b || tris[3 * u + (j + 2) % 3] != a) continue
                    val d = tris[3 * u + j]
                    // convex: the new diagonal c-d separates a and b
                    if (orient(xs, ys, c, a, d) <= 0 || orient(xs, ys, d, b, c) <= 0) continue
                    val out = tris.copyOf()
                    out[3 * t] = c; out[3 * t + 1] = a; out[3 * t + 2] = d
                    out[3 * u] = d; out[3 * u + 1] = b; out[3 * u + 2] = c
                    return out
                }
            }
            error("no flippable edge")
        }

        /** FNV-1a over the whole output: the slot count, then each slot's liveness, vertices and neighbors. */
        fun outputHash(dt: Delaunay, tamper: Boolean = false): Long {
            var h = -0x340d631b7bdddcdbL
            fun mix(v: Long) { h = (h xor v) * 0x100000001b3L }
            mix(dt.triangleCount.toLong())
            var tampered = !tamper
            for (t in 0 until dt.triangleCount) {
                if (!dt.isAlive(t)) { mix(0); continue }
                mix(1)
                for (i in 0 until 3) mix(dt.v(t, i).toLong())
                for (i in 0 until 3) {
                    var o = dt.nb(t, i).toLong()
                    if (!tampered && o >= 0) { o += 1; tampered = true }
                    mix(o)
                }
            }
            return h
        }

        fun hex(h: Long) = String.format("%016x", h)
    }
}

/** The inputs: deterministic (seeded), each named for what it exercises. */
object DelaunayCases {
    class Case(val name: String, val xs: LongArray, val ys: LongArray)

    private fun case(name: String, pts: List<Pair<Long, Long>>) =
        Case(name, LongArray(pts.size) { pts[it].first }, LongArray(pts.size) { pts[it].second })

    private fun random(seed: Long, n: Int, w: Long, h: Long = w): List<Pair<Long, Long>> {
        val r = java.util.Random(seed)
        return List(n) { (r.nextDouble() * w).toLong() to (r.nextDouble() * h).toLong() }
    }

    /** A ring's outline sampled every [step] µm as [Skeleton] samples it: each edge cut into equal parts, start included. */
    private fun sampled(ring: List<Pair<Long, Long>>, step: Long): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        for (i in ring.indices) {
            val (ax, ay) = ring[i]; val (bx, by) = ring[(i + 1) % ring.size]
            val k = maxOf(1, Math.ceil(Math.hypot((bx - ax).toDouble(), (by - ay).toDouble()) / step).toInt())
            for (s in 0 until k) out.add(ax + Math.round((bx - ax) * s.toDouble() / k) to ay + Math.round((by - ay) * s.toDouble() / k))
        }
        return out
    }

    private fun rect(x: Long, y: Long, w: Long, h: Long, ccw: Boolean = true): List<Pair<Long, Long>> {
        val r = listOf(x to y, x + w to y, x + w to y + h, x to y + h)
        return if (ccw) r else r.asReversed()
    }

    fun all(): List<Case> {
        val out = ArrayList<Case>()
        out += case("empty", emptyList())
        out += case("one point", listOf(5L to 7L))
        out += case("two points", listOf(0L to 0L, 1000L to 300L))
        out += case("three points", listOf(0L to 0L, 1000L to 0L, 0L to 1000L))
        out += case("three points clockwise", listOf(0L to 0L, 0L to 1000L, 1000L to 0L))
        out += case("collinear three", listOf(0L to 0L, 500L to 500L, 1000L to 1000L))
        for (n in listOf(10, 100, 1000)) out += case("random $n", random(1000L + n, n, 50_000))
        out += case("random 500 in a 60 µm box (duplicates and near-duplicates)", random(7, 500, 60))
        out += case("random 400, large coordinates", random(8, 400, 30_000_000))
        out += case("random 300 in a thin strip", random(9, 300, 40_000, 40))
        run {
            val r = java.util.Random(10)
            out += case("collinear horizontal", List(200) { (r.nextInt(100_000)).toLong() to 2_500L })
            out += case("collinear diagonal", List(200) { val t = r.nextInt(5_000).toLong(); 7 * t to 3 * t })
        }
        run {
            val base = random(11, 200, 20_000)
            val r = java.util.Random(12)
            val all = (base + base + base).toMutableList().also { java.util.Collections.shuffle(it, r) }
            out += case("duplicates, each point three times", all)
            out += case("near-duplicates, each point with one 1 µm away", base.flatMap { (x, y) -> listOf(x to y, x + 1 to y) })
        }
        out += case("grid 30 x 30, 100 µm", (0 until 900).map { (it % 30) * 100L to (it / 30) * 100L })
        out += case("grid 12 x 12 with a near-duplicate per row", (0 until 144).map { (it % 12) * 250L to (it / 12) * 250L } +
            (0 until 12).map { 1L to it * 250L + 1 })
        out += case("circle 360 points, r 10 mm", (0 until 360).map {
            val a = Math.toRadians(it.toDouble()); Math.round(10_000 * Math.cos(a)) to Math.round(10_000 * Math.sin(a))
        })
        out += case("circle of every integer point at r 5525 µm (180 points exactly cocircular)", pythagoreanCircle())
        out += case("square with a square hole, sampled every 100 µm",
            sampled(rect(0, 0, 20_000, 20_000), 100) + sampled(rect(6_000, 7_000, 8_000, 5_000, ccw = false), 100))
        out += case("two islands with holes, sampled every 100 µm",
            sampled(listOf(0L to 0L, 15_000L to 0L, 15_000L to 4_000L, 4_000L to 4_000L, 4_000L to 12_000L, 0L to 12_000L), 100) +
                sampled(rect(1_000, 1_000, 2_000, 1_500, ccw = false), 100) +
                sampled(rect(20_000, 0, 9_000, 9_000), 100) + sampled(rect(22_000, 2_000, 5_000, 5_000, ccw = false), 100))
        run {
            // a narrow strip, 0.3 to 1.5 mm wide over 30 mm, sampled every 100 µm: long collinear runs side by side
            val n = 300; val ring = ArrayList<Pair<Long, Long>>()
            for (i in 0..n) { val x = 30_000.0 * i / n; ring.add(Math.round(x) to -Math.round(150 + 600 * Math.sin(Math.PI * x / 30_000))) }
            for (i in n downTo 0) { val x = 30_000.0 * i / n; ring.add(Math.round(x) to Math.round(150 + 600 * Math.sin(Math.PI * x / 30_000))) }
            out += case("narrow strip outline, sampled every 100 µm", sampled(ring, 100))
        }
        return out
    }

    /** The integer points on the circle x² + y² = 5525² (5525 = 5² · 13 · 17 has many representations), all 4-way cocircular. */
    private fun pythagoreanCircle(): List<Pair<Long, Long>> {
        val r = 5525L; val out = ArrayList<Pair<Long, Long>>()
        for (x in -r..r) {
            val y2 = r * r - x * x
            val y = Math.round(Math.sqrt(y2.toDouble()))
            if (y * y != y2) continue
            out.add(x to y); if (y != 0L) out.add(x to -y)
        }
        return out
    }

    /**
     * The cases whose real triangles fall short of the convex hull: each has hull points nearly in line (a strip 40 µm
     * thin, points 1 µm beside a hull point), and a triangle of three of them has a circumcircle so large it reaches a
     * super-triangle vertex, so that sliver stays with the super-triangle's triangles. A property of the finite
     * super-triangle ([Delaunay]'s 20 times the points' extent), kept as it is. The triangles still tile the
     * super-triangle in these cases (checked).
     */
    val hullShort = setOf(
        "random 300 in a thin strip",
        "near-duplicates, each point with one 1 µm away",
        "grid 12 x 12 with a near-duplicate per row",
    )

    /**
     * Each case's output hash ([DelaunayTest.outputHash]), captured once from the boxed implementation this one replaced
     * (hash sets, maps and boxed lists per insert; plymeld at a60e68d), before the flat rewrite.
     */
    val pinnedHashes: Map<String, String> = mapOf(
        "empty" to "74f3c8665d00118d",
        "one point" to "6a8a1bc8713addc2",
        "two points" to "07f2686e53d99827",
        "three points" to "918c8d4be00dddda",
        "three points clockwise" to "1dbf561acba24f64",
        "collinear three" to "27df607961566556",
        "random 10" to "d5720c7cdc0c2c2d",
        "random 100" to "dfdf9c301957547f",
        "random 1000" to "28b3dea9d221edd7",
        "random 500 in a 60 µm box (duplicates and near-duplicates)" to "0084858e31dcb772",
        "random 400, large coordinates" to "5035cebcb0686389",
        "random 300 in a thin strip" to "762ace9fee29cf5f",
        "collinear horizontal" to "f227c7158f30e9fe",
        "collinear diagonal" to "fbdd2d4b4eadcad5",
        "duplicates, each point three times" to "7b576e984e0740f5",
        "near-duplicates, each point with one 1 µm away" to "08af7a90ad3d6d51",
        "grid 30 x 30, 100 µm" to "0a45b6008cb8d6ad",
        "grid 12 x 12 with a near-duplicate per row" to "36b8eb62d7a7bca5",
        "circle 360 points, r 10 mm" to "d9d948a0d1ff214e",
        "circle of every integer point at r 5525 µm (180 points exactly cocircular)" to "200a81fc07641d87",
        "square with a square hole, sampled every 100 µm" to "1e332af948dc4cd6",
        "two islands with holes, sampled every 100 µm" to "4cde9ab560cda65d",
        "narrow strip outline, sampled every 100 µm" to "e9b86ce43f3196ca",
    )
}
