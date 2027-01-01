package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * How near support lies to the model (plan.support.gap: side, top, bottom; Supports.Clearance), read from the written
 * g-code: every line a bead as wide as the file says. Over every point of support's beads the first plastic of the model
 * is at least the top gap up, whichever part of the model it is; under them, at least the bottom gap down; and beside
 * them, on the same layer, at least the side gap away, edge to edge.
 *
 * Four undersides on small models, each stepping out faster than a layer holds: a slope, a round bowl, stairs, and a slope
 * over a sloping base support stands on (and a level one, for support laid touching); at layers of 0.08 mm, and of heights following the surfaces (0.16 to 0.3 mm). The
 * gaps are the bundled ones: 0.2 mm at least over and under in whole layers, one support line (0.4 mm) beside.
 *
 * Controls: the same reading finds support too near where the gaps set are smaller (0.2 mm beside, which is where the
 * interface lies when its lines run to the edge of an area the gap away; two layers of 0.08 mm over; one under).
 *
 * The pre-print check's warning, from the settings to the printed line (SliceSession, as `slice` runs it): a file sliced with
 * smaller gaps and read by the bundled ones prints it; controls: each file read by its own. With a fuzzy skin as thick as the
 * side gap the slice prints that the gap beside the model was not checked, and why.
 */
class SupportClearanceTest : StringSpec({
    val b = SupportRegionBench("support-clearance")
    b.put("fine.toml", b.machine)
    b.put("follow.toml", b.machine.replace("technique.flat.heights = \"one\"", "technique.flat.heights = \"follow\"").replace("0.08 mm", "0.2 mm"))
    b.put("on.toml", "[plan]\nsupport.enabled = \"true\"\nfaces.under.technique = \"as_laid\"\n")
    b.put("sloped.stl", b.tower(0.0 to 3.0, 3.0 to 3.0, 4.8 to 10.0, 6.0 to 10.0))
    // a bowl of 12 mm radius from 6 degrees off its bottom up to 90
    fun bowl(i: Int): Pair<Double, Double> { val a0 = Math.toRadians(6.0); val a = Math.toRadians(6.0 + 3.0 * i)
        return 3.0 + 12 * (Math.cos(a0) - Math.cos(a)) to 2.5 + 12 * (Math.sin(a) - Math.sin(a0)) }
    b.put("rounded.stl", b.turned(64, 0.0 to 2.5, *Array(29) { bowl(it) }))
    // stairs 0.5 mm deep and 0.16 mm high
    b.put("stepped.stl", b.tower(0.0 to 3.0, *Array(24) { i -> 3.0 + 0.16 * (i / 2) to 3.0 + 0.5 * ((i + 1) / 2) }, 6.0 to 9.0))
    b.put("standing.stl", b.tower(0.0 to 10.0, 2.0 to 10.0, 2.6 to 3.0, 6.0 to 3.0, 7.8 to 10.0, 9.0 to 10.0))
    b.put("level.stl", b.tower(0.0 to 10.0, 2.0 to 10.0, 2.0 to 3.0, 6.0 to 3.0, 6.0 to 10.0, 8.0 to 10.0))
    val models = listOf("sloped", "rounded", "stepped", "standing")

    /**
     * What a slice's support reads: its interface seen from above, mm² ([roofMm2]: no support right over it); the fewest
     * empty mm over it and under it to the model ([over], [under]), and the nearest beside it ([side]); how much of that
     * interface with the model over it has less than [NEED] over it ([shortOver], a share).
     */
    class Reading(val roofMm2: Double, val over: Double, val under: Double, val side: Double, val shortOver: Double)
    fun read(gcode: String): Reading {
        val layers = b.beads(gcode).groupBy { Math.round(it.z * 1000) }.toSortedMap()
        class Cells(beads: List<SupportRegionBench.Bead>) {
            private val m = HashMap<Pair<Int, Int>, MutableList<SupportRegionBench.Bead>>()
            private fun c(v: Double) = Math.floor(v).toInt()
            // a cell of 1 mm holds the lines within 1 mm of it: every line whose bead is within 0.7 mm of a point in it
            init { for (l in beads) for (x in c(minOf(l.x0, l.x1) - 1)..c(maxOf(l.x0, l.x1) + 1)) for (y in c(minOf(l.y0, l.y1) - 1)..c(maxOf(l.y0, l.y1) + 1)) m.getOrPut(x to y) { ArrayList() } += l }
            fun near(x: Double, y: Double): List<SupportRegionBench.Bead> = m[c(x) to c(y)].orEmpty()
            /** The bead holding (x, y), if any, [insideMm] or more inside its edge. */
            fun at(x: Double, y: Double, insideMm: Double) = near(x, y).firstOrNull { it.from(x, y) < it.w / 2 - insideMm }
        }
        val keys = layers.keys.toList()
        val model = keys.map { z -> Cells(layers.getValue(z).filter { !it.support }) }
        val support = keys.map { z -> Cells(layers.getValue(z).filter { it.support }) }
        var roof = 0.0; var under = 0.0; var short = 0.0
        var over = Double.MAX_VALUE; var below = Double.MAX_VALUE; var side = Double.MAX_VALUE
        for ((k, z) in keys.withIndex()) for (l in layers.getValue(z).filter { it.support }) {
            val n = maxOf(1, Math.ceil(l.length / 0.1).toInt())
            val ux = (l.x1 - l.x0) / l.length; val uy = (l.y1 - l.y0) / l.length
            for (i in 0 until n) {
                val mx = l.x0 + (l.x1 - l.x0) * (i + 0.5) / n; val my = l.y0 + (l.y1 - l.y0) * (i + 0.5) / n
                model[k].near(mx, my).minOfOrNull { it.from(mx, my) - it.w / 2 - l.w / 2 }?.let { side = minOf(side, it) }
                // five points across the bead, the outer two 0.02 mm inside its edges
                for (q in -2..2) {
                    val o = q / 2.0 * (l.w / 2 - 0.02); val x = mx - uy * o; val y = my + ux * o
                    // the first plastic of the model up from here, and down, within a few millimeters (more is no gap to read)
                    val up = (k + 1 until minOf(keys.size, k + 30)).firstNotNullOfOrNull { j -> model[j].at(x, y, 0.005) }?.let { it.z - it.h - z / 1000.0 }
                    val down = (k - 1 downTo maxOf(0, k - 30)).firstNotNullOfOrNull { j -> model[j].at(x, y, 0.005) }?.let { l.z - l.h - it.z }
                    if (up != null) over = minOf(over, up)
                    if (down != null) below = minOf(below, down)
                    if (!l.feature.endsWith("interface") || k + 1 < keys.size && support[k + 1].at(x, y, 0.0) != null) continue
                    val mm2 = l.length / n * l.w / 5
                    roof += mm2
                    if (up != null) { under += mm2; if (up < NEED - FIT) short += mm2 }
                }
            }
        }
        return Reading(roof, over, below, side, if (under == 0.0) 0.0 else short / under)
    }
    fun slice(model: String, layers: String, vararg plan: String): Pair<Reading, String> {
        val name = "$model-$layers-${plan.size}"
        b.put("$name.toml", "[plan]\n" + plan.joinToString("") { "support.$it\n" })
        val said = b.slice("$name.gcode", "$model.stl", "$layers.toml", "on.toml", "$name.toml")
        val r = read("$name.gcode")
        fun mm(v: Double) = if (v == Double.MAX_VALUE) "none" else "%.3f mm".format(v)
        println("%s, %s layers %s: %.1f mm2 of roof seen from above, %.1f %% of it nearer than %.1f mm; the nearest %s over, %s under, %s beside".format(
            model, layers, plan.toList(), r.roofMm2, 100 * r.shortOver, NEED, mm(r.over), mm(r.under), mm(r.side)))
        return r to said
    }

    for (layers in listOf("fine", "follow")) "support keeps its gaps to every part of the model, $layers layers" {
        for (m in models) withClue(m) {
            val (r, said) = slice(m, layers)
            // support is laid, under enough of the underside to be one
            r.roofMm2 shouldBeGreaterThan 50.0
            r.over shouldBeGreaterThan NEED - FIT
            r.shortOver shouldBe 0.0
            r.side shouldBeGreaterThan SIDE - FIT
            if (m == "standing") r.under shouldBeGreaterThan NEED - FIT
            said shouldNotContain "laid closer to the model"
        }
        // the layers are what the case says: one height, or several
        val heights = b.beads("sloped-$layers-0.gcode").map { it.h }.distinct()
        if (layers == "fine") heights shouldBe listOf(0.08) else heights.size.toDouble() shouldBeGreaterThan 2.0
    }

    "controls: gaps set smaller are read as smaller" {
        val (r, _) = slice("sloped", "fine", "gap.side = \"0.2 mm\"", "gap.top.value = \"0.16 mm\"")
        r.side shouldBeLessThan SIDE - 0.1
        r.over shouldBeLessThan NEED - 0.03
        r.shortOver shouldBeGreaterThan 0.5
        slice("standing", "fine", "gap.bottom.value = \"0.08 mm\"").first.under shouldBeLessThan NEED - 0.1
    }

    "a file whose support is nearer than the config's gaps is warned of in the slice's output, through the check slice runs; controls: its own config's file is not, and a skin as thick as the gap is noted" {
        fun product(vararg cfs: String) = Product(plymeld.config.ConfigStack.load(listOf("fine.toml", "on.toml", *cfs), emptyList(), b.d), listOf(b.d.resolve("sloped.stl")), null) { }
        b.put("near.toml", "[plan]\nsupport.gap.side = \"0.2 mm\"\nsupport.gap.top.value = \"0.16 mm\"\n")
        b.put("skin.toml", "[plan]\nfaces.side.technique = \"fuzzy_skin\"\ntechnique.fuzzy_skin.thickness = \"0.2 mm\"\nsupport.gap.side = \"0.2 mm\"\n")
        /** What `slice`'s check prints of the file sliced with [with], read by the config of [by]. */
        fun printed(with: Array<String>, by: Array<String>): List<String> { val said = ArrayList<String>(); val w = SliceSession(keepSlicers = false).write(product(*with), b.d.resolve("printed.gcode"), { })
            val pr = product(*by); val plan = pr.decide()
            SliceSession(keepSlicers = false).check(pr, plan, pr.result.setup, w.output, w.text, w.partTools, { said += it }); return said.filter { "support" in it } }
        val near = printed(arrayOf("near.toml"), emptyArray())
        println("SupportClearanceTest printed: $near")
        near.single { "laid closer to the model than its gaps" in it }.let { l ->
            l.startsWith("warning: check: support: laid closer to the model than its gaps, so it may not come off cleanly: of its ") shouldBe true
            l shouldContain "less than 0.400 mm beside the model, edge to edge (on "
            l shouldContain "mm of empty layers between it and the model over it (on "
            l shouldContain "(reported, not refused; a picture of the layer in " }
        printed(emptyArray(), emptyArray()).filter { "laid closer" in it || "not checked" in it } shouldBe emptyList()
        printed(arrayOf("near.toml"), arrayOf("near.toml")).filter { "laid closer" in it } shouldBe emptyList()
        // and through the command: what the check could not read of the support is printed too
        b.slice("skin.gcode", "sloped.stl", "fine.toml", "on.toml", "skin.toml").lines().single { "was not checked" in it }.let { l ->
            println(l); l.startsWith("note: check: support: its gap of 0.200 mm beside the model was not checked: the model's lines may lie up to 0.2") shouldBe true }
    }

    "0 lays support touching, and the check does not judge it" {
        val (r, said) = slice("level", "fine", "gap.top.value = \"0 mm\"", "gap.bottom.value = \"0 mm\"")
        r.roofMm2 shouldBeGreaterThan 50.0
        r.over shouldBeLessThan 0.001
        r.under shouldBeLessThan 0.001
        said shouldNotContain "laid closer to the model"
        said shouldContain "decided"
    }
}) {
    companion object {
        /** The least empty height over and under support (plan.support.gap.top.min, gap.bottom.min as bundled), and the gap beside it (one support line of 0.4 mm), mm. */
        const val NEED = 0.2
        const val SIDE = 0.4
        /** How far under a gap a reading may come out (mm): layers fitted to a surface come out a micrometer or two thin (Supports.Gap.FIT_UM), and the file rounds to 0.001. */
        const val FIT = 0.0051
    }
}
