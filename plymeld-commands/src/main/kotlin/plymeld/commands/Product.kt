package plymeld.commands

import com.github.ajalt.clikt.core.UsageError
import plymeld.config.Config
import plymeld.config.ConfigError
import plymeld.config.ConfigFiles
import plymeld.config.ConfigSetup
import plymeld.config.ConfigStack
import plymeld.config.Dimension
import plymeld.config.Fingerprint
import plymeld.config.ModelObject
import plymeld.config.Site
import plymeld.core.decide.PrintTechnique
import plymeld.core.decide.Decision
import plymeld.core.decide.SurfaceTechnique
import plymeld.core.decide.FlatLayers
import plymeld.core.decide.InfillAngle
import plymeld.core.decide.ObjectOrder
import plymeld.core.decide.Plan
import plymeld.core.decide.Pose
import plymeld.core.decide.TechniquePlan
import plymeld.mesh.TriangleSoup
import java.nio.file.Path
import java.util.Locale

/**
 * The product path: models and a layered config in, a plan and a
 * print out. Nothing here reads another slicer's settings or a model file's print settings
 *: a model gives its geometry, its parts, and each part's filament number only.
 */
class Product(given: ConfigStack, modelFiles: List<Path>, machine: String? = null,
              /** Which plate of a 3MF project (1-based, as the project numbers them); null: the only one with objects. */
              plateNumber: Int? = null,
              /**
               * `plymeld plan`: a plan file's lines (the file carrying `plan.source_fingerprint`) are decided again, except
               * the ones written as `"!value"`, which stay locks; `slice` (false) takes every line as a lock, as before.
               */
              private val rePlan: Boolean = false,
              /** false: the job is worked out again to read a g-code already made (`render`), so a build plate the filaments' first-layer settings are not for does not refuse it. */
              private val toPrint: Boolean = true, private val say: (String) -> Unit) {
    private val rePlanned: Pair<ConfigStack, Set<String>> = if (!rePlan) given to given.all.filter { it.keep }.map { it.key }.toSet() else rePlanStack(given, say)
    private val stack: ConfigStack = rePlanned.first
    /** The config the print is made from, and the model files, for the g-code's source block (SourceBlock). */
    internal val usedStack: ConfigStack get() = stack
    /** The config lines this job has read so far: the values the planner and the slice asked for, and what the setup read itself. */
    internal val usedKeys: Set<String> get() = result.setup.used + config.readDirectly
    internal val modelPaths: List<Path> = modelFiles
    /** The keys of the values kept (marked `!`, or in a band, an island, a pose, or a support spot one of whose lines is), for the plan file written back. */
    val keptKeys: Set<String> = rePlanned.second
    /**
     * The boxes of the kept support spots (x0, x1, y0, y1, z0, z1 mm in the posed frame): a spot's number is its survey order, so a kept
     * spot is written back marked by its BOX, wherever it lands in the new numbering.
     */
    private val keptSpotBoxes: List<plymeld.core.decide.Coordination.Volume.Region> = stack.all.filter { it.key in keptKeys && it.path.size == 7 && it.path[0] == "plan" && it.path[1] == "object" && it.path[3] == "support" && it.path[4] == "spot" }
        .groupBy { it.path.take(6) }.values.mapNotNull { es ->
            val (lo, hi) = listOf("min", "max").map { c -> es.firstOrNull { it.path[6] == c }?.value?.let { plymeld.config.Units.point(it, plymeld.config.Dimension.LENGTH, "kept spot").first } }
            if (lo == null || hi == null) null else plymeld.core.decide.Coordination.Volume.Region(lo[2], hi[2], lo[0], hi[0], lo[1], hi[1])
        }
    private fun keptSpot(r: plymeld.core.decide.Coordination.Volume.Region) = keptSpotBoxes.any { it.sameBox(r) }
    /** Each object of the model files, once (a copy is the same model). */
    private val inputs: List<ModelInput> = modelFiles.flatMap { loadModel(it, plateNumber) }
    val config: Config
    val result: ConfigSetup.Result
    /** Each object on the plate, in plate order (copies included), with its model input. */
    val plate: List<Pair<plymeld.config.PlateObject, ModelInput>>

    init {
        inputs.mapNotNull { it.note }.distinct().forEach(say)
        // a section (model.object.<key>.section) is in the config, and what it leaves of the model is what the config is about:
        // the config is read once over the models as their files give them, to find the sections; with one set, the models
        // are cut and the config read again over the objects as cut (a part with nothing in the box is not an object's part)
        val effective: List<ModelInput>
        val models: List<ModelObject>
        try {
            val asRead = inputs.map { ModelObject(it.objectName, it.partNames, it.partSlots, it.source) }
            val first = Config(stack, asRead, machine)
            effective = inputs.mapIndexed { i, input -> first.objects.firstOrNull { it.model === asRead[i] }?.let { sectioned(first, it, input) } ?: input }
            if (effective.indices.all { effective[it] === inputs[it] }) { models = asRead; config = first }
            else { models = effective.map { ModelObject(it.objectName, it.partNames, it.partSlots, it.source) }; config = Config(stack, models, machine) }
            result = ConfigSetup.setup(config)
        } catch (e: ConfigError) {
            throw UsageError("the config has ${e.problems.size} problem(s):\n" + e.problems.joinToString("\n") { "  $it" })
        }
        // the parts the slot map (model.slots) or a part's own slot moved off the model file's filament: said per object
        for ((k, o) in config.objects.withIndex()) {
            val moved = o.model.partSlots.indices.mapNotNull { i -> result.setup.objects[k].parts[i].spool.removePrefix("spool ").toIntOrNull()
                ?.takeIf { it != o.model.partSlots[i] }?.let { o.model.partSlots[i] to it } }.distinct().sortedBy { it.first }
            if (moved.isNotEmpty()) say("'${o.key}': the model's filament ${moved.joinToString { (f, t) -> "$f printed from slot $t" }} (model.slots, or a part's own slot)")
        }
        // every setting the slice needs, for each object and part, before anything is decided: one run names every value to set
        val missing = LinkedHashSet<String>()
        for ((k, o) in result.setup.objects.withIndex()) for (part in listOf<Int?>(null) + o.parts.indices) {
            missing += plymeld.model.SliceSettings.missing(result.setup, plymeld.model.Context(k, part))
        }
        if (missing.isNotEmpty()) throw UsageError("the config has ${missing.size} problem(s):\n" + missing.joinToString("\n") { "  $it" })
        // a kept value in the posed object's frame (a band, a support spot, the infill angle) means nothing in another pose:
        // keeping one keeps the pose too, or it is refused
        if (rePlan) for (e in stack.all.filter { it.key in keptKeys && it.path.size > 4 && it.path[0] == "plan" && it.path[1] == "object" }) {
            val posed = e.path[3] == "band" || e.path[3] == "island" || (e.path[3] == "support" && e.path[4] == "spot") || e.path.drop(3) == listOf("layer", "infill", "angle")
            // the pose is fixed when a surviving entry locks it: kept with !, in a file of the user's own, or plan.pose = "as-given"
            val poseLocked = stack.all.any { it.path == listOf("plan", "object", e.path[2], "pose", "turn") } || stack.all.any { it.path == listOf("plan", "pose") }
            if (posed && !poseLocked) throw UsageError("${e.key} (${e.source}) is kept (!) but the object's pose is not locked: a band, an island, a support spot, and the infill angle " +
                "are in the posed object's frame, so keep ${ConfigFiles.pathText(listOf("plan", "object", e.path[2], "pose", "turn"))} too (\"!...\"), lock the pose in your config, or drop the ! to have it decided again")
        }
        // a keep mark outside a plan file (a file of the user's own, -cv) is a lock as any value: the mark decides nothing there
        run {
            val planFiles = planFilesOf(given)
            for (e in given.all.filter { it.keep && fileOf(it.source) !in planFiles }) say("warning: ${e.key} (${e.source}) is marked ! outside a plan file: it is a lock as any value there; the mark keeps a line of a plan file across re-plans and has no other effect")
        }
        result.notes.forEach { say("config: $it") }
        result.warnings.forEach { say("warning: $it") }
        plate = config.objects.map { o -> o to effective[models.indexOf(o.model)] }
        val flavor = plymeld.model.Resolver.resolve(result.setup, "hardware.machine.firmware.flavor").value
        if (flavor != "klipper") throw UsageError("only klipper g-code is written so far (hardware.machine.<key>.firmware.flavor = '$flavor')")
    }

    /** Locks from the config's plan (and job.allowed_techniques), for the decisions. */
    fun overrides(/** The clock a time limit on the search is read on ([Plan.Companion.Overrides.clock]). */ clock: () -> Long = System::nanoTime): Plan.Companion.Overrides {
        fun plan(rest: String) = config.entry(("plan.$rest").split('.'))?.value as String?
        val pose = when (plan("pose")) {
            "as-given" -> if (plan("placement") == "center") Pose.asGivenCentered() else Pose.asGiven()
            else -> { if (plan("placement") == "as-given") throw UsageError("plan.placement = \"as-given\" needs plan.pose = \"as-given\": a decided pose turns the model, so it has no position of its own"); null }
        }
        @Suppress("UNCHECKED_CAST")
        val allowed = (config.entry("job.allowed_techniques".split('.'))?.value as List<String>?)?.map(::technique)
        val order = when (plan("objects.printing")) { "together" -> ObjectOrder.TOGETHER; "one_at_a_time" -> ObjectOrder.ONE_AT_A_TIME; else -> null }
        // flat layers are the only technique the search tries, so allowing only them locks nothing
        return Plan.Companion.Overrides(pose = pose, technique = allowed?.singleOrNull()?.takeIf { it != PrintTechnique.FLAT_LAYERS }, order = order,
            sequenceAsGiven = plan("objects.order") == "as_given",
            gapMm = config.entry(listOf("plan", "objects", "gap"))?.let { config.quantity(it, Dimension.LENGTH, Site()) },
            objects = plate.map { (o, _) -> locks(o) },
            decideLayerHeight = true, decidedInfillAngle = plate.map { (o, _) -> !lockedInfillAngle(o) },
            weighedSurfaceTechniques = plate.map { (o, _) -> unlockedSurfaceTechniques(o) }, clock = clock)
    }

    /** Whether the job locks nothing under `job.<key>` for [o], neither for the object nor for any of its parts. */
    private fun unlocked(o: plymeld.config.PlateObject, key: String): Boolean {
        val rest = key.split('.')
        return config.scoped("plan", rest, Site(obj = o)) == null && o.partKeys.none { p -> config.scoped("plan", rest, Site(obj = o, part = p)) != null }
    }

    /**
     * The surface techniques the search may weigh against as laid for [o]: those its surfaces have no lock
     * for (`plan.faces.flat_top.technique`, `.sloped_top`, `.wall`, at the object or any part). A lock, `as_laid` included, locks.
     */
    private fun unlockedSurfaceTechniques(o: plymeld.config.PlateObject): Set<SurfaceTechnique> = setOfNotNull(
        if (unlocked(o, "faces.flat_top.technique")) SurfaceTechnique.IRONING else null,
        if (unlocked(o, "faces.sloped_top.technique")) SurfaceTechnique.Z_ANTIALIASING else null,
        if (unlocked(o, "faces.under.technique")) SurfaceTechnique.WAVE_OVERHANG else null,
        if (unlocked(o, "faces.side.technique")) SurfaceTechnique.FUZZY_SKIN else null)

    /** How flat layers set [o]'s heights (plan.technique.flat.heights, the object's else the general one): null = decided. */
    private fun flatHeights(o: plymeld.config.PlateObject): FlatLayers.Heights? =
        when (config.scoped("plan", listOf("technique", "flat", "heights"), Site(obj = o))?.value) {
            "one" -> FlatLayers.Heights.ONE; "follow" -> FlatLayers.Heights.FOLLOW; else -> null
        }

    private fun technique(s: String) = when (s) {
        "flat" -> PrintTechnique.FLAT_LAYERS
        // locked only, for now: no survey proposes it yet
        "curved" -> PrintTechnique.CURVED_LAYERS
        "underside" -> PrintTechnique.CURVED_UNDERSIDE
        "bridge" -> PrintTechnique.LIFTED_BRIDGE
        else -> throw UsageError("no technique '$s'")
    }

    /** One object's locks: `plan.object.<key>.pose.turn` and its bands (the copy's own, else the object's). */
    private fun locks(o: plymeld.config.PlateObject): Plan.Companion.ObjectLocks {
        fun at(vararg rest: String) = listOf(o.key, o.base).distinct().firstNotNullOfOrNull { k -> config.entry(listOf("plan", "object", k) + rest) }
        val pose = at("pose", "turn")?.let { e ->
            Pose((at("pose", "label")?.value as String?) ?: "locked", (e.value as List<*>).map { (it as Number).toDouble() }.toDoubleArray(), doubleArrayOf(0.0, 0.0, 0.0))
        }
        val keys = listOf(o.key, o.base).distinct().firstOrNull { k -> config.values.values.any { it.path.size >= 6 && it.path.subList(0, 4) == listOf("plan", "object", k, "band") } }
        val techniques = keys?.let { k ->
            val bands = config.values.values.filter { it.path.size >= 6 && it.path.subList(0, 4) == listOf("plan", "object", k, "band") }.groupBy { it.path[4] }
            val site = Site(obj = o)
            fun len(e: ConfigFiles.Entry?) = e?.let { config.quantity(it, Dimension.LENGTH, site) }
            // a curved band with depth = "auto": its start worked out on the posed object (CurvedDepth); the only band
            val auto = bands.filter { (_, es) -> es.any { it.path[5] == "depth" && it.value == "auto" } }.keys
            if (auto.isNotEmpty()) {
                val n = auto.single()
                val es = bands.getValue(n)
                if (bands.size > 1 || es.any { it.path[5] == "from" || it.path[5] == "to" } || es.firstOrNull { it.path[5] == "technique" }?.value != "curved")
                    throw UsageError("plan.object.$k.band.$n.depth = \"auto\" is for a curved band on its own (no from, to, or other bands): plymeld splits it into flat layers below and the curved band above")
                return@let TechniquePlan(listOf(TechniquePlan.Banded(0.0, Double.POSITIVE_INFINITY, PrintTechnique.CURVED_LAYERS)), curvedDepthAuto = true) to null
            }
            // a flat band says its heights: "one" with band.<n>.layer.height (or the object's locked
            // plan.technique.flat.layer.height, which every flat band of one height takes), or "follow" without one
            val bandHeights = LinkedHashMap<String, Double>()
            val objectHeight by lazy { lockedLayerHeight(o) }
            val list = bands.map { (n, es) ->
                fun f(name: String) = es.firstOrNull { it.path.drop(5).joinToString(".") == name }
                val band = "plan.object.$k.band.$n"
                val s = f("technique")?.value as String? ?: throw UsageError("$band has no technique")
                val t = technique(s)
                val h = len(f("layer.height"))
                val heights = f("heights")?.value as String?
                if (t != PrintTechnique.FLAT_LAYERS) {
                    if (h != null) throw UsageError("$band.layer.height is for a flat band (this one is '$s')")
                    if (heights != null) throw UsageError("$band.heights is for a flat band (this one is '$s')")
                }
                val follow = t == PrintTechnique.FLAT_LAYERS && when (heights) {
                    null -> throw UsageError("$band is flat but does not say how its layers' heights are set: write $band.heights = \"one\" " +
                        "with $band.layer.height for one layer height throughout the band, or $band.heights = \"follow\" for layers each as thick as the " +
                        "surfaces they cross allow (a flat band without heights used to follow the surfaces)")
                    "follow" -> if (h != null) throw UsageError("$band.heights = \"follow\" with $band.layer.height: a band whose layers follow the surfaces has " +
                        "no one layer height; leave layer.height out, or write heights = \"one\" to keep that height") else true
                    else -> {
                        if (h == null && objectHeight == null) throw UsageError("$band.heights = \"one\" without a layer height: write $band.layer.height, or " +
                            "lock the object's plan.technique.flat.layer.height (every flat band of one height in an object takes it)")
                        false
                    }
                }
                if (h != null) bandHeights[n] = h
                TechniquePlan.Banded(len(f("from")) ?: 0.0, len(f("to")) ?: Double.POSITIVE_INFINITY, t, follow = follow)
            }.sortedBy { it.lo }
            if (bandHeights.values.distinct().size > 1) throw UsageError("plan.object.$k.band: flat bands of different layer heights (" +
                bandHeights.entries.joinToString { "band.${it.key} ${mmText(it.value)}" } + ") are not planned yet: every flat band of one height in an object has the same height, for now")
            try { TechniquePlan(list) to bandHeights.values.firstOrNull() } catch (e: IllegalArgumentException) {
                throw UsageError("plan.object.$k.band: ${e.message} (" + list.joinToString { "%.3f-%s %s".format(Locale.ROOT, it.lo, if (it.hi.isInfinite()) "top" else "%.3f".format(Locale.ROOT, it.hi), it.short) } + ")")
            }
        }
        val locked = lockedLayerHeight(o)
        val bandHeight = techniques?.second
        if (bandHeight != null && locked != null && Math.abs(bandHeight - locked) > 1e-9) throw UsageError(
            "'${o.key}': its flat bands' layer height (${mmText(bandHeight)}) differs from plan.technique.flat.layer.height (${mmText(locked)}): the bands print with one, so give them the same")
        val h = bandHeight ?: locked
        val planSpots = lockedSupportSpots(o)
        val seamLock = config.scoped("plan", listOf("seam"), Site(obj = o))?.let { plymeld.core.decide.SeamDecision.Lock(it.value as String, "${it.key} (${it.source})") }
        // scarf seams locked on (their where) or off ("none"); the where itself is a value beside the lock
        val scarfLock = config.scoped("plan", listOf("technique", "scarf_seam", "enabled"), Site(obj = o))?.let { e ->
            val on = config.boolean(e, Site(obj = o))
            val where = if (on) config.scoped("plan", listOf("technique", "scarf_seam", "where"), Site(obj = o))?.value as String? ?: "smooth" else "none"
            plymeld.core.decide.SeamDecision.Lock(where, "${e.key} (${e.source})") }
        val bondLock = config.scoped("plan", listOf("bond_cooling"), Site(obj = o))?.let { e -> when (e.value) { "on" -> true; "off" -> false; else -> null }?.let { it to "${e.key} (${e.source})" } }
        // the regions; those with support = "always" or "where_needed" are the spots support is locked on, whether or not a plan file is read: its
        // spots hold their boxes and orders too, and the plan takes those as the region's own (PoseFacts.planSpotFor)
        val rs = regions(o)
        val lockedSpots = rs.filter { it.support in plymeld.core.decide.Region.LOCKS_ON }.map { plymeld.core.decide.LockedSpot(it.key, it, it.source) }
        return Plan.Companion.ObjectLocks(pose, techniques?.first?.at(h), h, flatHeights(o), lockedSpots, planSpots, inserts(o),
            seam = seamLock, scarf = scarfLock, bondCooling = bondLock, islands = islands(o), regions = rs)
    }

    /**
     * The regions of [o] (`plan.object.<key>.region.<key>`, its copy's or its own; a region keyed alike under both is the copy's):
     * each its box (min, max), height range (from, to), and faces (facing), the values set for the lines in it
     * (Schema.REGION_VALUES; the config refuses any other value under a region), and its support rule (support).
     */
    private fun regions(o: plymeld.config.PlateObject): List<plymeld.core.decide.Region> {
        val site = Site(obj = o)
        return listOf(o.key, o.base).distinct().flatMap { k ->
            val head = listOf("plan", "object", k, "region")
            config.values.values.filter { it.path.size > head.size + 1 && it.path.subList(0, head.size) == head }.groupBy { it.path[head.size] }.map { (n, es) ->
                val at = head + n
                fun e(vararg rest: String) = config.entry(at + rest.toList())
                val box = if (e("min") == null && e("max") == null) null else box(at, es.filter { it.path.size == at.size + 1 && (it.path.last() == "min" || it.path.last() == "max") })
                // in plan.faces's words: side and under are the walls' and the undersides' faces
                val facing = e("facing")?.let { f -> (f.value as List<*>).map { id -> when (id) {
                    "side" -> plymeld.core.decide.Coordination.Facing.WALL; "under" -> plymeld.core.decide.Coordination.Facing.UNDERSIDE
                    else -> plymeld.core.decide.Coordination.Facing.entries.first { it.id == id } } }.toSet() }
                fun motion(leaf: String, dim: Dimension) = e("mechanism", "motion", leaf, "max")?.let { config.quantity(it, dim, site) }
                try {
                    plymeld.core.decide.Region(n, box, e("from")?.let { config.quantity(it, Dimension.LENGTH, site) }, e("to")?.let { config.quantity(it, Dimension.LENGTH, site) },
                        facing, motion("speed", Dimension.SPEED), motion("acceleration", Dimension.ACCEL), ConfigFiles.pathText(at) + " (${es.first().source})",
                        support = e("support")?.value as String?)
                } catch (x: IllegalArgumentException) { throw UsageError(x.message ?: "bad region") }
            }
        }.distinctBy { it.key } + listOfNotNull(openSection(o))
    }

    /** [o]'s section left open (`model.object.<key>.section`, faces unset or "open") as the region that carries its box to the slice; null with none, or a closed one. */
    private fun openSection(o: plymeld.config.PlateObject): plymeld.core.decide.Region? {
        val head = listOf("model", "object", o.base, "section")
        val b = sectionBox(config, head) ?: return null
        if (config.entry(head + "faces")?.value == "closed") return null
        return plymeld.core.decide.Region("(section)", b, null, null, null, null, null, ConfigFiles.pathText(head), section = true)
    }

    /** The box of a section under [head] in [cfg] (x0, x1, y0, y1, z0, z1 mm, the model's own coordinates); null with none set. */
    private fun sectionBox(cfg: Config, head: List<String>): DoubleArray? {
        if (cfg.entry(head + "min") == null && cfg.entry(head + "max") == null) return null
        val b = box(head, listOfNotNull(cfg.entry(head + "min"), cfg.entry(head + "max")))
        if (!(b[0] < b[1] && b[2] < b[3] && b[4] < b[5])) throw UsageError("${ConfigFiles.pathText(head)}: each of min must be below max (x ${b[0]}..${b[1]}, y ${b[2]}..${b[3]}, z ${b[4]}..${b[5]} mm)")
        return b
    }

    /** The curved islands a plan locks for [o] (`plan.object.<key>.island.<key>`: x and y required, start and layer.height optional). */
    private fun islands(o: plymeld.config.PlateObject): List<plymeld.core.decide.CurvedIsland.Lock> {
        val k = listOf(o.key, o.base).distinct().firstOrNull { k -> config.values.values.any { it.path.size >= 6 && it.path.subList(0, 4) == listOf("plan", "object", k, "island") } }
            ?: return emptyList()
        val site = Site(obj = o)
        return config.values.values.filter { it.path.size >= 6 && it.path.subList(0, 4) == listOf("plan", "object", k, "island") }.groupBy { it.path[4] }.map { (n, es) ->
            fun len(name: String) = es.firstOrNull { it.path.drop(5).joinToString(".") == name }?.let { config.quantity(it, Dimension.LENGTH, site) }
            val head = "plan.object.$k.island.$n"
            plymeld.core.decide.CurvedIsland.Lock(n, len("x") ?: throw UsageError("$head has no x (the point on its cap, from the posed object's corner)"),
                len("y") ?: throw UsageError("$head has no y (the point on its cap, from the posed object's corner)"), len("start"), len("layer.height"))
        }
    }

    /**
     * [input] cut to its object's closed section (`model.object.<key>.section.min` / `.max` in [cfg] with faces = "closed",
     * by the object's key: every copy of it), each part's cut faces closed (SectionCut), the parts with nothing in the box
     * left out; [input] itself with none set, or with a section left open (the model stays whole: [openSection] carries its
     * box to the slice). Said once: the box, how much of the model is in it, and the parts left out. Refused when nothing of
     * the object lies in the box, or the model is not closed where the box cuts it.
     */
    private fun sectioned(cfg: Config, o: plymeld.config.PlateObject, input: ModelInput): ModelInput {
        val head = listOf("model", "object", o.base, "section")
        val b = sectionBox(cfg, head) ?: return input
        fun f(v: Double) = plymeld.core.decide.Control.fmt(v)
        val all = input.parts.map { it.bounds() }
        val whole = "the model spans x ${f(all.minOf { it[0] })}..${f(all.maxOf { it[3] })}, y ${f(all.minOf { it[1] })}..${f(all.maxOf { it[4] })}, z ${f(all.minOf { it[2] })}..${f(all.maxOf { it[5] })} mm"
        if (cfg.entry(head + "faces")?.value != "closed") {
            say("'${o.base}': only its section prints, x ${f(b[0])}..${f(b[1])}, y ${f(b[2])}..${f(b[3])} mm up to z ${f(b[5])} mm in the model's own coordinates " +
                "(${ConfigFiles.pathText(head)}; $whole), its cut faces left open: the whole object is planned, and its lines inside the box are laid")
            return input
        }
        synchronized(sectionCache) { sectionCache.firstOrNull { it.first === input && it.second.contentEquals(b) }?.let { return it.third } }
        val cut = try { input.parts.map { plymeld.mesh.SectionCut.cut(it, b) } }
            catch (x: IllegalArgumentException) { throw UsageError("'${o.base}' (${ConfigFiles.pathText(head)}): ${x.message}") }
        val keep = cut.indices.filter { cut[it].count > 0 }
        if (keep.isEmpty()) throw UsageError("${ConfigFiles.pathText(head)}: nothing of '${o.base}' lies in the box x ${f(b[0])}..${f(b[1])}, y ${f(b[2])}..${f(b[3])}, z ${f(b[4])}..${f(b[5])} mm ($whole)")
        val left = input.partNames.filterIndexed { i, _ -> i !in keep }
        say("'${o.base}': only its section prints, x ${f(b[0])}..${f(b[1])}, y ${f(b[2])}..${f(b[3])}, z ${f(b[4])}..${f(b[5])} mm in the model's own coordinates " +
            "(${ConfigFiles.pathText(head)}; $whole)" + (if (left.isEmpty()) "" else "; nothing of ${left.joinToString { "'$it'" }} is in it"))
        return ModelInput(keep.map { cut[it] }, input.objectName, input.note, input.settings, input.source, keep.map { input.partNames[it] }, keep.map { input.partSlots[it] }, keep.map { input.partSettings[it] })
            .also { r -> synchronized(sectionCache) { if (sectionCache.size >= 4) sectionCache.removeAt(0); sectionCache.add(Triple(input, b, r)) } }
    }

    /** The six sides of a box under [head] (`<head>.min` / `.max`, its corners as points), x0, x1, y0, y1, z0, z1; or a UsageError naming what is missing. */
    private fun box(head: List<String>, es: List<ConfigFiles.Entry>): DoubleArray {
        val missing = listOf("min", "max").filter { n -> es.none { it.path.last() == n } }
        if (missing.isNotEmpty()) throw UsageError("${ConfigFiles.pathText(head)}: a box needs min and max (its corners, \"x y z mm\"); missing ${missing.joinToString()}")
        val (lo, hi) = listOf("min", "max").map { n -> es.first { it.path.last() == n }.let { plymeld.config.Units.point(it.value, Dimension.LENGTH, it.key).first } }
        return doubleArrayOf(lo[0], hi[0], lo[1], hi[1], lo[2], hi[2])
    }


    /**
     * The planned inserts for [o]: `plan.insert.<key>` for every object and `plan.object.<key>.insert.<key>` for this one, each a
     * box in the model's own coordinates with the insert's top (`top`, unset: the box's top). They need the pose locked (plan.pose =
     * "as-given" or the object's pose.turn): the socket must keep opening upward, and the search would turn the model.
     */
    private fun inserts(o: plymeld.config.PlateObject): List<plymeld.core.decide.Insert> {
        val found = insertsIn(o, config.values.values)
        if (found.isNotEmpty()) {
            val poseLocked = listOf(o.key, o.base).distinct().any { k -> config.entry(listOf("plan", "object", k, "pose", "turn")) != null } || config.entry(listOf("plan", "pose"))?.value == "as-given"
            if (!poseLocked) throw UsageError("planned insert '${found.first().key}' (${found.first().source}): its socket must keep opening upward, so the pose cannot be decided; " +
                "set plan.pose = \"as-given\" or lock plan.object.${o.key}.pose.turn (a turn about z only)")
        }
        return found
    }

    /** The inserts [entries] define for [o]: the object's own (`plan.object.<key>.insert.<key>`) first, then the plate's (`plan.insert.<key>`), once per key. */
    private fun insertsIn(o: plymeld.config.PlateObject, entries: Collection<ConfigFiles.Entry>): List<plymeld.core.decide.Insert> {
        val heads = listOf(o.key, o.base).distinct().map { listOf("plan", "object", it, "insert") } + listOf(listOf("plan", "insert"))
        return heads.flatMap { head ->
            entries.filter { it.path.size == head.size + 2 && it.path.subList(0, head.size) == head }.groupBy { it.path[head.size] }.map { (k, es) ->
                val b = box(head + k, es.filter { it.path.last() != "top" })
                val top = es.firstOrNull { it.path.last() == "top" }?.let { config.quantity(it, Dimension.LENGTH, Site(obj = o)) } ?: b[5]
                try { plymeld.core.decide.Insert(k, b[0], b[1], b[2], b[3], b[4], b[5], top, ConfigFiles.pathText(head + k) + " (${es.first().source})") }
                catch (e: IllegalArgumentException) { throw UsageError(e.message ?: "bad insert") }
            }
        }.distinctBy { it.key }
    }

    /** An insert as a plan file writes it and the slice compares it: its corners and top in the model's own coordinates. */
    private fun insertText(i: plymeld.core.decide.Insert): String =
        "${lengthText(i.minX)} ${lengthText(i.minY)} ${lengthText(i.minZ)} .. ${lengthText(i.maxX)} ${lengthText(i.maxY)} ${lengthText(i.maxZ)} mm, top ${lengthText(i.topMm)} mm"

    /**
     * The inserts given for [o] that its plan file was not made with, said with the reason; null when none (or no plan file
     * that records the object's inserts is given). A plan file written by `plymeld plan -o` holds every insert the plan was
     * made with ([planText]); each insert set elsewhere (the user's own config, a value on the command line) must be one of
     * them, the same: one the plan did not have would pause the print and cover a socket the plan's bands and support were
     * not decided with. A plan file records the object's inserts where it records its position (a file from before holds
     * neither, and is not checked).
     */
    private fun insertsNotPlanned(o: plymeld.config.PlateObject): String? {
        val planFiles = planFilesOf(stack)
        if (planFiles.isEmpty()) return null
        fun inPlan(e: ConfigFiles.Entry) = fileOf(e.source) in planFiles
        if (stack.all.none { inPlan(it) && it.path == listOf("plan", "object", o.key, "position") }) return null
        val planned = insertsIn(o, stack.all.filter(::inPlan).associateBy { it.key }.values).associateBy { it.key }
        val given = insertsIn(o, stack.all.filterNot(::inPlan).associateBy { it.key }.values)
        val off = given.mapNotNull { i ->
            val p = planned[i.key]
            when {
                p == null -> "'${i.key}' (${i.source}) is not one the plan was made with"
                insertText(p) != insertText(i) -> "'${i.key}' (${i.source}) is ${insertText(i)}, the plan's ${insertText(p)} (${p.source})"
                else -> null
            }
        }
        if (off.isEmpty()) return null
        return "'${o.key}': an insert differs from the plan's: ${off.joinToString("; ")}. The plan file holds " +
            (if (planned.isEmpty()) "none" else planned.keys.joinToString { "'$it'" }) + " for it; an insert sets a pause and covers its socket, and the plan's " +
            "bands and support were decided with the plan's inserts. Re-run `plymeld plan -o` with the insert, or remove it to print as planned"
    }

    /** The support spots a plan locks for [o] (`plan.object.<key>.support.spot.<key>`, what `plan -o` wrote), or null when none. */
    private fun lockedSupportSpots(o: plymeld.config.PlateObject): List<plymeld.core.decide.SupportPlan.Spot>? {
        val head = listOf(o.key, o.base).distinct().map { listOf("plan", "object", it, "support", "spot") }
            .firstOrNull { h -> config.values.values.any { it.path.size == h.size + 2 && it.path.subList(0, h.size) == h } } ?: return null
        return config.values.values.filter { it.path.size == head.size + 2 && it.path.subList(0, head.size) == head }.groupBy { it.path[head.size] }.map { (k, es) ->
            val b = box(head + k, es.filter { it.path.last() != "order" })
            val order = when (val v = es.firstOrNull { it.path.last() == "order" }?.value) {
                null, "interleaved" -> plymeld.core.decide.Coordination.Order.INTERLEAVED
                "first" -> plymeld.core.decide.Coordination.Order.FIRST
                else -> throw UsageError("${ConfigFiles.pathText(head + k)}.order = \"$v\": interleaved or first")
            }
            // a flat underside is a region of no height (min's z = max's z): what the plan writes for it
            if (b[0] >= b[1] || b[2] >= b[3] || b[4] > b[5]) throw UsageError("${ConfigFiles.pathText(head + k)}: min must be below max on every axis (z may be equal: a flat underside)")
            plymeld.core.decide.SupportPlan.Spot(k, plymeld.core.decide.Coordination.Volume.Region(b[4], b[5], b[0], b[1], b[2], b[3]), false, order,
                "the bed or the model (as the plan found it)", b[4], why = "locked by the plan (${es.first().source})")
        }
    }

    private fun mmText(v: Double) = String.format(Locale.ROOT, "%.6f", v).trimEnd('0').trimEnd('.') + " mm"

    /**
     * The keys the plan writes object [k]'s support spots under: the locked ones' region keys ([locked]), then, for each of the
     * others ([regions]), where the object has several parts, the part most of the spot is the underside of (the largest area
     * facing down in the spot's box, seen from below, less what another part covers; the first of two alike); else the box's rounded
     * center, `at_x<x>_y<y>_z<z>` (whole mm, in the spot's own frame: x, y from the posed object's corner, z from its bottom).
     * Two spots alike get `_2`, `_3`. A name that is not a bare TOML key is quoted. The box stays the spot's identity
     * (a kept spot is found by its box, never by its name): the name is for reading.
     */
    private fun spotNames(p: Plan, k: Int, locked: List<String>, regions: List<plymeld.core.decide.Coordination.Volume.Region>): List<String> {
        val placed = p.layout.placed.getOrNull(p.layout.objectIndex.indexOf(k))
        val names = plate[k].second.partNames
        val bounds = placed?.parts?.map { it.bounds() }
        val ox = bounds?.minOf { it[0] } ?: 0.0; val oy = bounds?.minOf { it[1] } ?: 0.0; val oz = bounds?.minOf { it[2] } ?: 0.0
        fun key(name: String) = Config.safeKey(name).let { if (Regex("[A-Za-z0-9_-]+").matches(it)) it else "\"${it.replace("\"", "'")}\"" }
        val out = ArrayList<String>(locked.map(::key))
        // how much of each region is each part's underside (mm²)
        val undersides = if (regions.isEmpty() || placed == null || placed.parts.size < 2 || names.size != placed.parts.size) null else {
            val all = plymeld.core.decide.PoseDecision.merged(placed.parts)
            val covered = plymeld.core.decide.Cavities.manifoldShells(all).takeIf { it.toSet().size > 1 }?.let { plymeld.core.decide.Cavities.coveredShare(all, it) }
            val sums = Array(regions.size) { DoubleArray(placed.parts.size) }
            val near = 0.01    // mm: the part's coordinates are rounded where it was placed, and a level underside's box has no height
            val c = all.coords; var part = 0; var end = placed.parts[0].count
            for (i in 0 until all.count) {
                while (i >= end) end += placed.parts[++part].count
                val o = 9 * i
                val seen = -((c[o + 3] - c[o]).toDouble() * (c[o + 7] - c[o + 1]) - (c[o + 4] - c[o + 1]).toDouble() * (c[o + 6] - c[o])) / 2
                if (seen <= 0) continue
                val x = (c[o].toDouble() + c[o + 3] + c[o + 6]) / 3 - ox; val y = (c[o + 1].toDouble() + c[o + 4] + c[o + 7]) / 3 - oy; val z = (c[o + 2].toDouble() + c[o + 5] + c[o + 8]) / 3 - oz
                for ((q, r) in regions.withIndex()) if (x > r.x0 - near && x < r.x1 + near && y > r.y0 - near && y < r.y1 + near && z > r.fromMm - near && z < r.toMm + near)
                    sums[q][part] += seen * (1 - (covered?.get(i) ?: 0f))
            }
            sums
        }
        for ((q, r) in regions.withIndex()) {
            val cx = (r.x0 + r.x1) / 2; val cy = (r.y0 + r.y1) / 2; val cz = r.toMm
            var name = undersides?.get(q)?.let { s -> s.indices.maxBy { s[it] }.takeIf { s[it] > 0 } }?.let { key(names[it]) }
            if (name == null) name = "at_x%d_y%d_z%d".format(Locale.ROOT, Math.round(cx), Math.round(cy), Math.round(cz))
            var unique = name; var n = 2
            while (unique in out) { unique = if (name.endsWith("\"")) name.dropLast(1) + "_$n\"" else "${name}_$n"; n++ }
            out += unique
        }
        return out
    }

    /**
     * The flat layer height the user's config sets for [o] (the object's, else the general one), in
     * mm: a lock. plymeld's bundled value is only a stand-in, so it locks nothing: the search decides.
     */
    private fun lockedLayerHeight(o: plymeld.config.PlateObject): Double? {
        val e = config.scoped("plan", listOf("technique", "flat", "layer", "height"), Site(obj = o)) ?: return null
        if (e.source.startsWith(ConfigFiles.BUNDLED_SOURCE)) return null
        val tool = result.setup.spool(result.setup.objects[plate.indexOfFirst { it.first === o }].spool).tool
        val toolKey = plymeld.config.ConfigSetup.slots(config, config.machine ?: "", ArrayList())
            .firstOrNull { it.toolIndex - 1 == tool }?.tool
        return config.quantity(e, Dimension.LENGTH, Site(obj = o, tool = toolKey, machine = config.machine))
    }

    /**
     * The tool (0-based) the config's loadout assigns each placed part, in the order of [Plan.parts] (plymeld.config.LoadoutTools):
     * the pre-print check's reference for which tool prints which part.
     */
    fun partTools(p: Plan): List<Int> {
        val byObject = plymeld.config.LoadoutTools.byObject(config)
        return p.layout.placed.withIndex().flatMap { (j, placed) ->
            val o = plate[p.layout.objectIndex[j]].first
            byObject.getValue(o.key).also { check(it.size == placed.parts.size) { "'${o.key}' has ${it.size} parts in the config but ${placed.parts.size} placed" } }
        }
    }

    /** Whether the user's config (not plymeld's bundled stand-in) sets [o]'s infill direction: a lock. */
    private fun lockedInfillAngle(o: plymeld.config.PlateObject): Boolean =
        config.scoped("plan", listOf("layer", "infill", "angle"), Site(obj = o))?.let { !it.source.startsWith(ConfigFiles.BUNDLED_SOURCE) } ?: false

    /** Each placed object's decided infill direction (deg) and its long axis, by setup index; locked objects left out. */
    private fun infillAngles(p: Plan): Map<Int, Pair<Double, Double>> = p.layout.placed.withIndex().mapNotNull { (j, pl) ->
        val k = p.layout.objectIndex[j]
        if (lockedInfillAngle(plate[k].first)) null else k to (InfillAngle.degrees(pl.parts) to InfillAngle.longAxisDeg(pl.parts))
    }.toMap()

    /** Plan values the user's config gives (not plymeld's bundled ones, not fingerprints). */
    private val userPlan = config.values.values.filter { it.path[0] == "plan" && !it.source.startsWith(ConfigFiles.BUNDLED_SOURCE) && it.path.getOrNull(1) != "source_fingerprint" }

    /** Every decision locked: each object's pose and bands, and the object order. */
    val planComplete: Boolean get() = overrides().let { o -> o.order != null && o.objects.all { it.pose != null && it.techniques != null } }

    /**
     * Before slicing: no plan values at all, or a plan made from
     * another model or config, is said; a complete plan is used as it is.
     */
    fun checkPlan() {
        if (userPlan.isEmpty()) { say("no plan given: deciding now; run `plymeld plan -o FILE` to see and keep the decisions"); return }
        val fps = config.fingerprints()
        val made = config.values.values.filter { it.path.size == 4 && it.path.subList(0, 3) == listOf("plan", "source_fingerprint", "config") }
        val changed = made.filter { fps[it.path[3]] != it.value }.map { it.path[3] } + fps.keys.filter { s -> made.isNotEmpty() && made.none { it.path[3] == s } }
        if (changed.isNotEmpty()) say("warning: the config changed since this plan was made (${changed.distinct().joinToString()}); its values still apply as locks — re-run `plymeld plan -o` to re-decide")
        for ((o, input) in plate) {
            val e = config.entry(listOf("plan", "source_fingerprint", "model", o.key)) ?: continue
            if (e.value != geometry(input.parts)) say("warning: the model of '${o.key}' changed since this plan was made (${e.source}); its values still apply as locks — re-run `plymeld plan -o` to re-decide")
        }
        say(if (planComplete) "plan: complete in the config, used as it is (not decided again)" else "plan: partly given; deciding the rest around it")
    }

    /**
     * The decisions; a decided flat layer height, and the surface technique of the flat tops where the search weighed it, go into
     * each object's settings, so the slice prints what was decided (and the plan file, `plan -o`, locks them).
     */
    fun decide(locks: Plan.Companion.Overrides? = null): Plan {
        // the job's own plan, decided once: deciding writes the decided values into the setup (below), so a second deciding
        // would start from the first one's answers (a seam decision would find its own and keep it as a lock) and the window,
        // which decides as a job opens and slices later, would write another file than `slice`, which decides once
        if (locks == null) decidedPlan?.let { return it }
        return decideNow(locks ?: overrides()).also { if (locks == null) decidedPlan = it }
    }
    private var decidedPlan: Plan? = null

    private fun decideNow(locks: Plan.Companion.Overrides): Plan {
        refuseOtherPlate { filamentsOnBed(locks) }
        plate.mapNotNull { (o, _) -> insertsNotPlanned(o) }.takeIf { it.isNotEmpty() }?.let { throw UsageError(it.joinToString("\n")) }
        // what the planner reads to weigh its candidates is not what the print uses: the slice that writes the file counts
        result.setup.counting.set(false)
        val p = try { Plan.makeFor(plate.map { (o, i) -> o.key to i.parts }, result.setup, locks) } finally { result.setup.counting.set(true) }
        // support the search chose, standing on the bed: known only now, still before anything is sliced to a file
        refuseOtherPlate { p.layout.placed.indices.flatMap { j -> if (p.layout.techniques[j].support?.laid.orEmpty().any { it.standsOnMm == null }) supportFilaments(p.layout.objectIndex[j]) else emptyList() } }
        layoutMoved(p)?.let { throw UsageError(it) }
        val techniques = p.decisions.filter { it.value is TechniquePlan }
        for ((k, ob) in plate.withIndex()) {
            val h = (techniques.getOrNull(k)?.value as TechniquePlan?)?.layerHeightMm ?: continue
            result.setup.intents.getValue(ob.first.key)["plan.technique.flat.layer.height"] = plymeld.model.Sourced(h, "decided: the plan's flat layer height")
        }
        for ((k, ob) in plate.withIndex()) {
            if (SurfaceTechnique.IRONING !in (p.weighed.getOrNull(k) ?: emptySet())) continue
            val on = SurfaceTechnique.IRONING in p.surfaceTechniques[k]
            result.setup.intents.getValue(ob.first.key)["plan.technique.ironing.type"] = plymeld.model.Sourced(if (on) "top" else "none",
                "decided: the flat tops' surface technique, weighed against as laid (no plan.faces.flat_top.technique lock): " + (if (on) "ironing" else "as laid"))
        }
        // the infill direction: 45 deg to each object's long axis as posed (InfillAngle), unless the user's config sets it
        for ((k, a) in infillAngles(p)) result.setup.intents.getValue(plate[k].first.key)["plan.layer.infill.angle"] =
            plymeld.model.Sourced(a.first, "decided: 45 deg to the object's long axis as posed (${a.second} deg)")
        // the view on the model's own side, turned with each object's pose: the slice's seams read it
        val poses = p.decisions.filter { it.value is Pose }.map { it.value as Pose }
        if (poses.size == plate.size) for ((k, v) in Plan.posedViews(result.setup, poses).withIndex())
            if (v != null) result.setup.intents.getValue(plate[k].first.key)["plan.view_from"] = plymeld.model.Sourced(v, Plan.POSED_VIEW_WHY)
        // bond-first cooling, the seams, and the in-island retraction, decided per object in the plan
        // (ObjectDecisions): the decided values go into the object's settings, so the slice prints what was decided and
        // `plan -o` writes them as locks; a locked one is in the config already
        for ((k, d) in p.bonds.withIndex()) if (d != null && d.value.on) {
            val v = result.setup.intents.getValue(plate[k].first.key)
            val c = d.value.conditions
            val why = "decided: bond-first cooling (" + (if (d.overridden) "plan.bond_cooling = on" else "weighed by the job's weights") + ")"
            v["hardware.filament.cooling.fan"] = plymeld.model.Sourced(c.fanPct / 100, why)   // the setting is a share
            v["hardware.filament.cooling.layer.time.min"] = plymeld.model.Sourced(c.minLayerTimeS, why)
            v["hardware.filament.temperature.print"] = plymeld.model.Sourced(c.nozzleC, why)
        }
        for ((k, d) in p.seams.withIndex()) if (d != null && !d.overridden) {
            val v = result.setup.intents.getValue(plate[k].first.key)
            val why = "decided: the seams, weighed by the job's weights (seam_scar against the scarf's extra pass): ${d.value.words()}"
            // the pipeline's two seam settings, the halves the weights decided (a locked half is the config's already)
            if (!d.value.placementLocked) v["plan.seam"] = plymeld.model.Sourced(d.value.placement.start, why)
            if (!d.value.scarfLocked) v["plan.technique.scarf_seam.where"] = plymeld.model.Sourced(d.value.scarf, why)
        }
        for ((k, d) in p.retractions.withIndex()) if (d != null && !d.overridden)
            result.setup.intents.getValue(plate[k].first.key)["plan.mechanism.motion.no_retract_in_island"] = plymeld.model.Sourced(d.value,
                "decided: the in-island retraction, weighed by the job's weights on the object's own program (string_risk, restart_starved; plan.mechanism.motion.no_retract_in_island unset)")
        return p
    }

    /**
     * Refuses the print where a filament on the bed's first layer ([filaments]: its key and the index of its tool) has
     * first-layer settings for other build plates and none for the one the loadout names, unless the plate is stated for
     * this run (FirstLayerPlates): then the setup's warning stands alone.
     */
    private fun refuseOtherPlate(filaments: () -> List<Pair<String, Int>>) {
        if (!toPrint || plymeld.config.FirstLayerPlates.stated(config)) return
        // what tells the plates apart is not what the print uses
        result.setup.counting.set(false)
        val off = try { config.reading { filaments().distinctBy { it.first }.mapNotNull { (f, tool) -> plymeld.config.FirstLayerPlates.mismatch(config, f, tool) } }.first }
            finally { result.setup.counting.set(true) }
        if (off.isNotEmpty()) throw UsageError(plymeld.config.FirstLayerPlates.refusal(off, " (in the window, Try on that setting does the same)", plymeld.config.FirstLayerPlates::asValue))
    }

    /**
     * The filaments that may print on the bed: every part's, but a part known to start above its object's first layer, and
     * the support's of an object whose support is locked on. Where a part starts is known only with its object's pose
     * locked ([locks]); with the pose still to decide, any part may come to stand on the bed, and its filament counts.
     */
    private fun filamentsOnBed(locks: Plan.Companion.Overrides): List<Pair<String, Int>> = plate.withIndex().flatMap { (k, ob) ->
        val (_, input) = ob
        fun value(id: String) = plymeld.model.Resolver.resolveOrNull(result.setup, id, plymeld.model.Context(k))?.value
        val bottoms = (locks.pose ?: locks.objects.getOrNull(k)?.pose)?.let { pose -> input.parts.map { pose.apply(it).bounds()[2] } }
        val first = value("plan.mechanism.adhesion.first_layer.height") as Double?
        val parts = result.setup.objects[k].parts.filterIndexed { i, _ -> bottoms == null || first == null || bottoms[i] < bottoms.min() + first - 1e-6 }
        parts.map { filamentOf(it.spool) } + (if (value("plan.support.enabled") == true) supportFilaments(k) else emptyList())
    }

    /** The filaments the config names for object [k]'s support body, which stands on the bed (its interface lies above it): per filament held up (plan.support.filament), or by slot (plan.support.slot); none named: the object's own. */
    private fun supportFilaments(k: Int): List<Pair<String, Int>> {
        val slots = plymeld.config.ConfigSetup.slots(config, config.machine!!, ArrayList())
        val named = result.supportFilament.filter { it.obj == plate[k].first.key }.mapNotNull { it.support }
        val slot = (plymeld.model.Resolver.resolveOrNull(result.setup, "plan.support.slot", plymeld.model.Context(k))?.value as Number?)?.toInt() ?: 0
        return slots.filter { it.filament in named || (slot > 0 && it.number == slot) }.map { it.filament to it.toolIndex }
    }

    /** The filament (its key) of the setup's spool [id], and the index of its tool, from 1. */
    private fun filamentOf(id: String): Pair<String, Int> = result.setup.spool(id).let { it.material to it.tool + 1 }

    /**
     * Where the layout of [p] puts an object other than where a plan file laid it out (`plan.object.<key>.position`), said
     * with the reason; null when every recorded position holds (or none is recorded). The layout is worked out again from
     * the plan's values and the config, so an object that lands elsewhere was laid out from other values than the plan's
     * (a gap or an order the plan was given and this run is not, another model or machine): it is refused, not printed
     * where the plan did not say. Positions are compared as the plan file writes them.
     */
    private fun layoutMoved(p: Plan): String? {
        val moved = p.layout.placed.withIndex().mapNotNull { (j, pl) ->
            val o = plate[p.layout.objectIndex[j]].first
            val e = config.entry(listOf("plan", "object", o.key, "position")) ?: return@mapNotNull null
            val at = plymeld.config.Units.point(e.value, Dimension.LENGTH, e.key).first
            val was = positionText(at[0], at[1]); val now = positionText(pl.cx, pl.cy)
            if (was == now) null else "'${o.key}' at x y $now mm, not $was mm (${e.key}, ${e.source})"
        }
        if (moved.isEmpty()) return null
        val gap = config.entry(listOf("plan", "objects", "gap"))?.let { "${it.value} (${it.source})" } ?: "not set"
        return "the layout differs from the plan's: ${moved.joinToString("; ")}. The objects are laid out again from the plan's values and the config " +
            "(plan.objects.gap: $gap; plan.objects.order, plan.placement, each object's pose and size, the bed), and one of them is not what the plan was made with. " +
            "Give the values the plan was made with, re-run `plymeld plan -o` to lay the plate out again, or remove the position lines to accept this layout"
    }

    /**
     * The first layers a first-layer window decided (ConfigSetup.FirstLayerNote), as (step, why) for `plan` and `slice`:
     * the step names the object (and the part, where its filament makes it differ).
     */
    fun firstLayerLines(): List<Pair<String, String>> = result.firstLayer.map { n ->
        val what = listOfNotNull(n.heightMm?.let { plymeld.config.FirstLayerWindow.mm(it) }, n.speedMmS?.let { "at " + plymeld.config.FirstLayerWindow.mms(it) }).joinToString(" ")
        "first layer ('${n.obj}'${n.part?.let { ", part '$it'" } ?: ""})" to (if (what.isEmpty()) "" else "$what, ") + n.why
    }

    /**
     * Which filament lays each object's support where plan.support.filament / interface.filament name one for a filament it
     * prints, as `slice` and `plan` say it: the step and why.
     */
    fun supportFilamentLines(): List<Pair<String, String>> = result.supportFilament.map { n ->
        "support filament ('${n.obj}')" to "the support holding up filament '${n.held}' laid ${n.support?.let { "in '$it'" } ?: "as without the setting"}, " +
            "its interface ${n.iface?.let { "in '$it'" } ?: "as without the setting"} (${n.why})"
    }

    /** The pauses asked for, as the slicer takes them: an object by its key, a part by its name. */
    fun pauses(): List<plymeld.core.PauseLock> = result.pauses.map { p ->
        when (p.kind) {
            "at" -> plymeld.core.PauseLock.AtZ(p.value as Double)
            else -> {
                val key = p.value as String
                val name = plate.firstNotNullOfOrNull { (o, i) -> o.partKeys.indexOf(key).takeIf { it >= 0 }?.let { i.partNames[it] } } ?: key
                if (p.kind == "before") plymeld.core.PauseLock.Before(name) else plymeld.core.PauseLock.After(name)
            }
        }
    }

    /**
     * The decisions as a config file: every decision a value under
     * `plan`, with the reason as a comment, plus what it was made from.
     */
    /** The plan as a config file, the kept values marked `!`. */
    fun planFile(p: Plan): String = withKeepMarks(planText(p), keptKeys.filter { ".support.spot." !in it }.toSet())

    private fun planText(p: Plan): String = buildString {
        fun num(v: Double) = if (v == Math.floor(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        fun mm(v: Double) = "\"%s mm\"".format(Locale.ROOT, String.format(Locale.ROOT, "%.6f", v).trimEnd('0').trimEnd('.'))
        fun comment(text: String) = text.lines().joinToString("\n") { "# $it" }
        append("# Written by `plymeld plan`: the decisions it made. For `plymeld slice` every value here is a LOCK: it prints\n")
        append("# as planned and decides nothing again. For `plymeld plan` every value here is decided AGAIN, except one you\n")
        append("# write as \"!value\": that one is kept (a kept band, island, support spot, or infill angle keeps the pose too).\n")
        // a search the time limit cut short: this plan may not repeat, so the file says so at its top
        for (c in p.cutShort) append("#\n" + comment("CUT SHORT: $c") + "\n")
        append("\n")
        val order = p.order
        append("[plan]\n")
        append(comment(order.why) + "\n")
        append("objects.printing = \"${if (p.layout.order == ObjectOrder.TOGETHER) "together" else "one_at_a_time"}\"\n")
        config.entry("plan.pose".split('.'))?.takeIf { it.value == "as-given" }?.let { append("pose = \"as-given\"\n") }
        config.entry("plan.placement".split('.'))?.let { append("placement = \"${it.value}\"\n") }
        // what the layout was worked out from besides the poses: the least gap between objects (plymeld's own where the config
        // sets none), and the order one at a time where the config sets it. A slice lays the plate out again from the plan's
        // values, so a value given to `plan` alone (on its command line), or a bundled one changed since, would otherwise be
        // missing there, and the slice would lay the objects out without it
        config.entry("plan.objects.gap".split('.'))?.let { append("objects.gap = ${mm(config.quantity(it, Dimension.LENGTH, Site()))}\n") }
        config.entry("plan.objects.order".split('.'))?.let { append("objects.order = \"${it.value}\"\n") }
        val placedAt = p.layout.placed.withIndex().associate { (j, pl) -> p.layout.objectIndex[j] to pl }
        val poses = p.decisions.filter { it.value is Pose }
        val techniques = p.decisions.filter { it.value is TechniquePlan }
        val angles = infillAngles(p)
        for ((k, ob) in plate.withIndex()) {
            val o = ob.first
            @Suppress("UNCHECKED_CAST") val pose = poses[k] as Decision<Pose>
            @Suppress("UNCHECKED_CAST") val st = techniques[k] as Decision<TechniquePlan>
            append("\n[${ConfigFiles.pathText(listOf("plan", "object", o.key))}]\n")
            append(comment(pose.why) + "\n")
            append("pose.label = \"${pose.value.label.replace("\"", "'")}\"\n")
            append("pose.turn = \"${pose.value.r.joinToString(" ") { num(it) }}\"\n")
            placedAt[k]?.let { pl ->
                append(comment("where the layout put it (the center of its box): `slice` lays the plate out again from this plan and refuses a layout that puts it elsewhere") + "\n")
                append("position = \"${positionText(pl.cx, pl.cy)} 0 mm\"\n")
            }
            // the inserts the plan was made with, as the object's own: a slice from this file pauses and covers each socket as
            // planned, and refuses an insert set elsewhere that is not one of them (insertsNotPlanned)
            val ins = inserts(o)
            if (ins.isNotEmpty()) append(comment("the inserts the plan was made with (in the model's own coordinates): `slice` refuses an insert that is not one of them") + "\n")
            for (i in ins) {
                fun at(field: String) = ConfigFiles.pathText(listOf("insert", i.key, field))
                append("${at("min")} = \"${lengthText(i.minX)} ${lengthText(i.minY)} ${lengthText(i.minZ)} mm\"\n")
                append("${at("max")} = \"${lengthText(i.maxX)} ${lengthText(i.maxY)} ${lengthText(i.maxZ)} mm\"\n")
                append("${at("top")} = \"${lengthText(i.topMm)} mm\"\n")
            }
            append(comment(st.why) + "\n")
            st.value.layerHeightMm?.let { append("technique.flat.layer.height = ${mm(it)}\n") }
            // the first layer as this slice lays it: its height was worked out before the layer height was decided, and slicing
            // with this plan (the decided height set) would work it out again from that; where a first-layer window decided the
            // object's height, its own line below writes it, with its reason (a key twice in one table is a TOML error)
            if (result.firstLayer.none { it.obj == o.key && it.part == null && it.heightMm != null }) (plymeld.model.Resolver.resolveOrNull(result.setup, "plan.mechanism.adhesion.first_layer.height", plymeld.model.Context(k))?.value as Number?)
                ?.toDouble()?.let { append("mechanism.adhesion.first_layer.height = ${mm(it)}\n") }
            for ((i, b) in st.value.bands.withIndex()) {
                val n = i + 1
                append("band.$n.technique = \"${b.technique.short}\"\n")
                // a flat band says its heights: one height with its layer height, or following the surfaces with none
                // (the settings' layer height where none was decided, so reading the plan back keeps the band at one height)
                if (b.follow) append("band.$n.heights = \"follow\"\n")
                if (b.oneHeight) {
                    append("band.$n.heights = \"one\"\n")
                    (st.value.layerHeightMm ?: (plymeld.model.Resolver.resolveOrNull(result.setup, "plan.technique.flat.layer.height", plymeld.model.Context(k))?.value as Number?)?.toDouble())
                        ?.let { append("band.$n.layer.height = ${mm(it)}\n") }
                }
                append("band.$n.from = ${mm(b.lo)}\n")
                if (!b.hi.isInfinite()) append("band.$n.to = ${mm(b.hi)}\n")
            }
            // curved islands (locked only, for now): each by the point on its cap, its start, and its own layer height as resolved
            for (isl in st.value.islands) {
                fun line(field: String, v: Double) = append("${ConfigFiles.pathText(listOf("island", isl.key) + field.split('.'))} = ${mm(v)}\n")
                line("x", isl.seedXMm); line("y", isl.seedYMm); line("start", isl.startMm); line("layer.height", isl.layerMm)
            }
            // support decided per overhang: the spots chosen, as locks (the faces needing support within
            // each get it), or the switch locked off when none was; the locked spots stay the job's own requirement
            // written whenever support was decided here, or the plan holds spots (a plan file's own, kept or given: locked by it,
            // not decided again; without this a kept spot vanished from the written plan)
            val decidedHere = p.supportDecided.getOrNull(k) == true
            val locked = st.value.support?.locked.orEmpty(); val chosen = st.value.support?.chosen.orEmpty()
            if (decidedHere || locked.isNotEmpty() || chosen.isNotEmpty()) {
                if (locked.isEmpty() && chosen.isEmpty()) {
                    append(comment("support decided per overhang (plan.support.enabled unset): none chosen") + "\n")
                    append("support.enabled = \"false\"\n")
                } else {
                    // the locked spots are written as the plan's own spots too (first), so `slice` decides nothing again and never meets
                    // the switch locked off beside a locked spot (that plan file was refused by plymeld's own rule)
                    append(comment((if (decidedHere) "support decided per overhang (plan.support.enabled unset): " else "support locked by the plan given (its spots, kept or as given): ") +
                        (if (locked.isEmpty()) "" else "${locked.size} locked spot(s) (a region's support = \"always\" or \"where_needed\", under the region's name: every downward face in its box, or the faces needing support there, as long as the job has the region) and ") +
                        "${chosen.size} spot(s) ${if (decidedHere) "chosen" else "locked"} (the faces needing support within its box), each with its box " +
                        "(x, y from the posed object's corner, z from its bottom) and its column's print order beside the model's layers") + "\n")
                    // a locked spot under its region's name; the others named by what they hold up: the part most of the spot is
                    // the underside of, when the object has several parts; else the box's rounded center. The box stays the
                    // spot's identity (keeps, re-plans)
                    val names = spotNames(p, k, locked.map { it.id }, chosen.map { it.region })
                    for ((i, sp) in (locked + chosen).withIndex()) {
                        val n = names[i]; val r = sp.region
                        val mark = if (keptSpot(r)) "!" else ""
                        fun q(x: Double, y: Double, z: Double) = "\"$mark" + listOf(x, y, z).joinToString(" ") { mm(it).removeSurrounding("\"").removeSuffix(" mm") } + " mm\""
                        append("support.spot.$n.min = ${q(r.x0, r.y0, r.fromMm)}\nsupport.spot.$n.max = ${q(r.x1, r.y1, r.toMm)}\n")
                        append("support.spot.$n.order = \"$mark${sp.order.id}\"\n")
                    }
                }
            }
            angles[k]?.let { (deg, axis) ->
                append(comment("infill direction: 45 deg to the object's long axis as posed (${num(axis)} deg from +X), so a grid's two line\nfamilies cross it at the same angle and neither runs along it") + "\n")
                append("layer.infill.angle = \"${num(deg)} deg\"\n")
            }
            // the first layer a first-layer window decided (the object's height and speed; a part's own speed where it differs)
            for (n in result.firstLayer.filter { it.obj == o.key }) {
                val at = n.part?.let { "part.${ConfigFiles.pathText(listOf(it))}." } ?: ""
                if (n.heightMm == null && n.speedMmS == null) continue
                append(comment("first layer${n.part?.let { " of part '$it'" } ?: ""}: ${n.why}") + "\n")
                n.heightMm?.let { append("${at}mechanism.adhesion.first_layer.height = ${mm(it)}\n") }
                n.speedMmS?.let { append("${at}mechanism.motion.first_layer.speed = \"${num(it)} mm/s\"\n") }
            }
            // the surface technique of the flat tops the search weighed: the lock that locks what it chose
            if (SurfaceTechnique.IRONING in (p.weighed.getOrNull(k) ?: emptySet())) {
                append(comment("the flat tops' surface technique, weighed against as laid (no plan.faces.flat_top.technique lock): " + (if (SurfaceTechnique.IRONING in p.surfaceTechniques[k]) "ironing won" else "as laid won")) + "\n")
                append("faces.flat_top.technique = \"${if (SurfaceTechnique.IRONING in p.surfaceTechniques[k]) "ironing" else "as_laid"}\"\n")
            }
            // bond-first cooling, weighed: the lock that locks what was chosen (a lock already in force stays as it is)
            p.bonds.getOrNull(k)?.takeIf { !it.overridden }?.let { d ->
                append(comment("bond-first cooling, weighed (no plan.bond_cooling lock): " + (if (d.value.on) "bond-first won" else "the filament's cooling won") + "; ${d.value}") + "\n")
                append("bond_cooling = \"${if (d.value.on) "on" else "off"}\"\n")
            }
            // the seams, weighed: the locks that lock what was chosen (where the loops start; scarf seams on, with their
            // loops, or off), the halves the weights decided, so `slice` places them so and decides nothing again (a plan
            // file carried none and the slice decided the seams a second time)
            p.seams.getOrNull(k)?.takeIf { !it.overridden }?.let { d ->
                append(comment("the seams, weighed: ${d.value.words()}") + "\n")
                if (!d.value.placementLocked) append("seam = \"${d.value.placement.start}\"\n")
                if (!d.value.scarfLocked) {
                    if (d.value.scarf == "none") append("technique.scarf_seam.enabled = \"false\"\n")
                    else append("technique.scarf_seam.enabled = \"true\"\ntechnique.scarf_seam.where = \"${d.value.scarf}\"\n")
                }
            }
            // the in-island retraction, weighed on the object's own program: the lock that locks what was chosen, so a
            // slice with this plan does not decide it again
            p.retractions.getOrNull(k)?.takeIf { !it.overridden }?.let { d ->
                append(comment("the in-island retraction, weighed (plan.mechanism.motion.no_retract_in_island unset): " + (if (d.value) "hidden travels kept unretracted" else "every travel retracts")) + "\n")
                append("mechanism.motion.no_retract_in_island = \"${d.value}\"\n")
            }
        }
        append("\n# What the decisions were made from: `plymeld slice` warns when either has changed.\n")
        append("[plan.source_fingerprint.model]\n")
        for ((o, i) in plate) append("${ConfigFiles.pathText(listOf(o.key))} = \"${geometry(i.parts)}\"\n")
        append("\n[plan.source_fingerprint.config]\n")
        for ((s, h) in config.fingerprints().toSortedMap()) append("$s = \"$h\"\n")
    }

    companion object {
        /** An object's position on the bed (mm) as a plan file writes it and the slice compares it: x and y, up to six decimals. */
        fun positionText(x: Double, y: Double): String = "${lengthText(x)} ${lengthText(y)}"

        /** A length (mm) as a plan file writes it: up to six decimals, no trailing zeros. */
        fun lengthText(v: Double): String = String.format(Locale.ROOT, "%.6f", v).trimEnd('0').trimEnd('.').let { if (it == "-0") "0" else it }

        /**
         * The stack for a re-plan, and the keys kept: a plan file's lines (every file carrying `plan.source_fingerprint`) left out unless
         * kept with `!`; a band (`band.<n>.*`), an island (`island.<n>.*`), and a support spot (`support.spot.<n>.*`) are one unit each, kept whole when any
         * of their lines is (a band without its technique is no band).
         */
        /** The file part of an entry's source ("file:line", or the file itself). */
        fun fileOf(source: String) = Regex("^(.*):\\d+$").find(source)?.groupValues?.get(1) ?: source
        /** The plan files among the stack's sources: every file carrying `plan.source_fingerprint` (what `plymeld plan -o` writes). */
        fun planFilesOf(given: ConfigStack): Set<String> = given.all.filter { it.path.size >= 2 && it.path[0] == "plan" && it.path[1] == "source_fingerprint" }.map { fileOf(it.source) }.toSet()

        private fun rePlanStack(given: ConfigStack, say: (String) -> Unit): Pair<ConfigStack, Set<String>> {
            val planFiles = planFilesOf(given)
            if (planFiles.isEmpty()) {
                if (given.all.any { it.path.size > 2 && it.path[0] == "plan" && it.path[1] == "object" && !it.source.startsWith(ConfigFiles.BUNDLED_SOURCE) })
                    say("plan values given with no plan.source_fingerprint (not a file `plymeld plan -o` wrote, or its source_fingerprint tables removed): read as locks, not decided again")
                return given to given.all.filter { it.keep }.map { it.key }.toSet()
            }
            val fromPlan = given.all.filter { it.path.isNotEmpty() && it.path[0] == "plan" && fileOf(it.source) in planFiles }
            fun unit(e: ConfigFiles.Entry): List<String>? = when {
                e.path.size > 5 && e.path[1] == "object" && (e.path[3] == "band" || e.path[3] == "island") -> e.path.take(5)
                e.path.size > 4 && e.path[1] == "object" && e.path[3] == "pose" -> e.path.take(4)
                e.path.size > 6 && e.path[1] == "object" && e.path[3] == "support" && e.path[4] == "spot" -> e.path.take(6)
                else -> null
            }
            val keptUnits = fromPlan.filter { it.keep }.mapNotNull(::unit).toSet()
            val kept = fromPlan.filter { it.keep || unit(it) in keptUnits }
            val dropped = fromPlan.filter { it !in kept }
            say("plan file${if (planFiles.size > 1) "s" else ""} ${planFiles.joinToString()}: ${kept.size} value(s) kept (!)" +
                (if (kept.isEmpty()) "" else ": " + kept.joinToString { it.key }) + "; ${dropped.count { it.path.getOrNull(1) != "source_fingerprint" }} decided again")
            return ConfigStack(given.all.filter { it !in dropped && !plymeld.config.Migrations.isUnrecordedGap(it) }, given.migrated) to (kept.map { it.key }.toSet() + given.all.filter { it.keep && it !in fromPlan }.map { it.key })
        }

        /** [text] (a plan file) with `!` on every value whose key is in [kept]: `key = "!value"`. */
        fun withKeepMarks(text: String, kept: Set<String>): String {
            if (kept.isEmpty()) return text
            var table = ""
            val header = Regex("""^\[(.+)]$""")
            val line = Regex("""^((?:"[^"]*"|[A-Za-z0-9_#-]+)(?:\.(?:"[^"]*"|[A-Za-z0-9_#-]+))*)\s*=\s*"(.*)"$""")
            return text.lines().joinToString("\n") { l ->
                header.find(l.trim())?.let { table = it.groupValues[1]; return@joinToString l }
                val m = line.find(l) ?: return@joinToString l
                val key = (if (table.isEmpty()) "" else "$table.") + m.groupValues[1]
                if (key in kept && !m.groupValues[2].startsWith("!")) l.replaceFirst("= \"", "= \"!") else l
            }
        }
        /** A fingerprint of an object's geometry: its triangles as read, not the file's bytes. */
        fun geometry(parts: List<TriangleSoup>): String {
            val buf = java.nio.ByteBuffer.allocate(parts.sumOf { it.count * 9 * 4 + 4 })
            for (p in parts) { buf.putInt(p.count); for (i in 0 until p.count * 9) buf.putFloat(p.coords[i]) }
            return Fingerprint.of(buf.array())
        }
    }
}

/** The last few models cut to a section ([Product]'s sectioned): the model as read, the box, the cut model; a job opened again (the window) cuts it once. */
private val sectionCache = ArrayList<Triple<ModelInput, DoubleArray, ModelInput>>()
