package plymeld.commands

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import plymeld.commands.TechniqueSamples.box

/**
 * The name a written plan gives a support spot of an object of several parts (Product.spotNames): the part most of the spot
 * is the underside of. The object: a wall with a ledge out from it, a lip that makes the ledge's underside a little longer,
 * and a hook standing round the ledge without touching it, whose box holds the middle of the underside and is smaller than the
 * wall's, and on which nothing faces down there. Control: the same shapes with the ledge a piece of the hook.
 *
 * The name is for reading: a plan whose spot has another name lays the same support, and planning again finds the spot by
 * its box and names it anew.
 */
class SupportSpotNameTest : StringSpec({
    val b = SupportRegionBench("spot-name")
    b.put("search.toml", b.machine.lines().filter { "flat.heights" !in it }.joinToString("\n"))
    b.put("weigh.toml", "[plan]\nfaces.under.technique = \"as_laid\"\n[job.priorities]\nquality = \"1\"\nmeasure.unsupported_area = \"50\"\n")
    val wall = box(-10.0, -10.0, 0.0, -3.0, 10.0, 12.0)
    val ledge = box(-3.0, -3.0, 8.0, 3.0, 3.0, 12.0)
    val lip = box(3.0, -3.0, 8.0, 3.6, 3.0, 12.0)
    val hook = box(5.0, -8.0, 0.0, 7.0, 4.0, 10.0) + box(-1.0, -8.0, 0.0, 5.0, -6.0, 10.0)
    fun names(plan: String) = Regex("support\\.spot\\.([^. ]+)\\.min =").findAll(plan).map { it.groupValues[1] }.toList()
    fun support(gcode: String) = b.beads(gcode).filter { it.support }.map { listOf(it.x0, it.y0, it.x1, it.y1, it.z) }

    "a spot is named for the part it is the underside of, not for one whose box surrounds it; control: the ledge that part's" {
        TechniqueSamples.threeMf(b.d.resolve("wall.3mf"), "bench", listOf("wall" to wall + ledge, "lip" to lip, "hook" to hook))
        TechniqueSamples.threeMf(b.d.resolve("hook.3mf"), "bench", listOf("wall" to wall, "lip" to lip, "hook" to hook + ledge))
        for (owner in listOf("wall", "hook")) withClue("the ledge a piece of the $owner") {
            b.plan("$owner.toml", "$owner.3mf", "search.toml", "weigh.toml")
            names(b.text("$owner.toml")) shouldBe listOf("bench_$owner")
        }
    }

    "a plan whose spot has another name lays the same support, and planning again with it names the spot anew" {
        b.slice("own.gcode", "wall.3mf", "search.toml", "weigh.toml", "wall.toml")
        support("own.gcode").shouldNotBeEmpty()
        b.put("renamed.toml", b.text("wall.toml").replace("support.spot.bench_wall.", "support.spot.bench_hook."))
        names(b.text("renamed.toml")) shouldBe listOf("bench_hook")
        b.slice("renamed.gcode", "wall.3mf", "search.toml", "weigh.toml", "renamed.toml")
        support("renamed.gcode") shouldBe support("own.gcode")
        b.plan("again.toml", "wall.3mf", "search.toml", "weigh.toml", "renamed.toml")
        names(b.text("again.toml")) shouldBe listOf("bench_wall")
    }
})
