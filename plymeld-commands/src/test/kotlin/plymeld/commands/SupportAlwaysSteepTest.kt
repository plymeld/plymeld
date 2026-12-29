package plymeld.commands

import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.testing.test
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path

/**
 * A region's `support = "always"` over an underside that steps out much less than a line a layer (steep, so it holds
 * itself and no survey proposes support there), high over other geometry: supported all the same, in the slice that
 * decides its plan and in the one that reads the plan file back; where nothing can be laid in the region, refused by the
 * plan, before a slice; and `"always"` and `"never"` regions refused together only where they hold the same faces.
 *
 * The model: a 20 x 20 x 1 mm base, a 6 x 6 mm post on it to z 7, whose head widens to 11 x 11 mm at z 10 (0.83 mm out per
 * mm up: 0.067 mm a layer of 0.08 mm) and goes on to z 11.
 */
class SupportAlwaysSteepTest : StringSpec({
    val machine = """
        [hardware.machine.m]
        model = "qidi-q2"
        build.x = "250 mm"
        build.y = "250 mm"
        build.z = "250 mm"
        motion.travel.speed = "300 mm/s"
        motion.print.speed = "300 mm/s"
        motion.print.acceleration = "5000 mm/s2"
        motion.travel.acceleration = "= machine.motion.print.acceleration"
        firmware.flavor = "klipper"
        firmware.arcs = "false"
        firmware.exclude_object = "false"
        gcode.start = "M109 S{first_layer_nozzle_temperature}"
        gcode.end = "M104 S0"
        [hardware.tool.t1]
        machine = "m"
        bore = "0.4 mm"
        layer.height.min = "= tool.bore / 5"
        layer.height.max = "= tool.bore * 0.75"
        head.nozzle.height = "20 mm"
        [hardware.machine.m.loadout]
        plate = "pei"
        tool.t1.filament = "pla-generic"
        [method.search]
        log.enabled = "false"
        [plan]
        pose = "as-given"
        placement = "center"
        technique.flat.layer.height = "0.08 mm"
        technique.flat.heights = "one"
    """.trimIndent()

    /** A square tower as ASCII STL, centered on x 0, y 0: its half width at each height of [profile], bottom up, joined straight. */
    fun tower(vararg profile: Pair<Double, Double>): String {
        val faces = ArrayList<List<DoubleArray>>()
        fun quad(a: DoubleArray, b: DoubleArray, c: DoubleArray, d: DoubleArray) { faces += listOf(a, b, c); faces += listOf(a, c, d) }
        fun ring(z: Double, h: Double) = listOf(doubleArrayOf(-h, -h, z), doubleArrayOf(h, -h, z), doubleArrayOf(h, h, z), doubleArrayOf(-h, h, z))
        for ((a, b) in profile.toList().zipWithNext()) { val lo = ring(a.first, a.second); val hi = ring(b.first, b.second)
            for (i in 0 until 4) quad(lo[i], lo[(i + 1) % 4], hi[(i + 1) % 4], hi[i]) }
        ring(profile.first().first, profile.first().second).let { quad(it[0], it[3], it[2], it[1]) }
        ring(profile.last().first, profile.last().second).let { quad(it[0], it[1], it[2], it[3]) }
        return buildString {
            append("solid t\n")
            for (f in faces) { append("facet normal 0 0 0\nouter loop\n"); for (v in f) append("vertex ${v[0]} ${v[1]} ${v[2]}\n"); append("endloop\nendfacet\n") }
            append("endsolid t\n")
        }
    }
    val d: Path = Files.createTempDirectory("plymeld-support-always-steep")
    fun p(n: String) = d.resolve(n).toString()
    fun put(n: String, text: String) = Files.writeString(d.resolve(n), text)
    put("m.toml", machine)
    put("head.stl", tower(0.0 to 10.0, 1.0 to 10.0, 1.0 to 3.0, 7.0 to 3.0, 10.0 to 5.5, 11.0 to 5.5))
    fun region(name: String, min: String, max: String, rule: String, model: String = "head.stl") =
        "[plan.object.\"$model\".region.$name]\nmin = \"$min\"\nmax = \"$max\"\nsupport = \"$rule\"\n"
    // the head's underside toward -x
    val under = region("under", "-6 -6 6.5 mm", "-3 6 10.5 mm", "always")
    put("under.toml", under)
    fun slice(out: String, model: String, vararg cfs: String) =
        SliceCommand().test(cfs.flatMap { listOf("-cf", p(it)) } + listOf("-m", p(model), "-o", p(out))).let { it.stderr + it.stdout }
    fun plan(out: String, model: String, vararg cfs: String) =
        PlanCommand().parse(cfs.flatMap { listOf("-cf", p(it)) } + listOf("-m", p(model), "-o", p(out)))
    /** The middles of the support and interface lines of a slice: x and y from the bed's middle (where the model stands), and z. */
    fun support(gcode: String): List<DoubleArray> {
        var x = Double.NaN; var y = Double.NaN; var z = 0.0; var feature = ""; val out = ArrayList<DoubleArray>()
        for (l in Files.readString(d.resolve(gcode)).lines()) {
            if (l.startsWith("; FEATURE: ")) { feature = l.removePrefix("; FEATURE: "); continue }
            if (!l.startsWith("G1 ")) continue
            val w = l.substringBefore(';').trim().split(' ').drop(1).filter { it.length > 1 }.associate { it[0] to it.substring(1).toDouble() }
            val nx = w['X'] ?: x; val ny = w['Y'] ?: y; z = w['Z'] ?: z
            if ((w['E'] ?: 0.0) > 0 && feature.startsWith("Support") && !x.isNaN()) out += doubleArrayOf((x + nx) / 2 - 125, (y + ny) / 2 - 125, z)
            x = nx; y = ny
        }
        return out
    }
    fun refusal(block: () -> Unit): String = io.kotest.assertions.throwables.shouldThrow<IllegalStateException> { block() }.message!!

    "an underside stepping out much less than a line a layer is supported in an always region, and so in the slice of its plan file; control: without the region, none" {
        plan("under_plan.toml", "head.stl", "m.toml", "under.toml")
        slice("planned.gcode", "head.stl", "m.toml", "under.toml", "under_plan.toml") shouldContain "complete in the config"
        val s = support("planned.gcode")
        // on the region's side of the post, under the head's underside there and nowhere else
        (s.isNotEmpty() && s.all { it[0] < -3 }) shouldBe true
        // up under the sloped underside itself, not only a stump below it
        (s.maxOf { it[2] } > 8.5) shouldBe true
        // the slice that decides the plan itself lays the same support
        slice("direct.gcode", "head.stl", "m.toml", "under.toml")
        support("direct.gcode").map { it.toList() } shouldBe s.map { it.toList() }
        slice("none.gcode", "head.stl", "m.toml")
        support("none.gcode").size shouldBe 0
    }

    "the plan file holds the region's spot under the region's name, once, and its column's order is kept; a region the plan file does not hold is supported too" {
        val text = Files.readString(d.resolve("under_plan.toml"))
        fun spots(s: String) = Regex("""support\.spot\.(\S+)\.min =""").findAll(s).map { it.groupValues[1] }.toList()
        spots(text) shouldBe listOf("under")
        // kept across a re-plan (marked !) with the other of the two orders: the region's spot still, in that order
        val (was, other) = if ("spot.under.order = \"interleaved\"" in text) "interleaved" to "first" else "first" to "interleaved"
        put("turned.toml", text.replace("spot.under.order = \"$was\"", "spot.under.order = \"!$other\"").replace(Regex("spot\\.under\\.(min|max) = \"")) { it.value + "!" })
        plan("turned_plan.toml", "head.stl", "m.toml", "under.toml", "turned.toml")
        val again = Files.readString(d.resolve("turned_plan.toml"))
        spots(again) shouldBe listOf("under")
        again shouldContain "spot.under.order = \"!$other\""
        // a plan holding a spot elsewhere only (toward +x, where nothing needs support), the region added after it
        put("elsewhere.toml", "[plan.object.\"head.stl\".support.spot.right]\nmin = \"!13 4 6.5 mm\"\nmax = \"!16 16 10.5 mm\"\n")
        plan("elsewhere_plan.toml", "head.stl", "m.toml", "under.toml", "elsewhere.toml")
        spots(Files.readString(d.resolve("elsewhere_plan.toml"))) shouldBe listOf("under", "at_x15_y10_z11")
    }

    "a region in which no line of support can be laid is refused by the plan, saying why; control: a ledge wide enough in the same region is supported" {
        // a ledge all round a straight post: 0.3 mm wide it lies within the side gap (0.4 mm) of the post all the way down
        put("narrow.stl", tower(0.0 to 5.0, 4.0 to 5.0, 4.0 to 5.3, 6.0 to 5.3))
        put("wide.stl", tower(0.0 to 5.0, 4.0 to 5.0, 4.0 to 7.0, 6.0 to 7.0))
        for (m in listOf("narrow", "wide")) put("$m.toml", region("ledge", "-8 -8 3 mm", "-4 8 5 mm", "always", "$m.stl"))
        val refused = refusal { plan("narrow_plan.toml", "narrow.stl", "m.toml", "narrow.toml") }
        refused shouldContain "region 'ledge'"
        refused shouldContain "narrow.toml"
        refused shouldContain "no support can be laid in it"
        refused shouldContain "plan.support.gap.side (0.4 mm)"
        Files.exists(d.resolve("narrow_plan.toml")) shouldBe false
        plan("wide_plan.toml", "wide.stl", "m.toml", "wide.toml")
        Files.readString(d.resolve("wide_plan.toml")) shouldContain "support.spot.ledge.min"
    }

    "always and never regions that only touch are both kept; ones sharing volume, or a level face on the height they share, are refused, before the search" {
        // around the always region, touching it: below, above, and beside it
        put("around.toml", region("below", "-6 -6 0 mm", "-3 6 6.5 mm", "never") + region("above", "-6 -6 10.5 mm", "-3 6 11 mm", "never") + region("beside", "-3 -6 0 mm", "6 6 11 mm", "never"))
        slice("around.gcode", "head.stl", "m.toml", "under.toml", "around.toml")
        val s = support("around.gcode")
        (s.isNotEmpty() && s.all { it[0] < -3 }) shouldBe true
        // a machine the object is too tall for, so the search itself refuses: what is refused before it says so first
        put("low.toml", "[hardware.machine.m]\nbuild.z = \"5 mm\"\n")
        // (flat layers' heights left to weigh: with the pose locked too there would be nothing to search)
        val weighed = machine.replace("technique.flat.heights = \"one\"", "")
        put("weighed.toml", weighed)
        refusal { plan("low_plan.toml", "head.stl", "weighed.toml", "low.toml", "under.toml", "around.toml") } shouldContain "exceeds 5"
        put("shared.toml", region("below", "-6 -6 0 mm", "-3 6 6.6 mm", "never"))
        val shared = refusal { plan("shared_plan.toml", "head.stl", "weighed.toml", "low.toml", "under.toml", "shared.toml") }
        shared shouldContain "region 'under'"
        shared shouldContain "region 'below'"
        shared shouldContain "over the same faces"
        shared shouldNotContain "level face"
        // the pose left to the search: two boxes sharing volume share it in every pose
        put("any_pose.toml", weighed.replace("pose = \"as-given\"\n", ""))
        refusal { plan("shared_plan.toml", "head.stl", "any_pose.toml", "low.toml", "under.toml", "shared.toml") } shouldContain "over the same faces"
        // two regions touching at the height of a level underside: the face is in both
        put("level.toml", region("on", "-8 -8 3 mm", "-4 8 4 mm", "always", "wide.stl") + region("off", "-8 -8 4 mm", "-4 8 5 mm", "never", "wide.stl"))
        refusal { plan("level_plan.toml", "wide.stl", "m.toml", "level.toml") } shouldContain "a level face looking down lies on the height they share, 4 mm"
    }
})
