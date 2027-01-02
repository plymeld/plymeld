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

    "each change purges at least its volume: length >= volume / (width x height), and less than one line more than needed" {
        for (i in 0..t.top) {
            val l = t.layer(i, changes[i])
            l.purges.size shouldBe changes[i]
            for (g in l.purges) {
                val mm = g.sumOf(::len)
                mm shouldBeGreaterThanOrEqual 30.0 / (0.4 * 0.2)            // model-free: a bead is at most w x h in section
                val bead = 0.2 * (0.4 - 0.2 * (1 - Math.PI / 4))
                (mm * bead) shouldBeGreaterThanOrEqual 30.0
                (mm * bead - 30.0) shouldBeLessThan (35.0 - 0.8) * bead      // under one more line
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
            val ranges = (l.purges + l.base.filter { !it.closed }.map(::listOf)).map { g -> g.flatMap { p -> (0 until p.xy.size / 2).map { p.xy[2 * it + 1] } }.let { it.min()..it.max() } }
            for (a in ranges.indices) for (b in a + 1 until ranges.size) (ranges[a].last < ranges[b].first || ranges[b].last < ranges[a].first) shouldBe true
        }
    }

    "a layer without a change keeps the (banded) tower going: wall and lines in every band" {
        val l = t.layer(5, 0)
        l.purges.size shouldBe 0
        l.base.count { !it.closed } shouldBe 3                             // 3 bands (the most changes on a layer)
        len(l.base.single { it.closed }) shouldBeGreaterThanOrEqual 2 * (35.0 - 0.4)
        // and it stops after the last change
        t.top shouldBe 14
        shouldThrow<IllegalArgumentException> { t.layer(15, 0) }
    }

    // ---- compact layout: 0.08 mm layers and a 0.28 mm max gap (TEST VALUES) ----
    val tops8 = LongArray(120) { 80L * (it + 1) }
    val changes8 = IntArray(120) { if (it % 7 == 0) 2 else if (it % 5 == 0) 1 else 0 }.also { it[119] = 1 }
    val compact = PurgeTower(165_000, 204_365, 35_000, 30.0, 400, 4_070, changes8, tops8, compact = true, maxGapUm = 280, fillAngleDeg = 45.0, wallOverlap = 0.25)
    val banded = PurgeTower(165_000, 204_365, 35_000, 30.0, 400, 4_070, changes8, tops8, fillAngleDeg = 45.0, wallOverlap = 0.25)
    fun bead(p: ToolPath) = p.heightUm / 1000.0 * (0.4 - p.heightUm / 1000.0 * (1 - Math.PI / 4))

    "every purge lands on solid laid under it, and the lines over ribs are bridges; control: a layer of ribs is under some layer" {
        for (layout in listOf(compact to changes8, banded to changes8, t to changes)) {
            val (tower, ch) = layout
            // by band (the depth shared by the most changes on a layer): how far from its front edge the last layer printed there is solid
            val bands = ch.max(); val depth = (tower.depthUm - 800) / bands
            val solid = LongArray(bands) { Long.MAX_VALUE / 2 }
            var overRibs = 0
            for (i in 0..tower.top) {
                val l = tower.layer(i, ch[i])
                fun ys(p: ToolPath) = (0 until p.xy.size / 2).map { p.xy[2 * it + 1] - 204_365 - 400 }
                val now = HashMap<Int, Long>()
                for (p in l.base + l.purges.flatten()) {
                    if (p.closed) continue
                    val k = ((ys(p).min() + ys(p).max()) / 2 / depth).toInt()
                    // solid: lines beside one another, covering all of what they lie across; ribs cover a small part of it
                    val wide = (0 until p.xy.size / 2).map { p.xy[2 * it] }.let { it.max() - it.min() } + p.widthUm
                    if (len(p) * 1000 * p.widthUm > 0.7 * wide * (ys(p).max() - ys(p).min() + p.widthUm)) {
                        val reach = ys(p).max() - k * depth
                        if (p.feature == plymeld.core.Feature.TOWER) (reach <= solid[k] + 200) shouldBe true else { overRibs++; (reach > solid[k]) shouldBe true }
                        now[k] = maxOf(now[k] ?: 0, reach)
                    } else now.putIfAbsent(k, 0)
                }
                for ((k, r) in now) solid[k] = r
            }
            (overRibs > 0) shouldBe true
        }
    }

    "compact: between two changes the tower is laid as few times as the gap allows, the last of them as far under the next as it may be: a purge after a gap is thick and on few lines" {
        // one change every 5th 0.08 mm layer, gaps up to 0.28 mm: one layer of ribs between, right over the purge, the next purge 0.24 mm or more thick
        val c = IntArray(41) { if (it % 5 == 0) 1 else 0 }
        val ts = LongArray(41) { 80L * (it + 1) }
        val tw = PurgeTower(165_000, 204_365, 15_000, 20.0, 400, 2_000, c, ts, compact = true, maxGapUm = 280, fillAngleDeg = 45.0, wallOverlap = 0.25)
        for (i in 5..40 step 5) tw.layer(i, 1).purges.single().first().heightUm shouldBe 240L
        for (i in 1..40) (tw.layer(i, c[i]).let { it.base + it.purges.flatten() }.isNotEmpty()) shouldBe (i % 5 == 0 || i % 5 == 2)
    }

    "compact: each change still purges its volume, counting the wall it prints first, at the height actually printed" {
        for (i in 0..compact.top) for (g in compact.layer(i, changes8[i]).purges) {
            val mm3 = g.sumOf { len(it) * bead(it) }
            mm3 shouldBeGreaterThanOrEqual 30.0
        }
    }

    "compact: every tower path lands on something printed earlier under it (or the bed), never over a gap above 0.28 mm" {
        class Printed(val y: LongRange, val z: Long)
        val done = ArrayList<Printed>()
        for (i in 0..compact.top) {
            val l = compact.layer(i, changes8[i])
            for (p in l.base + l.purges.flatten()) {
                p.heightUm shouldBeLessThan_ 280
                val bottom = tops8[i] - p.heightUm
                val ys = (0 until p.xy.size / 2).map { p.xy[2 * it + 1] }
                val y = if (p.closed) ys.min()..ys.max() else ys.min()..ys.max()
                // the wall's bottom must meet an earlier wall; a band's bottom an earlier print over the same Y
                val supported = bottom == 0L || done.any { d -> d.z == bottom && d.y.first <= y.last && y.first <= d.y.last }
                if (!supported) error("layer $i: ${p.feature} at y ${y.first / 1e3}..${y.last / 1e3} starts at z ${bottom / 1e3} with nothing printed there")
            }
            for (p in l.base + l.purges.flatten()) { val ys = (0 until p.xy.size / 2).map { p.xy[2 * it + 1] }; done += Printed(ys.min()..ys.max(), tops8[i]) }
        }
    }

    "compact: fewer tower visits and less plastic than banded for the same changes (control: banded visits every layer)" {
        fun stats(t: PurgeTower): Pair<Int, Double> {
            var visits = 0; var mm3 = 0.0
            for (i in 0..t.top) { val l = t.layer(i, changes8[i]); val ps = l.base + l.purges.flatten(); if (ps.isNotEmpty()) visits++; mm3 += ps.sumOf { len(it) * bead(it) } }
            return visits to mm3
        }
        val (vc, mc) = stats(compact); val (vb, mb) = stats(banded)
        println("  tower visits compact %d vs banded %d of %d layers; plastic %.0f vs %.0f mm3".format(Locale.ROOT, vc, vb, compact.top + 1, mc, mb))
        vb shouldBe banded.top + 1
        (vc < vb) shouldBe true
        (mc < mb) shouldBe true
    }

    "the first layer is solid wall to wall even where its purge needs fewer lines than the band holds (a thicker first layer); control: the layer above is not" {
        // a 0.28 mm first layer under 0.08 mm layers: the band is sized for the thin layers' purge, the first layer's takes far fewer lines
        val tops = LongArray(60) { 280L + 80L * it }
        val changes = IntArray(60) { 1 }
        for (compactLayout in listOf(true, false)) {
            val t = PurgeTower.square(165_000, 165_000, 20.0, 400, 4_070, changes, tops, compact = compactLayout, maxGapUm = 280, fillAngleDeg = 45.0, wallOverlap = 0.25)
            /** The share of the tower's outline its lines' plastic covers on layer [i]: their length times their spacing. */
            fun filled(t: PurgeTower, i: Int, n: Int): Double = t.layer(i, n).let { l -> (l.base + l.purges.flatten()).sumOf { len(it) * (it.widthUm - it.heightUm * (1 - Math.PI / 4)) / 1000.0 } } / (t.widthUm / 1000.0 * t.depthUm / 1000.0)
            println("  first layer: %.3f of the tower filled".format(Locale.ROOT, filled(t, 0, 1)))
            (20.0 / 0.28 < 0.6 * t.widthUm / 1000.0 * t.depthUm / 1000.0) shouldBe true      // the case: the purge alone leaves much of the band empty
            (filled(t, 0, 1) in 0.97..1.03) shouldBe true                                     // the first layer: wall to wall
            val sparseAbove = PurgeTower.square(165_000, 165_000, 20.0, 400, 4_070, IntArray(60) { if (it == 0) 1 else 0 }.also { it[59] = 1 }, tops, compact = false, fillAngleDeg = 45.0, wallOverlap = 0.25)
            (filled(sparseAbove, 1, 0) < 0.6) shouldBe true                                   // control: a layer without a change is ribs, not solid
        }
    }

    "square: the smallest width whose depth is no greater; control: the 35 mm setting is far from square" {
        val sq = PurgeTower.square(165_000, 204_365, 30.0, 400, 4_070, changes8, tops8, compact = true, maxGapUm = 280, fillAngleDeg = 45.0, wallOverlap = 0.25)
        (sq.depthUm <= sq.widthUm) shouldBe true
        val narrower = PurgeTower(165_000, 204_365, sq.widthUm - 1, 30.0, 400, 4_070, changes8, tops8, compact = true, maxGapUm = 280, fillAngleDeg = 45.0, wallOverlap = 0.25)
        (narrower.depthUm > narrower.widthUm) shouldBe true
        (sq.widthUm - sq.depthUm < 1_000) shouldBe true                 // within about two purge lines of square
        (Math.abs(compact.widthUm - compact.depthUm) > 5_000) shouldBe true
    }
})

private infix fun Long.shouldBeLessThan_(limit: Long) { if (this > limit) error("$this exceeds $limit") }
