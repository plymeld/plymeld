package plymeld.commands

import io.kotest.core.spec.style.StringSpec
import plymeld.config.ConfigStack
import plymeld.core.decide.CurvedRegions
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

/**
 * PROTOTYPE report, not a gate (a draft's): the catalog's stand with a spherical cup at full size, 30 mm tall, its cup
 * offered as bands one nozzle's height deep down the cup (CurvedRegions.bandsOf), each an island of its own. Sliced with
 * every band and the top ring locked, with the top ring alone (the trimmed island), in flat layers, and decided by the plan
 * (the bands weighed as sets); prints each one's predicted time and filament, the islands, where the bands meet, and the
 * pre-print check's findings on the banded file, and writes the banded file to [OUT] for rendering.
 */
class CurvedBandsPrototypeTest : StringSpec({
    val session = SliceSession(keepSlicers = false)
    val tris by lazy { CreaseModels.cupStand(30.0, 1.0) }

    fun product(plan: String, locks: String): Product {
        val d = Files.createTempDirectory("plymeld-bands")
        Files.writeString(d.resolve("hw.toml"), TechniqueSamples.HARDWARE)
        Files.writeString(d.resolve("plan.toml"), TechniqueSamples.PLAN)
        Files.writeString(d.resolve("more.toml"), "[plan]\ntechnique.flat.layer.height = \"0.095 mm\"\nmechanism.adhesion.first_layer.height = \"0.2 mm\"\n" + plan)
        Files.writeString(d.resolve("cup.stl"), TechniqueSamples.stl(tris))
        Files.writeString(d.resolve("isl.toml"), locks)
        return Product(ConfigStack.load(listOf("hw.toml", "plan.toml", "more.toml", "isl.toml"), emptyList(), d), listOf(d.resolve("cup.stl")), null) { }
    }
    fun line(label: String, w: SliceSession.Written) {
        println("BANDS $label: time %.0f s, filament %.0f mm; islands %d".format(w.prediction.timeS ?: Double.NaN, w.prediction.filamentMm,
            w.plan.layout.techniques.sumOf { it.islands.size }))
        w.plan.layout.techniques.flatMap { it.islands }.forEach { println("BANDS   $it") }
        println("BANDS   ${w.prediction.strings?.words()}")
    }

    "bands".config(timeout = 30.minutes) {
        // the survey as the plan reads it: the test tool's 45 deg, 4 mm cone, flat layers 0.095, the crease read
        val soup = plymeld.mesh.TriangleSoup(FloatArray(tris.size * 9) { tris[it / 9][it % 9].toFloat() }, tris.size)
        val p = CurvedRegions.Params(45.0, 4.0, 0.095, 0.08, minStartMm = 0.2, creaseDeg = 25.0)
        val r = CurvedRegions.survey(soup, p, withBands = false)
        val found = CurvedRegions.shifted(r, p, 0.095, 0.3)
        val locks = StringBuilder("[plan.object.\"cup.stl\"]\n")
        var top = ""
        for ((cap, x) in found) {
            val isl = x as? CurvedRegions.Island
            println("BANDS survey cap ${cap.id} (band of ${cap.parentId}), z %.2f..%.2f: ${isl ?: x}".format(cap.zLoMm, cap.zHiMm))
            if (isl == null || isl.followedMm2 < 1.0) continue
            val (sx, sy) = CurvedRegions.seedOf(r, cap)
            val key = if (cap.parentId == 0) "top" else "band${cap.id}"
            val l = "island.$key.x = \"$sx mm\"\nisland.$key.y = \"$sy mm\"\n"
            locks.append(l)
            if (cap.parentId == 0) top = l
        }
        val flat = session.write(product("[job]\nfaces.sloped_top.look = \"concentric_steps\"\n", ""), Files.createTempDirectory("plymeld-bands-flat").resolve("cup.gcode"), { })
        line("flat", flat)
        val single = session.write(product("", "[plan.object.\"cup.stl\"]\n$top"), Files.createTempDirectory("plymeld-bands-single").resolve("cup.gcode"), { })
        line("single (the top ring, trimmed)", single)
        val banded = session.write(product("", locks.toString()), Files.createTempDirectory("plymeld-bands-all").resolve("cup.gcode"), { })
        line("all bands", banded)
        Files.createDirectories(OUT.parent)
        Files.writeString(OUT, banded.text)
        println("BANDS file: $OUT")
        val problems = session.check(banded, { }).problems
        println("BANDS check: ${problems.size} problem(s)")
        problems.take(40).forEach { println("BANDS   $it") }
        val decided = session.write(product("", ""), Files.createTempDirectory("plymeld-bands-decided").resolve("cup.gcode"), { })
        line("decided", decided)
        decided.plan.decisions.filter { it.step.startsWith("curved islands") }.forEach { d ->
            println("BANDS   decision: ${d.why}")
            d.alternatives.forEach { println("BANDS     alt ${it.label}: ${it.score.take(400)}") }
        }
    }
}) {
    companion object {
        val OUT: Path = Path.of("build/bands/cup-bands.gcode").toAbsolutePath()
    }
}
