package plymeld.commands

import com.github.ajalt.clikt.core.parse
import com.github.ajalt.clikt.testing.test
import java.nio.file.Files
import java.nio.file.Path

/** What the tests of the regions' support rules share: a machine, square towers as models, and a slice's support lines. */
class SupportRegionBench(name: String) {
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
    fun tower(vararg profile: Pair<Double, Double>): String = solid(profile.toList(), 4) { h -> listOf(-h to -h, h to -h, h to h, -h to h) }

    /** [tower]'s round fellow: its radius at each height of [profile], turned round in [sides] flats. */
    fun turned(sides: Int, vararg profile: Pair<Double, Double>): String =
        solid(profile.toList(), sides) { r -> (0 until sides).map { i -> val a = 2 * Math.PI * i / sides; r * Math.cos(a) to r * Math.sin(a) } }

    /** A prism of the x z outline [xz] (counter-clockwise, all of it in sight of its first corner), from y [y0] to [y1]. */
    fun sideways(xz: List<Pair<Double, Double>>, y0: Double, y1: Double): List<DoubleArray> =
        TechniqueSamples.prism(xz, y0, y1).map { t -> TechniqueSamples.tri(doubleArrayOf(t[0], t[2], t[1]), doubleArrayOf(t[6], t[8], t[7]), doubleArrayOf(t[3], t[5], t[4])) }

    /**
     * A hill falling 0.08 mm in 0.13 mm to the right, and beside it a block whose side steps out [step] mm toward it at z 2.4
     * and leans out by 0.15 mm in 0.08 mm from there to 4.16, [apart] mm from the hill at z 2.4: between them a valley
     * narrowing slowly upward.
     */
    fun valley(apart: Double, step: Double = 0.6): String = TechniqueSamples.stl(sideways(listOf(-2.0 to 0.0, 13.9 to 0.0, 2.2 to 7.2, -2.0 to 7.2), 0.0, 5.0) +
        sideways(listOf(20.0 to 7.2, 6.7 + apart to 7.2, 6.7 + apart to 4.16, 10 + apart to 2.4, 10 + step + apart to 2.4, 10 + step + apart to 0.0, 20.0 to 0.0), 0.0, 5.0))

    private fun solid(profile: List<Pair<Double, Double>>, sides: Int, at: (Double) -> List<Pair<Double, Double>>): String {
        val faces = ArrayList<List<DoubleArray>>()
        fun ring(z: Double, h: Double) = at(h).map { (x, y) -> doubleArrayOf(x, y, z) }
        for ((a, b) in profile.zipWithNext()) { val lo = ring(a.first, a.second); val hi = ring(b.first, b.second)
            for (i in 0 until sides) { val j = (i + 1) % sides; faces += listOf(lo[i], lo[j], hi[j]); faces += listOf(lo[i], hi[j], hi[i]) } }
        ring(profile.first().first, profile.first().second).let { for (i in 1 until sides - 1) faces += listOf(it[0], it[i + 1], it[i]) }
        ring(profile.last().first, profile.last().second).let { for (i in 1 until sides - 1) faces += listOf(it[0], it[i], it[i + 1]) }
        return buildString {
            append("solid t\n")
            for (f in faces) { append("facet normal 0 0 0\nouter loop\n"); for (v in f) append("vertex ${v[0]} ${v[1]} ${v[2]}\n"); append("endloop\nendfacet\n") }
            append("endsolid t\n")
        }
    }
    val d: Path = Files.createTempDirectory("plymeld-$name")
    fun p(n: String) = d.resolve(n).toString()
    fun put(n: String, text: String) { Files.writeString(d.resolve(n), text) }
    fun text(n: String): String = Files.readString(d.resolve(n))
    fun region(name: String, min: String, max: String, rule: String, model: String) =
        "[plan.object.\"$model\".region.$name]\nmin = \"$min\"\nmax = \"$max\"\nsupport = \"$rule\"\n"
    fun slice(out: String, model: String, vararg cfs: String) =
        SliceCommand().test(cfs.flatMap { listOf("-cf", p(it)) } + listOf("-m", p(model), "-o", p(out))).let { it.stderr + it.stdout }
    fun plan(out: String, model: String, vararg cfs: String) =
        PlanCommand().parse(cfs.flatMap { listOf("-cf", p(it)) } + listOf("-m", p(model), "-o", p(out)))
    /** What `plymeld plan` prints: each decision, why, and its facts. */
    fun planWords(model: String, vararg cfs: String): String =
        PlanCommand().test(cfs.flatMap { listOf("-cf", p(it)) } + listOf("-m", p(model))).let { it.stderr + it.stdout }
    /** A laid line of a slice: its feature, its ends (x and y from the bed's middle), its layer's top z and height, and its width, as the file states them (mm). */
    class Bead(val feature: String, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val z: Double, val h: Double, val w: Double) {
        val support get() = feature.startsWith("Support")
        val length get() = Math.hypot(x1 - x0, y1 - y0)
        /** How far (x, y) lies from the line's middle (mm). */
        fun from(x: Double, y: Double): Double {
            val dx = x1 - x0; val dy = y1 - y0; val l2 = dx * dx + dy * dy
            val t = if (l2 == 0.0) 0.0 else (((x - x0) * dx + (y - y0) * dy) / l2).coerceIn(0.0, 1.0)
            return Math.hypot(x - x0 - t * dx, y - y0 - t * dy)
        }
    }
    /** Every support line and every line of the model a slice lays. */
    fun beads(gcode: String): List<Bead> {
        val notModel = setOf("", "Custom", "Prime line", "Skirt", "Brim", "Prime tower", "Prime tower, bridge")
        var x = Double.NaN; var y = Double.NaN; var z = 0.0; var h = 0.0; var w = 0.0; var feature = ""; val out = ArrayList<Bead>()
        for (l in Files.readString(d.resolve(gcode)).lines()) {
            when {
                l.startsWith("; Z_HEIGHT: ") -> z = l.removePrefix("; Z_HEIGHT: ").toDouble()
                l.startsWith("; FEATURE: ") -> feature = l.removePrefix("; FEATURE: ")
                l.startsWith("; LAYER_HEIGHT: ") -> h = l.removePrefix("; LAYER_HEIGHT: ").toDouble()
                l.startsWith("; LINE_WIDTH: ") -> w = l.removePrefix("; LINE_WIDTH: ").toDouble()
                l.startsWith("G2 ") || l.startsWith("G3 ") -> error("an arc in $gcode: the bench's machine lays none")
            }
            if (!l.startsWith("G1 ")) continue
            val v = l.substringBefore(';').trim().split(' ').drop(1).filter { it.length > 1 }.associate { it[0] to it.substring(1).toDouble() }
            val nx = v['X'] ?: x; val ny = v['Y'] ?: y
            if ((v['E'] ?: 0.0) > 0 && (nx != x || ny != y) && feature !in notModel) out += Bead(feature, x - 125, y - 125, nx - 125, ny - 125, z, h, w)
            x = nx; y = ny
        }
        return out
    }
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
}
