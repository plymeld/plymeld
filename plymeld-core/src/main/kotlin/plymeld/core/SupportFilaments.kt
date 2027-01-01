package plymeld.core

import plymeld.geom.Polygon
import plymeld.geom.Polygons
import plymeld.model.Context
import plymeld.model.Resolver
import plymeld.model.Setup

/**
 * Support laid in another filament than the material it holds up (plan.support.filament.<key>,
 * plan.support.interface.filament.<key>): which spool lays the support, and the interface, under each of an object's spools
 * ([Assign], [of]), and an object's support split by column into the spools that lay it ([split]).
 *
 * The rule: support holding up material of one filament is laid in the support filament named for that filament's key
 * (hardware.filament.<key>, not the model's filament number); a filament with no pair keeps its support where it is laid
 * without the setting (plan.support.slot, else whichever filament is loaded), and with an interface pair alone only its
 * interface moves. A column of support (support lines that meet on a layer or between neighboring layers: the body under a face and
 * its roof) that holds up material of several filaments takes the mapping of the one it holds up
 * most, by area, so a column is laid in one material: support of two materials in one column would bond to neither, and
 * one filament's support standing on another's could part mid-column.
 */
object SupportFilaments {
    /**
     * By each of an object's spools (the material held up), the spool that lays its support and the one that lays its
     * interface; null = laid as without the setting.
     */
    class Assign(val support: Map<String, String?>, val iface: Map<String, String?>) {
        /** Whether any support or interface goes to a spool other than the one it holds up. */
        val moves: Boolean get() = support.any { (h, s) -> s != null && h != s } || iface.any { (h, s) -> s != null && h != s }
        /** Every spool a pair names to lay support or interface of the object. */
        val spools: Set<String> get() = (support.values + iface.values).filterNotNull().toSet()
    }

    /** An object's support split by [SupportFilaments.split]: by the spool a pair names ([by]), and what no pair names, laid as without the setting. */
    class Split(val by: Map<String, List<List<ToolPath>>>, val support: List<List<ToolPath>>, val iface: List<List<ToolPath>>)

    /** `petg=pla,pla=pva` (plan.support.filament's text) as a map; null for none. */
    fun parse(text: String?): Map<String, String>? = text?.takeIf { it.isNotBlank() }?.split(',')?.associate { pair ->
        val (k, v) = pair.split('=', limit = 2).also { require(it.size == 2) { "'$pair' is not held=support, two filament keys (plan.support.filament)" } }
        k.trim() to v.trim()
    }

    /**
     * Object [objectIndex]'s [Assign] from plan.support.filament and plan.support.interface.filament, or null when neither
     * names a filament it prints with, or support is locked off. A filament without a support pair: null (as without the
     * setting); without an interface pair: its support pair's spool, else null. A support filament is laid from the object's own spool of it, else the loadout's first slot
     * holding it; one not loaded is refused (ConfigSetup refuses it first, naming the line). [record]: the values read
     * count as used by the print.
     */
    fun of(setup: Setup, objectIndex: Int, record: Boolean = true): Assign? {
        val ctx = Context(objectIndex, record = record)
        // support locked off: nothing to lay (a pair naming a filament not loaded is then not refused either)
        if (Resolver.resolveOrNull(setup, "plan.support.enabled", ctx)?.value == false) return null
        val sup = parse(Resolver.resolveOrNull(setup, "plan.support.filament", ctx)?.value as String?)
        val itf = parse(Resolver.resolveOrNull(setup, "plan.support.interface.filament", ctx)?.value as String?)
        if (sup == null && itf == null) return null
        val o = setup.objects[objectIndex]
        val own = (listOf(o.spool) + o.parts.map { it.spool }).distinct()
        // pairs only for filaments the object does not print: none applies
        if (own.none { h -> setup.spool(h).material.let { sup?.containsKey(it) == true || itf?.containsKey(it) == true } }) return null
        fun spoolOf(filament: String, id: String): String = own.firstOrNull { setup.spool(it).material == filament }
            ?: setup.spools.firstOrNull { it.material == filament }?.id
            ?: throw IllegalArgumentException("$id: '${o.name}' lays support in filament '$filament', which is not loaded on a tool")
        val s = own.associateWith { h -> sup?.get(setup.spool(h).material)?.let { spoolOf(it, "plan.support.filament") } }
        val i = own.associateWith { h -> itf?.get(setup.spool(h).material)?.let { spoolOf(it, "plan.support.interface.filament") } ?: s[h] }
        return Assign(s, i)
    }

    /**
     * An object's support ([support]) and interface ([iface]) paths per layer split into the spools that lay them: each
     * column's paths go to the spool [assign] gives the spool it holds up most, support then interface on each layer; where
     * it gives none, they stay with the support laid as without the setting ([Split.support], [Split.iface]).
     * [areas]: each spool's areas of the object per layer (several units on one spool count together); [over]: by layer, the
     * lowest layer clear of support's top there by the top gap (Supports.overRoof; what it holds up lies no higher). A column holding up nothing of the object
     * (standing on it, under no face) is laid as one holding up [fallback]; equal areas go to the spool first in [order].
     */
    fun split(support: List<List<ToolPath>>, iface: List<List<ToolPath>>, areas: List<Pair<String, List<List<Polygon>>>>, over: (Int) -> Int,
              assign: Assign, fallback: String, order: List<String>): Split {
        val n = maxOf(support.size, iface.size)
        val paths = List(n) { i -> support.getOrNull(i).orEmpty() + iface.getOrNull(i).orEmpty() }
        val column = columns(paths)
        // the area each column holds up, by spool
        val held = HashMap<Int, HashMap<String, Double>>()
        val bySpool = areas.groupBy({ it.first }, { it.second })
        val regions = bySpool.mapValues { (_, ls) -> List(n) { i -> Region(ls.flatMap { it.getOrNull(i).orEmpty() }) } }
        for (i in 0 until n) for ((k, p) in paths[i].withIndex()) {
            val c = column[i][k]
            sample(p) { x, y, mm2 ->
                for (j in i + 1..minOf(n - 1, over(i))) {
                    val sp = regions.entries.firstOrNull { (_, r) -> r[j].inside(x, y) }?.key ?: continue
                    held.getOrPut(c) { HashMap() }.merge(sp, mm2, Double::plus)
                    break
                }
            }
        }
        val rank = order.withIndex().associate { it.value to it.index }
        fun heldBy(c: Int): String = held[c]?.entries?.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { rank[it.key] ?: Int.MAX_VALUE })?.first()?.key ?: fallback
        val out = LinkedHashMap<String, MutableList<MutableList<ToolPath>>>()
        fun into(sp: String) = out.getOrPut(sp) { MutableList(n) { ArrayList() } }
        val restSupport = List(n) { ArrayList<ToolPath>() }; val restIface = List(n) { ArrayList<ToolPath>() }
        for (i in 0 until n) {
            val sCount = support.getOrNull(i)?.size ?: 0
            // support first on the layer, then interface, each in its planned order
            for ((k, p) in paths[i].withIndex()) {
                val h = heldBy(column[i][k])
                val sp = if (k < sCount) assign.support[h] else assign.iface[h]
                if (sp != null) into(sp)[i].add(p) else (if (k < sCount) restSupport else restIface)[i].add(p)
            }
        }
        return Split(out, restSupport, restIface)
    }

    /** A layer's areas for point tests: its polygons with their bounds (inside: within an odd number of them, outer loops and holes alike). */
    private class Region(val ps: List<Polygon>) {
        private val bs = ps.map { it.bounds() }
        fun inside(x: Long, y: Long): Boolean {
            var odd = false
            for ((k, p) in ps.withIndex()) { val b = bs[k]; if (x < b[0] || x > b[2] || y < b[1] || y > b[3]) continue; if (Polygons.contains(p, x, y)) odd = !odd }
            return odd
        }
    }

    /** Points along [p] a line width apart (at least [STEP_MIN_UM]), each with the area of line it stands for (mm²). */
    private inline fun sample(p: ToolPath, at: (Long, Long, Double) -> Unit) {
        val m = p.xy.size / 2
        if (m == 0) return
        val step = maxOf(p.widthUm, STEP_MIN_UM).toDouble()
        val segs = if (p.closed) m else m - 1
        if (segs <= 0) { at(p.xy[0], p.xy[1], p.widthUm * p.widthUm / 1e6); return }
        for (k in 0 until segs) {
            val j = (k + 1) % m
            val ax = p.xy[2 * k].toDouble(); val ay = p.xy[2 * k + 1].toDouble(); val dx = p.xy[2 * j] - ax; val dy = p.xy[2 * j + 1] - ay
            val len = Math.hypot(dx, dy)
            val pieces = maxOf(1, Math.ceil(len / step).toInt())
            val mm2 = len / pieces * p.widthUm / 1e6
            for (q in 0 until pieces) { val t = (q + 0.5) / pieces; at(Math.round(ax + t * dx), Math.round(ay + t * dy), mm2) }
        }
    }

    /** The finest sampling along a support line (µm): a numerical step, finer than any line, not a physical value. */
    private const val STEP_MIN_UM = 200L

    /**
     * Each path's column, per layer ([paths]: the support and interface paths of each layer): paths whose extents (their
     * bounds grown by half their width) meet on one layer, or on neighboring layers, are one column.
     */
    fun columns(paths: List<List<ToolPath>>): List<IntArray> {
        val start = IntArray(paths.size + 1).also { for (i in paths.indices) it[i + 1] = it[i] + paths[i].size }
        val parent = IntArray(start.last()) { it }
        fun find(a: Int): Int { var x = a; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        fun union(a: Int, b: Int) { val ra = find(a); val rb = find(b); if (ra != rb) { if (ra < rb) parent[rb] = ra else parent[ra] = rb } }
        val boxes = paths.map { ps -> ps.map { p ->
            var x0 = Long.MAX_VALUE; var y0 = Long.MAX_VALUE; var x1 = Long.MIN_VALUE; var y1 = Long.MIN_VALUE
            for (k in 0 until p.xy.size / 2) { val x = p.xy[2 * k]; val y = p.xy[2 * k + 1]; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
            val g = p.widthUm / 2
            longArrayOf(x0 - g, y0 - g, x1 + g, y1 + g)
        } }
        fun meet(a: LongArray, b: LongArray) = a[0] <= b[2] && b[0] <= a[2] && a[1] <= b[3] && b[1] <= a[3]
        for (i in paths.indices) {
            val here = boxes[i].indices.sortedBy { boxes[i][it][0] }
            for ((q, a) in here.withIndex()) for (r in q + 1 until here.size) {
                val b = here[r]
                if (boxes[i][b][0] > boxes[i][a][2]) break
                if (meet(boxes[i][a], boxes[i][b])) union(start[i] + a, start[i] + b)
            }
            if (i + 1 < paths.size) for ((a, ba) in boxes[i].withIndex()) for ((b, bb) in boxes[i + 1].withIndex()) if (meet(ba, bb)) union(start[i] + a, start[i + 1] + b)
        }
        return paths.indices.map { i -> IntArray(paths[i].size) { find(start[i] + it) } }
    }
}
