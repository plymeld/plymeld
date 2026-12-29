package plymeld.commands

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files

/**
 * A region's `support = "where_needed"`: locked on like `"always"`, but only under the faces too steep to hold themselves
 * up, by the limit the filament's `overhang.share` and the outer wall's line width set, wherever that limit lies.
 *
 * The model: a 20 x 20 x 1 mm base, a 6 x 6 mm post on it to z 4, whose head widens on every side first gently, to 11 x 11
 * mm at z 7 (0.067 mm out a layer of 0.08 mm: it holds itself up), then by 0.4 mm a layer to 19 x 19 mm at z 7.8 (it does
 * not), and goes on to z 9. The same underside looks to every side: -x is an `"always"` region, +x a `"where_needed"` one,
 * and both y sides `"never"` ones.
 */
class SupportWhereNeededTest : StringSpec({
    val b = SupportRegionBench("support-where-needed")
    b.put("m.toml", b.machine)
    b.put("head.stl", b.tower(0.0 to 10.0, 1.0 to 10.0, 1.0 to 3.0, 4.0 to 3.0, 7.0 to 5.5, 7.8 to 9.5, 9.0 to 9.5))
    val never = b.region("front", "-10 -10 1.5 mm", "10 -3 9 mm", "never", "head.stl") + b.region("back", "-10 3 1.5 mm", "10 10 9 mm", "never", "head.stl")
    fun side(name: String, sign: Int, rule: String) = b.region(name, "${if (sign < 0) -10 else 3} -3 1.5 mm", "${if (sign < 0) -3 else 10} 3 9 mm", rule, "head.stl")
    b.put("sides.toml", side("left", -1, "always") + side("right", 1, "where_needed") + never)
    /** The overhang limit moved by its setting: how far a line of the filament hangs past the one below, a share of its width. */
    fun share(n: String, share: String) = b.put(n, "[hardware.filament.pla-generic]\noverhang.share = \"$share\"\n")
    // well under the gentle part of the underside, from the post outward, past the side gap; and under the flatter part
    fun List<DoubleArray>.gentle(sign: Int) = count { sign * it[0] in 3.0..4.9 && Math.abs(it[1]) < 3 }
    fun List<DoubleArray>.flatter(sign: Int) = count { sign * it[0] > 6 && Math.abs(it[1]) < 3 }
    fun List<DoubleArray>.keys() = map { it.toList() }
    fun refusal(block: () -> Unit): String = io.kotest.assertions.throwables.shouldThrow<IllegalStateException> { block() }.message!!

    "over the same underside, where_needed supports the part that does not hold itself up, always all of it, never none; and so in the slice of the plan file" {
        b.plan("plan.toml", "head.stl", "m.toml", "sides.toml")
        val spots = Regex("""support\.spot\.(\S+)\.min =""").findAll(b.text("plan.toml")).map { it.groupValues[1] }.toList()
        spots shouldBe listOf("left", "right")
        b.slice("planned.gcode", "head.stl", "m.toml", "sides.toml", "plan.toml") shouldContain "complete in the config"
        val s = b.support("planned.gcode")
        (s.gentle(-1) > 0 && s.flatter(-1) > 0) shouldBe true
        s.gentle(1) shouldBe 0
        (s.flatter(1) > 0) shouldBe true
        // under the never regions, clear of the others' columns: none
        s.count { Math.abs(it[1]) > 3.5 } shouldBe 0
        // the slice that decides the plan itself lays the same
        b.slice("direct.gcode", "head.stl", "m.toml", "sides.toml")
        b.support("direct.gcode").keys() shouldBe s.keys()
        // what set the limit, each setting with where its value comes from
        val fact = b.planWords("head.stl", "m.toml", "sides.toml").lines().single { "region 'right'" in it && "support locked on where it is needed" in it }
        fact shouldContain "50 % (hardware.filament.overhang.share: "
        fact shouldContain "(plan.layer.walls.outer.line.width: "
        fact shouldContain "(plan.support.column.width, unset: two support lines"
    }

    "the limit moved by the filament's overhang share moves what is supported: a smaller share supports the gentle part too, a larger one nothing, which is no error and said" {
        share("small.toml", "10%")
        b.slice("small.gcode", "head.stl", "m.toml", "sides.toml", "small.toml")
        val s = b.support("small.gcode")
        (s.gentle(1) > 0 && s.flatter(1) > 0) shouldBe true
        share("large.toml", "98%")
        b.put("right.toml", side("right", 1, "where_needed") + side("left", -1, "never") + never)
        for (cfs in listOf(arrayOf("m.toml", "right.toml", "large.toml"), arrayOf("m.toml", "right.toml", "large.toml", "large_plan.toml"))) {
            val said = b.slice("large.gcode", "head.stl", *cfs)
            said shouldContain "no face in region 'right' needs support, so none is laid there"
            Files.exists(b.d.resolve("large.gcode")) shouldBe true
            b.support("large.gcode").size shouldBe 0
            Files.delete(b.d.resolve("large.gcode"))
            b.plan("large_plan.toml", "head.stl", "m.toml", "right.toml", "large.toml")
        }
        val words = b.planWords("head.stl", "m.toml", "right.toml", "large.toml")
        words shouldContain "no face in region 'right' needs support, so none is laid there (support = \"where_needed\")"
        words shouldContain "98 % (hardware.filament.overhang.share: "
        words shouldContain "large.toml"
        // control: at the filament's own share the same region is supported
        b.slice("own.gcode", "head.stl", "m.toml", "right.toml") shouldNotContain "needs support, so none"
        (b.support("own.gcode").flatter(1) > 0) shouldBe true
    }

    "with the layers' heights left to the search it is kept all the same, whether or not a face in it needs support" {
        b.put("searched.toml", b.machine.replace("technique.flat.heights = \"one\"", "").replace("technique.flat.layer.height = \"0.08 mm\"", ""))
        b.slice("searched.gcode", "head.stl", "searched.toml", "right.toml")
        (b.support("searched.gcode").flatter(1) > 0) shouldBe true
        b.plan("searched_plan.toml", "head.stl", "searched.toml", "right.toml")
        b.text("searched_plan.toml") shouldContain "support.spot.right.min"
        // a post with no underside at all: nothing needs it, whatever the layers
        b.put("post.stl", b.tower(0.0 to 10.0, 1.0 to 10.0, 1.0 to 3.0, 9.0 to 3.0))
        b.put("post.toml", b.region("post", "-6 -6 1.5 mm", "6 6 9 mm", "where_needed", "post.stl"))
        val said = b.slice("post.gcode", "post.stl", "searched.toml", "post.toml")
        said shouldContain "no face in region 'post' needs support, so none is laid there"
        said shouldNotContain "support under 1 spot(s)"
        b.support("post.gcode").size shouldBe 0
    }

    "it is a requirement: refused with the switch off, and by the plan where faces need support and none can be laid; control: the same ledge with a smaller side gap" {
        b.put("off.toml", "[plan]\nsupport.enabled = \"false\"\n")
        refusal { b.plan("off_plan.toml", "head.stl", "m.toml", "sides.toml", "off.toml") } shouldContain "plan.support.enabled = false forbids support"
        // a level ledge 1 mm wide, wider than a column (0.8 mm) but no wider than the side gap set here leaves room beside
        b.put("ledge.stl", b.tower(0.0 to 5.0, 4.0 to 5.0, 4.0 to 6.0, 6.0 to 6.0))
        b.put("ledge.toml", b.region("ledge", "-7 -7 3 mm", "-4 7 5 mm", "where_needed", "ledge.stl"))
        b.put("gap.toml", "[plan]\nsupport.gap.side = \"0.9 mm\"\n")
        val refused = refusal { b.plan("ledge_plan.toml", "ledge.stl", "m.toml", "ledge.toml", "gap.toml") }
        refused shouldContain "region 'ledge'"
        refused shouldContain "faces in it need it, but no support can be laid in it"
        refused shouldContain "plan.support.gap.side (0.9 mm)"
        Files.exists(b.d.resolve("ledge_plan.toml")) shouldBe false
        b.put("gap.toml", "[plan]\nsupport.gap.side = \"0.2 mm\"\n")
        b.plan("ledge_plan.toml", "ledge.stl", "m.toml", "ledge.toml", "gap.toml")
        b.text("ledge_plan.toml") shouldContain "support.spot.ledge.min"
    }

    "beside other regions: over a never one's faces it is refused as an always one is; over an always one's, the always rule holds" {
        b.put("both.toml", side("right", 1, "where_needed") + side("blocked", 1, "never"))
        val said = refusal { b.plan("both_plan.toml", "head.stl", "m.toml", "both.toml") }
        said shouldContain "region 'right'"
        said shouldContain "region 'blocked'"
        said shouldContain "over the same faces"
        b.put("twice.toml", side("right", 1, "where_needed") + side("whole", 1, "always") + side("left", -1, "never") + never)
        b.slice("twice.gcode", "head.stl", "m.toml", "twice.toml")
        val s = b.support("twice.gcode")
        (s.gentle(1) > 0 && s.flatter(1) > 0) shouldBe true
    }

    "with support switched on, a where_needed region is supported where wave overhangs would lay it; control: without the region they do" {
        b.put("on.toml", "[plan]\nsupport.enabled = \"true\"\n")
        // a shelf 6 mm deep off the top of a post, hanging off one side: within the waves' reach
        b.put("shelf.stl", TechniqueSamples.stl(TechniqueSamples.box(0.0, 0.0, 0.0, 10.0, 10.0, 12.0) + TechniqueSamples.box(10.0, 0.0, 10.0, 16.0, 10.0, 12.0)))
        b.put("shelf.toml", b.region("shelf", "10 0 9 mm", "16 10 12 mm", "where_needed", "shelf.stl"))
        b.slice("waves.gcode", "shelf.stl", "m.toml", "on.toml")
        b.slice("on.gcode", "shelf.stl", "m.toml", "on.toml", "shelf.toml")
        b.support("waves.gcode").size shouldBe 0
        (b.support("on.gcode").size > 0) shouldBe true
        ("; FEATURE: Wave overhang" in b.text("waves.gcode")) shouldBe true
        ("; FEATURE: Wave overhang" in b.text("on.gcode")) shouldBe false
    }
})
