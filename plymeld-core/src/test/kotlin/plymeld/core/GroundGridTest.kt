package plymeld.core

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import plymeld.geom.Booleans
import plymeld.geom.Offset
import plymeld.geom.Polygon
import kotlin.random.Random

/**
 * The beads clear of a ground (GroundGrid), on a ring round a hatched disc, whose box takes in every line inside it, and on
 * rings of every size among lines at every angle:
 *  - none said to be clear lies over any of the ground; control: each eight times as wide, some do;
 *  - what is left of the ground is what taking off every bead its box takes in leaves, but for slivers no wider than the
 *    grid's rounding; control: with one bead that meets it left out too, more differs.
 */
class GroundGridTest : StringSpec({
    val tol = 13L
    fun circle(cx: Double, cy: Double, r: Double, n: Int) = Polygon(LongArray(2 * n) { i -> val a = 2 * Math.PI * (i / 2) / n; Math.round(if (i % 2 == 0) cx + r * Math.cos(a) else cy + r * Math.sin(a)) })
    fun ring(cx: Double, cy: Double, r: Double, wide: Double, n: Int) = listOf(circle(cx, cy, r, n), circle(cx, cy, r - wide, n).reversed())
    class Line(val xy: LongArray, val r: Long)
    /** A hatch over the disc of [radius] round (0, 0), at [deg], its lines [step] apart. */
    fun hatch(radius: Double, deg: Double, step: Double, r: Long, pieces: Int = 1): List<Line> { val c = Math.cos(Math.toRadians(deg)); val s = Math.sin(Math.toRadians(deg)); val k = (radius / step).toInt()
        return (-k..k).flatMap { i -> val v = i * step; val u = Math.sqrt(maxOf(0.0, radius * radius - v * v))
            (0 until pieces).map { q -> val a = u * (2.0 * q / pieces - 1); val b = u * (2.0 * (q + 1) / pieces - 1)
                Line(longArrayOf(Math.round(a * c - v * s), Math.round(a * s + v * c), Math.round(b * c - v * s), Math.round(b * s + v * c)), r) } } }
    fun left(ground: List<Polygon>, lines: List<Line>, quick: Boolean) = Walls.BeadCut(ground, tol, 64, quick = quick).also { c ->
        for (l in lines) c.chain(l.xy.size / 2, false, { l.xy[2 * it] }, { l.xy[2 * it + 1] }) { l.r } }.rest()
    fun over(ground: List<Polygon>, l: Line, r: Long): Double { val beads = ArrayList<Polygon>()
        Walls.eachBead(l.xy.size / 2, false, tol, { l.xy[2 * it] }, { l.xy[2 * it + 1] }, { r }, { _, _, _, _, _ -> 2 }) { beads += it!! }
        return Booleans.intersection(ground, beads).sumOf { it.signedAreaMm2() } }

    val rnd = Random(7)
    // (the scattered rings 40 mm apart, each within 18 mm of its place: none over another)
    val cases = linkedMapOf("a ring round a hatched disc" to (ring(0.0, 0.0, 30000.0, 900.0, 400) to hatch(29300.0, 37.0, 408.0, 210, 5)),
        "a ring crossed by its hatch" to (ring(0.0, 0.0, 20000.0, 1300.0, 300) to hatch(19400.0, 45.0, 408.0, 210, 5)))
    repeat(12) { k -> cases["scattered rings $k"] = (0 until 6).flatMap { ring(rnd.nextDouble(-9000.0, 9000.0) + 40000 * it, rnd.nextDouble(-9000.0, 9000.0), rnd.nextDouble(700.0, 9000.0), rnd.nextDouble(150.0, 600.0), 24 + 17 * it) } to
        List(900) { val x = rnd.nextLong(-20000, 220000); val y = rnd.nextLong(-20000, 20000); Line(longArrayOf(x, y, x + rnd.nextLong(-6000, 6000), y + rnd.nextLong(-6000, 6000)), rnd.nextLong(80, 450)) } }

    for ((name, c) in cases) "$name: no bead said to be clear of the ground lies over it, and what is left without them is the same" {
        val (ground, lines) = c; val grid = GroundGrid(ground)
        val clear = lines.filter { !grid.meets(it.xy[0], it.xy[1], it.xy[2], it.xy[3], it.r) }
        println("$name: ${clear.size} of ${lines.size} beads clear")
        clear.size shouldBeGreaterThan lines.size / 5
        withClue("a clear bead over the ground") { clear.count { over(ground, it, it.r) > 0 } shouldBe 0 }
        // control: the same beads, each eight times as wide
        withClue("wider than read") { (clear.count { over(ground, it, 8 * it.r) > 0 } > 0) shouldBe true }
        /** Whether the two differ by more than slivers of the grid's rounding. */
        fun differ(a: List<Polygon>, b: List<Polygon>) = Offset.offset(Booleans.unionPositive(Booleans.difference(a, b) + Booleans.difference(b, a)), -2, Offset.Join.MITER).isNotEmpty()
        val all = left(ground, lines, quick = false)
        withClue("what is left") { differ(all, left(ground, lines, quick = true)) shouldBe false }
        val met = lines.first { over(ground, it, it.r) > 0.01 }
        withClue("a bead that meets the ground left out") { differ(all, left(ground, lines.filter { it !== met }, quick = true)) shouldBe true }
    }
})
