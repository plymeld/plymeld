package plymeld.check

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import plymeld.core.Feature
import plymeld.core.PurgeTower
import plymeld.core.ToolPath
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
    class Sliced(val text: String, val rule: TowerCheck.Rule, val purgeMm3: Double)
    /**
     * [tools] parts, one a tool: A 20 mm square and 10 [unit] tall, each other one a block beside it over the lowest 2 [unit]
     * and the highest 2; or with [on] (two tools, 0.08 mm layers over a 0.2 mm first), B on the layers it names alone, of 120.
     */
    fun slice(tools: Int, layer: String, unit: Float, vararg extra: Pair<String, Any>, on: ((Int) -> Boolean)? = null): Sliced {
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
        val parts = if (on != null) listOf(testBox(100f, 100f, 0f, 120f, 120f, 9.72f), (0 until 120).filter(on).map { i ->
            testBox(120f, 100f, if (i == 0) 0f else 0.12f + 0.08f * i, 126f, 106f, 0.2f + 0.08f * i) }.reduce(::both))
        else listOf(testBox(100f, 100f, 0f, 120f, 120f, 10 * unit)) + (1 until tools).map { k ->
            val y = 100f + 7 * (k - 1)
            both(testBox(120f, y, 0f, 126f, y + 6, 2 * unit), testBox(120f, y, 8 * unit, 126f, y + 6, 10 * unit)) }
        val out = java.io.StringWriter()
        plymeld.core.IncrementalSlicer(parts, "test", "stack").slice(setup, out)
        return Sliced(out.toString(), TowerCheck.Rule.of(setup), (plymeld.model.Resolver.resolve(setup, "hardware.filament.purge.volume", plymeld.model.Context()).value as Number).toDouble())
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
    /** What a tool laid on the tower after a change to it, on the layer of its first line there: before its first bridge (mm3, by the filament's own flow), and whether it laid one. */
    class Visit(val z: Double, val tool: Int, var mm3: Double = 0.0, var bridged: Boolean = false)
    fun visits(text: String, rule: TowerCheck.Rule): List<Visit> {
        val out = ArrayList<Visit>(); var on: Visit? = null; var fresh = false; var tool = -1
        var x = 0.0; var y = 0.0; var z = 0.0; var feature = ""
        for (l in text.lineSequence()) {
            if (l.startsWith("; FEATURE:") || l.startsWith(";TYPE:")) { feature = l.substringAfter(':').trim(); continue }
            val c = l.substringBefore(';').trim()
            if (Regex("T\\d+").matches(c)) { tool = c.substring(1).toInt(); fresh = true; on = null; continue }
            if (!c.startsWith("G1 ") && !c.startsWith("G0 ")) continue
            val w = c.split(' ').drop(1).associate { it[0] to it.substring(1).toDouble() }
            val nx = w['X'] ?: x; val ny = w['Y'] ?: y; z = w['Z'] ?: z
            if ((w['E'] ?: 0.0) > 0 && (nx != x || ny != y) && feature.startsWith("Prime tower")) {
                if (fresh) { on = Visit(z, tool).also { out += it }; fresh = false }
                on?.takeIf { it.z == z && !it.bridged }?.let { v ->
                    if (feature == "Prime tower, bridge") v.bridged = true
                    else v.mm3 += w.getValue('E') * (rule.byTool[tool] ?: rule.plastic).let { it.filamentMm2 / it.flow } }
            }
            x = nx; y = ny
        }
        return out
    }
    /** Every change's whole purge before its first bridge, of [s] whose purges all go into the tower; how many changes laid a bridge. */
    fun purgedFirst(name: String, s: Sliced): Int {
        val b = visits(s.text, s.rule).filter { it.bridged }
        println("$name: ${b.size} changes lay bridges, after at least ${b.minOfOrNull { it.mm3 }} of ${s.purgeMm3} mm3")
        // (the file's rounding of E, 0.00001 mm a move)
        for (v in b) if (v.mm3 < s.purgeMm3 - 0.02) error("$name: tool ${v.tool} at z ${v.z}: ${v.mm3} of ${s.purgeMm3} mm3 before its first bridge")
        return b.size
    }
    /** Every tower line held, a layer of bridges where purging resumes, and each rib over the one under it, at the heights [sparse] without a change. */
    fun held(name: String, s: Sliced, sparse: ClosedFloatingPointRange<Double>) {
        val ls = TowerCheck.read(s.text, s.rule)
        val worst = ls.minBy { it.heldShare }
        println("$name: ${ls.size} tower layers, the least held %.1f %% (z %.2f), the most laid as bridges %.0f %%".format(Locale.ROOT, 100 * worst.heldShare, worst.z, ls.maxOf { 100 * it.bridgedMm2 / it.areaMm2 }))
        (ls.size > 20) shouldBe true
        for (l in ls) l.unheld.firstOrNull()?.let { error("$name: ${l.unheld.size} stretches over nothing at z ${l.z}, the first ${it.mm} mm from ${it.x}, ${it.y}, line ${it.line}") }
        TowerCheck.check(s.text, s.rule) shouldBe emptyList()
        purgedFirst(name, s)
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

    /** B on the layers of every fifth and seventh, and on every other. */
    val fewApart = { i: Int -> i % 5 == 0 || i % 7 == 0 }
    val everyOther = { i: Int -> i % 2 == 0 }
    "every line is held with tool changes every few layers, a first layer thicker than the rest, purging into the infill, other bridge flows, and a line's end coasted or its start pushed back into" {
        fun allHeld(name: String, s: Sliced) {
            val ls = TowerCheck.read(s.text, s.rule)
            println("$name: ${ls.size} tower layers, ${ls.sumOf { it.unheld.size }} stretches over nothing, bridges on ${ls.count { it.bridgedMm2 > 0 }}")
            (ls.size > 20) shouldBe true
            TowerCheck.check(s.text, s.rule) shouldBe emptyList()
        }
        val pu = "plan.mechanism.purge"
        for (layout in listOf("compact", "banded")) for ((share, on) in listOf("0" to fewApart, "3" to fewApart, "0" to everyOther))
            slice(2, "0.08 mm", 1f, "$pu.tower.layout" to layout, "$pu.tower.side_share.min" to share, on = on).let { s ->
                allHeld("changes few layers apart, $layout, side_share $share", s); purgedFirst("changes few layers apart, $layout, side_share $share", s) }
        slice(4, "0.08 mm", 0.5f).let { s ->
            allHeld("three changes a layer after a long stretch", s)
            // the layer's first change, which lays the wall, among those that bridge
            (purgedFirst("three changes a layer after a long stretch", s) > 0) shouldBe true
            // what the slice says of it: which share and which length are meant
            val said = TowerCheck.words(TowerCheck.read(s.text, s.rule), s.rule)!!
            println(said)
            said shouldContain "% of its line area (length times width) within the overhang step ("
            said shouldContain "mm between the places so held (up to "
        }
        allHeld("the same, each purging into its infill first", slice(4, "0.08 mm", 0.5f, "$pu.into" to "infill"))
        allHeld("a 0.28 mm first layer", slice(3, "0.08 mm", 0.5f, "plan.mechanism.adhesion.first_layer.height" to "0.28 mm"))
        allHeld("into the infill", slice(3, "0.2 mm", 1f, "$pu.into" to "infill_and_object"))
        for (flow in listOf("70%", "130%")) allHeld("bridge flow $flow", slice(3, "0.08 mm", 0.5f, "plan.layer.bridge.flow" to flow))
        val re = "hardware.filament.test-pla.retract"; val re2 = "hardware.filament.test-pla-2.retract"
        allHeld("coast and spread restore", slice(2, "0.2 mm", 1f, "$re.coast.distance" to "0.6 mm", "$re2.coast.distance" to "0.6 mm", "$re.return.distance" to "3 mm", "$re2.return.distance" to "3 mm"))
        // the coasted end is the bridge's last reach onto the wall: read as laid only as far as the filament coasts
        val coasted = slice(2, "0.2 mm", 1f, "$re.coast.distance" to "0.6 mm", "$re2.coast.distance" to "0.6 mm")
        allHeld("coasted", coasted)
        coasted.rule.let { r -> TowerCheck.check(coasted.text, TowerCheck.Rule(r.stepMm, r.spanMm, r.plastic.let { TowerCheck.Plastic(it.flow, it.bridgeFlow, it.filamentMm2) })).size shouldBe 1 }
        // each line's thickness by its own filament's flow: one of them half the other's. By one flow for both, sound layers read as over nothing
        val half = slice(2, "0.2 mm", 1f, "hardware.filament.test-pla-2.flow" to "50%")
        allHeld("one filament at half the other's flow", half)
        TowerCheck.check(half.text, TowerCheck.Rule(half.rule.stepMm, half.rule.spanMm, half.rule.plastic)).size shouldBe 1
        allHeld("density 5 %, 0.28 mm layers", slice(2, "0.28 mm", 1f, "plan.layer.infill.density" to "5%", "$pu.tower.side_share.min" to "2"))
    }

    "the ribs stand no further apart than the filament bridges, whatever the infill's spacing; control: with a longer span, further" {
        fun ribs(span: String): Int {
            val s = slice(2, "0.2 mm", 1f, "plan.layer.infill.density" to "3%", "hardware.filament.test-pla.bridge.span.max" to span,
                "hardware.filament.test-pla-2.bridge.span.max" to span, "plan.mechanism.purge.tower.side_share.min" to "3")
            TowerCheck.check(s.text, s.rule) shouldBe emptyList()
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
    val rule = TowerCheck.Rule(0.2, 40.0, TowerCheck.Plastic(1.0, 1.0, Math.PI * 1.75 * 1.75 / 4))
    class Hand {
        val out = StringBuilder(); var z = 0.0
        fun layer(dz: Double = 0.2) { z += dz; out.append("G1 Z%.3f\n".format(Locale.ROOT, z)) }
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
        // the first rib with none under it: two of them, each 18.8 mm between the wall's reach at either end
        p[0] shouldContain "the purge tower's layer at z 0.600 has 37.6 mm of line over nothing"
        p[0] shouldContain "The tower's layer under it, at z 0.400"
        p[0] shouldContain "6 of the tower's layers have such a line, the last at z 1.600"
        // the layer of purge laid along them is mostly over nothing
        (TowerCheck.read(old, rule).last().heldShare < 0.2) shouldBe true

        fun fixed(feature: String) = Hand().apply {
            layer(); wall(); along(dense)
            repeat(6) { layer(); wall(); across(listOf(4.0, 8.0, 12.0, 16.0)) }
            layer(); wall(); along(dense, feature)
            layer(); wall(); along(dense)
        }.out.toString()
        TowerCheck.check(fixed("Prime tower, bridge"), rule) shouldBe emptyList()
        // not laid as bridges, or spanning further than the filament bridges: refused
        TowerCheck.check(fixed("Prime tower"), rule).single() shouldContain "at z 1.600"
        TowerCheck.check(fixed("Prime tower, bridge"), TowerCheck.Rule(0.2, 2.0, rule.plastic)).single() shouldContain "at most 2 mm apart"
    }

    "a change's whole purge is laid on plastic and never as a bridge, with what the next purge needs laid after it: three changes resuming after a long stretch without one, their purges unequal, on bands laid every third layer; controls: the wall laid after the bridges leaves them part of the purge, and a floor one line short is refused" {
        // 0.08 mm layers over a 0.2 mm first: three changes a layer on the lowest 13 and the highest 20 of 120, none between
        val n = 120; val tops = LongArray(n) { 200L + 80 * it }
        val changes = IntArray(n) { if (it < 13 || it >= 100) 3 else 0 }
        // what each change purges here, in turn: the infill took the rest
        val needs = List(n) { i -> List(changes[i]) { k -> listOf(30.0, 12.0, 21.0)[(i + k) % 3] } }
        val t = PurgeTower.square(0, 0, 30.0, 400, 5000, changes, tops, compact = true, maxGapUm = 280)
        val plan = t.plan(needs); val layers = (0 until n).map { if (it <= t.top) plan.layer(it) else null }.filterNotNull()
        /** The tower as a file, the path [short] of layer [at] with its first [keep] lines alone. */
        fun text(at: Int = -1, short: ToolPath? = null, keep: Int = 0, order: (List<ToolPath>) -> List<ToolPath> = { it }) = Hand().apply {
            for ((i, l) in layers.withIndex()) {
                layer(tops[i] / 1000.0 - z)
                for ((k, ps) in (listOf(l.base) + l.purges.map(order)).withIndex()) { if (k > 0) out.append("T$k\n"); for (p in ps) {
                    val xy = if (i == at && p === short) p.xy.copyOf(4 * keep) else p.xy
                    val pts = xy.map { it / 1000.0 } + (if (p.closed) listOf(xy[0] / 1000.0, xy[1] / 1000.0) else emptyList())
                    if (pts.size >= 4) line(p.feature.label, p.heightUm / 1000.0, *pts.toDoubleArray())
                } }
            }
        }.out.toString()
        TowerCheck.check(text(), rule) shouldBe emptyList()
        /** Of each change that lays a bridge, what is missing of its purge (mm3) before the first one. */
        fun missing(text: String): List<Double> = visits(text, rule).also { it.size shouldBe changes.sum() }.zip(needs.flatten()).filter { (v, _) -> v.bridged }.map { (v, need) -> need - v.mm3 }
        val short = missing(text())
        println("before its first bridge, each of ${short.size} changes has laid its purge and ${short.map { -it }.min()} mm3 or more besides")
        (short.size > 3 && short.all { it < 0.02 }) shouldBe true
        // control: the wall laid last, after the bridges, leaves part of its change's purge to them
        val last = missing(text(order = { ps -> ps.filter { !it.closed } + ps.filter { it.closed } }))
        println("the wall last: up to ${last.max()} mm3 of a purge is bridged")
        (last.max() > 1.0) shouldBe true
        // the case is there: bands three layers thick in the stretch, and on the first layer to purge again, and changes that lay bridges after their purge
        layers[100].purges.all { p -> p.first().heightUm == 240L } shouldBe true
        layers[100].purges[0].let { p -> p.any { it.closed } && p.any { it.feature == Feature.TOWER_BRIDGE } } shouldBe true
        // the floor under each of the three, laid at z 7.96 and purged on three layers up: without the line under the purge's last
        // one (a floor may reach part of a line past that), refused
        val at = (99 downTo 0).first { i -> layers[i].base.any { it.feature == Feature.TOWER_BRIDGE } }
        at shouldBe 97
        val floors = layers[at].base.filter { it.feature == Feature.TOWER_BRIDGE }
        floors.size shouldBe 3
        fun rows(p: ToolPath) = (0 until p.xy.size / 4).map { p.xy[4 * it + 1] }
        for ((f, purge) in floors.zip(layers[100].purges.map { rows(it.first()).max() })) {
            val keep = rows(f).count { it < purge - 200 }
            (rows(f).size - keep in 1..2) shouldBe true
            TowerCheck.check(text(at, f, keep), rule).single() shouldContain "the purge tower's layer at z 8.200"
        }
    }

    "a band laid every third layer is read on what lies three layers down, not on the layer before it; controls: nothing there, or the band laid one layer thick, is refused" {
        val a = dense.take(26); val b = dense.drop(27)                // two bands, one behind the other
        fun tower(first: List<Double>, thick: Double) = Hand().apply {
            layer(); along(first)
            layer(0.08); along(b, h = 0.08)                           // the other band alone, twice: nothing of this one in the layer before
            layer(0.08); along(b, h = 0.08)
            layer(0.08); along(b, h = 0.08); along(a, h = thick)
        }.out.toString()
        TowerCheck.check(tower(dense, 0.24), rule) shouldBe emptyList()
        TowerCheck.check(tower(b, 0.24), rule).single() shouldContain "the purge tower's layer at z 0.440"
        TowerCheck.check(tower(dense, 0.08), rule).single() shouldContain "the purge tower's layer at z 0.440"
    }

    "one line of a few millimeters over nothing is refused, on a layer otherwise held; control: shorter than a piece of this reading, or on a rib, it passes" {
        // a layer of ribs at x 4, 8, 12, and 16, and a line along the one at 8 but 1.5 mm beside it, [mm] long
        fun stray(mm: Double, x: Double = 9.5) = Hand().apply {
            layer(); wall(); along(dense)
            repeat(3) { layer(); wall(); across(listOf(4.0, 8.0, 12.0, 16.0)) }
            layer(); wall(); across(listOf(4.0, 8.0, 12.0, 16.0)); line("Prime tower", 0.2, x, 10.0, x, 10.0 + mm)
        }.out.toString()
        val p = TowerCheck.check(stray(3.0), rule).single()
        println(p)
        p shouldContain "the purge tower's layer at z 1.000 has 3.0 mm of line over nothing (1.2 of its 63.3 mm2)"
        p shouldContain "from X9.50 Y10.00"
        TowerCheck.check(stray(0.3), rule).size shouldBe 1
        TowerCheck.check(stray(0.1), rule) shouldBe emptyList()
        TowerCheck.check(stray(3.0, x = 8.1), rule) shouldBe emptyList()
    }

    "a layer laid as thick as the gap under it lies on the layer before the gap; control: laid thinner, on nothing" {
        fun over(thickMm: Double) = Hand().apply { layer(); wall(); along(dense); layer(); layer(); along(dense, h = thickMm) }.out.toString()
        TowerCheck.check(over(0.4), rule) shouldBe emptyList()
        TowerCheck.check(over(0.2), rule).size shouldBe 1
    }
})
