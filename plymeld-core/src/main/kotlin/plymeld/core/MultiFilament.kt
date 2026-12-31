package plymeld.core

import plymeld.program.Progress
import plymeld.program.Counter
import plymeld.geom.Booleans
import plymeld.geom.Polygon
import plymeld.model.SliceSettings

/**
 * Multi-color step 2: one object whose parts are on different spools, planned per filament.
 *
 *  - each layer is split into non-overlapping areas per filament ([FilamentAreas], overlap by
 *    [precedence]);
 *  - the WHOLE object is planned once (walls, regions) only as the reference for what each
 *    filament's paths rest on, are covered by, and bridge over;
 *  - each filament's areas get their own walls (a crisp edge where two colors meet), regions and
 *    paths, judged against the whole object;
 *  - brim and supports are made once, in the pass of [objectSpool] (the object's own spool); the supports are then laid
 *    by the filament the layer's order gives them, or, where the object names its support's filaments, each column in
 *    the pass of its own support filament (SupportFilaments, [Result.supportBy]);
 *  - the filaments' order on each layer ([layerOrder]), then the print steps ([steps]): a tool change
 *    between object blocks, each followed by the new tool's purge into the [PurgeTower].
 * The g-code itself is the writer's (plymeld-gcode).
 */
object MultiFilament {
    /** False: each filament's walls judge their pockets alone, not with the ground the others leave bare beside them ([wallsBeside]; a test's control). */
    @Volatile var pocketsBeside: Boolean = true
    /** True: each filament's walls read the filaments planned before it as built again ([wallsBeside]'s inSequence; a test's control). */
    @Volatile var pocketsInSequence: Boolean = false
    /** False: every filament with a tip at a hole lays a line into it, not only the one holding more of it ([wallsBeside]; a test's control). */
    @Volatile var oneLinePerHole: Boolean = true
    /** plan.mechanism.purge.into: where the purge after a change goes ([steps]). */
    val PURGE_INTO = listOf("tower", "infill", "infill_and_object")
    /** What a filament lays first after a change on a layer: its infill, hidden inside the model (sparse and internal solid). */
    private val HIDDEN_FIRST = setOf(Feature.SPARSE, Feature.SOLID)
    /**
     * One filament's share of the object, or one settings group's share of a filament ([unit]:
     * parts on one spool with the same own settings), with its layers' areas and planned paths.
     */
    class FilamentPlan(val spool: String, val areas: List<List<Polygon>>, val layers: List<LayerPlanOut>, val unit: String = spool)

    /**
     * [timingMs]: wall time of each phase of [plan] (split, whole object, then each filament's walls/regions/paths).
     * [support] / [supportInterface]: per layer, the object's support paths, kept apart from every
     * filament's paths: which filament prints them is decided when the layer is ordered ([steps]).
     * [supportBy]: the support and interface paths per layer by the spool that lays them, where the object names its support's
     * filaments (SupportFilaments.split; [support] and [supportInterface] are then empty); each laid first in its spool's pass.
     */
    class Result(val filaments: List<FilamentPlan>, val overlapUm2PerLayer: DoubleArray, val whole: Planner.Whole,
                 val timingMs: Map<String, Long> = emptyMap(),
                 val support: List<List<ToolPath>> = emptyList(), val supportInterface: List<List<ToolPath>> = emptyList(),
                 val supportBy: Map<String, List<List<ToolPath>>> = emptyMap())

    /**
     * The spools with paths on each layer: every filament's, plus [supportSpool] / [interfaceSpool]
     * where that layer has support / interface (null = whichever filament is loaded: no spool of its own), and each spool of
     * [Result.supportBy] where it lays support there.
     */
    fun present(r: Result, supportSpool: String?, interfaceSpool: String?): List<Set<String>> =
        r.overlapUm2PerLayer.indices.map { i ->
            r.filaments.filter { it.layers[i].paths.isNotEmpty() }.map { it.spool }.toSet() +
                listOfNotNull(supportSpool?.takeIf { r.support.getOrNull(i)?.isNotEmpty() == true },
                    interfaceSpool?.takeIf { r.supportInterface.getOrNull(i)?.isNotEmpty() == true }) +
                r.supportBy.filterValues { it.getOrNull(i)?.isNotEmpty() == true }.keys
        }

    /**
     * The object's other parts beside group [unit]'s on one layer ([split]): the other groups' areas, as they are laid
     * (Planner.paths' otherParts: what covers a speck or a seam). Not the object's outline less the group's: that outline
     * is closed (method.slicing.close_gaps), and along a part's open edges the closing leaves hairline slivers outside it,
     * which read as another part there.
     */
    fun otherParts(split: FilamentAreas.Split, unit: String): List<Polygon> =
        split.bySpool.filterKeys { it != unit }.values.flatten().let { if (it.isEmpty()) it else Booleans.normalize(it) }

    /**
     * [partLayers]: per part, per layer, its (cleaned) outline; [spools]: each part's spool;
     * [precedence]: part indices, the first takes contested area first.
     * Per-part settings: [units] names each part's settings group (default: its spool, i.e. one group
     * per filament) and [unitSettings] the settings a group is planned with (default [s], the
     * object's). Groups on one spool are separate areas, each with its own walls, regions, and paths.
     * The object-wide things (brim, supports) are planned once, with the object's settings, in the
     * unit named [objectSpool].
     */
    fun plan(s: SliceSettings, partLayers: List<List<List<Polygon>>>, spools: List<String>, precedence: List<Int>,
             layerTopsUm: LongArray, objectSpool: String, units: List<String> = spools, unitSettings: Map<String, SliceSettings> = emptyMap(),
             /** Layers of varying height (adaptive): shells are counted layer by layer (Planner.shellCounts). */
             varyingLayers: Boolean = false,
             /** Where support goes when it is decided per spot (the plan's SupportPlan as Planner.paths takes it); null = the switch alone decides. Without it the plan's spots were never printed for a multi-color object. */
             supportSpots: Supports.Regions? = null,
             /** Planned inserts as Planner.paths takes them: the layer over each laid onto it. */
             covers: List<Supports.Box> = emptyList(), progress: Progress = Progress.NONE,
             /** By layer, what else it is laid onto (Planner.paths' standsOn). */
             standsOn: Map<Int, List<plymeld.geom.Polygon>> = emptyMap(),
             /** Per layer, areas whose paths are left out (Planner.paths' omit: curved islands, laid in their own layers); null = none. */
             omit: List<List<Polygon>>? = null): Result {
        val n = layerTopsUm.size
        require(partLayers.all { it.size == n }) { "every part needs one outline per layer" }
        require(units.size == spools.size) { "${units.size} units for ${spools.size} parts" }
        val spoolOf = HashMap<String, String>()
        for ((u, sp) in units.zip(spools)) require(spoolOf.getOrPut(u) { sp } == sp) { "unit '$u' spans spools ${spoolOf[u]} and $sp" }
        require(spoolOf[objectSpool].let { it == null || it == objectSpool }) { "unit '$objectSpool' must be on spool $objectSpool" }
        spoolOf[objectSpool] = objectSpool
        val ms = LinkedHashMap<String, Long>()
        fun <T> timed(name: String, body: () -> T): T { val t = System.nanoTime(); val r = body(); ms[name] = (ms[name] ?: 0L) + (System.nanoTime() - t) / 1_000_000; return r }
        // the thinnest area the walls print: a filament's area thinner than it goes to a neighbor (FilamentAreas.handOverSlivers).
        // Variable-width walls print an area down to the smallest feature (with a line of the narrowest width); handing
        // over everything under the narrowest LINE would split a two-color Benchy's thin cabin strips so neither color
        // prints them
        // (plan.layer.sliver.width asks for more). One lying along the object's surface beside another filament stays its
        // own with plan.layer.sliver.at_surface = own; beside another group of its own filament it goes over either way.
        val narrowest = s.sliverHandOverUm
        val keepOnSurface = s.sliverAtSurface == "own"
        val splits = timed("split") { Parallel.map(n, progress.Counter("filament areas", n)) { i ->
            FilamentAreas.split(partLayers.map { it[i] }, units, precedence, narrowest, keepOnSurface) { u -> spoolOf[u] ?: u } } }
        // The parts' union, closed like any slice (slice_closing_radius): parts sliced one by one meet
        // at hairline seams, which would read as "exposed from below" and, grown two nozzle widths as bridge
        // anchors, bridge a large area over solid material (MultiPartWholeTest).
        val union = timed("union") { Parallel.map(n) { i ->
            val u = Booleans.normalize(partLayers.flatMap { it[i] })
            // united with the raw union: a closing only ever adds, but its round joins, as polygons,
            // can shave a sliver off a convex corner
            if (s.closingRadiusUm <= 0 || u.isEmpty()) u
            else Booleans.union(u, plymeld.geom.Offset.offset(plymeld.geom.Offset.offset(u, s.closingRadiusUm, plymeld.geom.Offset.Join.ROUND), -s.closingRadiusUm, plymeld.geom.Offset.Join.ROUND))
        } }
        // The whole object's reference walls, which the vertical-shell cover test reads, are built with
        // EACH GROUP'S OWN wall settings: built with the object's, a part with fewer walls (an inner
        // core part: 2 of the object's 4) had two wall widths of its infill read as uncovered, solid
        // on every layer. One set per distinct wall configuration.
        val refWalls = HashMap<List<Long>, Planner.WallsOut>()
        fun wallsKey(st: SliceSettings) = listOf(st.wallLoops.toLong(), st.outerWallWidthUm, st.innerWallWidthUm, st.firstLayerWidthUm, st.elephantFootUm)
        // where the whole object may be sparse, layer by layer: the same for every group with those walls and shell layers
        val cores = HashMap<List<Any>, Regions.Cores>()
        fun coresFor(st: SliceSettings) = cores.getOrPut(listOf(wallsKey(st), st.topLayers, st.bottomLayers,
            if (varyingLayers) Planner.shellCounts(st, layerTopsUm).let { it.top.toList() to it.bottom.toList() } else "even")) { Regions.Cores(n) }
        fun wholeFor(st: SliceSettings) = Planner.Whole(union, refWalls.getOrPut(wallsKey(st)) {
            timed("whole walls") { Planner.walls(st, union, layerTopsUm, reference = true) } })
        val wholeW = wholeFor(s).w
        // the object-wide unit plans brim and supports even when no part is in it
        val order = (units.distinct() + objectSpool).distinct()
        class Mid(val u: String, val st: SliceSettings, val areas: List<List<Polygon>>, val w: Planner.WallsOut, val r: List<LayerRegions>)
        val unitAreas = order.map { u -> splits.map { it.bySpool[u] ?: emptyList() } }
        val unitSt = order.map { u -> unitSettings[u] ?: s }
        val insets = Walls.Insets(union)
        val first = order.indices.map { k -> timed("walls") { Planner.walls(unitSt[k], unitAreas[k], layerTopsUm, wholeFirst = union[0], progress = progress, whole = union, insets = insets) } }
        // A pocket each filament's walls leave at a junction between parts (a tip pointing at a third part's edge, the corners
        // beside it) may each be narrower than a line's floor, and together one hole wider. Each filament's thin areas judge
        // their pockets again with the ground the OTHER filaments' walls left bare beside them, as first built: every
        // filament reads the others' first build only, so none depends on which filament goes first; where two filaments' tips
        // meet at one hole, only the one holding more of it lays a line there (BarePocketsTest)
        val walled = if (!pocketsBeside) first else timed("walls beside") { wallsBeside(order.indices.toList(), unitSt, unitAreas, first, pocketsInSequence) { k, beside ->
            Planner.walls(unitSt[k], unitAreas[k], layerTopsUm, wholeFirst = union[0], whole = union, bareBeside = beside, prior = first[k], insets = insets) } }
        val mids = order.mapIndexed { k, u ->
            val st = unitSt[k]
            val areas = unitAreas[k]
            val w = walled[k]
            // where this group's own parts carry on to the next layer: what stands on them there is not another part
            val mine = units.indices.filter { units[it] == u }
            val selfCover = if (!st.topUnderParts) null else timed("self cover") { Parallel.map(n) { i ->
                if (i + 1 >= n) emptyList() else Booleans.normalize(mine.flatMap { k ->
                    val a = partLayers[k][i]; val b = partLayers[k][i + 1]
                    if (a.isEmpty() || b.isEmpty()) emptyList() else Booleans.intersection(a, b) })
            } }
            Mid(u, st, areas, w, timed("regions") { Planner.regions(st, w, wholeFor(st), if (varyingLayers) Planner.shellCounts(st, layerTopsUm) else null, selfCover, progress, cores = coresFor(st)) })
        }
        // the sparse infill actually printed on each layer: every unit's (they do not overlap)
        val hs = Planner.heights(layerTopsUm)
        // the parts' sparse lines laid out from the whole object's middle, as each part's own paths lay them (Planner.patternCenter)
        val center = Planner.patternCenter(union)
        val whole = Planner.Whole(union, wholeW, List(n) { i -> mids.flatMap { it.r[i].sparse } },
            List(n) { i -> mids.filter { it.r[i].sparse.isNotEmpty() }.flatMap { Planner.sparseFamilies(it.st, i, layerTopsUm[i], hs[i], center = center) }
                .distinctBy { Triple(it.angleDeg, it.spacingUm, it.offsetUm) } })
        // the object's support, made once: what it holds up is no wave overhang's in any part, and it keeps clear of every part's lines
        // (by the settings of the part it is laid with)
        val objectSupport = timed("support") { mids.firstOrNull { it.u == objectSpool }?.let { m -> Planner.objectSupport(m.st, supportSpots, whole.asPrinted, layerTopsUm, Planner.coverAt(covers, standsOn, layerTopsUm), walled) } }
        val support = MutableList<List<ToolPath>>(n) { emptyList() }
        val supportInterface = MutableList<List<ToolPath>>(n) { emptyList() }
        val plans = mids.map { m ->
            var layers = timed("paths") { Planner.paths(m.st, m.areas, m.w, m.r, layerTopsUm, whole, objectWide = m.u == objectSpool, support = supportSpots, covers = covers, standsOn = standsOn, progress = progress, omit = omit,
                otherParts = { i -> otherParts(splits[i], m.u) }, objectSupport = objectSupport) }
            if (m.u == objectSpool) layers = layers.mapIndexed { i, l ->
                // supports leave the object-wide unit: the filament that prints them is chosen per layer
                support[i] = l.paths.filter { it.feature == Feature.SUPPORT }
                supportInterface[i] = l.paths.filter { it.feature == Feature.SUPPORT_INTERFACE }
                LayerPlanOut(l.index, l.topZUm, l.heightUm, l.paths.filter { it.feature != Feature.SUPPORT && it.feature != Feature.SUPPORT_INTERFACE }, l.open)
            }
            FilamentPlan(spoolOf.getValue(m.u), m.areas, layers, m.u)
        }
        return Result(plans, DoubleArray(n) { splits[it].overlapUm2 }, whole, ms, support, supportInterface)
    }

    /**
     * Each group's walls with its tips' pockets judged beside the other groups' walls ([plan]). Per layer, where a group's
     * outer loop as [first] built turns sharper than 60 deg (mitred into a part's tip, past the usual bevel: its round bead
     * stops short of the tip, Walls.outerAsLaid), the ground round that corner (as far as the tip lies past the loop's
     * corner, and the narrowest place a line is laid in and a line's width more) that the OTHER groups' walls, as first
     * built, leave bare there (Walls.bare); a group with variable-width walls built again ([rebuild]) on the layers with
     * such ground beside it, the others kept as first built. Every group reads the others' first build alone: the result
     * does not depend on the groups' order. Where two groups would be built again for one hole (each with a tip there, the
     * ground each leaves bare and the ground beside it overlapping), only the one whose own ground is the larger share of
     * the hole lays a line into it: two would lie over each other (on an exact tie, both). Before any Boolean, a search by
     * distances ([spotPatches]) finds where round the tips such ground may join a spot wider than a line's floor; where
     * nowhere, nothing is read, and elsewhere the ground is read in those patches first and in full only where they join
     * one, so a group is built again from the same ground as without the search. [inSequence]: each group reads
     * the groups before it as built again, those after it as first built (a test's control: the result then depends on
     * the order).
     */
    internal fun wallsBeside(groups: List<Int>, st: List<SliceSettings>, areas: List<List<List<Polygon>>>, first: List<Planner.WallsOut>,
                             inSequence: Boolean = false, rebuild: (Int, List<List<Polygon>>) -> Planner.WallsOut): List<Planner.WallsOut> {
        val n = areas.firstOrNull()?.size ?: 0
        if (groups.size < 2 || n == 0) return first
        fun widths(v: Int, i: Int) = if (i == 0) st[v].firstLayerWidthUm to st[v].firstLayerWidthUm else st[v].outerWallWidthUm to st[v].innerWallWidthUm
        /**
         * Per layer, what the other groups' walls, as [read] holds them, leave bare round [u]'s tips (its first build's), with
         * the ground [u]'s own walls leave bare there; null where none is to be read.
         */
        fun sidesOf(u: Int, read: List<Planner.WallsOut>): List<Side?> = Parallel.map(n) { i ->
            val present = groups.filter { areas[it][i].isNotEmpty() }
            if (u !in present || present.size < 2 || st[u].wallGenerator != "arachne") null
            else {
                val spots = tipSpots(first[u].walls[i].walls.firstOrNull().orEmpty(), widths(u, i).first, st[u].minFeatureUm + 2 * st[u].resolutionUm)
                // each other group's ground read only round the tips its outline comes near (a tip at the object's surface, or
                // inside this group's own part, has none of theirs beside it)
                val nearSpots = if (spots.isEmpty()) emptyList() else present.filter { it != u }.map { v -> v to spotsNear(spots, read[v].effOutlines[i]) }
                    .filter { it.second.isNotEmpty() }
                if (nearSpots.isEmpty()) null
                else {
                    // each layer's reading kept (LayerCache) by what it reads: the walls and outlines of this group and of those
                    // beside it, their widths, and the spots (a slice again with the walls unchanged reads none of it again)
                    val kb = LayerCache.Builder("walls beside").text(st[u].minFeatureUm).text(st[u].resolutionUm)
                    fun walled(w: Planner.WallsOut, v: Int) {
                        val lw = w.walls[i]
                        kb.text(widths(v, i)).text(st[v].resolutionUm).polys(w.effOutlines[i]).text(lw.walls.size)
                        lw.walls.forEach { kb.polys(it) }
                        kb.polys(lw.inner).text(lw.center.size)
                        lw.center.forEach { kb.longs(it.xy).longs(it.widths) }
                        kb.text(lw.loopWidths.size)
                        lw.loopWidths.forEach { l -> kb.text(l.size); l.forEach { a -> if (a == null) kb.text("-") else kb.longs(a) } }
                    }
                    walled(first[u], u)
                    nearSpots.forEach { (v, ss) -> walled(read[v], v); kb.text(ss.size); ss.forEach { kb.longs(it) } }
                    val keepWider = st[u].minFeatureUm + 2 * st[u].resolutionUm
                    LayerCache.get(kb.build(), { r: List<Side> -> r.sumOf { LayerCache.bytesOfPolys(it.own) + LayerCache.bytesOfPolys(it.theirs) } }, st[u]) {
                        fun reach(w: Planner.WallsOut, v: Int) = Reach(w.effOutlines[i], w.walls[i], widths(v, i).first, widths(v, i).second)
                        // where round those tips a spot that wide may be joined (spotPatches, a bound with no Boolean in it): nowhere,
                        // nothing to read
                        val patches = spotPatches(nearSpots.flatMap { it.second }.distinct(), reach(first[u], u), nearSpots.map { (v, _) -> reach(read[v], v) },
                            keepWider / 2 + 1, st[u].resolutionUm)
                        if (patches.isEmpty()) return@get emptyList()
                        val nearBy = nearSpots.map { (v, ss) -> v to discsOf(ss) }
                        val discs = Booleans.unionPositive(nearBy.flatMap { it.second })
                        /** The ground the others' walls leave bare round the tips and this group's own there, each cut by [cut]. */
                        fun ground(cut: (List<Polygon>) -> List<Polygon>): Pair<List<Polygon>, List<Polygon>> {
                            val theirs = Booleans.normalize(nearBy.flatMap { (v, d) ->
                                Walls.bare(read[v].effOutlines[i], read[v].walls[i], widths(v, i).first, widths(v, i).second, cut(d), st[v].resolutionUm) })
                            val own = if (theirs.isEmpty()) theirs else Walls.bare(first[u].effOutlines[i], first[u].walls[i], widths(u, i).first, widths(u, i).second,
                                cut(discs), st[u].resolutionUm)
                            return own to theirs
                        }
                        // only where this group's own ground left bare at its tip and theirs together hold a spot wider than a line's
                        // floor that neither holds alone (Walls.joinsWider): elsewhere building it again changes nothing. Read first in
                        // the patches alone (any such spot lies in them, and less ground holds no more of it alone), then, where they
                        // hold one, all of it, as the line is built from
                        val near = ground { d -> Booleans.unionPositive(patches.flatMap { b -> Walls.clipToBox(d, b) }) }
                        if (!Walls.joinsWider(near.first, near.second, keepWider, st[u].resolutionUm)) return@get emptyList()
                        val (own, theirs) = ground { it }
                        if (!Walls.joinsWider(own, theirs, keepWider, st[u].resolutionUm)) emptyList() else listOf(Side(own, theirs))
                    }.firstOrNull()
                }
            }
        }
        fun built(u: Int, by: List<List<Polygon>>) = if (by.all { it.isEmpty() }) first[u] else rebuild(u, by)
        if (inSequence) {
            val now = first.toMutableList()
            for (u in groups) now[u] = built(u, sidesOf(u, now).map { it?.theirs.orEmpty() })
            return now
        }
        val sides = groups.associateWith { u -> sidesOf(u, first) }
        // one hole, one line: a group gives up the ground beside it that lies in a hole another group holds more of
        val beside = groups.associateWith { u -> List(n) { i ->
            val a = sides[u]!![i] ?: return@List emptyList<Polygon>()
            val lost = if (!oneLinePerHole) emptyList() else groups.filter { v -> v != u }.mapNotNull { v -> sides[v]!![i] }.filter { b -> b.share > a.share && b.meets(a) }
            if (lost.isEmpty()) a.theirs else a.theirs.filter { p -> lost.none { b -> b.meets(listOf(p)) } }
        } }
        return groups.map { u -> built(u, beside[u]!!) }
    }

    /**
     * What a group's tips leave bare on a layer ([own]) and what the other groups' walls leave bare beside them ([theirs]):
     * [share], the part of the two that is the group's own; [meets], whether a hole of another group's overlaps it.
     */
    internal class Side(val own: List<Polygon>, val theirs: List<Polygon>) {
        private fun area(p: List<Polygon>) = p.sumOf { it.signedArea2().toDouble() }
        val share: Double = area(own).let { o -> if (o <= 0) 0.0 else o / (o + maxOf(0.0, area(theirs))) }
        private val hole: List<Polygon> = Booleans.unionPositive(own + theirs)
        fun meets(o: Side): Boolean = meets(o.own + o.theirs)
        fun meets(p: List<Polygon>): Boolean = p.isNotEmpty() && hole.isNotEmpty() && Booleans.intersection(hole, Booleans.unionPositive(p)).isNotEmpty()
    }

    /**
     * Discs round the tips past the corners of [loops] (a group's outer loops) sharper than 60 deg, where the loop is mitred
     * into a tip (the tip half the bead [widthUm] over the sine of half its angle past the corner), each as (x, y, radius):
     * reaching back to the bead's round end, and two [floorUm] more.
     */
    private fun tipSpots(loops: List<Polygon>, widthUm: Long, floorUm: Long): List<LongArray> {
        val out = ArrayList<LongArray>()
        for (p in loops) {
            val m = p.size
            if (m < 3) continue
            for (k in 0 until m) {
                val a = (k + m - 1) % m; val b = (k + 1) % m
                val ux = (p.x(k) - p.x(a)).toDouble(); val uy = (p.y(k) - p.y(a)).toDouble()
                val vx = (p.x(b) - p.x(k)).toDouble(); val vy = (p.y(b) - p.y(k)).toDouble()
                val lu = Math.hypot(ux, uy); val lv = Math.hypot(vx, vy)
                if (lu < 1.0 || lv < 1.0) continue
                // a left turn is a convex corner of the area the loop bounds (outlines counter-clockwise, holes clockwise)
                if (ux * vy - uy * vx <= 0) continue
                val inner = Math.PI - Math.acos(((ux * vx + uy * vy) / (lu * lv)).coerceIn(-1.0, 1.0))
                if (inner >= TIP_RAD) continue
                // the tip: past the corner along its outward bisector, as far as the outline lies from a loop mitred half a bead in
                val d = widthUm / 2.0 / Math.sin(inner / 2)
                val bx = ux / lu - vx / lv; val by = uy / lu - vy / lv; val bl = Math.hypot(bx, by)
                val tx = p.x(k) + Math.round(bx / bl * d); val ty = p.y(k) + Math.round(by / bl * d)
                // from it back past the bead's round end (half a bead short of the corner), and two floors more: the pocket and what
                // lies beside it
                val r = Math.round(d - widthUm / 2.0) + 2 * floorUm
                out += longArrayOf(tx, ty, r)
            }
        }
        return out
    }

    /** The [spots] (x, y, radius) that come within their radius of an edge of [area]. */
    private fun spotsNear(spots: List<LongArray>, area: List<Polygon>): List<LongArray> =
        spots.filter { s -> area.any { p -> val q = p.bounds()
            s[0] + s[2] >= q[0] && s[0] - s[2] <= q[2] && s[1] + s[2] >= q[1] && s[1] - s[2] <= q[3] && (0 until p.size).any { e -> val f = (e + 1) % p.size
                val ax = p.x(e).toDouble(); val ay = p.y(e).toDouble(); val dx = p.x(f) - ax; val dy = p.y(f) - ay; val l2 = dx * dx + dy * dy
                val t = if (l2 == 0.0) 0.0 else (((s[0] - ax) * dx + (s[1] - ay) * dy) / l2).coerceIn(0.0, 1.0)
                Math.hypot(s[0] - ax - t * dx, s[1] - ay - t * dy) <= s[2] } } }

    /** The discs of [spots] (x, y, radius) as polygons, united. */
    private fun discsOf(spots: List<LongArray>): List<Polygon> =
        Booleans.unionPositive(spots.map { s -> plymeld.geom.Offset.disc(s[0], s[1], s[2], maxOf(1L, s[2] / 50)) })

    /** A group's area on a layer ([area], its effective outlines), its walls, and their outer and inner widths: what [spotPatches] reads of it. */
    internal class Reach(val area: List<Polygon>, val walls: LayerWalls, val outerUm: Long, val innerUm: Long)

    /**
     * Where [own] (the group with the tips) and [beside] (the groups whose outlines come near them) may together hold a
     * spot [halfUm] in radius that neither holds alone (Walls.joinsWider, on the ground Walls.bare reads), round each of
     * [spots] (x, y, radius): a box (x0, y0, x1, y1) per spot, of the ground such a spot reads; none where none may be.
     * Found with distances alone, no Boolean. A disc of that radius centered within the spot (its radius and the
     * tolerance [toleranceUm]) may be such a spot only where:
     * - the disc reaches into [own]'s area, and to within the tolerance of a [beside] group's (a disc all in one group's
     *   ground is held by that alone);
     * - it lies clear of every bead: the other groups' as Walls.bare takes them off (a quad along each segment, with a disc
     *   at each point that may leave a notch the tolerance deep), less the tolerance the ground beside is closed by;
     *   [own]'s as wide as laid, less the tolerance (the ground beside may reach that far into them);
     * - each of [RIM_POINTS] points round its rim lies in [own]'s area or within the tolerance of a [beside] group's (the
     *   ground of each lies in its area).
     * Each measure is a distance (it changes no faster than the center moves), so the search drops a square whose center
     * misses one by more than half the square's diagonal, takes whole one that meets them all by that much, and splits
     * the rest down to [BOUND_CELL_UM]. Every measure is [SPARE_UM] easier than exact, for the Booleans' rounding: a box
     * says only that a spot may be joined there; no box, that none is.
     */
    internal fun spotPatches(spots: List<LongArray>, own: Reach, beside: List<Reach>, halfUm: Long, toleranceUm: Long): List<LongArray> {
        val out = ArrayList<LongArray>()
        val rim = Array(RIM_POINTS) { k -> val a = 2 * Math.PI * k / RIM_POINTS; doubleArrayOf(halfUm * Math.cos(a), halfUm * Math.sin(a)) }
        val h = halfUm.toDouble(); val t = toleranceUm.toDouble(); val sp = SPARE_UM
        for (spot in spots) {
            val cx = spot[0].toDouble(); val cy = spot[1].toDouble(); val rad = spot[2] + t + sp
            // what lies farther than [far] from the spot changes no measure inside its square
            val far = 2 * rad + h + maxOf(own.outerUm, own.innerUm, beside.maxOf { maxOf(it.outerUm, it.innerUm) }).toDouble()
            val box = doubleArrayOf(cx - far, cy - far, cx + far, cy + far)
            // the beads (ax, ay, bx, by, the clearance a center needs, half): [own]'s each a capsule round its center line,
            // half a bead wide less the tolerance (the ground beside may reach that far into it; half < 0); the others' as
            // Walls.bare takes them off, a quad along each segment half a bead and the tolerance wide, the ground beside the
            // tolerance past what they leave bare: the quad half a bead wide with its ends the tolerance in (half, the quad's
            // half-width), and a disc at each point, half the narrower of its segments' widths less the tolerance in radius
            // (the quads may leave a notch there the tolerance deep, and the ground beside reaches the tolerance past it; half
            // < 0)
            val beads = ArrayList<DoubleArray>()
            // a bead counts where it comes within its clearance of a point read: a center in the spot's square, or the rim round it
            val reads = rad + h + maxOf(own.outerUm, own.innerUm, beside.maxOf { maxOf(it.outerUm, it.innerUm) }) / 2.0 + h
            fun near(ax: Double, ay: Double, bx: Double, by: Double) = !(maxOf(ax, bx) < cx - reads || minOf(ax, bx) > cx + reads || maxOf(ay, by) < cy - reads || minOf(ay, by) > cy + reads)
            for (g in listOf(own) + beside) {
                val mine = g === own
                /** One line: [n] points, closed or open, segment s from point s to the next [w] (s) wide. */
                fun line(n: Int, closed: Boolean, x: (Int) -> Long, y: (Int) -> Long, w: (Int) -> Long) {
                    val segs = if (closed) n else n - 1
                    for (k in 0 until segs) {
                        val e = (k + 1) % n
                        val ax = x(k).toDouble(); val ay = y(k).toDouble(); val bx = x(e).toDouble(); val by = y(e).toDouble()
                        if (!near(ax, ay, bx, by)) continue
                        val half = w(k) / 2.0
                        if (mine) { beads += doubleArrayOf(ax, ay, bx, by, half - t + h - sp, -1.0); continue }
                        val l = Math.hypot(bx - ax, by - ay)
                        if (l > 2 * t) { val ux = (bx - ax) / l * t; val uy = (by - ay) / l * t
                            beads += doubleArrayOf(ax + ux, ay + uy, bx - ux, by - uy, h - sp, half) }
                    }
                    if (mine) return
                    for (k in 0 until n) {
                        val inS = if (k > 0) k - 1 else if (closed) n - 1 else -1
                        val outS = if (k < segs) k else -1
                        val px = x(k).toDouble(); val py = y(k).toDouble()
                        if ((inS < 0 && outS < 0) || !near(px, py, px, py)) continue
                        val wk = minOf(if (inS >= 0) w(inS) else Long.MAX_VALUE, if (outS >= 0) w(outS) else Long.MAX_VALUE)
                        beads += doubleArrayOf(px, py, px, py, wk / 2.0 - t + h - sp, -1.0)
                    }
                }
                val lw = g.walls
                for ((k, lv) in lw.walls.withIndex()) for ((li, p) in lv.withIndex()) {
                    val ws = lw.widthsOf(k, li); val w0 = if (k == 0) g.outerUm else g.innerUm
                    if (p.size >= 2) line(p.size, true, p::x, p::y) { a -> if (ws == null) w0 else maxOf(ws[a], ws[(a + 1) % p.size]) }
                }
                for (c in lw.center) if (c.xy.size >= 4)
                    line(c.xy.size / 2, false, { c.xy[2 * it] }, { c.xy[2 * it + 1] }) { a -> maxOf(c.widths[a], c.widths[a + 1]) }
            }
            // the nearest beads first: they are the ones that drop a square
            beads.sortBy { e -> Math.hypot((e[0] + e[2]) / 2 - cx, (e[1] + e[3]) / 2 - cy) }
            val inOwn = Shape(own.area, box, far); val inBeside = beside.map { Shape(it.area, box, far) }
            /** The least of the measures at (x, y), each a distance less what it needs; below [stop], that one at once. */
            fun least(x: Double, y: Double, stop: Double): Double {
                var m = h + sp - inOwn.outside(x, y)
                if (m < stop) return m
                m = minOf(m, h + t + sp - inBeside.minOf { it.outside(x, y) })
                if (m < stop) return m
                for (e in beads) {
                    m = minOf(m, (if (e[5] < 0) segDist(x, y, e) else quadDist(x, y, e)) - e[4])
                    if (m < stop) return m
                }
                for (r in rim) {
                    val px = x + r[0]; val py = y + r[1]
                    val inside = inOwn.depth(px, py) + sp
                    m = minOf(m, if (inside >= m) inside else maxOf(inside, t + sp - inBeside.minOf { it.outside(px, py) }))
                    if (m < stop) return m
                }
                return m
            }
            // the box of the squares taken
            val got = doubleArrayOf(Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
            val cells = ArrayDeque<DoubleArray>()
            cells.addLast(doubleArrayOf(cx, cy, rad))
            while (cells.isNotEmpty()) {
                val (x, y, half) = cells.removeLast()
                val reach = half * Math.sqrt(2.0)
                // a square already inside the box takes nothing new
                if (Math.hypot(x - cx, y - cy) > rad + reach || x - half >= got[0] && y - half >= got[1] && x + half <= got[2] && y + half <= got[3]) continue
                val m = least(x, y, -reach)
                if (m < -reach) continue
                if (m >= reach || reach <= BOUND_CELL_UM) {
                    got[0] = minOf(got[0], x - half); got[1] = minOf(got[1], y - half); got[2] = maxOf(got[2], x + half); got[3] = maxOf(got[3], y + half)
                    continue
                }
                val q = half / 2
                cells.addLast(doubleArrayOf(x - q, y - q, q)); cells.addLast(doubleArrayOf(x + q, y - q, q))
                cells.addLast(doubleArrayOf(x - q, y + q, q)); cells.addLast(doubleArrayOf(x + q, y + q, q))
            }
            // the ground a spot centered there reads: the disc, the tolerance the ground beside reaches past its own, the spare
            val g = h + t + sp + 1
            if (got[0] <= got[2]) out += longArrayOf(Math.floor(got[0] - g).toLong(), Math.floor(got[1] - g).toLong(), Math.ceil(got[2] + g).toLong(), Math.ceil(got[3] + g).toLong())
        }
        return out
    }

    /** The distance from (x, y) to the segment [e] (ax, ay, bx, by, ...). */
    private fun segDist(x: Double, y: Double, e: DoubleArray): Double {
        val dx = e[2] - e[0]; val dy = e[3] - e[1]; val l2 = dx * dx + dy * dy
        val u = if (l2 == 0.0) 0.0 else (((x - e[0]) * dx + (y - e[1]) * dy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(x - e[0] - u * dx, y - e[1] - u * dy)
    }

    /** The distance from (x, y) to the quad [e] (ax, ay, bx, by, _, half): the segment, [e] [5] a side, its ends flat. */
    private fun quadDist(x: Double, y: Double, e: DoubleArray): Double {
        val dx = e[2] - e[0]; val dy = e[3] - e[1]; val l = Math.hypot(dx, dy)
        val along = ((x - e[0]) * dx + (y - e[1]) * dy) / l; val across = Math.abs((x - e[0]) * dy - (y - e[1]) * dx) / l
        return Math.hypot(maxOf(0.0, -along, along - l), maxOf(0.0, across - e[5]))
    }

    /**
     * [polys] (outlines counter-clockwise, holes clockwise) as [spotPatches] reads them inside [box] (x0, y0, x1, y1): the
     * edges within [far] of it, each with the points before and after it, the distance to the nearest and its side; where
     * none is within [far], the distance [far] and the side by the edges a row through the box crosses (inside: an odd
     * number of them to the left).
     */
    private class Shape(polys: List<Polygon>, box: DoubleArray, private val far: Double) {
        private val rows = ArrayList<DoubleArray>()
        /** ax, ay, bx, by, and the point before a and the point after b. */
        private val near = ArrayList<DoubleArray>()
        init {
            for (p in polys) { val n = p.size
                for (a in 0 until n) { val b = (a + 1) % n
                    val ax = p.x(a).toDouble(); val ay = p.y(a).toDouble(); val bx = p.x(b).toDouble(); val by = p.y(b).toDouble()
                    if (maxOf(ay, by) >= box[1] && minOf(ay, by) <= box[3]) rows += doubleArrayOf(ax, ay, bx, by)
                    if (n >= 3 && maxOf(ax, bx) >= box[0] - far && minOf(ax, bx) <= box[2] + far && maxOf(ay, by) >= box[1] - far && minOf(ay, by) <= box[3] + far)
                        near += doubleArrayOf(ax, ay, bx, by, p.x((a + n - 1) % n).toDouble(), p.y((a + n - 1) % n).toDouble(), p.x((b + 1) % n).toDouble(), p.y((b + 1) % n).toDouble())
                }
            }
        }
        private fun crossed(x: Double, y: Double): Boolean {
            var odd = false
            for (e in rows) if ((e[1] <= y) != (e[3] <= y) && e[0] + (y - e[1]) / (e[3] - e[1]) * (e[2] - e[0]) < x) odd = !odd
            return odd
        }
        /** How far (x, y) lies inside; less than 0 outside, by as far; at most [far] either way. */
        fun depth(x: Double, y: Double): Double {
            var best = Double.MAX_VALUE; var e: DoubleArray? = null; var at = 0.0
            for (f in near) {
                val dx = f[2] - f[0]; val dy = f[3] - f[1]; val l2 = dx * dx + dy * dy
                val u = if (l2 == 0.0) 0.0 else (((x - f[0]) * dx + (y - f[1]) * dy) / l2).coerceIn(0.0, 1.0)
                val d = Math.hypot(x - f[0] - u * dx, y - f[1] - u * dy)
                if (d < best) { best = d; e = f; at = u }
            }
            if (e == null || best >= far) return if (crossed(x, y)) far else -far
            fun left(ax: Double, ay: Double, bx: Double, by: Double) = (bx - ax) * (y - ay) - (by - ay) * (x - ax) > 0
            val inside = when {
                at > 0.0 && at < 1.0 -> left(e[0], e[1], e[2], e[3])
                // nearest a corner: inside both edges' sides at a convex one, either at a reflex one
                else -> {
                    val px: Double; val py: Double; val vx: Double; val vy: Double; val qx: Double; val qy: Double
                    if (at <= 0.0) { px = e[4]; py = e[5]; vx = e[0]; vy = e[1]; qx = e[2]; qy = e[3] } else { px = e[0]; py = e[1]; vx = e[2]; vy = e[3]; qx = e[6]; qy = e[7] }
                    val l1 = left(px, py, vx, vy); val l2 = left(vx, vy, qx, qy)
                    if ((vx - px) * (qy - vy) - (vy - py) * (qx - vx) > 0) l1 && l2 else l1 || l2
                }
            }
            return if (inside) best else -best
        }
        /** How far (x, y) lies outside; 0 inside; at most [far]. */
        fun outside(x: Double, y: Double) = maxOf(0.0, -depth(x, y))
    }

    /** The sharpest corner the walls bevel as usual, from the offsets' miter limit (60 deg), in radians: a loop's corner sharper is mitred into a tip. */
    private val TIP_RAD = 2 * Math.asin(1 / plymeld.geom.Offset.MITER_LIMIT)

    /**
     * How much easier than exact [spotPatches] makes each measure (µm): the Booleans' round joins and discs are polygons
     * (each arc's chord within 5 µm of it, Offset's arcs, read twice by an opening); a bound's margin, not a dimension of the
     * print.
     */
    private const val SPARE_UM = 12.0

    /** How many points round a disc's rim [spotPatches] reads: a bound's step, not a dimension of the print. */
    private const val RIM_POINTS = 16

    /** The smallest square [spotPatches] splits, by half its diagonal (µm): one that small it takes whole. A bound's step, not a dimension of the print. */
    private const val BOUND_CELL_UM = 16.0

    /**
     * Step 3 — the order of filaments within each layer ([present]: the spools with paths on each
     * layer). Each layer starts with the filament the previous one ended with, when it prints
     * there; the others follow in [spoolOrder]. Layer 0 starts with [firstSpool] (the one carrying
     * the brim) when it prints there. That makes each layer's changes the minimum (filaments − 1),
     * plus one between layers only when the last filament of a layer does not print on the next.
     */
    fun layerOrder(present: List<Set<String>>, spoolOrder: List<String>, firstSpool: String): List<List<String>> {
        var last = firstSpool
        return present.map { here ->
            val seq = spoolOrder.filter { it in here }.let { s -> if (last in s) listOf(last) + (s - last) else s }
            if (seq.isNotEmpty()) last = seq.last()
            seq
        }
    }

    /** Tool changes along [order] when printing starts with [startTool] loaded. */
    fun changes(order: List<List<String>>, toolOf: (String) -> Int, startTool: Int): Int {
        var t = startTool; var n = 0
        for (sp in order.flatten()) { val nt = toolOf(sp); if (nt != t) { n++; t = nt } }
        return n
    }

    /** Tool changes on each layer along [order], starting with [startTool] loaded. */
    fun changesPerLayer(order: List<List<String>>, toolOf: (String) -> Int, startTool: Int): IntArray {
        var t = startTool
        return IntArray(order.size) { i -> var n = 0; for (sp in order[i]) { val nt = toolOf(sp); if (nt != t) { n++; t = nt } }; n }
    }

    /**
     * Purges on each layer along [order]: a tool change, and a spool swapped by hand on a tool (the spool printed differs from
     * the one the tool holds, [loadedOn] at the start, then what it last printed: a swap is purged too).
     * The tower's bands are sized by this; [steps] purges the same way.
     */
    fun purgesPerLayer(order: List<List<String>>, toolOf: (String) -> Int, startTool: Int, loadedOn: Map<Int, String> = emptyMap()): IntArray {
        var t = startTool
        val held = HashMap<Int, String>(loadedOn)
        return IntArray(order.size) { i -> var n = 0
            for (sp in order[i]) { val nt = toolOf(sp); val last = held[nt]; if (nt != t || (last != null && last != sp)) n++; t = nt; held[nt] = sp }
            n }
    }

    /**
     * One object's lines for [plateSteps]: its [filaments] (each a spool's layers, by layer index; an object shorter than the
     * plate has fewer), its support and interface paths per layer with the spools that print them (null = whichever
     * filament is loaded), under its program [name]; [zaa], its whole top (all its parts) its lines are lowered onto with Z
     * anti-aliasing (ZAntiAlias.Top), null when it has that off; [supportBy], its support by the spool that lays it
     * ([Result.supportBy]).
     */
    class Laid(val name: String, val filaments: List<FilamentPlan>, val support: List<List<ToolPath>> = emptyList(),
               val supportInterface: List<List<ToolPath>> = emptyList(), val supportSpool: String? = null, val interfaceSpool: String? = null,
               val zaa: ZAntiAlias.Top? = null, val supportBy: Map<String, List<List<ToolPath>>> = emptyMap()) {
        /** The spools with paths on layer [i] ([present], for one object of a plate). */
        fun present(i: Int): Set<String> = filaments.filter { it.layers.getOrNull(i)?.paths?.isNotEmpty() == true }.map { it.spool }.toSet() +
            listOfNotNull(supportSpool?.takeIf { support.getOrNull(i)?.isNotEmpty() == true }, interfaceSpool?.takeIf { supportInterface.getOrNull(i)?.isNotEmpty() == true }) +
            supportBy.filterValues { it.getOrNull(i)?.isNotEmpty() == true }.keys
    }

    /**
     * The tower's layer each of the layers topping at [layerTopsUm] is printed with: layers topping at one height (objects on
     * different layer heights meeting there) share one, so the tower has a layer per height.
     */
    fun towerLayers(layerTopsUm: LongArray): IntArray { var t = -1; return IntArray(layerTopsUm.size) { i -> if (i == 0 || layerTopsUm[i] != layerTopsUm[i - 1]) t++; t } }

    /** One multi-filament object as print steps ([plateSteps] with that one object; [zaa], its top for Z anti-aliasing, as [Laid.zaa]). */
    fun steps(r: Result, order: List<List<String>>, toolOf: (String) -> Int, objectName: String, layerTopsUm: LongArray, startTool: Int,
              tower: PurgeTower? = null,
              tempOf: (String, Int) -> Int? = { _, _ -> null }, idleOf: (String, Int) -> Int? = { _, _ -> null },
              supportSpool: String? = null, interfaceSpool: String? = null,
              numberOf: (String) -> Int = { sp -> sp.removePrefix("spool ").trim().toIntOrNull() ?: 0 },
              loadedOn: Map<Int, String> = emptyMap(),
              purgeInto: String = "tower", zaa: ZAntiAlias.Top? = null,
              /** An object's own layers among its flat ones (curved islands): as [plateSteps] takes them; null = none. */
              own: OwnLayers? = null): List<plymeld.program.Step> =
        plateSteps(listOf(Laid(objectName, r.filaments, r.support, r.supportInterface, supportSpool, interfaceSpool, zaa, r.supportBy)), order, toolOf, layerTopsUm, startTool, tower,
            tempOf, idleOf, numberOf, loadedOn, purgeInto, own?.heightsUm, own?.objectLayers, own)

    /**
     * Layers of an object's own among its flat layers (an object laid per part with curved islands: each island layer a layer of
     * the list, after the flat layer under it): each layer's thickness ([heightsUm]) and its layer of the object
     * ([objectLayers]); the purge tower's layer each is laid with ([towerOf]: an island layer shares the flat layer's before it,
     * so the tower keeps the flat layers' heights) and that tower layer's top ([towerTopsUm]); each layer's island mark
     * ([island], null for a flat layer); and [lay], which lays a path of such a layer itself (back from its warped space) and
     * says so, or leaves a flat layer's to the usual laying.
     */
    class OwnLayers(val heightsUm: LongArray, val objectLayers: IntArray, val towerOf: IntArray, val towerTopsUm: LongArray,
                    val island: (Int) -> String?, val lay: (Int, ToolPath, Int, MutableList<plymeld.program.Step>) -> Boolean)

    /**
     * Objects laid per filament as print steps, layer by layer in [order] (from [layerOrder] over every object's spools):
     * on each layer each filament in turn lays its lines of every object, object after object, so a layer costs one change
     * per filament however many objects stand on the plate. A
     * tool change goes BETWEEN object blocks, never inside one: with exclude-object, moves inside a
     * canceled object's block are skipped, and a tool change must not be.
     * [tower]: after each change the NEW tool purges its band; the tower's base paths (wall and
     * spare bands, as its layout gives them) are printed at the layer's first visit (before its first
     * change) or, on a layer without a change, at the layer's end — up to the tower's top. After a change, the new
     * filament's first lines on each object are its infill on the layer, hidden inside it (its inner walls where it has no
     * infill there); then the rest in its order. An object with Z anti-aliasing on ([Laid.zaa]) has its lines on its layers
     * above the first lowered onto its whole top (ZAntiAlias.Head), whichever filament lays them.
     */
    fun plateSteps(objects: List<Laid>, order: List<List<String>>, toolOf: (String) -> Int, layerTopsUm: LongArray, startTool: Int,
              tower: PurgeTower? = null,
              /** Printing temperature of a spool on a layer, and the idle temperature of the tool put down (null = no command). */
              tempOf: (String, Int) -> Int? = { _, _ -> null }, idleOf: (String, Int) -> Int? = { _, _ -> null },
              /** A spool's filament number (the loadout's slot: "spool 5" is filament 5), for a FilamentSwap's note. */
              numberOf: (String) -> Int = { sp -> sp.removePrefix("spool ").trim().toIntOrNull() ?: 0 },
              /** The spool each tool holds when the print starts (the loadout's own filament per tool): a tool whose first spool differs swaps before its first line. */
              loadedOn: Map<Int, String> = emptyMap(),
              /**
               * Where the purge after a change goes (plan.mechanism.purge.into): "tower" = all of it into the tower;
               * "infill" = the new spool's own sparse infill on the layer is printed first, right after the change (the dirtiest
               * plastic hidden), its volume counted against the purge, and the tower takes what is left; "infill_and_object" =
               * its sparse, then its hidden solid infill, then the tower.
               */
              purgeInto: String = "tower",
              /**
               * Each layer's thickness (µm), when not the step from the layer before (a plate of objects on different layer
               * heights: [layerTopsUm] then holds a height more than once, a layer of each thickness that tops there), and the
               * layer of its object(s) it is (for the layer start); null = one stack of layers.
               */
              heightsUm: LongArray? = null, objectLayers: IntArray? = null,
              /** An object's own layers among the flat ones ([OwnLayers]: a lone object's curved islands); null = none. */
              own: OwnLayers? = null): List<plymeld.program.Step> {
        require(purgeInto in PURGE_INTO) { "plan.mechanism.purge.into '$purgeInto' is not known (${PURGE_INTO.joinToString()})" }
        require(own == null || objects.size == 1) { "an object's own layers are laid for a lone object" }
        val hs = heightsUm ?: Planner.heights(layerTopsUm)
        val byspool = objects.map { o -> o.filaments.groupBy { it.spool } }
        // each object's paths laid by a part group with settings of its own (FilamentPlan.unit other than its spool): the
        // group's key on each of its lines (Extrude.partSettings), so the writer lays them with that group's settings
        val unitOf = objects.map { o -> java.util.IdentityHashMap<ToolPath, String>().also { m ->
            for (f in o.filaments) if (f.unit != f.spool) for (l in f.layers) for (p in l.paths) m[p] = f.unit } }
        val perLayer = purgesPerLayer(order, toolOf, startTool, loadedOn)
        // layers topping at one height share one layer of the tower ([towerLayers]): its base once, their purges in turn; an
        // object's own layers (curved islands) the flat layer's before them
        val towerOf = own?.towerOf ?: towerLayers(layerTopsUm)
        /** The height tower layer [ti] is laid at: the layer's own top, or for an object's own layers the tower's. */
        fun towerZ(i: Int) = own?.towerTopsUm?.get(towerOf[i]) ?: layerTopsUm[i]
        val perTower = IntArray((towerOf.lastOrNull() ?: -1) + 1).also { a -> for (i in perLayer.indices) a[towerOf[i]] += perLayer[i] }
        val out = ArrayList<plymeld.program.Step>()
        var tool = startTool; var spoolNow: String? = null
        val spoolOnTool = HashMap<Int, String>(loadedOn)      // the spool each tool holds: the loadout's, then what it last printed with
        // the head laying the objects' paths (ZAntiAlias.Head): each object's lowered onto its own top where it has Z
        // anti-aliasing on (Laid.zaa; on the layer's own top and thickness, its object's), and lifted back to the layer's top
        // before the block it went low in ends ([endBlock]), so it never leaves an object's block below its layer: what follows
        // (another object's block, the tower, a tool change) starts from the layer's top, and with exclude-object a skipped
        // block does not leave the head low
        val head = ZAntiAlias.Head()
        /** Path [p] of object [o] on layer [i], laid with tool [t], its lines marked with part group [unit]'s settings (null: none). */
        fun extrude(p: ToolPath, i: Int, t: Int, o: Int, unit: String? = unitOf[o][p]) {
            val from = out.size
            if (own?.lay?.invoke(i, p, t, out) != true) head.lay(out, p, layerTopsUm[i], hs[i], t, objects[o].zaa, layerTopsUm[i])
            if (unit != null) for (k in from until out.size) (out[k] as? plymeld.program.Extrude)?.let { out[k] = it.withPartSettings(unit) }
        }
        fun endBlock(name: String) { head.lift(out); out += plymeld.program.ObjectEnd(name) }
        /** A path of the tower: on its first layer (its brim included) no faster than the tower's first-layer speed, when set. */
        fun towerExtrude(p: ToolPath, i: Int, t: Int) {
            val cap = tower?.firstLayerSpeed
            if (towerOf[i] != 0 || cap == null) { out += Scarf.extrudes(p, towerZ(i), t); return }
            val m = p.xy.size / 2
            out += plymeld.program.Extrude(p.feature.label, p.xy, p.closed, towerZ(i), p.widthUm, p.heightUm, t, p.overhangShare, p.ePerMmOverride,
                p.retractBefore, p.widths, hopOnly = p.hopOnly, speedMax = DoubleArray(if (p.closed) m else m - 1) { cap }, flowShares = p.flowShares)
        }
        /** Object [o]'s planned paths of [sp] on layer [i]. */
        fun pathsOf(o: Int, sp: String, i: Int): List<ToolPath> = byspool[o][sp].orEmpty().flatMap { f -> f.layers.getOrNull(i)?.paths.orEmpty() }
        /** The paths of [sp] on layer [i] in object [o] that take the purge first (none with the tower alone). */
        fun purgePaths(o: Int, sp: String, i: Int): List<ToolPath> = if (purgeInto == "tower") emptyList() else {
            val into = if (purgeInto == "infill") setOf(Feature.SPARSE) else setOf(Feature.SPARSE, Feature.SOLID)
            pathsOf(o, sp, i).filter { it.feature in into }
        }
        /** Plastic (mm³) in [ps]: each bead's cross-section (as the tower sizes its own lines) times its length. */
        fun mm3(ps: List<ToolPath>) = ps.sumOf { p ->
            val m = p.xy.size / 2; val segs = if (p.closed) m else m - 1
            val len = (0 until segs).sumOf { k -> val j = (k + 1) % m; Math.hypot((p.xy[2 * j] - p.xy[2 * k]).toDouble(), (p.xy[2 * j + 1] - p.xy[2 * k + 1]).toDouble()) } / 1000.0
            val h = p.heightUm / 1000.0; val w = p.widthUm / 1000.0
            len * h * (w - h * (1 - Math.PI / 4))
        }
        var tl: PurgeTower.Layer? = null; var baseDone = true; var k = 0
        for (i in layerTopsUm.indices) {
            out += plymeld.program.LayerStart(i, layerTopsUm[i], hs[i], objectLayer = objectLayers?.get(i) ?: i, island = own?.island?.invoke(i),
                open = byspool.flatMap { m -> m.values.flatten().flatMap { f -> f.layers.getOrNull(i)?.open.orEmpty().map { it.xy } } })
            val ti = towerOf[i]
            if (i == 0 || towerOf[i - 1] != ti) {
                // what each change on this layer of the tower (every layer topping here) still purges into the tower after
                // the new spool's own infill took its share
                val needs: List<Double>? = if (tower == null || purgeInto == "tower") null else {
                    var tl0 = tool; val held = HashMap(spoolOnTool); val ns = ArrayList<Double>()
                    var j = i
                    while (j < layerTopsUm.size && towerOf[j] == ti) {
                        for (sp in order[j]) {
                            val t = toolOf(sp); val last = held[t]
                            if (t != tl0 || (last != null && last != sp)) ns += Math.max(0.0, tower.purgeMm3 - objects.indices.sumOf { o -> mm3(purgePaths(o, sp, j)) })
                            tl0 = t; held[t] = sp
                        }
                        j++
                    }
                    ns
                }
                tl = if (tower != null && ti <= tower.top) tower.layer(ti, perTower[ti], needs) else null
                baseDone = tl == null; k = 0
            }
            val tlNow = tl
            fun base() { if (!baseDone) { tlNow!!.base.forEach { towerExtrude(it, i, tool) }; baseDone = true } }
            var first = true
            for (sp in order[i]) {
                val t = toolOf(sp)
                var changed = false
                val purged = HashSet<ToolPath>()
                if (t != tool) {
                    base()
                    out += plymeld.program.ToolChange(t, sp, tempOf(sp, i), tool, spoolNow?.let { idleOf(it, i) }); tool = t; changed = true
                }
                // the tool holds another spool than it last printed with: a filament swapped by hand at a pause (several spools
                // on one tool; Pauses.insert requires the pause). Its temperature set at the swap whatever came before: the mark
                // may be moved to the pause, where the tool change's M109 is not the one in force
                val last = spoolOnTool[t]
                val swapped = last != null && last != sp
                if (swapped) { if (!changed) base(); out += plymeld.program.FilamentSwap(t, last, sp, numberOf(last), numberOf(sp), tempOf(sp, i)) }
                spoolOnTool[t] = sp
                spoolNow = sp
                if (changed || swapped) {
                    // the purge after a change, and after a swap by hand (the old filament is in the nozzle
                    // as after a change): after the swap's note, so the note stays at the pause; into the new
                    // spool's own infill first, each in its object's block (plan.mechanism.purge.into), then the tower's share
                    for ((o, obj) in objects.withIndex()) {
                        val into = purgePaths(o, sp, i)
                        if (into.isEmpty()) continue
                        out += plymeld.program.ObjectStart(obj.name)
                        for (p in into) { extrude(p, i, t, o); purged += p }
                        endBlock(obj.name)
                    }
                    tlNow?.purges?.get(k)?.forEach { towerExtrude(it, i, t) }
                    k++
                }
                for ((o, obj) in objects.withIndex()) {
                    val sup = obj.support.getOrNull(i).orEmpty(); val itf = obj.supportInterface.getOrNull(i).orEmpty()
                    val supHere = obj.supportSpool == sp || (obj.supportSpool == null && first)
                    val itfHere = obj.interfaceSpool == sp || (obj.interfaceSpool == null && first)
                    // the support this spool lays where the object names its support's filaments (Laid.supportBy)
                    val own = obj.supportBy[sp]?.getOrNull(i).orEmpty()
                    val planned = pathsOf(o, sp, i)
                    // on a plate, an object with nothing of this filament on the layer gets no block
                    if (objects.size > 1 && planned.isEmpty() && own.isEmpty() && !(supHere && sup.isNotEmpty()) && !(itfHere && itf.isNotEmpty())) continue
                    out += plymeld.program.ObjectStart(obj.name)
                    // support first on the layer (it holds up what this layer's model prints over)
                    for (p in own) extrude(p, i, t, o)
                    if (supHere) for (p in sup) extrude(p, i, t, o)
                    if (itfHere) for (p in itf) extrude(p, i, t, o)
                    // after a change (or a swap by hand), the new filament's first lines on the model are its hidden infill (sparse and
                    // internal solid), in their planned order, then everything else in its order: a nozzle back from the dock
                    // (from its idle temperature, past the purge) lays its first, least even lines where they do not show. Its
                    // outer wall had come first: on an object of two filaments every change back to the first filament began
                    // on the visible face beside the second's part. The walls stay in their planned order among themselves, so the wall order
                    // (plan.layer.walls.order) holds; on a layer where it lays no infill nothing is moved, and its first line is
                    // the wall order's (hidden with inner walls first; all its inner walls laid ahead of its outer walls there
                    // had made every wall order print inner-first on about half of such an object's layers).
                    if (!changed && !swapped) { for (p in planned) if (p !in purged) extrude(p, i, t, o) } else {
                        val rest = planned.filter { it !in purged }
                        val laid = rest.filter { it.feature in HIDDEN_FIRST } + rest.filter { it.feature !in HIDDEN_FIRST }
                        // a line whose predecessor is not the one it was planned after retracts on the travel into it: whether that
                        // travel retracts was decided for the planned order (inside an island, crossing no wall), and moved lines'
                        // travels can cross open air (unretracted, they quadrupled the strings over air on that object)
                        val plannedBefore = java.util.IdentityHashMap<ToolPath, ToolPath?>()
                        for ((q, p) in planned.withIndex()) plannedBefore[p] = planned.getOrNull(q - 1)
                        for ((q, p) in laid.withIndex()) {
                            val before = laid.getOrNull(q - 1)
                            extrude(if (plannedBefore[p] === before || p.retractBefore) p else p.withRetract(true), i, t, o, unitOf[o][p])
                        }
                    }
                    endBlock(obj.name)
                }
                first = false
            }
            // a layer with support but no model paths: print it with whatever is loaded
            if (first) for ((o, obj) in objects.withIndex()) {
                val sup = obj.support.getOrNull(i).orEmpty(); val itf = obj.supportInterface.getOrNull(i).orEmpty()
                if (obj.supportSpool == null && sup.isNotEmpty() || obj.interfaceSpool == null && itf.isNotEmpty()) {
                    out += plymeld.program.ObjectStart(obj.name)
                    if (obj.supportSpool == null) for (p in sup) extrude(p, i, tool, o)
                    if (obj.interfaceSpool == null) for (p in itf) extrude(p, i, tool, o)
                    endBlock(obj.name)
                }
            }
            // the tower's base on a layer of it with no change: at the end of the last layer topping there
            if (i == layerTopsUm.size - 1 || towerOf[i + 1] != ti) base()
        }
        return out
    }
}
