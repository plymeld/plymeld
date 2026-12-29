package plymeld.commands

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A part's own motion and cooling values apply to that part's lines, the rest of the object keeping its own. One object of
 * two 10 x 10 x 3 mm boxes 5 mm apart on one filament, its part b with `plan.object.pair.part.b.mechanism.motion.speed.factor
 * = 50%`, its own visible acceleration (1234 mm/s2) and its own part fan (100 %, the object's 40 %): b's lines print at half
 * a's speeds (its outer and inner walls above the first layer, and its first layer), its outer walls at 1234 mm/s2 and its
 * fan at 100 %; a's lines at the object's own (the visible lines' 100 mm/s, its 3000 mm/s2 and 40 %). Control: the same
 * object without the part's values, b's lines as a's. A part's minimum layer time (the cooling slow-down on, every line by one factor) holds the
 * object's layer to it, so a's lines slow too; control: without it, a's lines at their own speed. A part's value no stage
 * reads (part a's density, the value it has anyway) is reported after the slice; control: b's values, read, are not. Parts
 * setting the same values (b and c of three boxes, walls 2.4 mm thick) are planned with the first's settings: c's walls laid
 * as b's and its values not reported; control: c's density set to the value it has anyway, reported.
 * On a plate of two objects (the pair and a box beside it, written together), b's values apply to b's lines alone, a's
 * and the other object's lines unchanged; control: without them, all alike. Inner walls' own speed and acceleration, set on
 * one part, on its object, and on the other object, reach the inner walls of each and no other line; control: none set, all at
 * the machine's. A travel's route is the plate's: an object's
 * avoid_crossing is refused with the reason, on a plate of several objects as on one; control: the plate's changes the
 * travels.
 */
class PartMotionTest : StringSpec({
    fun config(part: String, cooling: String = "slowdown.enabled = false", style: String = "hidden_first", placement: String = "center", motion: String = "") = """
        [hardware.machine.m]
        model = "qidi-q2"
        build.x = "250 mm"
        build.y = "250 mm"
        build.z = "250 mm"
        motion.travel.speed = "300 mm/s"
        motion.print.speed = "120 mm/s"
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
        [hardware.machine.m.loadout]
        plate = "pei"
        tool.t1.filament = "pla-generic"
        [hardware.filament.pla-generic.cooling]
        $cooling
        [plan]
        pose = "as-given"
        placement = "$placement"
        [plan.mechanism.adhesion.prime]
        enabled = false
        [plan.mechanism.motion]
        visible.speed = "100 mm/s"
        visible.acceleration = "3000 mm/s2"
        first_layer.speed = "40 mm/s"
        $motion
        [plan.mechanism.cooling]
        fan = "40%"
        slowdown.style = "$style"
        [plan.layer.infill]
        density = "15%"
        $part
    """.trimIndent()
    val bMotion = """
        [plan.object.pair.part.b.mechanism.motion]
        speed.factor = "50%"
        visible.acceleration = "1234 mm/s2"
        [plan.object.pair.part.b.mechanism.cooling]
        fan = "100%"
    """.trimIndent()

    /** Box triangles over [x0, x1] x [0, 10] x [0, 3] mm, as 3MF vertices and triangles. */
    fun boxMesh(x0: Double, x1: Double): String {
        val v = listOf(doubleArrayOf(x0, 0.0, 0.0), doubleArrayOf(x1, 0.0, 0.0), doubleArrayOf(x1, 10.0, 0.0), doubleArrayOf(x0, 10.0, 0.0),
            doubleArrayOf(x0, 0.0, 3.0), doubleArrayOf(x1, 0.0, 3.0), doubleArrayOf(x1, 10.0, 3.0), doubleArrayOf(x0, 10.0, 3.0))
        val f = listOf(listOf(0, 2, 1), listOf(0, 3, 2), listOf(4, 5, 6), listOf(4, 6, 7), listOf(0, 1, 5), listOf(0, 5, 4),
            listOf(1, 2, 6), listOf(1, 6, 5), listOf(2, 3, 7), listOf(2, 7, 6), listOf(3, 0, 4), listOf(3, 4, 7))
        return "<mesh><vertices>" + v.joinToString("") { "<vertex x=\"${it[0]}\" y=\"${it[1]}\" z=\"${it[2]}\"/>" } + "</vertices><triangles>" +
            f.joinToString("") { "<triangle v1=\"${it[0]}\" v2=\"${it[1]}\" v3=\"${it[2]}\"/>" } + "</triangles></mesh>"
    }
    val d: Path = Files.createTempDirectory("plymeld-part-motion")
    /** A 3MF project of one object [name] at x [atX] mm (y 100), its [parts] (name to box's x range) on filament 1. */
    fun project(name: String, atX: Double, parts: List<Pair<String, ClosedFloatingPointRange<Double>>>): Path = d.resolve("$name.3mf").also { p ->
        val id = parts.size + 1
        ZipOutputStream(Files.newOutputStream(p)).use { z ->
            z.putNextEntry(ZipEntry("3D/3dmodel.model"))
            z.write(("""<?xml version="1.0" encoding="utf-8"?><model unit="millimeter" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02"><resources>""" +
                parts.withIndex().joinToString("") { (i, pt) -> """<object id="${i + 1}" type="model">${boxMesh(pt.second.start, pt.second.endInclusive)}</object>""" } +
                """<object id="$id" type="model"><components>""" + parts.indices.joinToString("") { """<component objectid="${it + 1}"/>""" } + """</components></object>""" +
                """</resources><build><item objectid="$id" transform="1 0 0 0 1 0 0 0 1 $atX 100 0"/></build></model>""").toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("Metadata/model_settings.config"))
            z.write(("""<?xml version="1.0" encoding="UTF-8"?><config><object id="$id"><metadata key="name" value="$name"/>""" +
                parts.withIndex().joinToString("") { (i, pt) -> """<part id="${i + 1}" subtype="normal_part"><metadata key="name" value="${pt.first}"/><metadata key="extruder" value="1"/></part>""" } +
                """</object></config>""").toByteArray())
            z.closeEntry()
        }
    }
    /** A project of one object, boxes a (x 0 to 10) and b (x 15 to 25) as its parts. */
    val project: Path = project("pair", 100.0, listOf("a" to 0.0..10.0, "b" to 15.0..25.0))
    /** A second object, one box (x 0 to 10), placed 15 mm right of the pair's b where the plate keeps the models as given. */
    val solo: Path = project("solo", 140.0, listOf("box" to 0.0..10.0))

    /** One printing move: its part ("a" or "b", by where it lies; "solo" for the second object), layer, feature, feed (mm/s), the acceleration and fan in force. */
    data class Move(val part: String, val layer: Int, val feature: String, val feed: Double, val accel: Double, val fan: Double)
    class Sliced(val moves: List<Move>, val said: List<String>, val gcode: String) {
        /** The feeds of [part]'s [feature] moves on [layers], rounded to 0.1 mm/s, distinct. */
        fun feeds(part: String, feature: String, layers: IntRange) = moves.filter { it.part == part && it.feature == feature && it.layer in layers }.map { Math.round(it.feed * 10) / 10.0 }.distinct().sorted()
    }

    var n = 0
    /** `plymeld slice` of [models] with [cfgText]: its exit code, what it said, and its g-code (empty when refused). */
    fun run(cfgText: String, models: List<Path>): Triple<Int, List<String>, String> {
        val name = "pair-${n++}"
        val cfg = d.resolve("$name.toml").also { Files.writeString(it, cfgText) }
        val out = d.resolve("$name.gcode")
        val said = ArrayList<String>()
        val code = Commands.invoke(listOf("slice", "-cf", cfg.toString()) + models.flatMap { listOf("-m", it.toString()) } + listOf("-o", out.toString()), { said += it })
        return Triple(code, said, if (code == 0) Files.readString(out) else "")
    }
    fun slice(cfgText: String, models: List<Path> = listOf(project)): Sliced {
        val (code, said, gcode) = run(cfgText, models)
        code shouldBe 0
        // each printing move with its x (its middle) for now: the part is told by which side of the gap between the boxes it lies
        val raw = ArrayList<Pair<Double, Move>>()
        var layer = -1; var feature = ""; var x = Double.NaN; var y = Double.NaN; var f = 0.0; var a = Double.NaN; var fan = 0.0
        for (l in gcode.lines()) {
            if (l.startsWith("; PLYMELD_SOURCE_BLOCK_START")) break
            when {
                l.startsWith("; CHANGE_LAYER") -> layer++
                l.startsWith("; FEATURE: ") -> feature = l.removePrefix("; FEATURE: ")
                l.startsWith("M204 S") -> a = l.removePrefix("M204 S").trim().toDouble()
                l.startsWith("SET_VELOCITY_LIMIT") && "ACCEL=" in l -> a = Regex("ACCEL=([0-9.]+)").find(l)!!.groupValues[1].toDouble()
                l.startsWith("M106") -> fan = Regex(" S([0-9.]+)").find(l)!!.groupValues[1].toDouble() / 255 * 100
                l.startsWith("M107") -> fan = 0.0
                l.startsWith("G1 ") || l.startsWith("G0 ") -> {
                    Regex(" F([0-9.]+)").find(l)?.let { f = it.groupValues[1].toDouble() / 60 }
                    val nx = Regex(" X(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: x
                    val ny = Regex(" Y(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: y
                    val e = Regex(" E(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: 0.0
                    if ((nx != x || ny != y) && e > 0 && !x.isNaN()) raw += (nx + x) / 2 to Move("", layer, feature, f, a, fan)
                    x = nx; y = ny
                }
                l.startsWith("G2 ") || l.startsWith("G3 ") -> error("arcs are off in this config: $l")
            }
        }
        // box a is the pair's left 10 mm, box b its right 10 mm, 5 mm apart: alone, the gap's middle is halfway across what is
        // printed; with the solo box 15 mm right of b, a ends 12.5 mm and b 32.5 mm right of the leftmost line
        val x0 = raw.minOf { it.first }
        val mid = (x0 + raw.maxOf { it.first }) / 2
        fun part(mx: Double) = if (models.size == 1) (if (mx < mid) "a" else "b") else when { mx < x0 + 12.5 -> "a"; mx < x0 + 32.5 -> "b"; else -> "solo" }
        return Sliced(raw.map { (mx, m) -> m.copy(part = part(mx)) }, said, gcode)
    }

    "a part's speed factor, visible acceleration and fan apply to its lines alone; control: without them, its lines as the other part's" {
        val own = slice(config(bMotion))
        val plain = slice(config(""))
        val above = 1..Int.MAX_VALUE
        for (feature in listOf("Outer wall", "Inner wall")) {
            println("$feature feeds, part a / b: with b's own values ${own.feeds("a", feature, above)} / ${own.feeds("b", feature, above)}; without ${plain.feeds("a", feature, above)} / ${plain.feeds("b", feature, above)}")
            // the control: without the part's values, b's lines at a's speeds (so the halving below can fail)
            plain.feeds("b", feature, above) shouldBe plain.feeds("a", feature, above)
            // a's lines unchanged by b's values; b's at half of them
            own.feeds("a", feature, above) shouldBe plain.feeds("a", feature, above)
            own.feeds("b", feature, above) shouldBe own.feeds("a", feature, above).map { Math.round(it * 5) / 10.0 }
        }
        own.feeds("a", "Outer wall", above) shouldBe listOf(100.0)
        // the first layer: b's at half the 40 mm/s, a's at it
        own.feeds("a", "Outer wall", 0..0) shouldBe listOf(40.0)
        own.feeds("b", "Outer wall", 0..0) shouldBe listOf(20.0)
        // the visible acceleration and the fan of each part's outer walls above the first layer (where the fan is on)
        fun accels(s: Sliced, part: String) = s.moves.filter { it.part == part && it.feature == "Outer wall" && it.layer >= 3 }.map { it.accel }.distinct()
        fun fans(s: Sliced, part: String) = s.moves.filter { it.part == part && it.feature == "Outer wall" && it.layer >= 3 }.map { Math.round(it.fan) }.distinct()
        println("outer-wall accelerations a / b: ${accels(own, "a")} / ${accels(own, "b")} (without: ${accels(plain, "b")}); fans ${fans(own, "a")} / ${fans(own, "b")} (without: ${fans(plain, "b")})")
        accels(own, "a") shouldBe listOf(3000.0)
        accels(own, "b") shouldBe listOf(1234.0)
        accels(plain, "b") shouldBe listOf(3000.0)
        fans(own, "a") shouldBe listOf(40L)
        fans(own, "b") shouldBe listOf(100L)
        fans(plain, "b") shouldBe listOf(40L)
        // every value set for part b was read: none reported
        own.said.none { "part.b." in it && it.startsWith("warning:") } shouldBe true
    }

    "a part's minimum layer time holds its object's layer to it; control: without it, the layer at its own speed" {
        val slow = "slowdown.enabled = true\nlayer.time.min = \"2 s\"\nspeed.min = \"5 mm/s\""
        // every line of a layer slowed by one factor (slowdown.style = even), so the outer walls show it on every layer
        val own = slice(config("[plan.object.pair.part.b.mechanism.cooling]\nlayer.time.min = \"40 s\"", slow, "even"))
        val plain = slice(config("", slow, "even"))
        val above = 2..Int.MAX_VALUE
        val ownA = own.feeds("a", "Outer wall", above); val plainA = plain.feeds("a", "Outer wall", above)
        println("part a's outer-wall feeds above layer 1: b's minimum 40 s $ownA; none $plainA")
        plainA shouldBe listOf(100.0)              // the control: a 2 s minimum leaves the layer at its speeds
        (ownA.max() < 50.0) shouldBe true          // b's 40 s slows the object's whole layer
    }

    "a part's value no stage reads is reported; control: a part's values that apply are not" {
        val s = slice(config("[plan.object.pair.part.a.layer.infill]\ndensity = \"15%\"\n$bMotion"))
        val warned = s.said.filter { it.startsWith("warning:") && "part." in it }
        println(warned.joinToString("\n"))
        warned.size shouldBe 1
        warned.single() shouldContain "plan.object.pair.part.a.layer.infill.density"
        warned.single() shouldContain "nothing in this slice read it for part 'a'"
        warned.single() shouldNotContain "part.b."
        s.moves.map { it.part }.distinct().sorted() shouldContainAll listOf("a", "b")
    }

    "parts setting the same values share their first's settings: each one's value counts as read and lays its lines; control: a value a part has anyway is still reported" {
        // three boxes 5 mm apart: a at the object's walls, b and c each with walls 2.4 mm thick (planned as one group, with b's settings)
        val trio = project("trio", 100.0, listOf("a" to 0.0..10.0, "b" to 15.0..25.0, "c" to 30.0..40.0))
        val thick = { p: String -> "[plan.object.trio.part.$p.layer]\nwalls.thickness = \"2.4 mm\"\ntop.thickness = \"1.2 mm\"" }
        fun cfg(extra: String) = config(thick("b") + "\n" + thick("c") + "\n" + extra)
        /** What the slice said about parts, and each part's inner-wall moves on layer 5 (a, b, c by x: 12.5 and 27.5 mm right of the leftmost line). */
        fun read(extra: String): Pair<List<String>, Map<String, Int>> {
            val (code, said, gcode) = run(cfg(extra), listOf(trio))
            code shouldBe 0
            val mids = ArrayList<Double>(); var layer = -1; var feature = ""; var x = Double.NaN; val all = ArrayList<Double>()
            for (l in gcode.lines()) {
                if (l.startsWith("; PLYMELD_SOURCE_BLOCK_START")) break
                if (l.startsWith("; CHANGE_LAYER")) layer++
                if (l.startsWith("; FEATURE: ")) feature = l.removePrefix("; FEATURE: ")
                if (l.startsWith("G1 ")) {
                    val nx = Regex(" X(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: x
                    val e = Regex(" E(-?[0-9.]+)").find(l)?.groupValues?.get(1)?.toDouble() ?: 0.0
                    if (e > 0 && !x.isNaN()) { all += (nx + x) / 2; if (layer == 5 && feature == "Inner wall") mids += (nx + x) / 2 }
                    x = nx
                }
            }
            val x0 = all.min()
            val byPart = mids.groupingBy { when { it < x0 + 12.5 -> "a"; it < x0 + 27.5 -> "b"; else -> "c" } }.eachCount()
            return said.filter { it.startsWith("warning:") && ".part." in it } to byPart
        }
        val (warned, walls) = read("")
        println("warnings: $warned; inner-wall moves on layer 5 by part: $walls")
        warned shouldBe emptyList()
        walls.getValue("c") shouldBe walls.getValue("b")
        (walls.getValue("c") > walls.getValue("a")) shouldBe true
        // the control: c's density set to the object's own (15 %), the value it has anyway, is reported for c
        val (controlWarned, _) = read("[plan.object.trio.part.c.layer.infill]\ndensity = \"15%\"")
        println("control: $controlWarned")
        controlWarned.size shouldBe 1
        controlWarned.single() shouldContain "plan.object.trio.part.c.layer.infill.density"
    }

    "on a plate of two objects, a part's speed factor, acceleration and fan apply to its lines alone; control: without them, its lines as the rest's" {
        val both = listOf(project, solo)
        val own = slice(config(bMotion, placement = "as-given"), both)
        val plain = slice(config("", placement = "as-given"), both)
        own.gcode shouldContain "; object start solo"     // two objects on the plate: written together (Job), not one object's slice
        val above = 1..Int.MAX_VALUE
        for (feature in listOf("Outer wall", "Inner wall")) {
            println("$feature feeds on the plate, a / b / solo: with b's own values ${own.feeds("a", feature, above)} / ${own.feeds("b", feature, above)} / ${own.feeds("solo", feature, above)}; without ${plain.feeds("a", feature, above)} / ${plain.feeds("b", feature, above)} / ${plain.feeds("solo", feature, above)}")
            // the control: without the part's values, b's lines and the other object's at a's speeds
            plain.feeds("b", feature, above) shouldBe plain.feeds("a", feature, above)
            plain.feeds("solo", feature, above) shouldBe plain.feeds("a", feature, above)
            // a's and the other object's lines unchanged by b's values; b's at half of them
            own.feeds("a", feature, above) shouldBe plain.feeds("a", feature, above)
            own.feeds("solo", feature, above) shouldBe plain.feeds("solo", feature, above)
            own.feeds("b", feature, above) shouldBe own.feeds("a", feature, above).map { Math.round(it * 5) / 10.0 }
        }
        own.feeds("b", "Outer wall", 0..0) shouldBe listOf(20.0)
        own.feeds("solo", "Outer wall", 0..0) shouldBe listOf(40.0)
        fun accels(s: Sliced, part: String) = s.moves.filter { it.part == part && it.feature == "Outer wall" && it.layer >= 3 }.map { it.accel }.distinct()
        fun fans(s: Sliced, part: String) = s.moves.filter { it.part == part && it.feature == "Outer wall" && it.layer >= 3 }.map { Math.round(it.fan) }.distinct()
        println("outer-wall accelerations a / b / solo: ${accels(own, "a")} / ${accels(own, "b")} / ${accels(own, "solo")}; fans ${fans(own, "a")} / ${fans(own, "b")} / ${fans(own, "solo")}")
        accels(own, "b") shouldBe listOf(1234.0)
        accels(own, "a") shouldBe listOf(3000.0)
        accels(own, "solo") shouldBe listOf(3000.0)
        accels(plain, "b") shouldBe listOf(3000.0)
        fans(own, "b") shouldBe listOf(100L)
        fans(own, "solo") shouldBe listOf(40L)
        fans(plain, "b") shouldBe listOf(40L)
        own.said.none { "part.b." in it && it.startsWith("warning:") } shouldBe true
    }

    "inner walls at the speed and acceleration of their part, their object, or the other object, no other line changed; control: none set, all at the machine's" {
        val both = listOf(project, solo)
        val inner = listOf("object.pair" to (80 to 2000), "object.pair.part.b" to (50 to 1100), "object.solo" to (110 to 4200)).joinToString("\n") { (at, v) ->
            "[plan.$at.mechanism.motion]\ninner_walls.speed = \"${v.first} mm/s\"\ninner_walls.acceleration = \"${v.second} mm/s2\"" }
        val own = slice(config(inner, placement = "as-given"), both)
        val plain = slice(config("", placement = "as-given"), both)
        val above = 1..Int.MAX_VALUE
        fun accels(s: Sliced, part: String, feature: String) = s.moves.filter { it.part == part && it.feature == feature && it.layer >= 1 }.map { it.accel }.distinct()
        for ((part, v) in listOf("a" to (80.0 to 2000.0), "b" to (50.0 to 1100.0), "solo" to (110.0 to 4200.0))) {
            own.feeds(part, "Inner wall", above) shouldBe listOf(v.first)
            accels(own, part, "Inner wall") shouldBe listOf(v.second)
            plain.feeds(part, "Inner wall", above) shouldBe listOf(120.0)
            accels(plain, part, "Inner wall") shouldBe listOf(5000.0)
            for (feature in listOf("Outer wall", "Sparse infill")) {
                own.feeds(part, feature, above) shouldBe plain.feeds(part, feature, above)
                accels(own, part, feature) shouldBe accels(plain, part, feature)
            }
        }
        own.said.none { "inner_walls" in it && it.startsWith("warning:") } shouldBe true
    }

    "an object's travel route is refused, with the reason, on a plate of several objects as on one; control: the plate's is read and changes the travels" {
        val both = listOf(project, solo)
        for (models in listOf(both, listOf(project))) {
            val (code, said, _) = run(config("[plan.object.pair.mechanism.motion]\navoid_crossing = false", placement = "as-given"), models)
            println(said.filter { "avoid_crossing" in it }.joinToString("\n"))
            (code != 0) shouldBe true
            said.any { "plan.mechanism.motion.avoid_crossing cannot be set for an object; it applies to the plate: the travels of a layer are routed together" in it } shouldBe true
        }
        // the control: the same value on the plate is accepted and reaches the plate's writer (the travels change)
        val routed = slice(config("", placement = "as-given"), both).gcode
        val straight = slice(config("", placement = "as-given", motion = "avoid_crossing = false"), both).gcode
        fun travels(g: String) = g.lines().takeWhile { !it.startsWith("; PLYMELD_SOURCE_BLOCK_START") }.filter { (it.startsWith("G1 ") || it.startsWith("G0 ")) && " E" !in it && " X" in it }
        println("travel moves on the plate: avoid_crossing on ${travels(routed).size}, off ${travels(straight).size}")
        (travels(routed) == travels(straight)) shouldBe false
    }

})
