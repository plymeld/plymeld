package plymeld.core.check

import plymeld.program.Counter
import plymeld.geom.Polygon
import plymeld.mesh.Slicer
import plymeld.mesh.TriangleSoup
import java.util.Locale

/**
 * Judges a print's g-code against the MODEL, not against how it was planned: every layer's printed lines are compared
 * with the mesh's own cross-section at the layer's mid height, cut by the mesh slicer (not the planner):
 *
 *  - outside: the model's lines (walls, infill, surfaces) more than half a line plus [tolUm] outside
 *    the cross-section (the part printed oversize, or something printed where nothing is);
 *  - uncovered outline: stretches of the cross-section's outline with no wall within one line width of
 *    them (a wall or a feature missing). Parts of the outline in places narrower than a line (slivers,
 *    a feature's tip) are left out: no slicer could wall them. Gaps in the cross-section narrower than
 *    [tolUm] are not outline (it is closed by half the tolerance first): two pieces that close are one;
 *  - bare outline: stretches of the outline longer than a line where no line of the model (of any kind) lies where the
 *    outer bead belongs (half a line in, within the tolerance), where a line could lie (a disc as wide as the walls'
 *    narrowest place for a line, plan.layer.walls.feature.min, fits touching the outline there): a hole in a band a
 *    line or two wide, whose walls on either side the uncovered rule counts as near. Within a line of a convex corner, and
 *    on a layer laid with wave beads, not judged;
 *  - hole: a spot of the cross-section no line covers, closed in by walls and solid fills (not the outline's, not a sparse infill's gap),
 *    wider than that narrowest place for a line and narrower than the walls hand to infill ([HoleCheck]): a hole inside the
 *    walls. On a layer laid with wave beads, not judged;
 *  - laid twice: a spot where two runs' lines, or one run's a whole turn later, lie over each other further than the planner overlaps lines on purpose
 *    (neighboring beads' flanks, the slicing tolerance, a line end's reach into the walls, fuzzy skin), wider than that
 *    narrowest place for a line ([DoubledCheck]); ironing, wave beads, a run folded back over itself and two sparse infill lines
 *    crossing are not judged. Measured on every layer and reported ([checkAll]'s Result); a problem only when
 *    [DoubledCheck.REFUSES] (its own words say why it is off and when it turns on);
 *  - Z anti-aliasing (a [ZaaRule]): a layer's outline also takes in its cut at the thinnest lowered line (ZaaRule.minMm) above its bottom
 *    (the layer reaches out over a slope to there), and a point of a line below its layer, on the model's top within the
 *    layer, is not outside;
 *  - over air (a layer with wave beads): each piece of the layer's cross-section where the model has none under it (its
 *    cut at the middle of the layer below) that has a wave bead in it, laid all over: no point of it, where a line's center could go, more than a line's width
 *    from every line of the layer (a gap wider than a line between beads). Refused over [AIR_MM2] unlaid; wave beads are
 *    laid a spacing apart, and what no front reaches is bridged, so the planner leaves none;
 *  - held bridge: a bridge line over air with nothing under either end, neither the model below nor support
 *    ([bridgeProblems]): it is laid in the air with nothing to start or end on. Reported ([Result.said]), not refused,
 *    while the planner still lays such lines where the plan accepts them (support locked off or kept off a region, a
 *    sliver the wave overhangs leave to bridges, locked support spots that leave an overhang out);
 *  - support standing (when what a support line may rest on is given, [SupportStandingCheck]): the length of support
 *    and interface line with nothing laid under it, read from the bed up (a line on unheld support is unheld), a short
 *    stretch held at both ends counting as a bridge; one line for the file, its total and the layer with the most.
 *    Reported ([Result.said]), not refused (a body narrowing across its lines lays its loop over a gap; the reading under-reads in places);
 *  - support clearance (with the same, [SupportClearanceCheck]): the length of support and interface line closer to the
 *    model's lines than support's gaps, beside it, over it, and under it; one line for the file. Reported ([Result.said]),
 *    not refused (the file prints; its support is harder to take off). What of these two could not be read is said ([Result.unjudged]);
 *  - tool (when the config's part tools are given): the model's lines printed by the tool (the T command in force) the
 *    config's loadout assigns the part whose own cross-section holds them; and on the object's outer surface, no line's
 *    bead covering a stretch of the outline that belongs to another tool's part alone (a filament showing outside its own
 *    part).
 *
 * Support, brim, purge tower, and the start template's lines are not the model's and are not judged as the model's (the
 * tower is read for what it is laid on by a rule of its own, [TowerCheck]); support
 * is read for what it holds up (the held-bridge rule), for what it stands on (the support-standing rule), and for how near
 * the model it lies (the support-clearance rule).
 */
object ModelCheck {
    private val TOOL = Regex("T\\d+")
    /** Features that are the model itself (both dialects' names). */
    internal val MODEL = setOf("Outer wall", "Inner wall", "Overhang wall", "Sparse infill", "Internal solid infill", "Solid infill",
        "Top surface", "Bottom surface", "Bridge", "Internal Bridge", "Gap infill", "Ironing", "Wave overhang", ABOVE, COVER)
    /**
     * The widest hole a layer's planned [paths] leave in its [outline], (width, x, y; mm), where it is one this check refuses
     * the layer's file for, by the same reading and limit ([HoleCheck], a hole wider than its limitMm); null: none. What lies
     * under the open air is judged as the rest; the file's check reads the model's mesh there too.
     */
    fun hole(outline: List<Polygon>, paths: List<plymeld.core.ToolPath>, s: plymeld.model.SliceSettings): DoubleArray? {
        val segs = paths.flatMapIndexed { run, p -> val n = p.xy.size / 2; (0 until if (p.closed) n else n - 1).map { k -> val j = (k + 1) % n
            Seg(p.xy[2 * k] / 1000.0, p.xy[2 * k + 1] / 1000.0, p.xy[2 * j] / 1000.0, p.xy[2 * j + 1] / 1000.0, p.widthUm / 1000.0, p.feature.label in WALLS || p.feature == plymeld.core.Feature.INNER_WALL,
                infill = p.feature.label in INFILL, feature = p.feature.label, run = run).also { q -> p.widths?.let { q.bead = (it[k] + it[j]) / 2000.0 } } } }
        val edges = Grid(outline.flatMap { p -> (0 until p.size).flatMap { i -> val j = (i + 1) % p.size; listOf(p.x(i) / 1000.0, p.y(i) / 1000.0, p.x(j) / 1000.0, p.y(j) / 1000.0) } }.toDoubleArray())
        val floor = (s.minFeatureUm + 2 * s.resolutionUm) / 1000.0
        return HoleCheck.widest(outline, segs, edges, if (s.fuzzySkin == "none") 0.0 else s.fuzzyThicknessUm / 1000.0, HoleCheck.circleMm(floor), 2 * s.innerWallWidthUm / 1000.0)?.takeIf { it.widthMm > HoleCheck.limitMm(floor) }?.let { doubleArrayOf(it.widthMm, it.x, it.y) }
    }
    /** What stands along the model's outline: a wall, or a wave bead carrying the edge over air (its last bead runs along the far edge, half a bead in). */
    internal val WALLS = setOf("Outer wall", "Overhang wall", "Wave overhang", ABOVE)
    /** A wave bead laid one layer above its own (IncrementalSlicer.WAVE_ABOVE): one of the next layer's lines. */
    private const val ABOVE = "Wave overhang, layer above"
    /** The fill of the layer right over a wave overhang's beads (Feature.COVER): a fill as any, laid on them. */
    private const val COVER = "Wave overhang, cover"

    /**
     * A layer whose thickness varies along it (a curved layer read flat in warped space, CurvedCheck): its real thickness
     * (mm) at a point, given the layer's height as the text states it; NaN where the text's own layer height holds (a flat
     * layer). Its lines' plastic per mm goes as the thickness where they are, not as their width alone ([layers]).
     */
    fun interface Thickness { fun at(layerZ: Double, x: Double, y: Double): Double }

    /**
     * A printed segment: [w], its path's width as the file states it (`;WIDTH`, a variable-width line's widest); [bead], this
     * segment's own width from its plastic ([layers]: its share of the path's widest extrusion per mm, on the layer's
     * thickness where it lies); [t], that thickness (NaN: not read).
     */
    internal class Seg(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val w: Double, val wall: Boolean, val tool: Int = 0,
                       val z0: Double = Double.NaN, val z1: Double = Double.NaN, val wave: Boolean = false,
                       /** A line of an infill or a surface (not a wall: [INFILL]). */
                       val infill: Boolean = false,
                       /** Its feature, as the file names it. */
                       val feature: String = "",
                       /** Its run: what the nozzle lays without stopping ([layers]); one number a run, increasing through the file. */
                       val run: Int = 0) {
        /** A sparse infill line: the one fill that leaves ground between its lines by design. */
        val sparse: Boolean get() = feature == "Sparse infill"
        var bead: Double = w
        var t: Double = Double.NaN
        /** A scarf seam's ramp or the pass laid over it, the two read as one line ([scarfJoined]). */
        var scarf: Boolean = false
    }
    /** The features that fill an area (infill, surfaces, bridges, ironing), as against the walls. */
    private val INFILL = setOf("Sparse infill", "Internal solid infill", "Solid infill", "Top surface", "Bottom surface", "Bridge", "Internal Bridge",
        "Gap infill", "Ironing", COVER)
    /** A wave bead (laid in its own layer or carried into the one above): a layer with one lays the area over air ([airProblems]). */
    private val WAVES = setOf("Wave overhang", ABOVE)
    /** Support and its interface, as the file names them: not the model's, read for what they hold up ([bridgeProblems]). */
    private val SUPPORT = setOf("Support", "Support interface")

    /**
     * [parts]: the placed meshes in bed coordinates; [zBaseMm]: the height of the bed in their frame
     * (g-code Z = mesh Z - zBase). [tolUm]: extra allowance beyond half a line (fuzzy skin, rounding); gaps in the
     * cross-section narrower than it are not outline. [maxProblems]: how many problems are listed, the first in layer order;
     * the rest are counted ([Result.unlisted]), never dropped unsaid.
     * [imagesDir]: when given, a picture of each layer with a problem or a spot laid twice (ModelCheckPlot). [surface]: the
     * model cut at this g-code's layers, when already made (shared with GcodeCheck's travel rule).
     * [partTools]: the tool (0-based, T0 = the tool of index 1) the config's loadout assigns each of [parts], in their
     * order; null: the tool is not judged. [handOverMm]: how thin an area of one filament the config hands to the
     * neighboring filament (plan.layer.sliver.width, when set over the walls' own thinnest): a line of one tool may lie that
     * much further from its own tool's part. [surfaceHandOverMm]: the same allowance on the object's outer surface, where
     * the config hands a sliver lying along it to the neighbor too (plan.layer.sliver.at_surface = neighbor: the width it
     * hands over, SliceSettings.sliverHandOverUm); 0 = none there, the tolerance alone. [featureMinMm]: the narrowest place the walls surely lay a line in
     * (plan.layer.walls.feature.min and the slicing tolerance a side, as `slice` passes it); 0 = unknown, half the layer's
     * walls' usual width stands in. The bare-outline rule judges only outline a line of that width could lie against.
     * [firstLayerInsetMm]: how far the first layer's outline is drawn in (hardware.plate.first_layer.squish): there the
     * bare-outline rule judges the outline drawn in by it, which is where the walls lie (a star's thin tips, drawn in,
     * recede by a millimetre and more).
     * [fuzzMm]: the fuzzy skin's thickness where it is on (plan.technique.fuzzy_skin.thickness), 0 = off: the hole rule reads
     * each wall line as covering that much further either side (its points move in and out by up to it).
     * [infillMinMm]: the narrowest area the walls hand to infill (two inner wall lines, plan.layer.walls.inner.line.width):
     * the hole rule leaves an uncovered spot that wide to the infill region (no line of a sparse infill need cross it).
     * [topsLaid]: the model's top is laid solid (plan.layer.top.thickness gives it a layer): the hole rule refuses any spot left bare
     * under the open air, however wide and whatever lies beside it.
     * [slicingTolMm]: the slicing tolerance (method.slicing.tolerance) and [endOverlap]: how far a line's end reaches into
     * the walls past bead contact, a share of its width (plan.layer.infill.wall_overlap): overlaps the laid-twice rule
     * allows ([DoubledCheck]); 0: none.
     * The problems only; [checkAll] gives the laid-twice rule's measure too.
     */
    fun check(text: String, parts: List<TriangleSoup>, zBaseMm: Double, tolUm: Long = 100, maxProblems: Int = LISTED,
              imagesDir: java.nio.file.Path? = null, surface: Surface? = null, partTools: List<Int>? = null, zaa: ZaaRule? = null,
              progress: plymeld.program.Progress = plymeld.program.Progress.NONE, handOverMm: Double = 0.0, featureMinMm: Double = 0.0,
              firstLayerInsetMm: Double = 0.0, surfaceHandOverMm: Double = 0.0, fuzzMm: Double = 0.0, infillMinMm: Double = Double.MAX_VALUE,
              slicingTolMm: Double = 0.0, endOverlap: Double = 0.0, topsLaid: Boolean = true): List<String> =
        checkAll(text, parts, zBaseMm, tolUm, maxProblems, imagesDir, surface, partTools, zaa, progress, handOverMm, featureMinMm,
            firstLayerInsetMm, surfaceHandOverMm, fuzzMm, infillMinMm, slicingTolMm, endOverlap, topsLaid = topsLaid).problems

    /**
     * The check's outcome: its [problems] (the file is refused on any), and the laid-twice rule's measure over every layer
     * ([DoubledCheck.Summary]: reported, and among the problems only when [DoubledCheck.REFUSES]), and what it [said]
     * without refusing: the held-bridge rule's findings ([bridgeProblems]), reported until the planner lays no such line,
     * the support-standing rule's line ([SupportStandingCheck]), reported while the planner lays support on nothing, and the
     * support-clearance rule's ([SupportClearanceCheck]).
     * [unlisted]: the problems found past the first maxProblems, counted but not listed (problems.size + unlisted is all
     * of them). [support]: the support-standing rule's reading ([SupportStandingCheck]), null when it was not asked for or
     * the file lays no support; [clearance]: the support-clearance rule's ([SupportClearanceCheck]), null as [support] is;
     * [unjudged]: what those two did not read, and why ([SupportClearanceCheck.unjudged]).
     */
    class Result(val problems: List<String>, val laidTwice: DoubledCheck.Summary, val said: List<String> = emptyList(), val unlisted: Int = 0,
                 val support: SupportStandingCheck.Reading? = null, val clearance: SupportClearanceCheck.Reading? = null,
                 val unjudged: List<String> = emptyList())

    /**
     * As [check], with the laid-twice rule's measure and the held-bridge rule's findings ([Result]); with [supportReach]
     * (what a support line may rest on: the filament's overhang step, the support's spacing and gaps), the support-standing
     * rule's too ([SupportStandingCheck]; null: not judged), and the support-clearance rule's, by the same gaps ([SupportClearanceCheck]).
     */
    fun checkAll(text: String, parts: List<TriangleSoup>, zBaseMm: Double, tolUm: Long = 100, maxProblems: Int = LISTED,
                 imagesDir: java.nio.file.Path? = null, surface: Surface? = null, partTools: List<Int>? = null, zaa: ZaaRule? = null,
                 progress: plymeld.program.Progress = plymeld.program.Progress.NONE, handOverMm: Double = 0.0, featureMinMm: Double = 0.0,
                 firstLayerInsetMm: Double = 0.0, surfaceHandOverMm: Double = 0.0, fuzzMm: Double = 0.0, infillMinMm: Double = Double.MAX_VALUE,
                 slicingTolMm: Double = 0.0, endOverlap: Double = 0.0, supportReach: SupportStandingCheck.Reach? = null, topsLaid: Boolean = true): Result {
        require(partTools == null || partTools.size == parts.size) { "${partTools!!.size} part tools for ${parts.size} parts" }
        val sf = surface ?: Surface(parts, zBaseMm, text, zaaMinMm = zaa?.minMm)
        val layers = sf.layerLines
        if (layers.isEmpty()) return Result(listOf("no layers in the g-code"), DoubledCheck.Summary.NONE)
        // this check's own pictures from an earlier run would describe another file: cleared first
        imagesDir?.takeIf { java.nio.file.Files.isDirectory(it) }?.let { d ->
            java.nio.file.Files.list(d).use { s -> s.filter { it.fileName.toString().matches(Regex("z[0-9.]+\\.png")) }.forEach { java.nio.file.Files.delete(it) } }
        }
        val tol = tolUm / 1000.0
        if (imagesDir != null) System.setProperty("java.awt.headless", "true")
        // every layer on its own, in parallel; the problems in layer order (the model's cuts made first, here: Parallel)
        sf.ready(over = topsLaid)
        // each layer's problems and its laid-twice reading, returned by its own task (nothing shared between the tasks)
        val per = plymeld.core.Parallel.map(layers.size, progress.Counter("model check", layers.size)) { k ->
            val lo = layerProblems(sf, k, tol, imagesDir, zaa, featureMinMm, if (k == 0) firstLayerInsetMm else 0.0, fuzzMm, infillMinMm, slicingTolMm, endOverlap, topsLaid)
            LayerOut(lo.problems + airProblems(sf, k, tol, imagesDir) + toolProblems(sf, k, tol + handOverMm, partTools) + surfaceToolProblems(sf, k, tol + surfaceHandOverMm, partTools),
                lo.twice, lo.picture, said = bridgeProblems(sf, k, tol, imagesDir)).also { sf.release(k) } }
        // the layers' pictures, one at a time once every layer is read: drawn by the layers' own tasks, a picture each
        // (an image of about 4 MB, its line list and its PNG encoding) on every core at once takes a 512 MB test JVM to its
        // limit where a slice holds a spot laid twice on dozens of layers
        if (imagesDir != null) for (k in per.indices) { val p = per[k].picture ?: continue
            val file = imagesDir.resolve("z%07.3f.png".format(Locale.ROOT, layers[k].z))
            val lines = layers[k].segs.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1, it.w, if (it.wall) 1.0 else 0.0) }
            if (p.uncoveredIs == null) ModelCheckPlot.write(file, p.title, sf.wallLoops(k), lines, p.outPts, p.uncPts, p.cx, p.cy)
            else ModelCheckPlot.write(file, p.title, sf.wallLoops(k), lines, p.outPts, p.uncPts, p.cx, p.cy, uncoveredIs = p.uncoveredIs) }
        val all = per.flatMap { it.problems }
        // the support-standing rule: read over the whole file, bottom up, once every layer's own rules are done
        val standing = supportReach?.let { SupportStandingCheck.read(sf, it) }
        val standingSaid = if (standing == null) null else SupportStandingCheck.said(standing, supportReach)
            ?.also { w -> if (imagesDir != null) SupportStandingCheck.picture(sf, standing, w, imagesDir) }
        // the support-clearance rule: the model's lines lie off its outline by the slicing tolerance, and a fuzzy skin's by its own
        val clearance = supportReach?.let { SupportClearanceCheck.read(sf, it, slicingTolMm + fuzzMm) }
        val clearanceSaid = if (clearance == null) null else SupportClearanceCheck.said(clearance, supportReach)
            ?.also { w -> if (imagesDir != null) SupportClearanceCheck.picture(sf, clearance, w, imagesDir) }
        val unjudged = supportReach?.let { SupportClearanceCheck.unjudged(sf, it, slicingTolMm + fuzzMm) }
        return Result(all.take(maxProblems),
            DoubledCheck.Summary(per.indices.mapNotNull { k -> per[k].twice.takeIf { it.spots.isNotEmpty() || it.capped }?.let { DoubledCheck.Layer(layers[k].z, "", it) } }),
            per.flatMap { it.said }.take(maxProblems) + listOfNotNull(standingSaid, clearanceSaid), unlisted = maxOf(0, all.size - maxProblems), support = standing, clearance = clearance, unjudged = listOfNotNull(unjudged))
    }

    /**
     * How many of a model's problems the check lists, the first in layer order (the rest are counted, [Result.unlisted]):
     * enough to see what kind of fault a file has and where it starts, few enough to read. plymeld's choice.
     */
    const val LISTED = 30

    /** The unlaid area over air a waved layer may leave (mm2): a few sampling cells, so a corner's rounding is not one. */
    private const val AIR_MM2 = 0.25

    /**
     * The over-air rule: on a layer with wave beads, the area over air with no line within a line's width ([AIR_MM2]), in
     * the pieces of it the beads were laid for (a wave bead's middle in them).
     * Over air: the layer's cut at its middle less the model's cut at the middle of the layer below (one layer height
     * down); the first layer stands on the bed. Points are sampled a quarter line apart where a line's center could go
     * (half a line inside the cross-section); a point is unlaid when no line of the layer, of any feature, has its center
     * within a line's width (the beads' widest) and the tolerance of it.
     */
    private fun airProblems(sf: Surface, k: Int, tol: Double, imagesDir: java.nio.file.Path?): List<String> {
        val layer = sf.layerLines[k]
        val waves = layer.segs.filter { it.wave }
        if (waves.isEmpty() || layer.z - layer.h < 1e-6) return emptyList()
        // the pieces of the area over air the beads were laid for: those with a wave bead in them (a narrow hole closing
        // within the layer, walled as still open, is over air by the cut at the middle but no wave's)
        fun gridOf(ps: List<Polygon>) = Grid.ofLoops(ps)
        val air = plymeld.geom.Polygons.group(plymeld.geom.Booleans.difference(sf.loops(k), sf.below(k))).map { (o, hs) -> listOf(o) + hs }
            .filter { piece -> val g = gridOf(piece); waves.any { g.inside((it.x0 + it.x1) / 2, (it.y0 + it.y1) / 2) } }.flatten()
        if (air.isEmpty()) return emptyList()
        val w = waves.maxOf { it.w }
        val airGrid = gridOf(air)
        val edges = sf.grid(k)
        val lines = Grid(layer.segs.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1) })
        val step = w / 4
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (p in air) for (i in 0 until p.size) { val x = p.x(i) / 1000.0; val y = p.y(i) / 1000.0; x0 = minOf(x0, x); x1 = maxOf(x1, x); y0 = minOf(y0, y); y1 = maxOf(y1, y) }
        var unlaid = 0.0; var far = 0.0; var fx = 0.0; var fy = 0.0
        val pts = ArrayList<DoubleArray>()
        var y = y0 + step / 2
        while (y < y1) {
            var x = x0 + step / 2
            while (x < x1) {
                if (airGrid.inside(x, y) && edges.nearest(x, y, w) >= w / 2) {
                    if (lines.nearest(x, y, w + tol) > w + tol) {
                        unlaid += step * step; pts += doubleArrayOf(x, y)
                        val d = lines.nearest(x, y, 5.0)
                        if (d > far) { far = d; fx = x; fy = y }
                    }
                }
                x += step
            }
            y += step
        }
        if (unlaid <= AIR_MM2) return emptyList()
        val problem = "layer at z ${f(layer.z, 3)}: ${f(unlaid, 1)} mm2 of the area over air laid by no line (a gap wider than a line, " +
            "up to ${if (far >= 5.0) "5+" else f(far - w / 2, 2)} mm from the nearest line's edge, at ${f(fx, 2)}, ${f(fy, 2)})"
        // the layer's picture, unless the layer's other rules drew one: the area over air as the outline, the unlaid points marked
        val file = imagesDir?.resolve("z%07.3f.png".format(Locale.ROOT, layer.z))
        if (file != null && !java.nio.file.Files.exists(file))
            ModelCheckPlot.write(file, problem, sf.loops(k) + air, layer.segs.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1, it.w, if (it.wall) 1.0 else 0.0) }, emptyList(), pts, fx, fy, "over air, no line within a line")
        return listOf(problem)
    }

    /**
     * The held-bridge rule: a bridge line over air (the model's cut below the layer, [Surface.below], not under its middle
     * nor within half its width and the tolerance of it: a line beside a step rests on the step's edge) that nothing holds
     * at either end. An end is held where printed material lies under it, or under the point one line width past it (the
     * probe the planner's bridge direction reads, Bridges): the model's cut below the layer, within the same reach, or a support
     * line within reach (the two beads' half widths and the tolerance) in a layer below, the highest such, with no surface
     * of the model between it and this layer ([Surface.modelTopUnder]). A line held at neither end is held all the same where
     * it fills the ground between a wall and a bridge line held itself (or another wall), both laid before it, its bead
     * touching both all along what lies over air: the planner's line in the strip a bridge's lines leave beside the wall
     * (FillGaps). A bridge line is a straight run of a bridge's moves (a move continuing another in line, within the
     * tolerance, extends it) longer than three line widths: the planner links two lines no further apart than three
     * spacings, so a link along an edge is never one. A shorter run is not judged, so it holds no other line. The first
     * layer stands on the bed; a move in a warped frame (its height changing along it, or read in warped space, [Surface.thickness]) is not
     * judged, nor holds another: the cut below a warped layer is not what lies under it.
     */
    private fun bridgeProblems(sf: Surface, k: Int, tol: Double, imagesDir: java.nio.file.Path?): List<String> {
        val layer = sf.layerLines[k]
        if (layer.z - layer.h < 1e-6) return emptyList()
        // a move of a layer read in warped space (a curved layer, a lifted bridge: its thickness known along it) is not judged
        val moves = layer.segs.withIndex().filter { (_, it) -> it.feature == "Bridge" && (it.z0.isNaN() || it.z1.isNaN() || Math.abs(it.z0 - it.z1) < 1e-6) &&
            sf.thickness?.at(layer.z, (it.x0 + it.x1) / 2, (it.y0 + it.y1) / 2)?.isNaN() != false }
        if (moves.isEmpty()) return emptyList()
        // the straight runs: a move continuing the one before (same run, starting where it ends) in line with it
        val lines = ArrayList<DoubleArray>()   // x0, y0, x1, y1, width, its first and last segment of the layer
        var cur: DoubleArray? = null; var curRun = -1
        for ((si, s) in moves) {
            val c = cur
            if (c != null && s.run == curRun && Math.hypot(s.x0 - c[2], s.y0 - c[3]) <= 1e-6) {
                val len = Math.hypot(s.x1 - c[0], s.y1 - c[1])
                // the joint's distance from the line through the run's start and the move's end
                val off = if (len == 0.0) 0.0 else Math.abs((s.x1 - c[0]) * (c[3] - c[1]) - (s.y1 - c[1]) * (c[2] - c[0])) / len
                val forward = (c[2] - c[0]) * (s.x1 - s.x0) + (c[3] - c[1]) * (s.y1 - s.y0) > 0
                if (off <= tol && forward) { c[2] = s.x1; c[3] = s.y1; c[4] = maxOf(c[4], s.bead); c[6] = si.toDouble(); continue }
            }
            cur = doubleArrayOf(s.x0, s.y0, s.x1, s.y1, s.bead, si.toDouble(), si.toDouble()).also { lines += it }; curRun = s.run
        }
        val below = Grid.ofLoops(sf.below(k))
        val bottom = layer.z - layer.h
        /** Whether the model below lies under a bead [w] wide centered at (x, y): under its center, or within its half width and the tolerance. */
        fun onBelow(x: Double, y: Double, w: Double): Boolean = below.inside(x, y) || below.nearest(x, y, w / 2 + tol) <= w / 2 + tol
        /** Whether printed material lies under (x, y) for a line [w] wide: the model below, or support with no model between. */
        fun held(x: Double, y: Double, w: Double): Boolean {
            if (onBelow(x, y, w)) return true
            for (j in k - 1 downTo 0) {
                val g = sf.supportGrid(j) ?: continue
                val reach = sf.layerLines[j].support.maxOf { it.w } / 2 + w / 2 + tol
                if (g.nearest(x, y, reach) > reach) continue
                val top = sf.modelTopUnder(x, y, bottom) ?: return true
                return sf.layerLines[j].z > top + 1e-6
            }
            return false
        }
        val judged = lines.filter { l -> Math.hypot(l[2] - l[0], l[3] - l[1]) > 3 * l[4] }
        val ends = judged.filter { l ->
            val len = Math.hypot(l[2] - l[0], l[3] - l[1])
            val w = l[4]
            if (onBelow((l[0] + l[2]) / 2, (l[1] + l[3]) / 2, w)) return@filter false
            val ux = (l[2] - l[0]) / len; val uy = (l[3] - l[1]) / len
            !(held(l[0], l[1], w) || held(l[0] - ux * w, l[1] - uy * w, w) || held(l[2], l[3], w) || held(l[2] + ux * w, l[3] + uy * w, w))
        }
        if (ends.isEmpty()) return emptyList()
        /**
         * Whether [l] lies between a wall and another or one of the bridge lines [holding], all laid before it, its bead
         * touching both wherever it is over air.
         */
        fun between(l: DoubleArray, holding: List<DoubleArray>): Boolean {
            val walls = layer.segs.withIndex().filter { (i, q) -> i < l[5] && (q.feature == "Inner wall" || (q.wall && !q.wave)) }.map { it.value }
            val bridge = holding.filter { it[6] < l[5] }.flatMap { layer.segs.subList(it[5].toInt(), it[6].toInt() + 1) }
            val len = Math.hypot(l[2] - l[0], l[3] - l[1]); val ux = (l[2] - l[0]) / len; val uy = (l[3] - l[1]) / len
            val n = Math.ceil(len / (l[4] / 2)).toInt()
            return (0..n).all { i -> val x = l[0] + ux * len * i / n; val y = l[1] + uy * len * i / n
                // (the bead's edge [side] of its middle, in one of [by]'s beads)
                fun touches(side: Int, by: List<Seg>): Boolean { val ex = x - uy * side * l[4] / 2; val ey = y + ux * side * l[4] / 2
                    return by.any { q -> pointSeg(ex, ey, q.x0, q.y0, q.x1, q.y1) <= q.bead / 2 } }
                onBelow(x, y, l[4]) || listOf(1, -1).any { side -> touches(side, walls) && (touches(-side, walls) || touches(-side, bridge)) } }
        }
        // the lines in the order they are laid: one held between two others may hold the next
        val holding = (judged - ends.toSet()).toMutableList(); val loose = ArrayList<DoubleArray>()
        for (l in ends) if (between(l, holding)) holding += l else loose += l
        if (loose.isEmpty()) return emptyList()
        val total = loose.sumOf { Math.hypot(it[2] - it[0], it[3] - it[1]) }
        val longest = loose.maxBy { Math.hypot(it[2] - it[0], it[3] - it[1]) }
        val problem = "layer at z ${f(layer.z, 3)}: ${loose.size} bridge line(s) over air, ${f(total, 1)} mm in all (about ${f(loose.sumOf { Math.hypot(it[2] - it[0], it[3] - it[1]) * it[4] }, 1)} mm2), " +
            "rest on nothing at either end: no model and no support under them (the longest from ${f(longest[0], 2)}, ${f(longest[1], 2)} to ${f(longest[2], 2)}, ${f(longest[3], 2)}); " +
            "a bridge line over air needs printed material under at least one end"
        val file = imagesDir?.resolve("z%07.3f.png".format(Locale.ROOT, layer.z))
        if (file != null && !java.nio.file.Files.exists(file)) {
            val pts = loose.flatMap { l -> val n = maxOf(1, Math.ceil(Math.hypot(l[2] - l[0], l[3] - l[1]) / 0.25).toInt()); (0..n).map { i -> doubleArrayOf(l[0] + (l[2] - l[0]) * i / n, l[1] + (l[3] - l[1]) * i / n) } }
            ModelCheckPlot.write(file, problem, sf.loops(k) + sf.below(k), layer.segs.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1, it.w, if (it.wall) 1.0 else 0.0) }, emptyList(), pts,
                (longest[0] + longest[2]) / 2, (longest[1] + longest[3]) / 2, "bridge line held at neither end")
        }
        return listOf(problem)
    }

    /**
     * The tool rule: every model line printed by the tool of a part whose cross-section holds it. A point of a line is
     * wrong when no part on the line's tool holds it (within half the line and the tolerance) while a part on another tool
     * does; a point no part holds is the outside rule's. Refused over 0.5 mm wrong on a layer (the outside rule's own
     * allowance; plymeld's choice). With every part on one tool, simply: every model line by that tool, none
     * excused.
     */
    private fun toolProblems(sf: Surface, k: Int, tol: Double, partTools: List<Int>?): List<String> {
        if (partTools == null) return emptyList()
        val layer = sf.layerLines[k]
        val one = partTools.distinct().singleOrNull()
        var wrongMm = 0.0; var at: Seg? = null; var wanted: Set<Int> = emptySet()
        for (s in layer.segs) {
            val len = Math.hypot(s.x1 - s.x0, s.y1 - s.y0)
            if (one != null) { if (s.tool != one) { wrongMm += len; if (at == null) { at = s; wanted = setOf(one) } }; continue }
            val n = maxOf(1, Math.ceil(len / 0.5).toInt())
            for (j in 0..n) {
                val px = s.x0 + (s.x1 - s.x0) * j / n; val py = s.y0 + (s.y1 - s.y0) * j / n
                val reach = s.w / 2 + tol
                val holding = partTools.indices.filter { p -> sf.partGrid(p, k).let { g -> g.inside(px, py) || g.nearest(px, py, reach) <= reach } }
                if (holding.isEmpty() || holding.any { partTools[it] == s.tool }) continue
                wrongMm += len / (n + 1)
                if (at == null) { at = s; wanted = holding.map { partTools[it] }.toSet() }
            }
        }
        if (wrongMm <= (if (one != null) 0.0 else 0.5)) return emptyList()
        val s = at!!
        return listOf("layer at z ${f(layer.z, 3)}: ${f(wrongMm, 1)} mm of the model's lines printed by the wrong tool: T${s.tool} (tool ${s.tool + 1}) " +
            "at (${f(s.x0, 2)}, ${f(s.y0, 2)}), where the part there is assigned ${wanted.sorted().joinToString(" or ") { "T$it (tool ${it + 1})" }}")
    }

    /**
     * The tool rule on the object's outer surface: no line's bead (half its width round its middle, the width from its
     * plastic, Seg.bead: a variable-width line's file width is its widest) covers a stretch of the
     * layer's outline (its cut at the middle, the union of the parts) that belongs to the parts of other tools alone (no part
     * on the line's tool holds it within [allowMm]). There the line's filament shows on the surface outside its own part: a
     * sliver of one part lying along the surface laid by its neighbor. The tool rule above reads only where a line's middle
     * lies, so a bead reaching past its own part over a thin piece of another's passed it. A bead covers an outline point
     * within half its width and [SURFACE_EDGE_MM] of its middle: an outer wall laid round the object's outline has its
     * edge right on it. The outline is sampled every [SURFACE_STEP_MM]; a stretch of it covered by one tool's beads (gaps of
     * up to [SURFACE_GAP_MM] bridged) longer than [SURFACE_RUN_MM] is refused: shorter ones are where a feature narrower
     * than a line meets another part (a tip a wall passes over, a line's round end in the narrowest place a line is laid
     * in), which the walls cannot follow. The section's cut (an open section's sides) is not surface.
     */
    private fun surfaceToolProblems(sf: Surface, k: Int, allowMm: Double, partTools: List<Int>?): List<String> {
        if (partTools == null) return emptyList()
        val tools = partTools.distinct().sorted()
        if (tools.size < 2) return emptyList()
        val layer = sf.layerLines[k]
        if (layer.segs.isEmpty()) return emptyList()
        val all = (1 shl tools.size) - 1
        // the outline's samples, loop by loop in order; those some tool's parts do not hold bucketed by cell, each with the
        // tools that do hold it
        class Sample(val x: Double, val y: Double, val held: Int) { var wrong = 0; var by: Seg? = null }
        val loops = ArrayList<List<Sample?>>()
        val cells = HashMap<Long, MutableList<Sample>>()
        fun key(cx: Int, cy: Int) = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)
        for (p in sf.loops(k)) {
            val seq = ArrayList<Sample?>()
            for (i in 0 until p.size) {
                val ax = p.x(i) / 1000.0; val ay = p.y(i) / 1000.0
                val bx = p.x((i + 1) % p.size) / 1000.0; val by = p.y((i + 1) % p.size) / 1000.0
                val n = maxOf(1, Math.ceil(Math.hypot(bx - ax, by - ay) / SURFACE_STEP_MM).toInt())
                for (j in 0 until n) {
                    val x = ax + (bx - ax) * j / n; val y = ay + (by - ay) * j / n
                    if (sf.onCut(x, y, allowMm)) { seq += null; continue }
                    var held = 0
                    for (q in partTools.indices) {
                        val g = sf.partGrid(q, k)
                        if (g.inside(x, y) || g.nearest(x, y, allowMm) <= allowMm) held = held or (1 shl tools.indexOf(partTools[q]))
                    }
                    if (held == all) { seq += null; continue }
                    val sm = Sample(x, y, held)
                    seq += sm
                    cells.getOrPut(key(Math.floor(x / SURFACE_CELL_MM).toInt(), Math.floor(y / SURFACE_CELL_MM).toInt())) { ArrayList() } += sm
                }
            }
            loops += seq
        }
        if (cells.isEmpty()) return emptyList()
        for (s in layer.segs) {
            val bit = tools.indexOf(s.tool).takeIf { it >= 0 }?.let { 1 shl it } ?: continue   // a tool of no part: the tool rule's
            val r = s.bead / 2 + SURFACE_EDGE_MM
            val cx0 = Math.floor((minOf(s.x0, s.x1) - r) / SURFACE_CELL_MM).toInt(); val cx1 = Math.floor((maxOf(s.x0, s.x1) + r) / SURFACE_CELL_MM).toInt()
            val cy0 = Math.floor((minOf(s.y0, s.y1) - r) / SURFACE_CELL_MM).toInt(); val cy1 = Math.floor((maxOf(s.y0, s.y1) + r) / SURFACE_CELL_MM).toInt()
            for (cx in cx0..cx1) for (cy in cy0..cy1) cells[key(cx, cy)]?.forEach { p ->
                if (p.held and bit == 0 && p.wrong and bit == 0 && pointSeg(p.x, p.y, s.x0, s.y0, s.x1, s.y1) <= r) { p.wrong = p.wrong or bit; if (p.by == null) p.by = s }
            }
        }
        // the longest stretch one tool covers, round each loop (a loop all covered: its whole length)
        val gap = Math.round(SURFACE_GAP_MM / SURFACE_STEP_MM).toInt()
        var longest = 0; var at: Sample? = null
        for (seq in loops) for (b in tools.indices) {
            val bit = 1 shl b
            val n = seq.size
            if (seq.none { it != null && it.wrong and bit != 0 }) continue
            if (seq.all { it != null && it.wrong and bit != 0 }) { if (n > longest) { longest = n; at = seq[0] }; continue }
            // start after an uncovered sample, so a stretch over the loop's start is read whole
            val start = seq.indices.first { seq[it]?.let { s -> s.wrong and bit != 0 } != true }
            var run = 0; var miss = 0; var first: Sample? = null
            for (t in 1..n) {
                val sm = seq[(start + t) % n]
                if (sm != null && sm.wrong and bit != 0) { if (run == 0) first = sm; run += 1 + miss; miss = 0; if (run > longest) { longest = run; at = first } }
                else if (run > 0 && ++miss > gap) { run = 0; miss = 0 }
            }
        }
        val mm = longest * SURFACE_STEP_MM
        if (mm <= SURFACE_RUN_MM) return emptyList()
        val p = at!!; val s = p.by!!
        val owners = tools.filterIndexed { i, _ -> p.held and (1 shl i) != 0 }
        return listOf("layer at z ${f(layer.z, 3)}: ${f(mm, 1)} mm of the object's surface laid by the wrong tool: T${s.tool} (tool ${s.tool + 1})'s bead " +
            "covers it from (${f(p.x, 2)}, ${f(p.y, 2)}), outside that tool's parts, where the surface is " +
            (if (owners.isEmpty()) "no part's" else "the part of ${owners.joinToString(" or ") { "T$it (tool ${it + 1})" }}"))
    }
    /** How far apart the surface tool rule samples the outline (mm): well under the thinnest line. plymeld's choice. */
    private const val SURFACE_STEP_MM = 0.05
    /** The surface tool rule's buckets (mm). */
    private const val SURFACE_CELL_MM = 0.5
    /** How far past half its width a bead still lays the outline (mm): the file's and the slice's rounding. plymeld's choice. */
    private const val SURFACE_EDGE_MM = 0.02
    /** Uncovered samples a covered stretch of the outline runs on over (mm). plymeld's choice. */
    private const val SURFACE_GAP_MM = 0.1
    /**
     * The longest stretch of another tool's surface one tool's beads may cover (mm): longer than where a feature narrower than
     * a line meets another part (a tip 0.15 mm into a face, a wall passing over it, covers about 0.4 mm of it). plymeld's choice.
     */
    private const val SURFACE_RUN_MM = 1.0

    /** One layer's problems and its laid-twice reading ([DoubledCheck]); the bare-outline and hole rules' readings, where read. */
    private class LayerOut(val problems: List<String>, val twice: DoubledCheck.Reading, val picture: Picture? = null,
                           val bare: Bare? = null, val hole: HoleCheck.Hole? = null, val floor: Double = Double.NaN,
                           /** What the layer's rules found and say without refusing ([Result.said]). */
                           val said: List<String> = emptyList())

    /**
     * What the check measures on one layer, for `plymeld render`'s marks: [twice], the laid-twice rule's spots; the hole
     * rule's widest hole inside the walls ([holeWidthMm] NaN: none) and the bare-outline rule's bare points ([bare], each
     * x, y) and its longest bare stretch ([bareLongestMm]); NaN and empty where the model was not given (the laid-twice rule
     * reads the lines alone).
     */
    class LayerMarks(val z: Double, val twice: DoubledCheck.Reading, val holeWidthMm: Double, val holeX: Double, val holeY: Double, val holeAreaMm2: Double,
                     val bare: List<DoubleArray>, val bareLongestMm: Double,
                     /** The narrowest place a line is laid in, as the rules read it; a hole wider than it and two cells is refused. */
                     val floorMm: Double = Double.NaN) {
        /** The widest a hole may be before the check refuses the file for it. */
        val holeLimitMm: Double get() = HoleCheck.limitMm(floorMm)
    }

    /**
     * The check's measures on the layers of [text] whose stated heights are among [zs], each read as [checkAll] reads it
     * (the same rules on the same lines, with the same settings): with [parts] (the model placed as the file was sliced),
     * the hole and bare-outline rules too; without, the laid-twice rule alone (its floor [featureMinMm], which must then be
     * given). [coastMm] and [returnMm]: [Surface]'s; the other arguments are [checkAll]'s.
     */
    fun marks(text: String, parts: List<TriangleSoup>?, zBaseMm: Double, zs: Collection<Double>, tolUm: Long = 100, zaa: ZaaRule? = null,
              featureMinMm: Double = 0.0, firstLayerInsetMm: Double = 0.0, fuzzMm: Double = 0.0, infillMinMm: Double = Double.MAX_VALUE,
              slicingTolMm: Double = 0.0, endOverlap: Double = 0.0, coastMm: Double = 0.0, returnMm: Double = 0.0, topsLaid: Boolean = true): List<LayerMarks> {
        fun wanted(z: Double) = zs.any { Math.abs(it - z) < 1e-6 }
        if (parts == null) {
            require(featureMinMm > 0) { "the laid-twice rule's floor (plan.layer.walls.feature.min) is not known" }
            return layers(text, coastMm = coastMm, returnMm = returnMm).filter { wanted(it.z) }.map { l ->
                LayerMarks(l.z, DoubledCheck.read(l.segs, featureMinMm, slicingTolMm, endOverlap, fuzzMm), Double.NaN, Double.NaN, Double.NaN, Double.NaN, emptyList(), 0.0, featureMinMm) }
        }
        val sf = Surface(parts, zBaseMm, text, zaaMinMm = zaa?.minMm, coastMm = coastMm, returnMm = returnMm)
        val out = ArrayList<LayerMarks>()
        sf.ready()
        for ((k, l) in sf.layerLines.withIndex()) {
            if (!wanted(l.z)) continue
            val lo = layerProblems(sf, k, tolUm / 1000.0, null, zaa, featureMinMm, if (k == 0) firstLayerInsetMm else 0.0, fuzzMm, infillMinMm, slicingTolMm, endOverlap, topsLaid, small = true)
            val h = lo.hole
            out += LayerMarks(l.z, lo.twice, h?.widthMm ?: Double.NaN, h?.x ?: Double.NaN, h?.y ?: Double.NaN, h?.areaMm2 ?: Double.NaN, lo.bare?.pts ?: emptyList(), lo.bare?.longest ?: 0.0, lo.floor)
            sf.release(k)
        }
        return out
    }
    /** A layer's picture, drawn after the layers are read ([checkAll]): its title, the points marked, where it is centered. */
    private class Picture(val title: String, val outPts: List<DoubleArray>, val uncPts: List<DoubleArray>, val cx: Double, val cy: Double,
                          val uncoveredIs: String?)

    /** One layer's problems and laid-twice reading (and its picture, when [imagesDir] is given). [small]: with no hole to refuse, the widest spot left bare is read all the same ([marks]). */
    private fun layerProblems(sf: Surface, k: Int, tol: Double, imagesDir: java.nio.file.Path?, zaa: ZaaRule?, featureMinMm: Double, insetMm: Double,
                              fuzzMm: Double, infillMinMm: Double, slicingTolMm: Double, endOverlap: Double, topsLaid: Boolean, small: Boolean = false): LayerOut {
        val out = ArrayList<String>()
        val layer = sf.layerLines[k]
        var reading = DoubledCheck.Reading.NONE
        var bareRead: Bare? = null; var holeRead: HoleCheck.Hole? = null; var floorRead = Double.NaN
        run {
            // the outline the walls must cover (with Z anti-aliasing, reaching out over slopes); "outside" is judged on the
            // cut at the layer's middle, a point of a line lowered onto the model's top excused (below)
            val loops = sf.wallLoops(k)
            val model = layer.segs
            if (loops.isEmpty()) { if (model.isNotEmpty()) out += "layer at z ${f(layer.z, 3)}: ${model.size} model lines printed where the model has no cross-section"; return LayerOut(out, reading) }
            if (model.isEmpty()) {
                // a cross-section with nothing of the model printed on it: a sliver too thin to print, or a missing layer (its
                // cut at the middle: what reaches out over a slope with Z anti-aliasing is a sliver by nature)
                val area = sf.loops(k).sumOf { it.signedAreaMm2() }
                if (area > 1.0) out += "layer at z ${f(layer.z, 3)}: nothing of the model printed, though its cross-section there is ${f(area, 1)} mm2"
                return LayerOut(out, reading)
            }
            val edges = sf.grid(k)
            // outside
            var outsideMm = 0.0; var worst = 0.0; var wx = 0.0; var wy = 0.0
            val outPts = ArrayList<DoubleArray>(); val uncPts = ArrayList<DoubleArray>()
            for (s in model) {
                val len = Math.hypot(s.x1 - s.x0, s.y1 - s.y0); val n = maxOf(1, Math.ceil(len / 0.5).toInt())
                for (j in 0..n) {
                    val px = s.x0 + (s.x1 - s.x0) * j / n; val py = s.y0 + (s.y1 - s.y0) * j / n
                    if (edges.inside(px, py)) continue
                    // Z anti-aliasing: a point of a line below its layer, on the model's top within the layer (the rule's own
                    // reading of the model), is where the model is, though outside its cut at the layer's middle
                    if (zaa != null && !s.z0.isNaN() && !s.z1.isNaN()) {
                        val pz = s.z0 + (s.z1 - s.z0) * j / n
                        if (pz < layer.z - 1e-6 && zaa.fits(px, py, pz, layer.z - layer.h, layer.z)) continue
                    }
                    val d = edges.nearest(px, py, 5.0)
                    if (d > s.w / 2 + tol) { outsideMm += len / (n + 1); outPts += doubleArrayOf(px, py); if (d > worst) { worst = d; wx = px; wy = py } }
                }
            }
            val badOutside = outsideMm > 0.5
            if (badOutside) out += "layer at z ${f(layer.z, 3)}: ${f(outsideMm, 1)} mm of the model's lines outside the model, up to ${if (worst >= 5.0) "5+" else f(worst, 2)} mm out (at ${f(wx, 2)}, ${f(wy, 2)})"
            // uncovered outline
            val walls = model.filter { it.wall }
            val w = walls.maxOfOrNull { it.w } ?: model.maxOf { it.w }
            val wallGrid = Grid(walls.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1) })
            // inner walls: what walls a line between two parts printed apart inside the model (Surface.innerEdge)
            val innerGrid by lazy(LazyThreadSafetyMode.NONE) { Grid(model.filter { it.feature == "Inner wall" }.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1) }) }
            class Uncovered(val total: Double, val longest: Double, val x: Double, val y: Double, val pts: List<DoubleArray>)
            fun uncoveredOf(outline: List<Polygon>): Uncovered {
                // where a line's center could go: the cross-section shrunk by half a line. An outline point farther than
                // half a line from it is in a part narrower than a line (a sliver, a feature's tip): nothing could wall it
                val centerGrid by lazy {   // only on layers with an outline point no wall is near (the offset is the slow part)
                    val centers = plymeld.geom.Offset.offset(outline, -Math.round(w * 500))
                    Grid.ofLoops(centers)
                }
                var uncovered = 0.0; var run = 0.0; var longest = 0.0; var ux = 0.0; var uy = 0.0
                val pts = ArrayList<DoubleArray>()
                for (loop in outline) {
                    if (Math.abs(loop.signedAreaMm2()) < w * w * 2) continue                // too small to hold a line
                    val m = loop.size
                    for (i in 0 until m) {
                        val ax = loop.x(i) / 1000.0; val ay = loop.y(i) / 1000.0
                        val bx = loop.x((i + 1) % m) / 1000.0; val by = loop.y((i + 1) % m) / 1000.0
                        val len = Math.hypot(bx - ax, by - ay); val n = maxOf(1, Math.ceil(len / 0.5).toInt())
                        for (j in 0 until n) {
                            val px = ax + (bx - ax) * (j + 0.5) / n; val py = ay + (by - ay) * (j + 0.5) / n
                            // a section left open: its cut sides are not walled, by intent
                            val near = wallGrid.nearest(px, py, w + tol) <= w + tol || sf.onCut(px, py, tol) ||
                                (sf.onInnerEdge(k, px, py, tol) && innerGrid.nearest(px, py, w + tol) <= w + tol)
                            val wallable = !near && centerGrid.nearest(px, py, w) <= w / 2 + tol
                            if (!near && wallable) { uncovered += len / n; run += len / n; pts += doubleArrayOf(px, py); if (run > longest) { longest = run; ux = px; uy = py } } else run = 0.0
                        }
                    }
                    run = 0.0
                }
                return Uncovered(uncovered, longest, ux, uy, pts)
            }
            // A gap in the cross-section narrower than the tolerance is not outline: two pieces of the model that close
            // are one piece to any nozzle (a V groove cut just above its tip: the Benchy at 0.08 mm layers, z 14.920, is
            // two pieces 3 um apart there, which a slicer rightly prints as one, with no wall along the gap; NarrowGapCheckTest).
            // So the outline judged is the cross-section's, closed by half the tolerance (gaps under [tol] filled; rule:
            // plymeld's choice, on the check's own tolerance, not the planner's setting). The closing only removes
            // outline and moves the rest by less than its radius, so it is made only on a layer with an uncovered point.
            val uncov = uncoveredOf(loops).let { raw ->
                if (raw.pts.isEmpty()) raw else {
                    val r = Math.round(tol * 500)
                    uncoveredOf(plymeld.geom.Offset.offset(plymeld.geom.Offset.offset(loops, r, plymeld.geom.Offset.Join.ROUND), -r, plymeld.geom.Offset.Join.ROUND))
                }
            }
            uncPts += uncov.pts
            val uncovered = uncov.total; val longest = uncov.longest; val ux = uncov.x; val uy = uncov.y
            val badOutline = longest > 2.0
            if (badOutline) out += "layer at z ${f(layer.z, 3)}: the model's outline has no wall along ${f(uncovered, 1)} mm, ${f(longest, 1)} mm in one stretch (ending near ${f(ux, 2)}, ${f(uy, 2)})"
            // Bare outline: the rule above counts a wall within a whole line of the outline, so a hole in a thin band, a line
            // or two wide, whose walls on either side reach in (a ridge 0.78 mm wide with no line along 0.9 mm of it, a
            // loop's turn on one side and the band's end on the other) passed. Here each outline point is probed where its
            // outer bead's middle belongs (half the walls' usual width in from the outline), where the model holds a line
            // there (a disc as wide as the narrowest place the walls lay a line in, [featureMinMm], set against the point,
            // lies inside the model and clear of every line's bead): bare when no line of the model, of any kind, has its
            // bead within the tolerance of that point, each line read by its own width ([bareOf]). An acute
            // corner's tip and a place narrower than that floor hold no line: no line is laid there, by design. Refused over
            // a stretch longer than the walls' usual width: a seam, a line's round end, a coasted end (its bead reaches the
            // tolerance further), the squish compensation's inset all stay under it. A layer laid with wave beads is left
            // out: the over-air rule judges it (a lifted bridge's second layer laid as a crosshatch of Xs leaves its outline
            // open by design).
            // (on the cross-section closed by half the tolerance, as above, when the raw one has a bare point)
            // The line it probes for is the walls' usual one (their width over most of their length): the widest, a thin area's
            // line declared at its widest (up to two lines), left every band narrower than that unjudged and its holes passed.
            val wb = walls.sortedBy { it.w }.let { ws -> val total = ws.sumOf { Math.hypot(it.x1 - it.x0, it.y1 - it.y0) }; var acc = 0.0
                ws.firstOrNull { acc += Math.hypot(it.x1 - it.x0, it.y1 - it.y0); acc >= total / 2 }?.w ?: w }
            val floor = if (featureMinMm > 0) featureMinMm else wb / 2
            val bare = if (model.any { it.wave }) Bare(0.0, 0.0, 0.0, emptyList()) else bareOf(loops, model, edges, wb, floor, insetMm, tol, sf, slicingTolMm).let { raw ->
                if (raw.pts.isEmpty()) raw else {
                    val r = Math.round(tol * 500)
                    bareOf(plymeld.geom.Offset.offset(plymeld.geom.Offset.offset(loops, r, plymeld.geom.Offset.Join.ROUND), -r, plymeld.geom.Offset.Join.ROUND), model, edges, wb, floor, insetMm, tol, sf, slicingTolMm)
                }
            }
            uncPts += bare.pts
            val badBare = !badOutline && bare.longest > wb
            if (badBare) out += "layer at z ${f(layer.z, 3)}: the model's outline has no line beside it along ${f(bare.longest, 2)} mm in one stretch, where the model holds a line (ending near ${f(bare.x, 2)}, ${f(bare.y, 2)})"
            // a hole inside the walls (HoleCheck) wider than the narrowest place a line is laid in, read to a grid cell either
            // side; a piece of the layer laid with wave beads is left to the over-air rule, the pieces beside it are read
            val limit = HoleCheck.limitMm(floor)
            val unwaved = if (model.none { it.wave }) loops else plymeld.geom.Polygons.group(loops).filter { (o, hs) -> model.none { s -> s.wave && run {
                val x = Math.round((s.x0 + s.x1) * 500); val y = Math.round((s.y0 + s.y1) * 500)
                plymeld.geom.Polygons.contains(o, x, y) && hs.none { plymeld.geom.Polygons.contains(it, x, y) } } } }.flatMap { (o, hs) -> listOf(o) + hs }
            val exposed = if (!topsLaid || unwaved.isEmpty()) emptyList() else sf.above(k).let { if (it.isEmpty()) unwaved else plymeld.geom.Booleans.difference(unwaved, it) }
            val hole = HoleCheck.widest(unwaved, model, edges, fuzzMm, HoleCheck.circleMm(floor), infillMinMm, exposed) ?:
                if (small) HoleCheck.widest(unwaved, model, edges, fuzzMm, 2 * HoleCheck.CELL_MM, infillMinMm) else null
            val badHole = hole != null && hole.widthMm > limit
            if (badHole) { uncPts += doubleArrayOf(hole.x, hole.y)
                out += "layer at z ${f(layer.z, 3)}: a hole inside the walls ${f(hole.widthMm, 2)} mm wide${if (hole.orMore) " or more" else ""} (${f(hole.areaMm2, 3)} mm2, at ${f(hole.x, 2)}, ${f(hole.y, 2)}), beside ${hole.beside.joinToString(" and ") { it.lowercase() }}, where the model holds a line: no line laid there" }
            // plastic laid twice (DoubledCheck): two lines over each other further than neighboring lines overlap by plan, over
            // a spot wider than the narrowest place a line is laid in, read to a grid cell either side. Measured on every
            // layer (the slice's "laid twice" line), a problem only when DoubledCheck.REFUSES; drawn in the layer's picture
            // either way
            reading = DoubledCheck.read(model, floor, slicingTolMm, endOverlap, fuzzMm)
            bareRead = bare; holeRead = hole; floorRead = floor
            val twice = reading.spots
            val twiceWords = twice.firstOrNull()?.let { s ->
                "plastic laid twice over a spot ${f(s.widthMm, 2)} mm wide (${f(s.areaMm2, 3)} mm2, at ${f(s.x, 2)}, ${f(s.y, 2)}): " +
                    "${s.lines()} of the same layer, further than neighboring lines overlap" +
                    (if (twice.size > 1) " (${twice.size} such spots on the layer, ${f(twice.sumOf { it.areaMm2 }, 3)} mm2 in all)" else "") +
                    (if (reading.capped) String.format(Locale.ROOT, " (the reading stopped at %,d cells laid twice: more lies twice on the layer than this counts)", DoubledCheck.MAX_CELLS) else "") }
            if (twiceWords != null) uncPts += doubleArrayOf(twice[0].x, twice[0].y)
            if (twiceWords != null && DoubledCheck.REFUSES) out += "layer at z ${f(layer.z, 3)}: $twiceWords"
            if (imagesDir != null && (badOutside || badOutline || badBare || badHole || twiceWords != null)) {
                val (cx, cy) = if (badOutline) ux to uy else if (badBare) bare.x to bare.y else if (badHole) hole.x to hole.y else if (twiceWords != null) twice[0].x to twice[0].y else wx to wy
                // a layer with nothing refused, drawn for its spots laid twice: titled and marked as that
                val picture = if (out.isEmpty()) Picture("layer at z ${f(layer.z, 3)}: $twiceWords", outPts, uncPts, cx, cy, "the widest spot laid twice")
                    else Picture("layer at z ${f(layer.z, 3)}: ${out.last().substringAfter(": ")}", outPts, uncPts, cx, cy, null)
                return LayerOut(out, reading, picture, bareRead, holeRead, floorRead)
            }
        }
        return LayerOut(out, reading, bare = bareRead, hole = holeRead, floor = floorRead)
    }

    /**
     * A convex corner of the outline, for the bare-outline rule: turning toward the model by more than this (deg) within a
     * line either way (a corner rounded over a few vertices is one). A box's corner (90) and a hexagon's (60) are; a curved
     * face's facets (a few degrees each, over a line) are not. plymeld's choice.
     */
    private const val CORNER_DEG = 45.0

    /** The bare-outline rule's reading of one layer ([bareOf]): its longest bare stretch (mm), where it ends, the bare points. */
    private class Bare(val longest: Double, val x: Double, val y: Double, val pts: List<DoubleArray>)

    /**
     * The side of [loop], one of the cut [edges] (mm), the model is on: 1.0 left of the loop's way round, -1.0 right of it. Read
     * off its longest edge a hair to the left, not from which way it runs: a mesh turned inside out cuts into loops turned round.
     */
    internal fun sideOf(loop: Polygon, edges: Grid): Double {
        val m = loop.size
        var best = 0; var bl = -1.0
        for (i in 0 until m) { val l = Math.hypot((loop.x((i + 1) % m) - loop.x(i)).toDouble(), (loop.y((i + 1) % m) - loop.y(i)).toDouble()); if (l > bl) { bl = l; best = i } }
        val ax = loop.x(best) / 1000.0; val ay = loop.y(best) / 1000.0; val bx = loop.x((best + 1) % m) / 1000.0; val by = loop.y((best + 1) % m) / 1000.0
        val l = Math.hypot(bx - ax, by - ay); val eps = minOf(0.01, l / 4)
        return if (edges.inside((ax + bx) / 2 - (by - ay) / l * eps, (ay + by) / 2 + (bx - ax) / l * eps)) 1.0 else -1.0
    }

    /**
     * Each outline point of [loops] (the cross-section, outer loops counter-clockwise: the model on their left), every
     * quarter of [w], probed half of [w] in: bare when the model there holds a line (a disc as wide as the narrowest place
     * a line is laid in, [floor], fits in the cross-section touching the outline point within [tol]: an acute corner's
     * tip, a place narrower than [floor], holds none; on the first layer the disc fits the outline drawn in by [inset]),
     * and no line of [model] has its center within half of [w] and [tol] of the probe, a line wider than [w] within half
     * its own width and [tol] (its bead reaches that much further), and that disc, set against the point, lies clear of
     * every line's bead: the ground left beside the point holds a line too. Where the lines leave less than [floor] beside
     * the outline (a band narrowing past a loop's round end toward a neck narrower than [floor]), no line belongs there,
     * as the hole rule has it. Stretches run on round a loop's start.
     */
    private fun bareOf(loops: List<Polygon>, model: List<Seg>, edges: Grid, w: Double, floor: Double, inset: Double, tol: Double, sf: Surface, fitTol: Double): Bare {
        val lines = Grid(model.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1) })
        // each line's bead past the usual one's, a side: a thin area's line as wide as its band covers the probes beside it
        val wider = DoubleArray(model.size) { maxOf(0.0, (model[it].w - w) / 2) }
        val more = wider.maxOrNull() ?: 0.0
        // each line's half-width: how far its bead reaches from its middle
        val half = DoubleArray(model.size) { model[it].w / 2 }
        val halfMost = half.maxOrNull() ?: 0.0
        // where a disc of [floor] can have its center: the cross-section (drawn in by [inset]) shrunk by half of it
        val centers by lazy {
            val c = plymeld.geom.Offset.offset(loops, -Math.round((floor / 2 + inset) * 1000))
            Grid.ofLoops(c)
        }
        val step = w / 4; val reach = w / 2 + tol
        var longest = 0.0; var lx = 0.0; var ly = 0.0
        val pts = ArrayList<DoubleArray>()
        val judged = ArrayList<DoubleArray>()
        for (loop in loops) {
            if (Math.abs(loop.signedAreaMm2()) < w * w * 2) continue                // too small to hold a line
            val m = loop.size
            val side = sideOf(loop, edges)
            // the loop's convex corners (turning toward the model by more than [CORNER_DEG] within a line), by their place along
            // it: within a line of one, the outline is not judged (a wall rounds or cuts a corner, fuzzy skin's resampling across it)
            val at = DoubleArray(m + 1)
            for (i in 0 until m) at[i + 1] = at[i] + Math.hypot((loop.x((i + 1) % m) - loop.x(i)) / 1000.0, (loop.y((i + 1) % m) - loop.y(i)) / 1000.0)
            val perimeter = at[m]
            // each vertex's turn toward the model (radians; a corner rounded by a few vertices turns over all of them), summed
            // along the loop: the turn within a line either way of a point, by two binary searches
            val turn = DoubleArray(m) { i ->
                val p = (i + m - 1) % m; val q = (i + 1) % m
                val ux = (loop.x(i) - loop.x(p)).toDouble(); val uy = (loop.y(i) - loop.y(p)).toDouble()
                val vx = (loop.x(q) - loop.x(i)).toDouble(); val vy = (loop.y(q) - loop.y(i)).toDouble()
                maxOf(0.0, side * Math.atan2(ux * vy - uy * vx, ux * vx + uy * vy))
            }
            val sum = DoubleArray(m + 1); for (i in 0 until m) sum[i + 1] = sum[i] + turn[i]
            /** The convex turn of the vertices at places [a, b] along the loop (0 <= a <= b <= perimeter). */
            fun turned(a: Double, b: Double): Double {
                fun first(u: Double): Int { var lo = 0; var hi = m; while (lo < hi) { val mid = (lo + hi) / 2; if (at[mid] < u) lo = mid + 1 else hi = mid }; return lo }
                return sum[first(b + 1e-12).coerceAtMost(m)] - sum[first(a).coerceAtMost(m)]
            }
            fun nearCorner(u: Double): Boolean {
                if (2 * w >= perimeter) return true
                val a = u - w; val b = u + w
                val t = if (a < 0) turned(0.0, b) + turned(a + perimeter, perimeter) else if (b > perimeter) turned(a, perimeter) + turned(0.0, b - perimeter) else turned(a, b)
                return t > Math.toRadians(CORNER_DEG)
            }
            // each sample: 1 bare, 0 laid, -1 not judged (beside a corner: neither ends a bare stretch nor adds to it)
            val lens = ArrayList<Double>(); val state = ArrayList<Int>(); val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
            for (i in 0 until m) {
                val ax = loop.x(i) / 1000.0; val ay = loop.y(i) / 1000.0
                val bx = loop.x((i + 1) % m) / 1000.0; val by = loop.y((i + 1) % m) / 1000.0
                val len = Math.hypot(bx - ax, by - ay)
                if (len == 0.0) continue
                val nxl = -(by - ay) / len * side; val nyl = (bx - ax) / len * side
                val n = maxOf(1, Math.ceil(len / step).toInt())
                for (j in 0 until n) {
                    val px = ax + (bx - ax) * (j + 0.5) / n; val py = ay + (by - ay) * (j + 0.5) / n
                    val qx = px + nxl * w / 2; val qy = py + nyl * w / 2
                    val dx = px + nxl * (floor / 2 + inset); val dy = py + nyl * (floor / 2 + inset)
                    val e = !sf.onCut(px, py, tol) && edges.inside(dx, dy) && lines.nearest(qx, qy, reach + more, wider) > reach &&
                        edges.nearest(dx, dy, floor / 2 + inset) >= floor / 2 + inset - fitTol - 1e-6 && lines.nearest(dx, dy, floor / 2 + halfMost, half) >= floor / 2 &&
                        centers.nearest(px, py, floor + inset) <= floor / 2 + inset + tol
                    lens += len / n; xs += px; ys += py
                    state += if (!e) 0 else if (nearCorner(at[i] + len * (j + 0.5) / n)) -1 else 1
                    if (e) pts += doubleArrayOf(px, py)
                    if (state.last() == 1) judged += doubleArrayOf(px, py)
                }
            }
            val k = lens.size
            if (k == 0) continue
            // the longest run of bare points round the loop (from a laid point; none laid: the whole loop's bare points)
            val start = state.indexOfFirst { it == 0 }
            if (start < 0) { val total = (0 until k).sumOf { if (state[it] == 1) lens[it] else 0.0 }; if (total > longest) { longest = total; lx = xs[0]; ly = ys[0] }; continue }
            var run = 0.0
            for (t in 1..k) {
                val i = (start + t) % k
                when (state[i]) {
                    1 -> { run += lens[i]; if (run > longest) { longest = run; lx = xs[i]; ly = ys[i] } }
                    0 -> run = 0.0
                }
            }
        }
        // One hole is bare on both faces of a band: its bare points on either face, a band's width apart, are one stretch
        // (points within two lines of each other joined, unless a line lies between them), as long as the farthest two of
        // them are apart. Counted face by face, a hole in a ridge 0.75 mm wide passed: a stub of line across it broke each
        // face's run in two. Joined across a line between them, the two corners of an arch's mouth either side of the line
        // filling it read as one bare stretch 0.86 mm long.
        if (judged.size > 1) {
            val link = 2 * w
            val parent = IntArray(judged.size) { it }
            fun root(i: Int): Int { var r = i; while (parent[r] != r) r = parent[r]; var j = i; while (parent[j] != r) { val n = parent[j]; parent[j] = r; j = n }; return r }
            val cells = HashMap<Long, MutableList<Int>>()
            fun key(cx: Long, cy: Long) = (cx shl 32) xor (cy and 0xffffffffL)
            for ((i, p) in judged.withIndex()) cells.getOrPut(key(Math.floor(p[0] / link).toLong(), Math.floor(p[1] / link).toLong())) { ArrayList() } += i
            for ((i, p) in judged.withIndex()) {
                val cx = Math.floor(p[0] / link).toLong(); val cy = Math.floor(p[1] / link).toLong()
                for (gx in cx - 1..cx + 1) for (gy in cy - 1..cy + 1) for (j in cells[key(gx, gy)] ?: continue)
                    if (j > i && Math.hypot(judged[j][0] - p[0], judged[j][1] - p[1]) <= link &&
                        // not across a line lying between them: two small bare places either side of a line are two
                        lines.nearest((judged[j][0] + p[0]) / 2, (judged[j][1] + p[1]) / 2, reach + more, wider) > reach) parent[root(j)] = root(i)
            }
            for (group in judged.indices.groupBy { root(it) }.values) {
                if (group.size < 2) continue
                // the farthest two: exactly for a small group, else across its box
                val d = if (group.size <= 400) group.maxOf { a -> group.maxOf { b -> Math.hypot(judged[a][0] - judged[b][0], judged[a][1] - judged[b][1]) } }
                    else Math.hypot(group.maxOf { judged[it][0] } - group.minOf { judged[it][0] }, group.maxOf { judged[it][1] } - group.minOf { judged[it][1] })
                if (d > longest) { longest = d; lx = judged[group[0]][0]; ly = judged[group[0]][1] }
            }
        }
        return Bare(longest, lx, ly, pts)
    }

    /** A layer's model lines [segs], and its [support] lines (support and its interface: what holds a bridge line's end, [bridgeProblems]). */
    internal class LayerLines(val z: Double, val h: Double, val segs: List<Seg>, val support: List<Seg> = emptyList())

    /**
     * The model cut at a g-code's layers (mid heights, one pass of the mesh slicer for all of them), each
     * layer's outer surface the union of its parts (parts may overlap: parity across them would read an
     * overlap as outside, and their inner boundaries are not surfaces to wall). Shared by ModelCheck and
     * GcodeCheck's travel rule ([at]: is a point on the model's outer surface, within [withinMm] of the
     * outline, so a part's "outer wall" inside another part, a hidden surface, is not taken for a visible one).
     */
    class Surface(private val parts: List<TriangleSoup>, private val zBaseMm: Double, text: String, private val withinMm: Double = 0.6,
                  /**
                   * Z anti-aliasing (plan.faces.sloped_top.technique = "z_antialiasing"): the thinnest lowered line (ZaaRule.minMm). A layer above the bed then reaches out
                   * to where the model's top is that far above its bottom: its outline, which its walls must cover, is also cut
                   * there ([wallLoops]). Null: the outline is the cut at the layer's middle.
                   */
                  zaaMinMm: Double? = null,
                  /**
                   * The part of each cut this g-code is judged against (curved islands, CurvedCheck.readIslands: the flat layers
                   * without the islands' loops above their starts, an island's layers with its loops only): given the cut's height
                   * in the parts' frame and its loops, the loops kept. Null: all of them.
                   */
                  private val clip: ((Double, List<Polygon>) -> List<Polygon>)? = null,
                  /**
                   * A section left open (model.object.<key>.section, faces = "open"): the box the object's lines are laid in (x0,
                   * x1, y0, y1 and its top's z, mm, in the g-code's frame). Each cut is judged inside it only (nothing above
                   * its top), and its outline along the box's sides is the cut, where no wall is asked for ([onCut]).
                   */
                  val cut: DoubleArray? = null,
                  /** A curved layer's real thickness along it (CurvedCheck's Read and Frame), for its lines' beads ([layers]); null: every layer flat. */
                  internal val thickness: Thickness? = null,
                  /**
                   * Where an outline point (x, y, mm) of the cut at a height (the parts' frame) lies, within a tolerance (mm), on a
                   * line between two parts of the model printed apart, inside the model ([clip]'s cut: a curved island's region's
                   * edge where the model holds it, BoundaryWalls.onLine, CurvedCheck): an inner wall along it walls it, as an outer one does elsewhere (such a line never shows;
                   * plan.technique.curved.island.boundary.walls). Null: none.
                   */
                  private val innerEdge: ((Double, Double, Double, Double) -> Boolean)? = null,
                  /** How much of a path's end the filament coasts over (hardware.filament.retract.coast.distance, mm; [layers]); 0 = none. */
                  coastMm: Double = 0.0,
                  /** Over how much of a path's start the restore after a retraction may be spread (hardware.filament.retract.return.distance, mm; [layers]); 0 = none. */
                  returnMm: Double = 0.0) {
        /** Whether outline point ([x], [y]) of layer [k]'s cut lies on a line between two parts printed apart, inside the model ([innerEdge]). */
        internal fun onInnerEdge(k: Int, x: Double, y: Double, tolMm: Double): Boolean = innerEdge?.invoke(cutZ[k], x, y, tolMm) == true
        /** Whether an outline point lies on the open section's cut (within [tolMm] of a side of the box). */
        fun onCut(x: Double, y: Double, tolMm: Double): Boolean = cut != null &&
            (Math.abs(x - cut[0]) <= tolMm || Math.abs(x - cut[1]) <= tolMm || Math.abs(y - cut[2]) <= tolMm || Math.abs(y - cut[3]) <= tolMm)
        private val cutRect: List<Polygon>? = cut?.let { c -> listOf(Polygon(longArrayOf(Math.round(c[0] * 1000), Math.round(c[2] * 1000), Math.round(c[1] * 1000), Math.round(c[2] * 1000),
            Math.round(c[1] * 1000), Math.round(c[3] * 1000), Math.round(c[0] * 1000), Math.round(c[3] * 1000)))) }
        /** [loops], the model cut at [z] mm, inside the open section's box (as they are with none; none above its top). */
        private fun inCut(z: Double, loops: List<Polygon>): List<Polygon> = if (cutRect == null || loops.isEmpty()) loops
            else if (z > cut!![4] + 1e-6) emptyList() else plymeld.geom.Booleans.intersection(loops, cutRect)
        internal val layerLines: List<LayerLines> = layers(text, thickness, coastMm, returnMm)
        private val cutZ = DoubleArray(layerLines.size) { k -> layerLines[k].z - layerLines[k].h / 2 + zBaseMm }
        private val sections = if (layerLines.isEmpty()) emptyList() else
            parts.map { p -> Slicer.slice(p, cutZ).let { ls -> if (clip == null && cutRect == null) ls else ls.mapIndexed { k, l ->
                plymeld.mesh.Layer(l.z, inCut(cutZ[k], if (clip == null) l.loops else clip.invoke(cutZ[k], l.loops)), l.openChains) } } }
        // each layer's union of the parts, all layers at once in parallel (the union is the slow part). Made by [ready] on the
        // calling thread before the per-layer work reads it, and never under a lock (PUBLICATION): a lazy's lock taken by a
        // pool task whose initializer then forked the layers and joined them left the pool's tasks waiting on each other
        private val unions: List<List<Polygon>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            plymeld.core.Parallel.map(layerLines.size) { k -> sections.flatMap { it[k].loops }.let { if (it.size > 1) plymeld.geom.Booleans.unionPositive(it) else it }
                .let { if (clip == null) it else clip.invoke(cutZ[k], it) } }
        }
        // Z anti-aliasing: the layers above the bed whose cut at the thinnest layer above their bottom is below their middle
        private val zaaLayers: IntArray = if (zaaMinMm == null) IntArray(0) else
            layerLines.indices.filter { k -> val l = layerLines[k]; l.z - l.h > 1e-6 && l.z - l.h + zaaMinMm < l.z - l.h / 2 - 1e-9 }.toIntArray()
        private val zaaSections = if (zaaLayers.isEmpty()) emptyList() else
            parts.map { p -> Slicer.slice(p, DoubleArray(zaaLayers.size) { j -> layerLines[zaaLayers[j]].let { it.z - it.h + zaaMinMm!! } + zBaseMm }) }
        // (as [unions]: made by [ready], never under a lock; [unions] made first, on this thread, not by each of its tasks)
        private val wallUnions: List<List<Polygon>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
            val at = HashMap<Int, Int>(); for ((j, k) in zaaLayers.withIndex()) at[k] = j
            val u = unions
            plymeld.core.Parallel.map(layerLines.size) { k ->
                val j = at[k] ?: return@map u[k]
                val extra = zaaSections.flatMap { it[j].loops }
                if (extra.isEmpty()) u[k] else plymeld.geom.Booleans.unionPositive(sections.flatMap { it[k].loops } + extra).let { if (clip == null) it else clip.invoke(cutZ[k], it) }
            }
        }
        // the layers by the plane their cut lies on (the slicer's own grid): layers of one thickness each lie a cut apart, so the
        // model over or under one is the next one's own cut, not cut again. None where the cuts are an open section's or a region's
        private val atPlane = if (clip != null || cutRect != null) emptyMap() else cutZ.indices.associateBy { plymeld.geom.Units.mm(cutZ[it]) }
        private fun layerCutAt(z: Double): Int? = atPlane[plymeld.geom.Units.mm(z)]
        /**
         * The layers' unions and wall outlines made now, on the calling thread, and with [over] the parts' cuts over every layer
         * that is no layer's own ([above]): before per-layer parallel work reads them. Cut a layer at a time, a mesh too large for the slicer to keep
         * ready ([Slicer]) is made ready again on every thread at once, a copy of all its triangles each.
         */
        internal fun ready(over: Boolean = false) {
            wallUnions
            if (!over) return
            // low to high, as the slicer sweeps (layers of unlike thickness need not lie so)
            val order = aboves.indices.filter { layerCutAt(overZ(it)) == null }.sortedBy { overZ(it) }; val zs = DoubleArray(order.size) { overZ(order[it]) }
            val cuts = parts.map { Slicer.slice(it, zs) }
            for ((j, k) in order.withIndex()) aboves[k] = cuts.flatMap { it[j].loops }
        }
        /** The outline a layer's walls must cover: its cut at the middle, and with Z anti-aliasing where it reaches out over a slope. */
        internal fun wallLoops(k: Int): List<Polygon> = wallUnions[k]
        private val grids = arrayOfNulls<Grid>(layerLines.size)
        private val byZ = layerLines.withIndex().associate { (k, l) -> Math.round(l.z * 1000) to k }
        internal fun loops(k: Int): List<Polygon> = unions[k]
        internal fun grid(k: Int): Grid = grids[k] ?: gridOf(loops(k)).also { grids[k] = it }
        // each part's own cross-section (the tool rule), made when first asked for; layers are judged in parallel, one per thread
        private val partGrids = Array(sections.size) { arrayOfNulls<Grid>(layerLines.size) }
        internal fun partGrid(p: Int, k: Int): Grid = partGrids[p][k] ?: gridOf(sections[p][k].loops).also { partGrids[p][k] = it }
        /**
         * Layer [k]'s grids and its cuts below and above let go, once its rules have read it ([checkAll]): made again if asked for
         * (the travel rule after a plate's model check), so a check holds only the layers it is reading, not every one.
         */
        internal fun release(k: Int) { grids[k] = null; for (g in partGrids) g[k] = null; belows[k] = null; aboves[k] = null }
        /** How many of the layers' grids and cuts are held now (the outline's, each part's, the cuts below and above; [release]). */
        internal fun held(): Int = grids.count { it != null } + partGrids.sumOf { g -> g.count { it != null } } + belows.count { it != null } + aboves.count { it != null }
        private fun gridOf(loops: List<Polygon>) = Grid.ofLoops(loops)
        /** A layer this g-code does not have counts every point as on the surface (the stricter reading). */
        fun at(x: Double, y: Double, layerZ: Double, h: Double): Boolean {
            val k = byZ[Math.round(layerZ * 1000)] ?: return true
            return grid(k).nearest(x, y, withinMm) <= withinMm
        }
        private val belows = arrayOfNulls<List<Polygon>>(layerLines.size)
        /** The model's cross-section under layer [k]: its cut one layer height below the layer's middle (the over-air rule), made when first asked for. */
        internal fun below(k: Int): List<Polygon> = belows[k] ?: run {
            val z = cutZ[k] - layerLines[k].h
            layerCutAt(z)?.let { return loops(it) }
            val loops = parts.flatMap { p -> Slicer.slice(p, doubleArrayOf(z))[0].loops }.let { if (it.size > 1) plymeld.geom.Booleans.unionPositive(it) else it }
            (if (clip == null) loops else clip.invoke(z, loops)).also { belows[k] = it }
        }
        private fun overZ(k: Int) = cutZ[k] + layerLines[k].h
        // each part's loops there where no layer is cut, all made by [ready] (over), each let go once its layer is read ([release])
        private val aboves = arrayOfNulls<List<Polygon>>(layerLines.size)
        /**
         * The model's cross-section over layer [k]: its cut one layer height above the layer's middle, whatever prints it (another
         * frame, or nothing). Over an open section's top ([cut]) the model is not read, its parts cut there: the layer's own ground,
         * for the model goes on.
         */
        internal fun above(k: Int): List<Polygon> = if (cut != null && layerLines[k].z + layerLines[k].h / 2 > cut[4] + 1e-6) loops(k) else layerCutAt(overZ(k))?.let { loops(it) } ?:
            (aboves[k] ?: parts.flatMap { p -> Slicer.slice(p, doubleArrayOf(overZ(k)))[0].loops }).let { if (it.size > 1) plymeld.geom.Booleans.unionPositive(it) else it }
        /** Whether this g-code has a layer at [layerZ]. */
        fun has(layerZ: Double): Boolean = byZ.containsKey(Math.round(layerZ * 1000))
        // each layer's support lines as a grid, made when first asked for and kept (support lines are few): a bridge line's
        // end looks down through the layers below it for them ([bridgeProblems])
        private val supportGrids = arrayOfNulls<Grid>(layerLines.size)
        /** Layer [k]'s support lines as a grid; null when it has none. */
        internal fun supportGrid(k: Int): Grid? {
            val s = layerLines[k].support
            if (s.isEmpty()) return null
            return supportGrids[k] ?: Grid(s.map { doubleArrayOf(it.x0, it.y0, it.x1, it.y1) }).also { supportGrids[k] = it }
        }
        /**
         * The highest of the model's upward-facing surfaces straight under (x, y) below the g-code height [zMm] (in the
         * g-code's frame); null when nothing of the model is under it there (down to the bed).
         */
        internal fun modelTopUnder(x: Double, y: Double, zMm: Double): Double? =
            parts.mapNotNull { plymeld.core.decide.Overhangs.standsOn(it, x, y, zMm + zBaseMm) }.maxOrNull()?.let { it - zBaseMm }
    }

    /**
     * The outer-surface test over several surfaces, each its own g-code and parts (a plate's objects printed one at a time,
     * several lifted bridges' frames): at a layer height some of them print, on the surface of any of those; where none
     * prints, every point is (the stricter reading, as [Surface.at]). One surface of every part over the whole file would
     * cut each layer through all of them, and a layer of one frame through another's parts there.
     */
    class Surfaces(private val list: List<Surface>) {
        fun at(x: Double, y: Double, layerZ: Double, h: Double): Boolean =
            list.filter { it.has(layerZ) }.let { s -> s.isEmpty() || s.any { it.at(x, y, layerZ, h) } }
    }

    /**
     * The model's lines, layer by layer. [thickness]: where a layer's thickness varies along it (a curved layer), its real
     * thickness at each segment's middle; null: each layer as thick as its stated height everywhere. [coastMm]: how much of a
     * path's end before a retraction the filament's settings lay with no filament pushed, the pressure left in the nozzle
     * laying it (hardware.filament.retract.coast.distance): moves that push none, going on from a path at its own feed
     * rate for no longer than that and followed by a retraction, are read as the path's line; 0 = none are.
     * [returnMm]: over how much of a path's start the settings spread the plastic a retraction drew back
     * (hardware.filament.retract.return.distance): the widest of a path that starts with some of it still to return (drawn
     * back by the retractions before it and not pushed back standing still) is read past it, where there is more of the path
     * than that, or the rest of the line would read narrower than it is. A path that starts with nothing to return is read
     * whole.
     */
    internal fun layers(text: String, thickness: Thickness? = null, coastMm: Double = 0.0, returnMm: Double = 0.0): List<LayerLines> {
        val out = ArrayList<LayerLines>()
        var segs = ArrayList<Seg>(); var z = Double.NaN; var h = 0.2; var started = false
        var sup = ArrayList<Seg>()
        // the lines laid in this layer's block for the layer above (ABOVE): carried into the next layer's
        var above = ArrayList<Seg>()
        var x = Double.NaN; var y = Double.NaN; var zc = Double.NaN; var w = 0.4; var feature = ""; var tool = 0
        // the run: what the nozzle lays without stopping (Seg.run); a travel, a retraction, a tool or layer change, or a line
        // that is not the model's, ends it
        var run = 0; var broken = true
        // the segments of the path being read, each with its plastic per mm: a path's widest (its stated width) sets the
        // scale for the rest (Seg.bead): the bead's cross-section, t (w - t (1 - pi/4)) on a layer t thick, goes as the
        // plastic per mm
        val path = ArrayList<Pair<Seg, Double>>()
        // the restore spread over a path's start: the filament drawn back and not yet returned standing still ([owed]); how much
        // has been laid since the line that began with some of it started ([since], infinite: it began with none), and the same
        // where the path being read starts
        var owed = 0.0; var laying = false; var since = Double.POSITIVE_INFINITY; var pathSince = Double.POSITIVE_INFINITY
        // coasting: the path just ended, its layer's lines, and the moves since that push no filament (x0, y0, x1, y1, z0, z1)
        var ended: Seg? = null; var endedIn = segs; val dry = ArrayList<DoubleArray>()
        fun coasted() {
            val s = ended
            // (each end rounded to the file's 0.001 mm)
            if (s != null && dry.isNotEmpty() && dry.sumOf { Math.hypot(it[2] - it[0], it[3] - it[1]) } <= coastMm + 0.002 * dry.size) for (d in dry)
                endedIn += Seg(d[0], d[1], d[2], d[3], s.w, s.wall, s.tool, d[4], d[5], s.wave, s.infill, s.feature, s.run).also { it.bead = s.bead; it.t = s.t }
        }
        fun endPath() {
            if (path.isEmpty()) return
            // a scarf seam's ramp and the pass laid over it at the loop's end are one line ([scarfJoined])
            scarfJoined(path, z)?.let { r -> for (i in path.indices) path[i] = path[i].first to r[i] }
            // the widest, from stretches long enough that the file's rounding of E does not set it: from each segment on, as many
            // as reach 0.05 mm (a path widest over a run of shorter segments alone is widest there, not at its widest long one),
            // each stretch as the segments' plastic, length, and thickness times length ([t], by the segment's place in the path)
            fun long(ps: List<Pair<Seg, Double>>, t: (Seg) -> Double): List<DoubleArray>? {
                val len = DoubleArray(ps.size) { ps[it].first.let { s -> Math.hypot(s.x1 - s.x0, s.y1 - s.y0) } }
                val out = ArrayList<DoubleArray>(); var b = 0; var l = 0.0
                for (a in ps.indices) {
                    while (b < ps.size && l < 0.05) l += len[b++]
                    if (l < 0.05) break
                    out += DoubleArray(3).also { o -> for (i in a until b) { o[0] += ps[i].second * len[i]; o[1] += len[i]; o[2] += t(ps[i].first) * len[i] } }
                    l = if (b == a + 1) 0.0 else l - len[a]
                }
                return out.takeIf { it.isNotEmpty() }
            }
            var along = pathSince
            val past = if (returnMm <= 0) path else path.filter { (s, _) -> val at = along; along += Math.hypot(s.x1 - s.x0, s.y1 - s.y0); at >= returnMm - 0.002 }
            val ts = if (thickness == null || z.isNaN()) null else DoubleArray(path.size) { i -> val s = path[i].first
                thickness.at(z, (s.x0 + s.x1) / 2, (s.y0 + s.y1) / 2).let { t -> if (t.isNaN() || t <= 0) h else t } }
            if (ts == null) {
                val top = (long(past) { h } ?: long(path) { h })?.maxOf { it[0] / it[1] } ?: path.maxOf { it.second }
                val flank = h * (1 - Math.PI / 4)
                for ((s, rate) in path) { s.t = h; if (top > 0) s.bead = flank + (s.w - flank) * minOf(1.0, rate / top) }
            } else {
                // a layer whose thickness varies along the path (a curved layer): a segment's cross-section, c times its plastic
                // per mm, is t (bead - t (1 - pi/4)) on its own thickness t; c makes the path's widest bead its stated width
                // (on one thickness throughout, the reading above). A thinner stretch lays less plastic per mm at the same
                // width: read on the layer's stated height, a curved island's walls 0.44 mm wide read 0.32 mm where the layer
                // is two thirds as thick as where it is thickest
                val at = java.util.IdentityHashMap<Seg, Double>().also { m -> for ((i, p) in path.withIndex()) m[p.first] = ts[i] }
                val w0 = path[0].first.w
                var c = Double.MAX_VALUE
                for (o in long(past) { at[it]!! } ?: long(path) { at[it]!! } ?: path.mapIndexed { i, p -> doubleArrayOf(p.second, 1.0, ts[i]) }) { val rate = o[0] / o[1]; val t = o[2] / o[1]
                    if (rate > 0) c = minOf(c, (w0 - t * (1 - Math.PI / 4)) * t / rate) }
                if (c < Double.MAX_VALUE) for ((i, p) in path.withIndex()) { val (s, rate) = p; val t = ts[i]
                    s.bead = minOf(s.w, c * rate / t + t * (1 - Math.PI / 4)) }
                for ((i, p) in path.withIndex()) p.first.t = ts[i]
            }
            path.clear()
        }
        fun flush() { endPath(); broken = true; if (started && !z.isNaN()) out += LayerLines(z, h, segs, sup); segs = above; above = ArrayList(); sup = ArrayList() }
        for (raw in text.lineSequence()) {
            val l = raw.trim()
            if (l.startsWith(";LAYER_CHANGE") || l.startsWith("; CHANGE_LAYER")) { flush(); started = true; continue }
            if (l.startsWith(";WIDTH:") || l.startsWith("; LINE_WIDTH:") || l.startsWith(";TYPE:") || l.startsWith("; FEATURE:")) endPath()
            when {
                l.startsWith(";Z:") -> z = l.removePrefix(";Z:").trim().toDouble()
                l.startsWith("; Z_HEIGHT:") -> z = l.removePrefix("; Z_HEIGHT:").trim().toDouble()
                l.startsWith(";HEIGHT:") -> h = l.removePrefix(";HEIGHT:").trim().toDouble()
                l.startsWith("; LAYER_HEIGHT:") -> h = l.removePrefix("; LAYER_HEIGHT:").trim().toDouble()
                l.startsWith(";WIDTH:") -> w = l.removePrefix(";WIDTH:").trim().toDouble()
                l.startsWith("; LINE_WIDTH:") -> w = l.removePrefix("; LINE_WIDTH:").trim().toDouble()
                l.startsWith(";TYPE:") -> feature = l.removePrefix(";TYPE:").trim()
                l.startsWith("; FEATURE:") -> feature = l.removePrefix("; FEATURE:").trim()
            }
            val c = l.substringBefore(';').trim()
            if (TOOL.matches(c)) { endPath(); broken = true; tool = c.substring(1).toInt(); continue }
            val ws = c.split(Regex("\\s+"))
            val arc = ws[0] == "G2" || ws[0] == "G3"
            if (!(ws[0] == "G1" || ws[0] == "G0" || arc)) continue
            fun num(ch: Char) = ws.drop(1).firstOrNull { it.isNotEmpty() && it[0] == ch }?.substring(1)?.toDoubleOrNull()
            val nx = num('X') ?: x; val ny = num('Y') ?: y; val nz = num('Z') ?: zc; val e = num('E') ?: 0.0
            val moves = nx != x || ny != y || arc
            // (the last of a restore is what the file's rounding of its parts leaves)
            if (e > 0 && moves) { if (!laying) { laying = true; since = if (owed > 0.001) 0.0 else Double.POSITIVE_INFINITY; owed = 0.0 } }
            else if (e > 0) owed = maxOf(0.0, owed - e) else { owed -= e; if (moves || e < 0) laying = false }
            if (started && e > 0 && !x.isNaN() && moves && feature in MODEL) {
                if (path.isEmpty()) pathSince = since
                if (broken) { run++; broken = false }
                if (arc) {
                    val chords = ArrayList<Seg>()
                    arcChords(x, y, nx, ny, x + (num('I') ?: 0.0), y + (num('J') ?: 0.0), ws[0] == "G2") { ax, ay, bx, by -> chords += Seg(ax, ay, bx, by, w, feature in WALLS, tool, nz, nz, feature in WAVES, feature in INFILL, feature, run) }
                    val len = chords.sumOf { Math.hypot(it.x1 - it.x0, it.y1 - it.y0) }
                    segs += chords
                    ended = chords.lastOrNull(); endedIn = segs; dry.clear()
                    if (len > 0) for (s in chords) path += s to e / len
                } else {
                    val s = Seg(x, y, nx, ny, w, feature in WALLS, tool, zc, nz, feature in WAVES, feature in INFILL, feature, run)
                    (if (feature == ABOVE) above else segs) += s
                    ended = s; endedIn = if (feature == ABOVE) above else segs; dry.clear()
                    path += s to e / Math.hypot(nx - x, ny - y)
                }
            } else {
                // a support line: kept apart from the model's, for what it holds up
                if (started && e > 0 && !x.isNaN() && moves && feature in SUPPORT) {
                    if (arc) arcChords(x, y, nx, ny, x + (num('I') ?: 0.0), y + (num('J') ?: 0.0), ws[0] == "G2") { ax, ay, bx, by -> sup += Seg(ax, ay, bx, by, w, false, tool, nz, nz, feature = feature) }
                    else sup += Seg(x, y, nx, ny, w, false, tool, zc, nz, feature = feature)
                }
                if (nx != x || ny != y || e < 0) { endPath(); broken = true }     // a travel or a retraction ends it (a feed rate alone does not)
                if (e < 0) { coasted(); ended = null; dry.clear() }
                else if (nx != x || ny != y) { if (coastMm > 0 && ended != null && e == 0.0 && !arc && num('F') == null) dry += doubleArrayOf(x, y, nx, ny, zc, nz) else { ended = null; dry.clear() } }
            }
            if (laying && moves && !x.isNaN()) since += Math.hypot(nx - x, ny - y)
            x = nx; y = ny; zc = nz
        }
        flush()
        return out
    }

    /**
     * A scarf seam (Scarf) lays a loop's start as a ramp, rising from under the layer's top to it with its plastic rising,
     * and lays that stretch again at the loop's end, at the layer's top with its plastic falling: two passes, one over
     * the other, each as wide as the line and as thick as its share of the layer, together the line. Read alone on the
     * layer's thickness, each pass's plastic per mm is a fraction of the line's, so each read as a bead that fraction as
     * wide: a ramp beside another wall read as bare ground between them, a hole inside the walls. Here each segment of a wall's
     * run under the layer's top and the segment of the same run on the other side of the top laid over its middle (within
     * [SCARF_TOL_MM]) take the plastic per mm of both: one line on the layer's thickness. Null: the path has no segment
     * under its layer's top (no scarf), its rates as they are.
     */
    private fun scarfJoined(path: List<Pair<Seg, Double>>, layerZ: Double): DoubleArray? {
        if (layerZ.isNaN()) return null
        val low = BooleanArray(path.size) { i -> val s = path[i].first
            s.wall && !s.z0.isNaN() && !s.z1.isNaN() && minOf(s.z0, s.z1) < layerZ - SCARF_Z_MM }
        if (low.none { it }) return null
        // the ramp's box: only segments there can lie over it
        var bx0 = Double.MAX_VALUE; var by0 = Double.MAX_VALUE; var bx1 = -Double.MAX_VALUE; var by1 = -Double.MAX_VALUE
        for (i in path.indices) if (low[i]) { val s = path[i].first
            bx0 = minOf(bx0, s.x0, s.x1); by0 = minOf(by0, s.y0, s.y1); bx1 = maxOf(bx1, s.x0, s.x1); by1 = maxOf(by1, s.y0, s.y1) }
        val t = SCARF_TOL_MM
        val near = path.indices.filter { i -> val s = path[i].first
            maxOf(s.x0, s.x1) >= bx0 - t && minOf(s.x0, s.x1) <= bx1 + t && maxOf(s.y0, s.y1) >= by0 - t && minOf(s.y0, s.y1) <= by1 + t }
        val r = DoubleArray(path.size) { path[it].second }
        for (i in near) {
            val a = path[i].first
            if (!a.wall) continue
            val mx = (a.x0 + a.x1) / 2; val my = (a.y0 + a.y1) / 2
            val j = near.firstOrNull { j -> low[j] != low[i] && path[j].first.let { b -> b.wall && b.run == a.run && segDist(b, mx, my) <= t } } ?: continue
            r[i] = path[i].second + path[j].second
            a.scarf = true
        }
        return r
    }
    /** How far under its layer's top a segment's end lies to be a scarf ramp's (mm): under the file's Z step (0.001 mm). plymeld's choice. */
    private const val SCARF_Z_MM = 0.0005
    /** How near a pass's middle lies to the pass over or under it to be laid on it (mm): the file's rounding of X and Y, a few times over. plymeld's choice. */
    private const val SCARF_TOL_MM = 0.005
    private fun segDist(s: Seg, px: Double, py: Double): Double {
        val dx = s.x1 - s.x0; val dy = s.y1 - s.y0; val l2 = dx * dx + dy * dy
        val u = if (l2 == 0.0) 0.0 else (((px - s.x0) * dx + (py - s.y0) * dy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(s.x0 + u * dx - px, s.y0 + u * dy - py)
    }

    /**
     * An arc move (G2 clockwise, G3 counter-clockwise) from (x0, y0) to (x1, y1) about (cx, cy) as chords no longer than
     * [chordMm] ([ARC_CHORD_MM] unless a reader needs them finer, as `plymeld render` does to draw a curve round when
     * magnified) and lying no further than [ARC_SAG_MM] inside the arc, each passed to [seg]; an arc ending where it starts
     * is a full circle.
     */
    fun arcChords(x0: Double, y0: Double, x1: Double, y1: Double, cx: Double, cy: Double, cw: Boolean, chordMm: Double = ARC_CHORD_MM,
                  seg: (Double, Double, Double, Double) -> Unit) {
        val r = Math.hypot(x0 - cx, y0 - cy)
        val a0 = Math.atan2(y0 - cy, x0 - cx); val a1 = Math.atan2(y1 - cy, x1 - cx)
        var sweep = if (cw) a0 - a1 else a1 - a0          // the angle traveled, positive
        while (sweep <= 1e-12) sweep += 2 * Math.PI
        // a chord of an arc of angle t lies r (1 - cos(t / 2)) inside it at its middle
        val bySag = if (r <= ARC_SAG_MM) 1 else Math.ceil(sweep / (2 * Math.acos(1 - ARC_SAG_MM / r))).toInt()
        val n = maxOf(1, Math.ceil(sweep * r / chordMm).toInt(), bySag)
        var px = x0; var py = y0
        for (k in 1..n) {
            val a = a0 + (if (cw) -sweep else sweep) * k / n
            val qx = if (k == n) x1 else cx + r * Math.cos(a); val qy = if (k == n) y1 else cy + r * Math.sin(a)
            seg(px, py, qx, qy); px = qx; py = qy
        }
    }
    /**
     * An arc is judged as chords of at most this length (mm): the outside rule samples lines every 0.5 mm, so chords this
     * short add no coarser step. plymeld's choice.
     */
    private const val ARC_CHORD_MM = 0.5
    /**
     * The furthest a chord of an arc lies inside it (mm): a fifth of the hole rule's cell (HoleCheck.CELL_MM). Chords only
     * as long as [ARC_CHORD_MM] lay a small loop's beads inside its arcs (on a loop 0.69 mm round, 0.046 mm), and the
     * ground they close in read that much narrower each side: a small disc's middle as wide as the walls hand to infill read
     * narrower, a hole. plymeld's choice.
     */
    const val ARC_SAG_MM = 0.005

    /**
     * Segments (x0, y0, x1, y1, mm; [s] holds four numbers a segment) bucketed on a 1 mm grid: the nearest one to a point
     * within a radius, and inside / outside of closed loops by crossings of a ray along +x (rows by y).
     * Flat: the cells and rows are sorted primitive arrays, each one's segment indices a run of one array. The check keeps
     * a grid of every layer's outline and of each part's while it runs; held as maps of boxed indices and an array a
     * segment, they took about 70 MB of a 512 MB test heap on a 262k-triangle model.
     */
    internal class Grid(private val s: DoubleArray) {
        constructor(segs: List<DoubleArray>) : this(DoubleArray(4 * segs.size).also { a -> for ((i, q) in segs.withIndex()) System.arraycopy(q, 0, a, 4 * i, 4) })
        private val cell = 1.0
        // the cells' and rows' extent, in cells; a cell's id is its place in the extent, row by row
        private var lx = 0; private var ly = 0; private var hy = -1; private var w = 1
        // the cells holding a segment by id, ascending; cell k's segments are cellSegs[cellAt[k] until cellAt[k + 1]]
        private val cellIds: IntArray; private val cellAt: IntArray; private val cellSegs: IntArray
        // the same by row (y cell less [ly])
        private val rowIds: IntArray; private val rowAt: IntArray; private val rowSegs: IntArray
        init {
            val n = s.size / 4
            var hx = Int.MIN_VALUE; lx = Int.MAX_VALUE; ly = Int.MAX_VALUE; hy = Int.MIN_VALUE
            var ce = 0L; var re = 0L
            for (i in 0 until n) {
                val x0 = cellOf(minOf(s[4 * i], s[4 * i + 2])); val x1 = cellOf(maxOf(s[4 * i], s[4 * i + 2]))
                val y0 = cellOf(minOf(s[4 * i + 1], s[4 * i + 3])); val y1 = cellOf(maxOf(s[4 * i + 1], s[4 * i + 3]))
                lx = minOf(lx, x0); hx = maxOf(hx, x1); ly = minOf(ly, y0); hy = maxOf(hy, y1)
                ce += (x1 - x0 + 1).toLong() * (y1 - y0 + 1); re += y1 - y0 + 1
            }
            if (n == 0) { lx = 0; ly = 0; hy = -1; w = 1 } else w = hx - lx + 1
            require(n == 0 || (hy - ly + 1).toLong() * w < Int.MAX_VALUE && ce < Int.MAX_VALUE) { "a grid of ${w} x ${hy - ly + 1} cells and $ce entries is too large" }
            // each (cell, segment) and (row, segment) as one long, the id high and the segment low, sorted: grouped by id
            val ck = LongArray(ce.toInt()); val rk = LongArray(re.toInt())
            var c = 0; var r = 0
            for (i in 0 until n) {
                val x0 = cellOf(minOf(s[4 * i], s[4 * i + 2])); val x1 = cellOf(maxOf(s[4 * i], s[4 * i + 2]))
                val y0 = cellOf(minOf(s[4 * i + 1], s[4 * i + 3])); val y1 = cellOf(maxOf(s[4 * i + 1], s[4 * i + 3]))
                for (cx in x0..x1) for (cy in y0..y1) ck[c++] = (((cy - ly).toLong() * w + (cx - lx)) shl 32) or i.toLong()
                for (cy in y0..y1) rk[r++] = ((cy - ly).toLong() shl 32) or i.toLong()
            }
            ck.sort(); rk.sort()
            fun groups(k: LongArray): Triple<IntArray, IntArray, IntArray> {
                var g = 0
                for (j in k.indices) if (j == 0 || (k[j] ushr 32) != (k[j - 1] ushr 32)) g++
                val ids = IntArray(g); val at = IntArray(g + 1); val segs = IntArray(k.size)
                g = 0
                for (j in k.indices) {
                    if (j == 0 || (k[j] ushr 32) != (k[j - 1] ushr 32)) { ids[g] = (k[j] ushr 32).toInt(); at[g] = j; g++ }
                    segs[j] = (k[j] and 0xffffffffL).toInt()
                }
                at[g] = k.size
                return Triple(ids, at, segs)
            }
            val (ci, ca, cs) = groups(ck); cellIds = ci; cellAt = ca; cellSegs = cs
            val (ri, ra, rs) = groups(rk); rowIds = ri; rowAt = ra; rowSegs = rs
        }
        private fun cellOf(v: Double) = Math.floor(v / cell).toInt()
        /** The first index of [ids] whose value is at least [v]. */
        private fun lowerBound(ids: IntArray, v: Int): Int { var a = 0; var b = ids.size; while (a < b) { val m = (a + b) ushr 1; if (ids[m] < v) a = m + 1 else b = m }; return a }
        fun nearest(px: Double, py: Double, r: Double): Double = nearest(px, py, r, null)
        /**
         * The nearest segment's distance less its own [less] (one number a segment; null: none), searched within [r]: with
         * a line's extra half-width as [less], how far the point lies past the line's own bead edge less the usual one's.
         */
        fun nearest(px: Double, py: Double, r: Double, less: DoubleArray?): Double {
            var best = Double.MAX_VALUE
            val rc = Math.ceil(r / cell).toInt(); val cx = cellOf(px); val cy = cellOf(py)
            val gx0 = maxOf(cx - rc, lx); val gx1 = minOf(cx + rc, lx + w - 1)
            if (gx0 > gx1) return best
            for (gy in maxOf(cy - rc, ly)..minOf(cy + rc, hy)) {
                val base = (gy - ly) * w
                var k = lowerBound(cellIds, base + gx0 - lx)
                val last = base + gx1 - lx
                while (k < cellIds.size && cellIds[k] <= last) {
                    for (j in cellAt[k] until cellAt[k + 1]) { val i = cellSegs[j]; val q = 4 * i
                        best = minOf(best, pointSeg(px, py, s[q], s[q + 1], s[q + 2], s[q + 3]) - (less?.get(i) ?: 0.0)) }
                    k++
                }
            }
            return best
        }
        /**
         * The distance to the nearest line's plastic (below 0: within it), searched within [r] of the segments: each as wide as its
         * own half width [half] over its own length and no further, a move's plastic lying along it, and round at its two ends
         * ([ends]: six numbers a segment, for its start and then its end the radius there and the direction, x and y, in which the
         * line carries on from there; 0, 0: it ends there). Where the line carries on, the round only fills the outside of a
         * turn, past both moves: put right round, a wide move's would reach over a narrower one's place.
         */
        fun nearestPlastic(px: Double, py: Double, r: Double, half: DoubleArray, ends: DoubleArray): Double {
            var best = Double.MAX_VALUE
            val rc = Math.ceil(r / cell).toInt(); val cx = cellOf(px); val cy = cellOf(py)
            val gx0 = maxOf(cx - rc, lx); val gx1 = minOf(cx + rc, lx + w - 1)
            if (gx0 > gx1) return best
            for (gy in maxOf(cy - rc, ly)..minOf(cy + rc, hy)) {
                val base = (gy - ly) * w
                var k = lowerBound(cellIds, base + gx0 - lx)
                val last = base + gx1 - lx
                while (k < cellIds.size && cellIds[k] <= last) {
                    for (j in cellAt[k] until cellAt[k + 1]) { val i = cellSegs[j]; val q = 4 * i
                        val dx = s[q + 2] - s[q]; val dy = s[q + 3] - s[q + 1]; val l = Math.hypot(dx, dy)
                        val fromX = px - s[q]; val fromY = py - s[q + 1]
                        if (l < 1e-9) { best = minOf(best, Math.hypot(fromX, fromY) - half[i]); continue }
                        val along = (fromX * dx + fromY * dy) / l; val aside = Math.abs(fromX * dy - fromY * dx) / l
                        val past = maxOf(-along, along - l)
                        if (past <= 0) { best = minOf(best, aside - half[i]); continue }
                        best = minOf(best, Math.hypot(past, maxOf(0.0, aside - half[i])))
                        val e = 6 * i + if (along < 0) 0 else 3
                        val onX = ends[e + 1]; val onY = ends[e + 2]
                        val x = if (along < 0) fromX else px - s[q + 2]; val y = if (along < 0) fromY else py - s[q + 3]
                        if (onX == 0.0 && onY == 0.0 || x * onX + y * onY <= 0) best = minOf(best, Math.hypot(past, aside) - ends[e]) }
                    k++
                }
            }
            return best
        }
        fun inside(px: Double, py: Double): Boolean {
            var c = false
            val row = cellOf(py)
            if (row < ly || row > hy) return false
            val k = lowerBound(rowIds, row - ly)
            if (k >= rowIds.size || rowIds[k] != row - ly) return false
            for (j in rowAt[k] until rowAt[k + 1]) {
                val q = 4 * rowSegs[j]
                if ((s[q + 1] > py) != (s[q + 3] > py) && px < (s[q + 2] - s[q]) * (py - s[q + 1]) / (s[q + 3] - s[q + 1]) + s[q]) c = !c
            }
            return c
        }

        companion object {
            /** The edges of [loops] (µm), each loop closed, as a grid in mm. */
            fun ofLoops(loops: List<Polygon>): Grid {
                val a = DoubleArray(4 * loops.sumOf { it.size }); var at = 0
                for (p in loops) for (i in 0 until p.size) {
                    a[at++] = p.x(i) / 1000.0; a[at++] = p.y(i) / 1000.0; a[at++] = p.x((i + 1) % p.size) / 1000.0; a[at++] = p.y((i + 1) % p.size) / 1000.0
                }
                return Grid(a)
            }
        }
    }

    private fun pointSeg(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
        return Math.hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    private fun f(v: Double, d: Int) = String.format(Locale.ROOT, "%.${d}f", v)
}
