package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.core.check.TowerCheck
import plymeld.model.Entity
import plymeld.model.ObjectSetup
import plymeld.model.PartSetup
import plymeld.model.Values
import plymeld.model.withObjectSetups
import java.util.Locale

/**
 * Every line of the purge tower is held, and the pre-print check's tower rule ([TowerCheck]), both from written g-code. The
 * model: a block in the first filament beside which a small one in each other filament stands at the bottom and again at
 * the top, so between them many layers change no tool and the tower is a wall and ribs, and purging resumes over those. At
 * 0.08 and 0.2 mm layers, on two, three, and four tools, in both layouts, at the purge's own size and widened by
 * side_share.min. Held: the whole of every tower layer's line area lies over the tower's plastic under it or is a bridge
 * between two places that do; the ribs stand on ribs; the purge itself is never a bridge.
 *
 * Controls, a tower written by hand the way one that breaks is laid (ribs along X that take turns from layer to layer,
 * then a layer of purge lines along them): refused, naming the layer; the same lines across ribs in one place, as bridges,
 * pass; not laid as bridges, or past the filament's span, they are refused.
 */
class TowerHeldTest : StringSpec({
    class Sliced(val text: String, val rule: TowerCheck.Rule)
    fun slice(tools: Int, layer: String, unit: Float, vararg extra: Pair<String, Any>): Sliced {
        val names = ('A' until 'A' + tools).map { it.toString() }
        val toolValues = (2..tools).flatMap { t -> listOf(
            "hardware.tool.t$t.machine" to "tm", "hardware.tool.t$t.index" to t.toLong(), "hardware.tool.t$t.bore" to "0.4 mm",
            "hardware.tool.t$t.layer.height.min" to "0.08 mm", "hardware.tool.t$t.layer.height.max" to "0.28 mm",
            "hardware.filament.test-pla-$t.like" to "pla-generic", "hardware.machine.tm.loadout.tool.t$t.filament" to "test-pla-$t") }
        val base = testSetup(
            "hardware.machine.tm.model" to "flashforge-c5", "hardware.machine.tm.build.x" to "256 mm", "hardware.machine.tm.build.y" to "256 mm",
            "hardware.machine.tm.build.z" to "256 mm", "hardware.machine.tm.gcode.start" to "G90", "hardware.machine.tm.firmware.exclude_object" to false,
            "plan.mechanism.purge.tower.x" to Unset, "plan.mechanism.purge.tower.y" to Unset,
            "plan.technique.flat.layer.height" to layer, *toolValues.toTypedArray(), *extra,
            models = listOf(plymeld.config.ModelObject("test", names, (1..tools).toList(), "stack.3mf")))
        val o = base.objects[0]
        val setup = base.withObjectSetups(listOf(ObjectSetup(o.name, o.intent, "spool 1", o.overrides,
            names.mapIndexed { k, n -> PartSetup(n, "spool ${k + 1}", Values(Entity.INTENT, n)) })))
        fun both(a: plymeld.mesh.TriangleSoup, b: plymeld.mesh.TriangleSoup) =
            plymeld.mesh.TriangleSoup(a.coords.copyOf(9 * a.count) + b.coords.copyOf(9 * b.count), a.count + b.count)
        val parts = listOf(testBox(100f, 100f, 0f, 120f, 120f, 10 * unit)) + (1 until tools).map { k ->
            val y = 100f + 7 * (k - 1)
            both(testBox(120f, y, 0f, 126f, y + 6, 2 * unit), testBox(120f, y, 8 * unit, 126f, y + 6, 10 * unit)) }
        val out = java.io.StringWriter()
        plymeld.core.IncrementalSlicer(parts, "test", "stack").slice(setup, out)
        return Sliced(out.toString(), TowerCheck.Rule.of(setup))
    }
    /** The straight printing moves of [feature] in [text]: the layer's top, the ends, and the feed (mm/s). */
    fun moves(text: String, feature: String): List<DoubleArray> {
        val out = ArrayList<DoubleArray>(); var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var f = 0.0; var on = false
        for (l in text.lineSequence()) {
            if (l.startsWith("; FEATURE:") || l.startsWith(";TYPE:")) { on = l.substringAfter(':').trim() == feature; continue }
            if (!l.startsWith("G1 ") && !l.startsWith("G0 ")) continue
            val c = l.substringBefore(';').trim().split(' ')
            fun v(k: Char) = c.firstOrNull { it.startsWith(k) }?.substring(1)?.toDouble()
            val nx = v('X') ?: x; val ny = v('Y') ?: y; z = v('Z') ?: z; v('F')?.let { f = it / 60 }
            if (on && (v('E') ?: 0.0) > 0 && (nx != x || ny != y)) out += doubleArrayOf(z, x, y, nx, ny, f)
            x = nx; y = ny
        }
        return out
    }
    /** Every tower line held, a layer of bridges where purging resumes, and each rib over the one under it, at the heights [sparse] without a change. */
    fun held(name: String, s: Sliced, sparse: ClosedFloatingPointRange<Double>) {
        val ls = TowerCheck.read(s.text, s.rule)
        val worst = ls.minBy { it.heldShare }
        println("$name: ${ls.size} tower layers, the least held %.1f %% (z %.2f), the most laid as bridges %.0f %%".format(Locale.ROOT, 100 * worst.heldShare, worst.z, ls.maxOf { 100 * it.bridgedMm2 / it.areaMm2 }))
        (ls.size > 20) shouldBe true
        for (l in ls) if (l.heldShare < 0.999) error("$name: layer at z ${l.z}: ${l.heldShare} held")
        TowerCheck.check(s.text, s.rule) shouldBe emptyList()
        // the case is there: layers of ribs, and bridges over them where purging resumes
        (ls.minOf { it.areaMm2 } < ls.maxOf { it.areaMm2 } / 2) shouldBe true
        (ls.any { it.bridgedMm2 > 0 }) shouldBe true
        // the ribs: lines along Y, the wall's two sides among them, at the same X on every layer without a change
        val byLayer = moves(s.text, "Prime tower").filter { it[1] == it[3] && it[0] in sparse }.groupBy { it[0] }.mapValues { (_, v) -> v.map { it[1] }.toSortedSet().toList() }
        (byLayer.size >= 5) shouldBe true
        (byLayer.values.first().size >= 3) shouldBe true
        byLayer.values.distinct().size shouldBe 1
    }

    "every line of the tower is held, on models with a long stretch without a tool change; purging resumes over a layer of bridges" {
        held("3 tools, 0.08 mm", slice(3, "0.08 mm", 0.5f), 1.4..3.6)
        held("3 tools, 0.08 mm, widened", slice(3, "0.08 mm", 0.5f, "plan.mechanism.purge.tower.side_share.min" to "5"), 1.4..3.6)
        held("3 tools, 0.08 mm, banded", slice(3, "0.08 mm", 0.5f, "plan.mechanism.purge.tower.layout" to "banded"), 1.4..3.6)
        held("2 tools, 0.2 mm", slice(2, "0.2 mm", 1f), 2.7..7.5)
        held("4 tools, 0.2 mm, widened", slice(4, "0.2 mm", 1f, "plan.mechanism.purge.tower.side_share.min" to "3"), 2.7..7.5)
        held("4 tools, 0.2 mm, banded", slice(4, "0.2 mm", 1f, "plan.mechanism.purge.tower.layout" to "banded"), 2.7..7.5)
    }

    "the ribs stand no further apart than the filament bridges, whatever the infill's spacing; control: with a longer span, further" {
        fun ribs(span: String): Int {
            val s = slice(2, "0.2 mm", 1f, "plan.layer.infill.density" to "3%", "hardware.filament.test-pla.bridge.span.max" to span,
                "hardware.filament.test-pla-2.bridge.span.max" to span, "plan.mechanism.purge.tower.side_share.min" to "3")
            TowerCheck.read(s.text, s.rule).all { it.heldShare > 0.999 } shouldBe true
            return moves(s.text, "Prime tower").filter { it[1] == it[3] && it[0] in 4.9..5.1 }.map { it[1] }.distinct().size
        }
        (ribs("3 mm") > ribs("40 mm")) shouldBe true
    }

    "a tower's bridges are laid no faster than the bridge speed, whatever the tower's; control: the rest of it at its own" {
        val t = slice(2, "0.2 mm", 1f, "plan.mechanism.purge.tower.speed" to "150 mm/s").text
        // the test setup's bridge speed is 50 mm/s, as its first layer's
        fun fastest(feature: String) = moves(t, feature).filter { it[0] > 0.3 }.maxOf { it[5] }
        (fastest("Prime tower, bridge") in 1.0..50.01) shouldBe true
        (fastest("Prime tower") > 50.01) shouldBe true
    }

    "the same slice twice is the same file, byte for byte" {
        (slice(3, "0.08 mm", 0.5f).text == slice(3, "0.08 mm", 0.5f).text) shouldBe true
    }

    // ---- towers written by hand: 20 mm square, 0.4 mm lines, 0.2 mm layers ----
    val rule = TowerCheck.Rule(0.2, 40.0, 1.0, 1.0, Math.PI * 1.75 * 1.75 / 4)
    class Hand {
        val out = StringBuilder(); var z = 0.0
        fun layer() { z += 0.2; out.append("G1 Z%.3f\n".format(Locale.ROOT, z)) }
        fun line(feature: String, h: Double, vararg p: Double) {
            out.append("; FEATURE: $feature\n; LINE_WIDTH: 0.4\nG1 X%.3f Y%.3f F9000\n".format(Locale.ROOT, p[0], p[1]))
            for (k in 2 until p.size step 2) out.append("G1 X%.3f Y%.3f E%.5f\n".format(Locale.ROOT, p[k], p[k + 1],
                Math.hypot(p[k] - p[k - 2], p[k + 1] - p[k - 1]) * h * (0.4 - h * (1 - Math.PI / 4)) / (Math.PI * 1.75 * 1.75 / 4)))
        }
        fun wall() = line("Prime tower", 0.2, 0.2, 0.2, 19.8, 0.2, 19.8, 19.8, 0.2, 19.8, 0.2, 0.2)
        fun along(ys: List<Double>, feature: String = "Prime tower", h: Double = 0.2) { for (y in ys) line(feature, h, 0.4, y, 19.6, y) }
        fun across(xs: List<Double>) { for (x in xs) line("Prime tower", 0.2, x, 0.4, x, 19.6) }
    }
    val dense = (0 until 53).map { 0.58 + 0.36 * it }

    "a tower whose ribs take turns and whose purge resumes along them is refused, naming the layer; control: across ribs in one place, as bridges, it passes" {
        val old = Hand().apply {
            layer(); wall(); along(dense)
            repeat(6) { layer(); wall(); along(if (it % 2 == 0) listOf(4.0, 12.0) else listOf(8.0, 16.0)) }
            layer(); wall(); along(dense)
        }.out.toString()
        val p = TowerCheck.check(old, rule)
        println(p)
        p.size shouldBe 1
        p[0] shouldContain "the purge tower's layer at z 1.600 is laid mostly over air"
        p[0] shouldContain "the tower's layer under it, at z 1.400"
        // the ribs over nothing are read too: such a layer's wall is held, its ribs are not
        TowerCheck.read(old, rule).first { Math.abs(it.z - 0.6) < 1e-6 }.let { (it.heldShare > 0.5 && it.heldShare < 0.8) shouldBe true }

        fun fixed(feature: String) = Hand().apply {
            layer(); wall(); along(dense)
            repeat(6) { layer(); wall(); across(listOf(4.0, 8.0, 12.0, 16.0)) }
            layer(); wall(); along(dense, feature)
            layer(); wall(); along(dense)
        }.out.toString()
        TowerCheck.check(fixed("Prime tower, bridge"), rule) shouldBe emptyList()
        TowerCheck.read(fixed("Prime tower, bridge"), rule).all { it.heldShare > 0.999 } shouldBe true
        // not laid as bridges, or spanning further than the filament bridges: refused
        TowerCheck.check(fixed("Prime tower"), rule).single() shouldContain "at z 1.600"
        TowerCheck.check(fixed("Prime tower, bridge"), TowerCheck.Rule(0.2, 2.0, 1.0, 1.0, rule.filamentMm2)).single() shouldContain "at most 2 mm apart"
    }

    "a layer laid as thick as the gap under it lies on the layer before the gap; control: laid thinner, on nothing" {
        fun over(thickMm: Double) = Hand().apply { layer(); wall(); along(dense); layer(); layer(); along(dense, h = thickMm) }.out.toString()
        TowerCheck.check(over(0.4), rule) shouldBe emptyList()
        TowerCheck.check(over(0.2), rule).size shouldBe 1
    }
})
