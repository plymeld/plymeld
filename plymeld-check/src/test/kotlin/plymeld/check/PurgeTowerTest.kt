package plymeld.check

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import plymeld.core.PurgeTower
import plymeld.core.ToolPath
import java.util.Locale

private fun len(p: ToolPath): Double { var l = 0.0; val m = p.xy.size / 2; val segs = if (p.closed) m else m - 1
    for (k in 0 until segs) { val j = (k + 1) % m; l += Math.hypot((p.xy[2 * j] - p.xy[2 * k]).toDouble(), (p.xy[2 * j + 1] - p.xy[2 * k + 1]).toDouble()) }; return l / 1000.0 }

/** Multi-color step 4: the purge tower's geometry (TEST VALUES: a 30 mm³ purge, a tower 35 mm wide). */
class PurgeTowerTest : StringSpec({
    val tops = LongArray(20) { 200L * (it + 1) }                    // 0.2 mm layers
    val changes = IntArray(20) { if (it < 15) (if (it % 3 == 0) 3 else 1) else 0 }.also { it[5] = 0 }
    val t = PurgeTower(165_000, 204_365, 35_000, 30.0, 400, 4_070, changes, tops, fillAngleDeg = 45.0, wallOverlap = 0.25)

    "each change purges at least its volume: length >= volume / (width x height), and no more over than one line and a strip at its band's end too narrow for a rib" {
        for (i in 0..t.top) {
            val l = t.layer(i, changes[i])
            l.purges.size shouldBe changes[i]
            for (g in l.purges) {
                // the wall it lays and its solid, one path or two from one point; not the ribs beyond
                val mm = g.filter { it.closed || it.xy[0] == g[0].xy[0] && it.xy[1] == g[0].xy[1] }.sumOf(::len)
                mm shouldBeGreaterThanOrEqual 30.0 / (0.4 * 0.2)            // model-free: a bead is at most w x h in section
                val bead = 0.2 * (0.4 - 0.2 * (1 - Math.PI / 4))
                (mm * bead) shouldBeGreaterThanOrEqual 30.0
                (mm * bead - 30.0) shouldBeLessThan (1 + 2 * 0.4 / plymeld.core.Walls.spacing(400, 200) * 1000) * (35.0 - 0.8) * bead
            }
        }
        println("  tower: %.1f x %.1f mm, top layer %d; one purge = %.0f mm".format(Locale.ROOT, 35.0, t.depthUm / 1000.0, t.top, len(t.layer(1, 1).purges[0].first())))
    }

    "every tower path stays inside the footprint, and bands do not overlap" {
        for (i in 0..t.top) {
            val l = t.layer(i, changes[i])
            val all = l.base + l.purges.flatten()
            for (p in all) for (k in 0 until p.xy.size / 2) {
                (p.xy[2 * k] in 165_000L..200_000L) shouldBe true
                (p.xy[2 * k + 1] in 204_365L..(204_365L + t.depthUm)) shouldBe true
            }
            // (a purge, one path or two, is one band's)
            val ranges = (l.purges.map { g -> g.filter { !it.closed } } + l.base.filter { !it.closed }.map(::listOf)).map { g -> g.flatMap { p -> (0 until p.xy.size / 2).map { p.xy[2 * it + 1] } }.let { it.min()..it.max() } }
            for (a in ranges.indices) for (b in a + 1 until ranges.size) (ranges[a].last < ranges[b].first || ranges[b].last < ranges[a].first) shouldBe true
        }
    }

    "a layer without a change keeps the tower going: its wall, and ribs over all its bands in one path" {
        // changes far apart, so the layer above is no floor of a purge
        val t = PurgeTower(165_000, 204_365, 35_000, 30.0, 400, 4_070, IntArray(20) { if (it == 0 || it == 14) 3 else 0 }, tops, fillAngleDeg = 45.0, wallOverlap = 0.25)
        val l = t.layer(5, 0)
        l.purges.size shouldBe 0
        // one path from the front wall to the back one, across the 3 bands (the most changes on a layer)
        val ribs = l.base.single { !it.closed }; val ys = (0 until ribs.xy.size / 2).map { ribs.xy[2 * it + 1] }
        (ys.min() - 204_365 < 1_000 && 204_365 + t.depthUm - ys.max() < 1_000) shouldBe true
        len(l.base.single { it.closed }) shouldBeGreaterThanOrEqual 2 * (35.0 - 0.4)
        // and it stops after the last change
        t.top shouldBe 14
        shouldThrow<IllegalArgumentException> { t.layer(15, 0) }
    }

    // ---- 0.08 mm layers (TEST VALUES) ----
    val tops8 = LongArray(120) { 80L * (it + 1) }
    val changes8 = IntArray(120) { if (it % 7 == 0) 2 else if (it % 5 == 0) 1 else 0 }.also { it[119] = 1 }
    val thin = PurgeTower(165_000, 204_365, 35_000, 30.0, 400, 4_070, changes8, tops8, fillAngleDeg = 45.0, wallOverlap = 0.25)
    fun bead(p: ToolPath) = p.heightUm / 1000.0 * (0.4 - p.heightUm / 1000.0 * (1 - Math.PI / 4))

    "every purge lands on solid laid under it, and the lines over ribs are bridges; control: a layer of ribs is under some layer" {
        for ((tower, ch) in listOf(thin to changes8, t to changes)) {
            // by band (the depth shared by the most changes on a layer): how far from its front edge the last layer printed there is solid
            val bands = ch.max(); val depth = (tower.depthUm - 800) / bands
            val solid = LongArray(bands) { Long.MAX_VALUE / 2 }
            var overRibs = 0
            for (i in 0..tower.top) {
                val l = tower.layer(i, ch[i])
                fun ys(p: ToolPath) = (0 until p.xy.size / 2).map { p.xy[2 * it + 1] - 204_365 - 400 }
                val now = HashMap<Int, Long>().also { m -> for (k in 0 until bands) m[k] = 0 }
                for (p in l.base + l.purges.flatten()) {
                    if (p.closed) continue
                    val k = ((ys(p).min() + ys(p).max()) / 2 / depth).toInt()
                    // solid: lines beside one another, covering all of what they lie across, or half where a purge is laid from its longest line to one corner; ribs cover a smaller part of it
                    val wide = (0 until p.xy.size / 2).map { p.xy[2 * it] }.let { it.max() - it.min() } + p.widthUm
                    if (len(p) * 1000 * p.widthUm > 0.4 * wide * (ys(p).max() - ys(p).min() + p.widthUm)) {
                        val reach = ys(p).max() - k * depth
                        if (p.feature == plymeld.core.Feature.TOWER) (reach <= solid[k] + 200) shouldBe true else { overRibs++; (reach > solid[k]) shouldBe true }
                        now[k] = maxOf(now.getValue(k), reach)
                    }
                }
                for ((k, r) in now) solid[k] = r
            }
            (overRibs > 0) shouldBe true
        }
    }

    "every layer has the whole tower, each line at the layer's own height, and each change purges its volume, counting the wall it lays" {
        for (i in 0..thin.top) {
            val l = thin.layer(i, changes8[i]); val ps = l.base + l.purges.flatten()
            ps.count { it.closed } shouldBe 1
            for (p in ps) p.heightUm shouldBe 80L
            for (g in l.purges) g.sumOf { len(it) * bead(it) } shouldBeGreaterThanOrEqual 30.0
        }
    }

    "the first layer is solid wall to wall even where its purge needs fewer lines than the band holds (a thicker first layer); control: the layer above is not" {
        // a 0.28 mm first layer under 0.08 mm layers: the band is sized for the thin layers' purge, the first layer's takes far fewer lines
        val tops = LongArray(60) { 280L + 80L * it }
        val changes = IntArray(60) { 1 }
        run {
            val t = PurgeTower.square(165_000, 165_000, 20.0, 400, 4_070, changes, tops, fillAngleDeg = 45.0, wallOverlap = 0.25)
            /** The share of the tower's outline its lines' plastic covers on layer [i]: their length times their spacing. */
            fun filled(t: PurgeTower, i: Int, n: Int): Double = t.layer(i, n).let { l -> (l.base + l.purges.flatten()).sumOf { len(it) * (it.widthUm - it.heightUm * (1 - Math.PI / 4)) / 1000.0 } } / (t.widthUm / 1000.0 * t.depthUm / 1000.0)
            println("  first layer: %.3f of the tower filled".format(Locale.ROOT, filled(t, 0, 1)))
            (20.0 / 0.28 < 0.6 * t.widthUm / 1000.0 * t.depthUm / 1000.0) shouldBe true      // the case: the purge alone leaves much of the band empty
            (filled(t, 0, 1) in 0.97..1.03) shouldBe true                                     // the first layer: wall to wall
            val sparseAbove = PurgeTower.square(165_000, 165_000, 20.0, 400, 4_070, IntArray(60) { if (it == 0) 1 else 0 }.also { it[59] = 1 }, tops, fillAngleDeg = 45.0, wallOverlap = 0.25)
            (filled(sparseAbove, 1, 0) < 0.6) shouldBe true                                   // control: a layer without a change is ribs, not solid
        }
    }

    "square: the smallest width whose depth is no greater; control: the 35 mm setting is far from square" {
        val sq = PurgeTower.square(165_000, 204_365, 30.0, 400, 4_070, changes8, tops8, fillAngleDeg = 45.0, wallOverlap = 0.25)
        (sq.depthUm <= sq.widthUm) shouldBe true
        val narrower = PurgeTower(165_000, 204_365, sq.widthUm - 1, 30.0, 400, 4_070, changes8, tops8, fillAngleDeg = 45.0, wallOverlap = 0.25)
        (narrower.depthUm > narrower.widthUm) shouldBe true
        (sq.widthUm - sq.depthUm < 1_000) shouldBe true                 // within about two purge lines of square
        (Math.abs(thin.widthUm - thin.depthUm) > 5_000) shouldBe true
    }
})
