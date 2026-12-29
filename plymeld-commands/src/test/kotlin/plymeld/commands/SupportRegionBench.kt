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
