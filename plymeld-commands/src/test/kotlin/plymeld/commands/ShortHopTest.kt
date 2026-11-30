package plymeld.commands

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path

/**
 * The short hop (hardware.filament.<key>.retract.short.travel.max, short.length, short.z_hop, short.wipe.enabled) on the hole
 * block from the repo's test config, arcs off and travels straight (no detours), so each travel's length is the straight
 * distance from where its retraction starts (the path's end, before any wipe) to the start of the next line laid. Read from
 * the g-code alone, each retraction: that distance, the filament pulled back (wipe moves included) and pushed back before
 * the next line, whether the head rose above the layer on the way, and whether any of the pull was a move (a wipe).
 * - With the limit at 5 mm and the short length 0.3 mm: every retracted travel of a layer no longer than 5 mm pulls back and
 *   pushes back 0.3 mm, every longer one 0.8 mm (the filament's retract.length); both kinds are there.
 * - short.z_hop 0 and short.wipe.enabled false: the short hops neither rise nor wipe, the long ones do both. Control:
 *   unset, the short hops rise and wipe as the long ones.
 * - The limit set with every short value the filament's own: the same moves as unset (the rule changes nothing it does not
 *   name). Control: the short length 0.3 mm changes them.
 * - A short length longer than retract.length: refused, the message naming both.
 */
class ShortHopTest : StringSpec({
    val root = Path.of("..").toAbsolutePath().normalize()
    val cfs = Files.newDirectoryStream(root.resolve("test-models/config"), "0*.toml").use { it.map { p -> p.toString() }.sorted() }
    val f = "hardware.filament.pla-white.retract"
    fun run(vararg cv: String): Pair<Int, String> {
        val out = Files.createTempDirectory("plymeld-short-hop").resolve("block.gcode")
        val err = StringBuilder()
        val code = Commands.invoke(listOf("slice") + cfs.flatMap { listOf("-cf", it) } +
            (listOf("plan.pose=as-given", "plan.placement=center", "hardware.machine.example-corexy.firmware.arcs=false",
                "plan.mechanism.motion.avoid_crossing=false") + cv).flatMap { listOf("-cv", it) } +
            listOf("-m", root.resolve("test-models/holeblock.stl").toString(), "-o", out.toString()), { }, { err.append(it).append('\n') })
        return code to (if (code == 0) Files.readString(out) else err.toString())
    }
    fun slice(vararg cv: String): String = run(*cv).let { (code, text) -> withClue(text) { code shouldBe 0 }; text }
    /** The g-code's moves and commands, comments left out. */
    fun moves(g: String) = g.lines().map { it.substringBefore(';').trim() }.filter { it.isNotEmpty() }

    /** One retraction: the travel's straight length (mm), pulled back and pushed back (mm), whether the head rose, and whether it wiped. */
    class Hop(val travelMm: Double, val pulledMm: Double, val pushedMm: Double, val rose: Boolean, val wiped: Boolean)
    /** Every retraction between two lines of one layer (not a layer's first travel, whose retraction is the layer change's). */
    fun hops(g: String): List<Hop> {
        val out = ArrayList<Hop>()
        var x = Double.NaN; var y = Double.NaN; var z = Double.NaN; var layerZ = Double.NaN
        var fromX = 0.0; var fromY = 0.0; var pulled = 0.0; var pushed = 0.0; var rose = false; var wiped = false
        var inHop = false; var newLayer = true
        for (raw in g.lines()) {
            // the layer's marker in either dialect
            if (raw.startsWith(";Z:") || raw.startsWith("; Z_HEIGHT:")) { layerZ = raw.substringAfter(':').trim().toDouble(); newLayer = true; continue }
            val l = raw.substringBefore(';').trim()
            if (l.startsWith("G2 ") || l.startsWith("G3 ")) error("arcs are off: $l")
            if (!l.startsWith("G1 ")) continue
            val w = l.split(' ').drop(1).filter { it.length > 1 }.associate { it[0] to it.substring(1).toDouble() }
            val nx = w['X'] ?: x; val ny = w['Y'] ?: y; val nz = w['Z'] ?: z; val e = w['E']
            val xy = !x.isNaN() && (nx != x || ny != y)
            when {
                e != null && e < 0 -> {
                    if (!inHop) { inHop = true; fromX = x; fromY = y; pulled = 0.0; pushed = 0.0; rose = false; wiped = false }
                    pulled += -e; if (xy) wiped = true
                }
                e != null && e > 0 && xy -> {
                    // the first line laid after the travel: the hop ends where it starts
                    if (inHop && !newLayer) out += Hop(Math.hypot(x - fromX, y - fromY), pulled, pushed, rose, wiped)
                    inHop = false; newLayer = false
                }
                e != null && e > 0 -> if (inHop) pushed += e
            }
            if (inHop && !nz.isNaN() && !layerZ.isNaN() && nz > layerZ + 1e-6) rose = true
            x = nx; y = ny; z = nz
        }
        return out
    }
    fun near(a: Double, b: Double) = Math.abs(a - b) < 1e-4

    "a retracted travel up to the limit pulls back and pushes back the short length, a longer one the full length" {
        val hs = hops(slice("$f.short.travel.max=5 mm", "$f.short.length=0.3 mm"))
        val short = hs.filter { it.travelMm <= 5.0 - 0.01 }; val long = hs.filter { it.travelMm > 5.0 + 0.01 }
        println("short hops ${short.size}, longer ${long.size} of ${hs.size} retractions")
        (short.isNotEmpty() && long.isNotEmpty()) shouldBe true
        short.all { near(it.pulledMm, 0.3) && near(it.pushedMm, 0.3) } shouldBe true
        long.all { near(it.pulledMm, 0.8) && near(it.pushedMm, 0.8) } shouldBe true
    }

    "a short hop's own lift and wipe; control: unset, it rises and wipes as any retracted travel" {
        val own = hops(slice("$f.short.travel.max=5 mm", "$f.short.length=0.3 mm", "$f.short.z_hop=0 mm", "$f.short.wipe.enabled=false"))
        val ownShort = own.filter { it.travelMm <= 5.0 - 0.01 }; val ownLong = own.filter { it.travelMm > 5.0 + 0.01 }
        (ownShort.isNotEmpty() && ownLong.isNotEmpty()) shouldBe true
        ownShort.none { it.rose || it.wiped } shouldBe true
        ownLong.all { it.rose } shouldBe true
        (ownLong.count { it.wiped } > 0) shouldBe true
        val plain = hops(slice("$f.short.travel.max=5 mm", "$f.short.length=0.3 mm")).filter { it.travelMm <= 5.0 - 0.01 }
        plain.all { it.rose } shouldBe true
        (plain.count { it.wiped } > 0) shouldBe true
    }

    "with every short value the filament's own the moves are as unset; control: a shorter length changes them" {
        val unset = moves(slice())
        moves(slice("$f.short.travel.max=5 mm", "$f.short.length=0.8 mm")) shouldBe unset
        (moves(slice("$f.short.travel.max=5 mm", "$f.short.length=0.3 mm")) == unset) shouldBe false
    }

    "a short length longer than retract.length is refused, naming both" {
        val (code, err) = run("$f.short.travel.max=5 mm", "$f.short.length=0.9 mm")
        (code != 0) shouldBe true
        err shouldContain "retract.short.length (0.9 mm)"
        err shouldContain "retract.length (0.8 mm)"
    }
})

private inline fun <T> withClue(clue: String, block: () -> T): T = io.kotest.assertions.withClue(clue.take(2000), block)
