package plymeld.core.decide

import plymeld.core.Supports
import plymeld.mesh.TriangleSoup
import java.util.Locale

/**
 * Support as a volume technique: a sparse body under an overhang region too steep to hold itself up, over a volume
 * OUTSIDE the model (the air between the overhang and what is below it). It never competes for the model's plastic: the
 * overhang's entry need ("something under me") is met by support or by whatever lays the overhang over air (today flat
 * layers' bridging, or a locked lifted bridge / layers following the underside), and the weights choose. Its outcomes
 * are its costs only (its plastic, its time); the benefit shows once, in the supported region's outcome (scars as
 * support.interface instead of droop as unsupported_area).
 *
 * - [Overhangs.survey] finds the overhang regions of a posed model under one plan's layers: the faces needing support,
 *   clustered by shared vertices, each cluster an XY box within a height range ([Coordination.Volume.Region]).
 * - [LockedSpot] is a region the user locks support on (`plan.object.<key>.region.<key>.support = "always"`): a requirement,
 *   never weighed away; every downward face inside it is supported, whether or not it needs support, and a plan under
 *   which no line of support can be laid in it is refused (plymeld.core.IncrementalSlicer.supportReading).
 *   With support = "where_needed" ([LockedSpot.needed]) it is a requirement alike, for the faces in it too steep to hold
 *   themselves up alone, by the limit the survey and the generator read (plymeld.model.Overhang, the narrowest column); where
 *   it holds none, nothing is laid in it and the plan says so ([SupportPlan.Spot.notNeeded]).
 * - [order] is the print order of a support column beside the model's layers (searched, not assumed): finished first
 *   where the head clears it, or interleaved layer by layer.
 */
object Support {
    /**
     * Support's controls, each the setting it is locked at (its id, named as the config key) with its unit; the
     * values are read from the settings, never from here. Support's "density, gap, interface, width" are these: the
     * body's line spacing (how dense the body is), the line width, the interface layers, the gap to the model's side,
     * and the narrowest column laid.
     */
    val CONTROL_KEYS = listOf("plan.support.spacing" to "mm", "plan.support.line.width" to "mm",
        "plan.support.interface.top_layers" to "layers", "plan.support.gap.side" to "mm", "plan.support.column.width" to "mm")

    /** A control's single value from [controls], or null when it is not among them (unset). */
    private fun value(controls: List<Control>, id: String) = controls.firstOrNull { it.id == id }?.let { (it.range as? Control.Range.Steps)?.values?.singleOrNull() }

    /**
     * The narrowest overhang region support can hold up (mm): the narrowest column ([columnWidthMm]) with the side gap on
     * both sides, from [controls] (the settings' values); 0 when the line width is not known. A region narrower than this
     * is left out of the survey (Supports.generate removes the gap around the object from the body, so nothing of a column
     * survives in a sliver), and its faces droop: a plan promising support under a sliver narrower than that (on the
     * two-color Benchy, two under a millimeter wide) promises what the slice cannot build, which SupportCheck refuses.
     * Measured on the region's box; the faces' own footprint is held to [columnWidthMm].
     */
    fun minRegionWidthMm(controls: List<Control>): Double {
        // the generator's own fallbacks (Planner): a column two support lines wide, the gap one line (bundled: 0.8 + 2 x 0.4)
        val line = value(controls, "plan.support.line.width") ?: return 0.0
        val column = value(controls, "plan.support.column.width") ?: 2 * line
        val gap = value(controls, "plan.support.gap.side") ?: line
        return column + 2 * gap
    }

    /**
     * The narrowest column of support the generator lays (mm): [columnWidthSetting] (plan.support.column.width)
     * when set, else its rule, two support lines ([controls]: the line width, as Planner falls back); 0 when neither is
     * known. The generator drops every overhang whose downward faces are not this
     * wide anywhere (Supports.dropSpecks), so the survey leaves out a region whose faces, seen from below, are not either
     * ([Overhangs.holdsWidth]): a cluster of faces of almost no area lying diagonally across a box wide enough passes the
     * box's test (on the two-color Benchy, one filament on both parts, a 1.67 x 1.62 mm box), yet the slice prints no
     * support in it, which SupportCheck refuses.
     */
    fun columnWidthMm(controls: List<Control>, columnWidthSetting: Double?): Double =
        columnWidthSetting ?: value(controls, "plan.support.line.width")?.let { 2 * it } ?: 0.0

    /**
     * Whether a support column may be finished before the model's layers beside it ([Coordination.Order.FIRST]): the head
     * prints the model's lower layers beside the finished column, so the column must not rise above the nozzle tip's
     * protrusion ([nozzleHeightMm], hardware.tool.<key>.head.nozzle.height: how far the tip sits below the rest of the head).
     * Null = allowed; else why not. Unknown nozzle height: not allowed (the safe order), said.
     */
    fun firstBlocked(columnMm: Double, nozzleHeightMm: Double?, nozzleHeightSource: String): String? = when {
        nozzleHeightMm == null -> "the head's clearance is not known ($nozzleHeightSource): interleaved, the safe order"
        columnMm > nozzleHeightMm + 1e-9 -> "the column (%.2f mm) rises above the nozzle tip's %.2f mm protrusion (%s): the head would meet it".format(Locale.ROOT, columnMm, nozzleHeightMm, nozzleHeightSource)
        else -> null
    }

    /**
     * What finishing a column first saves (s): the travel between the model and the column every layer of the column's
     * height, there and back ([layers] layers, [distanceMm] apart, at [travelSpeedMmS]). Null = not known (no travel speed:
     * the order is then not weighed, and said). The quick time estimate leaves travel out, so this is the only place the
     * order's time shows; the finalists' full prediction measures the real g-code.
     */
    fun firstSavingS(layers: Int, distanceMm: Double, travelSpeedMmS: Double?): Double? =
        travelSpeedMmS?.takeIf { it > 0 }?.let { layers * 2 * distanceMm / it }

    /** The faces a locked spot supports, in words: every downward one, or ([needed]) the ones too steep to hold themselves up. */
    fun facesOf(needed: Boolean): String = if (needed) "the faces in it too steep to hold themselves up" else "every downward face in it"

    /** One support spot's words for the decision's log and the explain. */
    fun words(s: SupportPlan.Spot): String = (if (s.locked) "locked spot '${s.id}'" else s.id) + " " + s.region.words +
        ", standing on ${s.standsOn}, ${s.order.words}"
}

/**
 * A region of an object the user locks support on (`plan.object.<key>.region.<key>.support = "always"`): every downward face
 * in it is supported, whatever the switch or the weights decide; a requirement. With support = "where_needed" ([needed])
 * the faces in it too steep to hold themselves up are, just as surely. In each pose the region is turned with the
 * model ([Region.posed]: its box's bounding box there, cut to its height range).
 */
class LockedSpot(val key: String, val area: Region, val source: String) {
    /** A box in the model's own coordinates (mm), as a region of its own. */
    constructor(key: String, minX: Double, maxX: Double, minY: Double, maxY: Double, minZ: Double, maxZ: Double, source: String) :
        this(key, Region(key, doubleArrayOf(minX, maxX, minY, maxY, minZ, maxZ), null, null, null, null, null, source, support = Region.ALWAYS), source)

    val words: String get() = area.words
    /** Whether only the faces that need support get it (support = "where_needed"), not every downward one. */
    val needed: Boolean get() = area.support == Region.WHERE_NEEDED

    /** The spot in pose [pose] (the posed model's bounding box is [bounds]): its region from the posed model's corner and bottom. */
    fun posed(pose: Pose, bounds: DoubleArray): Coordination.Volume.Region = area.posed(pose, bounds).region
}

/**
 * Support's plan for one object: the spots it supports, each a region of the model's underside
 * with the air under it, locked or chosen, and the print order of its column. Null on a TechniquePlan = the switch
 * decides (plan.support.enabled true or false), as before.
 */
class SupportPlan(val spots: List<Spot>) {
    /**
     * One spot: [region] (the overhang faces, in the posed model); [locked] = the user's requirement (every downward face
     * in it is supported; [needed]: the faces needing support in it) rather than a chosen overhang region (the faces needing
     * support in it, while the weights choose it); [order] of its column
     * beside the model's layers; [standsOn] what the column rests on (words); [columnMm] the column's height.
     */
    class Spot(val id: String, val region: Coordination.Volume.Region, val locked: Boolean, val order: Coordination.Order, val standsOn: String,
               val columnMm: Double, val standsOnMm: Double? = null,
               /** Why its column has this order (the search's words; not part of its identity). */
               val why: String = "",
               /** A locked spot of support = "where_needed" ([LockedSpot.needed]). */
               val needed: Boolean = false,
               /** A [needed] spot no face of which needs support at the plan's layers: nothing is laid in it (by the search's measure, then read on the chosen plan's own layers; not part of its identity). */
               val notNeeded: Boolean = false,
               /** A chosen spot the search supports whatever the weights: nothing but support can lay it (a cantilever; not part of its identity). The search's own rule, which yields where no support can stand. */
               val required: Boolean = false,
               /** The area of the faces in it that need support, as the survey counts it under the plan's layers (mm²): what is said of it when none stands there; null: not surveyed (not part of its identity). */
               val areaMm2: Double? = null) {
        /** This spot, found to hold no face that needs support ([none]), or to hold some. */
        fun needing(none: Boolean) = Spot(id, region, locked, order, standsOn, columnMm, standsOnMm, why, needed, notNeeded = needed && none, required = required, areaMm2 = areaMm2)
        override fun equals(other: Any?) = other is Spot && region == other.region && locked == other.locked && order == other.order && needed == other.needed
        override fun hashCode() = region.hashCode() * 31 + order.hashCode()
    }

    val any: Boolean get() = spots.isNotEmpty()
    val locked: List<Spot> get() = spots.filter { it.locked }
    val chosen: List<Spot> get() = spots.filter { !it.locked }
    /** The spots support is laid in: all but the regions of support = "where_needed" that need none. */
    val laid: List<Spot> get() = spots.filter { !it.notNeeded }
    /** For a plan's short form: `+support(n)`, with `!` for each locked spot. */
    val short: String get() = "+support(" + spots.joinToString("") { if (it.locked) "!" else "" } + spots.size + ")"
    val words: String get() = if (spots.isEmpty()) "no support" else "support under " + spots.joinToString("; ") { Support.words(it) }

    override fun equals(other: Any?) = other is SupportPlan && spots == other.spots
    override fun hashCode() = spots.hashCode()
}

/**
 * The room (mm) support standing on the model needs between it and the face over it, at the settings' layers: the gap under
 * it ([bottomMm]), one layer of body, the interface under the face ([interfaceMm]), and the gap over it ([topMm]). In less
 * there is no body to lay the interface on, and none is laid (plymeld.core.Supports.generated).
 */
class SupportRoom(val bottomMm: Double, val layerMm: Double, val interfaceMm: Double, val topMm: Double,
                  /** The narrowest face support is laid under (plan.support.column.width, unset two support lines), and how far a layer steps out past the one below and holds (Overhang.stepMm). */
                  val columnMm: Double, val stepMm: Double) {
    val mm: Double get() = bottomMm + layerMm + interfaceMm + topMm

    companion object {
        fun of(s: plymeld.model.SliceSettings): SupportRoom { val h = s.layerHeightUm
            return SupportRoom(Supports.Gap.bottom(s).layers(h) * h / 1000.0, h / 1000.0, s.supportInterfaceTop * h / 1000.0, Supports.Gap.top(s).layers(h) * h / 1000.0,
                (s.supportMinWidthUm ?: (2 * s.supportWidthUm)) / 1000.0, s.overhang.stepMm) }

        /**
         * What lays [areaMm2] of face with no support under it, [waveMm2] of it wave overhangs (the planner's own reading;
         * null: they are not on): on, they may lay all of it, part, or none, as where each layer steps out by less than the
         * narrowest area they are grown over.
         */
        fun laidWords(areaMm2: Double, waveMm2: Double?): String {
            fun mm2(v: Double) = "%.1f mm²".format(Locale.ROOT, v)
            val waves = waveMm2 ?: 0.0; val rest = areaMm2 - waves
            val air = "over the air as the object's own walls and lines, with nothing under it"
            // (as the words round: less than 0.05 mm² is none)
            return if (waves < 0.05) "${mm2(areaMm2)} is laid $air" + (if (waveMm2 == null) "" else " (wave overhangs, plan.faces.under.technique, lay none of it)")
                else if (rest < 0.05) "wave overhangs lay ${mm2(waves)}" else "wave overhangs lay ${mm2(waves)}, ${mm2(rest)} is laid $air"
        }

        /**
         * Why [faces], or the parts of them given, get no support, and what lays those [then] ("instead", or "without the rule");
         * with no face known, no layer there steps out at all ([plymeld.core.IncrementalSlicer.supportReading] names every other).
         * [needMm2]: the area needing support there as the survey counts it, for a spot none of which is held: the areas given
         * add up to it, so the sentence says the area the plan's summary does (the faces' own are read off the layers); null: the faces' own.
         */
        fun words(faces: List<plymeld.core.IncrementalSlicer.BareFace>, need: SupportRoom, then: String, needMm2: Double? = null): String {
            val sum = faces.sumOf { it.areaMm2 }
            if (needMm2 != null && sum > 0 && faces.none { it.why == Supports.Why.PART }) return words(faces.map { it.scaled(needMm2 / sum) }, need, then)
            if (faces.isEmpty()) return ": no layer there steps out past the one below; $then, it is laid as the object's own walls and lines, each layer on the one below"
            fun of(why: Supports.Why) = faces.filter { it.why == why }
            fun mm2(v: Double) = "%.1f mm²".format(Locale.ROOT, v)
            /** Each of [fs] in [words], the first [LISTED] by name. */
            fun each(fs: List<plymeld.core.IncrementalSlicer.BareFace>, words: (plymeld.core.IncrementalSlicer.BareFace) -> String) =
                fs.take(LISTED).joinToString(", ", transform = words) + if (fs.size > LISTED) ", and ${fs.size - LISTED} more (${mm2(fs.drop(LISTED).sumOf { it.areaMm2 })})" else ""
            fun at(f: plymeld.core.IncrementalSlicer.BareFace) = "the face at z %.2f mm".format(Locale.ROOT, f.fromMm)
            val why = listOfNotNull(
                of(Supports.Why.PART).ifEmpty { null }?.let { fs -> each(fs) { "support holds up ${mm2(it.wholeMm2 - it.areaMm2)} of the ${mm2(it.wholeMm2)} of ${at(it)}" } +
                    ", and nothing can stand under the rest, for the model beside it or close under it" },
                of(Supports.Why.NARROW).ifEmpty { null }?.let { fs -> "nothing under " + (if (fs.size == faces.size) "its ${mm2(fs.sumOf { it.areaMm2 })} of faces" else each(fs) { "${at(it)} (${mm2(it.areaMm2)})" }) + " is wide enough and clear of the model's side" },
                of(Supports.Why.LOW).ifEmpty { null }?.let { fs -> each(fs) { "${at(it)} (${mm2(it.areaMm2)}) lies " + (it.roomMm?.let { r -> "%.2f mm over the model".format(Locale.ROOT, r) } ?: "low over the model") } +
                    ", and support there needs %.2f mm: %.2f under it, one layer of body (%.2f), %.2f of interface, and %.2f over it".format(Locale.ROOT, need.mm, need.bottomMm, need.layerMm, need.interfaceMm, need.topMm) },
                of(Supports.Why.SMALL).ifEmpty { null }?.let { fs -> "its ${mm2(fs.sumOf { it.areaMm2 })} of faces over air are narrower than a column of support, %.2f mm (plan.support.column.width)".format(Locale.ROOT, need.columnMm) },
                of(Supports.Why.HOLDS).ifEmpty { null }?.let { "at these layers none steps out more than %.2f mm past the one below, which holds (hardware.filament.overhang.share)".format(Locale.ROOT, need.stepMm) }).joinToString("; ")
            val (held, air) = faces.partition { it.why == Supports.Why.HOLDS }
            return ": $why; $then, " + listOfNotNull(if (air.isEmpty()) null else laidWords(air.sumOf { it.areaMm2 }, if (air.all { it.waveMm2 == null }) null else air.sumOf { it.waveMm2 ?: 0.0 }),
                if (held.isEmpty()) null else "${mm2(held.sumOf { it.areaMm2 })} is laid as the object's own walls and lines, each layer on the one below").joinToString(", ")
        }
        /** How many faces are named one by one, the rest counted together. */
        private const val LISTED = 4
    }
}

/**
 * An overhang region of a posed model under one plan's layers ([Overhangs.survey]): a cluster of the faces needing
 * support, its [region] (box), its downward area [areaMm2] (over air), the plastic support lays under it [plasticMm3]
 * ([SupportPlastic], as support.mass or support.volume), and what its column stands on: the model's surface [standsOnMm]
 * above the bottom, or null, the bed.
 */
class OverhangRegion(val index: Int, val region: Coordination.Volume.Region, val areaMm2: Double, val plasticMm3: Double, val standsOnMm: Double?,
                     /** The model surface its column stands on (mm², the support interface's bottom; 0 on the bed): [Overhangs.baseArea]. */
                     val baseMm2: Double = 0.0,
                     /** Its droop-equivalent area: [areaMm2] weighted by severity (PoseDecision.severity); what support under it prevents. */
                     val severityMm2: Double = areaMm2,
                     /**
                      * The heights (mm above the posed model's bottom, ascending) of its level faces above its lowest point: where
                      * a level underside starts over air higher up than the region's bottom ([Cantilever.readings]).
                      */
                     val flatFromMm: DoubleArray = DoubleArray(0),
                     /** Its faces (triangle indices of the posed model) with area over air: what support's plastic and the waves' share of the droop are read from. */
                     val faces: IntArray = IntArray(0),
                     /**
                      * Its sloped faces' area over air on one layer (mm): the layer's height there over the face's slope (how far each
                      * layer steps out past the one below), the least and the most of them; NaN where it has no sloped face (only
                      * level ones, read by [Cantilever.readings]). What [WaveReach] holds to the waves' narrowest area and reach.
                      */
                     val advanceMinMm: Double = Double.NaN, val advanceMaxMm: Double = Double.NaN,
                     /** Whether wave overhangs lay it ([WaveReach.of]; false where they are not on, or not read), why or why not, and their beads' time (s). */
                     val waves: Boolean = false, val wavesWords: String = "", val waveTimeS: Double = 0.0) {
    /** The same region with what wave overhangs do with it ([WaveReach.of]). */
    fun withWaves(on: Boolean, words: String, timeS: Double) = OverhangRegion(index, region, areaMm2, plasticMm3, standsOnMm, baseMm2, severityMm2, flatFromMm, faces,
        advanceMinMm, advanceMaxMm, on, words, timeS)
    val id: String get() = "overhang #${index + 1}"
    val standsOn: String get() = standsOnMm?.let { "the model's surface %.2f mm up".format(Locale.ROOT, it) } ?: "the bed"
    /** The column's height: from what it stands on to the lowest point of the overhang. */
    val columnMm: Double get() = region.fromMm - (standsOnMm ?: 0.0)
    val words: String get() = "%s: %.1f mm² of downward faces too steep to hold themselves up, %s, standing on %s%s, a column %.2f mm tall".format(Locale.ROOT, id, areaMm2, region.words, standsOn,
        if (baseMm2 > 0) " (%.1f mm² of it under the column)".format(Locale.ROOT, baseMm2) else "", columnMm)
}

/**
 * Support's plastic under a set of a posed model's downward faces (mm³): the search's estimate of what the generator lays
 * under them (plymeld.core.Supports.generate), at the pitches, gaps and interface layers it lays support by
 * (plymeld.core.Supports.Laying: one definition, read by the planner too). The body goes straight down from each face to the
 * bed or to the model's surface under it, whichever comes first ([Columns]), so the support under the set is:
 *
 * - each face's column (from its center down to what it stands on, less the gap under support over the model), seen from above (its area x how squarely it faces down), laid as
 *   the column is ([Supports.Laying.columnMm3]: the top gap, the interface, the bottom interface, the body's lines between);
 * - the body's loop around the support on every layer the body is laid ([Supports.Laying.loopMm3]), over the body's side: the
 *   edges of the set no other face of the set shares (the set's outline seen from below), each its length seen from above
 *   x the body's height under it; and where a sloped face meets the layer, the body's edge follows the face's contour, whose
 *   length summed over the heights is the face's area x the sine of its tilt (a level face has none);
 * - less the interface along that contour, its lines kept half a line from it ([Supports.Laying.contourMm3]).
 *
 * What it leaves out: the gap kept beside the model (the body less the model grown by plan.support.gap.side), the first
 * layer's wider lines, the lines' links along the body's edge, the speck filter (Supports.dropSpecks), and a face no body can
 * stand under (a narrow hole's ceiling, a face close over the model): it is counted as if a body could, so that a spot support
 * cannot stand in never looks cheaper than one it can.
 * Without [Supports.Laying] (no settings), the air column under the faces down to the bed, an upper bound.
 */
object SupportPlastic {
    /**
     * The plastic (mm³) of a column of support's body [heightMm] tall under [areaMm2], at layers [layerMm] thick: the body's
     * lines alone, as [mm3] lays the body ([Supports.Laying.bodyMm3]: no top gap, interface or loop). Without [laying], the
     * air column, as [mm3] is then; without a layer height ([layerMm] null) to lay it at, the air column too.
     */
    fun bodyColumnMm3(areaMm2: Double, heightMm: Double, layerMm: Double?, laying: Supports.Laying?): Double =
        layerMm?.let { laying?.bodyMm3(areaMm2, heightMm, it) } ?: (areaMm2 * heightMm)

    /**
     * The plastic under [faces] (triangle indices of the posed model [p], whose bottom is at [zMin]): each face's area
     * over air ([area]), at the layer height ([layerMm]) of the layer at its height (absolute z), laid by [laying], its
     * column down to what [columns] says it stands on.
     */
    fun mm3(p: TriangleSoup, zMin: Double, faces: IntArray, area: (Int) -> Double, layerMm: (Double) -> Double, laying: Supports.Laying?, columns: Columns = Columns(p, zMin)): Double {
        val c = p.coords
        var sum = 0.0
        fun zc(o: Int) = (c[o + 2].toDouble() + c[o + 5] + c[o + 8]) / 3.0
        if (laying == null) { for (i in faces) sum += area(i) * (zc(9 * i) - zMin); return sum }
        val h = DoubleArray(faces.size)
        val of = arrayOfNulls<FloatArray>(faces.size)
        /** The mean over the columns of face [j] of what [read] makes of one, its face [dz] over the face's center. */
        fun mean(j: Int, z: Double, dz: Double, read: (Double) -> Double): Double {
            val under = of[j]!!; var s = 0.0
            for (b in under) s += read((z + dz).let { if (b.isNaN()) it - zMin else laying.overModelMm(it - b, h[j]) })
            return s / under.size
        }
        for ((j, i) in faces.withIndex()) {
            val o = 9 * i
            val ux = (c[o + 3] - c[o]).toDouble(); val uy = (c[o + 4] - c[o + 1]).toDouble(); val uz = (c[o + 5] - c[o + 2]).toDouble()
            val vx = (c[o + 6] - c[o]).toDouble(); val vy = (c[o + 7] - c[o + 1]).toDouble(); val vz = (c[o + 8] - c[o + 2]).toDouble()
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            val len = Math.sqrt(nx * nx + ny * ny + nz * nz)
            if (len == 0.0) continue
            val down = maxOf(0.0, -nz / len)
            val a = area(i); val z = zc(o); h[j] = layerMm(z); of[j] = columns.under(i)
            sum += mean(j, z, 0.0) { laying.columnMm3(a * down, it, h[j]) }
            // the face's contours, summed over the heights: its area x the sine of its tilt; the interface's edge and the body's
            val lateral = a * Math.sqrt(maxOf(0.0, 1 - down * down))
            if (lateral > 0) sum += mean(j, z, 0.0) { (if (laying.Column(it, h[j]).bodyMm > 0) laying.loopMm3(lateral, h[j]) else 0.0) - laying.contourMm3(a * down, lateral, it, h[j]) }
        }
        // the set's outline from below: each edge (its two corners, positions within a micron) used by one face of the set only
        val vid = HashMap<Long, Int>()
        fun vertex(o: Int): Long {
            val key = (Math.round(c[o] * 1000.0) and 0x1FFFFF) or ((Math.round(c[o + 1] * 1000.0) and 0x1FFFFF) shl 21) or ((Math.round(c[o + 2] * 1000.0) and 0x1FFFFF) shl 42)
            return vid.getOrPut(key) { vid.size }.toLong()
        }
        val edges = LongArray(3 * faces.size)
        val uses = HashMap<Long, Int>()
        for ((j, i) in faces.withIndex()) for (e in 0 until 3) {
            val a = vertex(9 * i + 3 * e); val b = vertex(9 * i + 3 * ((e + 1) % 3))
            val key = (minOf(a, b) shl 32) or maxOf(a, b)
            edges[3 * j + e] = key
            uses.merge(key, 1, Int::plus)
        }
        for ((j, i) in faces.withIndex()) for (e in 0 until 3) {
            if (uses.getValue(edges[3 * j + e]) != 1) continue
            val o0 = 9 * i + 3 * e; val o1 = 9 * i + 3 * ((e + 1) % 3)
            val lengthMm = Math.hypot((c[o1] - c[o0]).toDouble(), (c[o1 + 1] - c[o0 + 1]).toDouble())
            if (lengthMm <= 0 || of[j] == null) continue
            val bodyMm = mean(j, zc(9 * i), (c[o0 + 2].toDouble() + c[o1 + 2]) / 2 - zc(9 * i)) { laying.Column(it, h[j]).bodyMm }
            if (bodyMm > 0) sum += laying.loopMm3(lengthMm * bodyMm, h[j])
        }
        return sum
    }

    /**
     * What the columns under the faces of a posed model [p] (its bottom at [zMin]) stand on ([under]): read by rays straight
     * down ([Overhangs.standsOn]), a face once, whatever plans ask.
     */
    class Columns(private val p: TriangleSoup, private val zMin: Double) {
        private val known = java.util.concurrent.ConcurrentHashMap<Int, FloatArray>()

        /**
         * The height (absolute z) of the model's surface under face [i], at its center, and for a face larger than [SAMPLE_MM2]
         * half way from there to each corner too; NaN: the bed. Where something lies against the face its column is no
         * column: those places are left out, unless all of them are.
         */
        fun under(i: Int): FloatArray = known.getOrPut(i) {
            val c = p.coords; val o = 9 * i
            val mx = (c[o].toDouble() + c[o + 3] + c[o + 6]) / 3; val my = (c[o + 1].toDouble() + c[o + 4] + c[o + 7]) / 3; val mz = (c[o + 2].toDouble() + c[o + 5] + c[o + 8]) / 3
            val seen = Math.abs((c[o + 3] - c[o]).toDouble() * (c[o + 7] - c[o + 1]) - (c[o + 4] - c[o + 1]).toDouble() * (c[o + 6] - c[o])) / 2
            val all = FloatArray(if (seen > SAMPLE_MM2) 4 else 1) { q ->
                val x = if (q == 0) mx else (mx + c[o + 3 * (q - 1)]) / 2; val y = if (q == 0) my else (my + c[o + 3 * (q - 1) + 1]) / 2
                val z = if (q == 0) mz else (mz + c[o + 3 * (q - 1) + 2]) / 2
                // (the column under this place, from the face's center: what it stands on as much lower as the face is there)
                Overhangs.standsOn(p, x, y, z)?.let { if (z - it < AGAINST_MM) Float.NEGATIVE_INFINITY else (it + mz - z).toFloat() } ?: Float.NaN
            }
            val open = all.filter { it != Float.NEGATIVE_INFINITY }
            if (open.isEmpty()) floatArrayOf((mz - AGAINST_MM).toFloat()) else open.toFloatArray()
        }

        private companion object {
            /** A face seen from above no larger than this (mm²) is read at its center alone: a sampling step, as Cavities reads how much of a face is covered. plymeld's choice. */
            const val SAMPLE_MM2 = 1.0
            /** Nearer under a face than this (mm) a surface lies against it (Cavities' probe distance): a geometric tolerance. */
            const val AGAINST_MM = 0.01
        }
    }
}

/** Support's survey of a posed model: where its overhangs are. */
object Overhangs {
    /**
     * The overhang regions of the posed model [p] (its bounds [b]): the triangles [needs] marks (facing down, over air,
     * needing support under the plan's layers), clustered where they share a vertex (positions within a micron), each
     * cluster's box, area ([area]: per triangle, over air), and the plastic support lays under it ([plasticOf], of the
     * cluster's triangles: [SupportPlastic] at the plan's layers; null = the air column under them, [SupportPlastic]'s
     * upper bound); what each stands on by a ray down from the box's center. [vertexIds] is [vertexIds] of [p], shared
     * across plans. Clusters in order of their lowest point, then x, y.
     */
    fun survey(p: TriangleSoup, b: DoubleArray, vertexIds: IntArray, needs: BooleanArray, area: DoubleArray, zc: DoubleArray, poseLabel: String = "",
               /** Regions narrower than this (mm, the box's narrow side) are left out: too narrow for a column of support ([minRegionWidthMm]). */
               minWidthMm: Double = 0.0,
               /** Each face's droop severity (PoseDecision.severity), for the regions' droop-equivalent area; null = 1 throughout. */
               sev: DoubleArray? = null,
               /** Regions whose faces, seen from below, are not this wide anywhere (mm, [holdsWidth]) are left out: the generator lays no column narrower ([Support.columnWidthMm]); 0 = not asked. */
               columnWidthMm: Double = 0.0,
               plasticOf: ((IntArray) -> Double)? = null,
               /** Each sloped face's area over air on one layer (mm, [OverhangRegion.advanceMinMm]); null = not read (NaN in every region). */
               advance: DoubleArray? = null): List<OverhangRegion> {
        val n = p.count
        val parent = IntArray(n) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        val firstAt = HashMap<Int, Int>()
        for (i in 0 until n) {
            if (!needs[i]) continue
            for (k in 0 until 3) {
                val v = vertexIds[3 * i + k]
                val o = firstAt.put(v, i)
                if (o != null) { val a = find(o); val c = find(i); if (a != c) parent[c] = a }
            }
        }
        // per cluster: its box, area, air column, droop, its triangles, and the heights of its level faces (in microns:
        // positions within one are one)
        class Acc { var x0 = Double.POSITIVE_INFINITY; var x1 = Double.NEGATIVE_INFINITY; var y0 = x0; var y1 = x1; var z0 = x0; var z1 = x1; var a = 0.0; var vol = 0.0; var sevA = 0.0
            var advMin = Double.NaN; var advMax = Double.NaN
            val flatUm = java.util.TreeSet<Long>(); val tris = ArrayList<Int>() }
        val acc = HashMap<Int, Acc>()
        val c = p.coords
        for (i in 0 until n) {
            if (!needs[i]) continue
            val g = acc.getOrPut(find(i)) { Acc() }
            val o = 9 * i
            var lo = Double.POSITIVE_INFINITY; var hi = Double.NEGATIVE_INFINITY
            for (k in 0 until 3) {
                val x = c[o + 3 * k].toDouble(); val y = c[o + 3 * k + 1].toDouble(); val z = c[o + 3 * k + 2].toDouble()
                g.x0 = minOf(g.x0, x); g.x1 = maxOf(g.x1, x); g.y0 = minOf(g.y0, y); g.y1 = maxOf(g.y1, y); g.z0 = minOf(g.z0, z); g.z1 = maxOf(g.z1, z)
                lo = minOf(lo, z); hi = maxOf(hi, z)
            }
            if (hi - lo < 1e-3) g.flatUm += Math.round((lo - b[2]) * 1000)
            else if (advance != null && area[i] > 0) advance[i].let { v -> if (g.advMin.isNaN() || v < g.advMin) g.advMin = v; if (g.advMax.isNaN() || v > g.advMax) g.advMax = v }
            g.a += area[i]; g.vol += area[i] * (zc[i] - b[2]); g.sevA += area[i] * (sev?.get(i) ?: 1.0)
            if (area[i] > 0) g.tris += i
        }
        val wideBox = acc.filter { (_, g) -> g.a > 0 && minOf(g.x1 - g.x0, g.y1 - g.y0) >= minWidthMm - 1e-9 }
        // the box's narrow side is not the region's width: a sliver lying diagonally across a box wide enough is narrower
        // than any column the generator lays, and gets none (Support.columnWidthMm). So the faces' own footprint, seen
        // from below, must hold a disc of the column's width: shrunk by half of it, something must be left.
        val tris = if (columnWidthMm <= 0 || wideBox.isEmpty()) null else HashMap<Int, ArrayList<Int>>().also { m ->
            for (i in 0 until n) if (needs[i]) find(i).let { r -> if (r in wideBox) m.getOrPut(r) { ArrayList() }.add(i) }
        }
        val sorted = wideBox.filter { (r, _) -> tris == null || holdsWidthCached(p, poseLabel, tris.getValue(r), columnWidthMm) }.values
            .sortedWith(compareBy({ Math.round(it.z0 * 1e4) }, { Math.round(it.x0 * 1e4) }, { Math.round(it.y0 * 1e4) }))
        val regions = sorted.map { g ->
            val region = Coordination.Volume.Region(g.z0 - b[2], g.z1 - b[2], g.x0 - b[0], g.x1 - b[0], g.y0 - b[1], g.y1 - b[1])
            Triple(region, g, standsOn(p, (g.x0 + g.x1) / 2, (g.y0 + g.y1) / 2, g.z0)?.let { it - b[2] })
        }
        val bases = baseAreas(p, b, regions.map { it.first to it.third }, poseLabel).also { for (i in it.indices) it[i] = minOf(it[i], footprintMm2(p, regions[i].second.tris)) }
        return regions.mapIndexed { i, (region, g, so) -> OverhangRegion(i, region, g.a, plasticOf?.invoke(g.tris.toIntArray()) ?: g.vol, so, bases[i], g.sevA,
            g.flatUm.map { it / 1000.0 }.filter { it > region.fromMm + 1e-3 }.toDoubleArray(), g.tris.toIntArray(), g.advMin, g.advMax) }
    }

    /** One region's faces for [holdsWidthCached]: the pose, the width, and the faces themselves (compared whole). */
    private class WidthKey(val pose: String, val widthMm: Double, val tris: IntArray) {
        private val hash = pose.hashCode() * 31 + tris.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is WidthKey && other.pose == pose && other.widthMm == widthMm && other.tris.contentEquals(tris)
    }
    /** Per posed model (by identity, held weakly: a model no longer used drops its entries), the regions' answers. */
    private val widthCache = java.util.WeakHashMap<TriangleSoup, HashMap<WidthKey, Boolean>>()

    /** [holdsWidth], remembered by model, pose, and faces: the survey runs per candidate plan, and plans with the same layers there find the same regions. */
    fun holdsWidthCached(p: TriangleSoup, poseLabel: String, tris: List<Int>, widthMm: Double): Boolean {
        val key = WidthKey(poseLabel, widthMm, tris.toIntArray())
        synchronized(widthCache) { widthCache[p]?.get(key) }?.let { return it }
        return holdsWidth(p, tris, widthMm).also { synchronized(widthCache) { widthCache.getOrPut(p) { HashMap() }[key] = it } }
    }

    /**
     * Whether the faces [tris] of [p], seen from below (their footprint on the bed's plane, the union of the triangles
     * projected down), hold a disc [widthMm] across: the footprint shrunk by half the width leaves something. A sliver
     * (narrower than the width everywhere, whatever its box) does not.
     */
    fun holdsWidth(p: TriangleSoup, tris: List<Int>, widthMm: Double): Boolean {
        val c = p.coords
        // one grid unit less than half: a footprint exactly the width across holds the disc (as the box test accepts it),
        // and shrinking it by exactly half would leave a line of no area
        val half = plymeld.geom.Units.mm(widthMm / 2) - 1
        // the triangles' directed edges, each triangle wound counter-clockwise: an edge and its reverse (the edge two
        // neighbors share) cancel, so what is left winds around every point as often as the triangles cover it; its
        // rings under the positive rule are the triangles' union, from the outline's edges alone (a union of every
        // triangle made the search five times slower on a 260 000-triangle model)
        val edges = HashMap<Long, HashMap<Long, Int>>()   // from -> (to -> count)
        fun key(x: Long, y: Long) = (x shl 32) or (y and 0xFFFFFFFFL)
        fun add(a: Long, b: Long) {
            val back = edges[b]?.get(a)
            if (back != null) { if (back == 1) edges.getValue(b).remove(a) else edges.getValue(b)[a] = back - 1; return }
            edges.getOrPut(a) { HashMap(4) }.merge(b, 1, Int::plus)
        }
        var sumUm2 = 0.0
        val centroids = ArrayList<DoubleArray>(tris.size)   // x, y (µm), area
        for (i in tris) {
            val o = 9 * i
            val xy = LongArray(6) { k -> plymeld.geom.Units.mm(c[o + 3 * (k / 2) + (k % 2)].toDouble()) }
            val t = plymeld.geom.Polygon(xy)
            val a2 = t.signedArea2()
            if (a2 == 0L) continue
            val a = Math.abs(a2) / 2.0
            // one triangle holding the disc is enough: its inscribed circle's radius is its area over half its perimeter
            if (2 * a / t.perimeter() >= half) return true
            sumUm2 += a
            centroids += doubleArrayOf((xy[0] + xy[2] + xy[4]) / 3.0, (xy[1] + xy[3] + xy[5]) / 3.0, a)
            val ccw = if (a2 > 0) t else t.reversed()
            val k0 = key(ccw.x(0), ccw.y(0)); val k1 = key(ccw.x(1), ccw.y(1)); val k2 = key(ccw.x(2), ccw.y(2))
            add(k0, k1); add(k1, k2); add(k2, k0)
        }
        // a footprint of less area than the disc cannot hold it (the triangles' sum is at least their union's area)
        if (sumUm2 < Math.PI * half * half) return false
        // every point has as many edges leaving as arriving (each triangle's do, and a canceled pair takes one of each),
        // so the edges left chain into closed rings
        val rings = ArrayList<plymeld.geom.Polygon>()
        for (start in edges.keys.toList()) while (edges.getValue(start).isNotEmpty()) {
            val ring = ArrayList<Long>()
            var at = start
            do {
                ring += at
                val outs = edges.getValue(at)
                val to = outs.keys.first()
                if (outs.getValue(to) == 1) outs.remove(to) else outs[to] = outs.getValue(to) - 1
                at = to
            } while (at != start)
            if (ring.size >= 3) rings += plymeld.geom.Polygon(LongArray(2 * ring.size) { j -> if (j % 2 == 0) ring[j / 2] shr 32 else (ring[j / 2] and 0xFFFFFFFFL).toInt().toLong() })
        }
        val union = plymeld.geom.Booleans.unionPositive(rings)
        if (union.isEmpty()) return false
        // a quick yes before the shrink (the shrink of a long, finely cut outline is the slow part): a triangle's centroid,
        // largest triangles first, inside the union and at least half the width from every edge of it holds the disc. Only the
        // QUICK_CENTROIDS largest: where none holds it, the shrink decides anyway, and trying every centroid against every
        // edge was most of a large model's pose search (~35 % of 593 s, on regions that did not hold the disc)
        val order = centroids.indices.sortedByDescending { centroids[it][2] }.take(QUICK_CENTROIDS)
        for (k in order) {
            val x = centroids[k][0]; val y = centroids[k][1]
            val xi = Math.round(x); val yi = Math.round(y)
            if (union.sumOf { r -> if (plymeld.geom.Polygons.contains(r, xi, yi)) (if (r.isCcw()) 1 else -1) else 0 } <= 0) continue
            if (union.all { r -> clearOf(r, x, y, half.toDouble()) }) return true
        }
        return plymeld.geom.Offset.offset(union, -half).isNotEmpty()
    }

    /** How many of a region's triangles' centroids [holdsWidth]'s quick yes tries, largest first: a search bound, not a print value. */
    const val QUICK_CENTROIDS = 64

    /** Whether every edge of [r] is at least [d] from (x, y) (squared distances: Math.hypot's overflow-safe path was a tenth of a pose search). */
    private fun clearOf(r: plymeld.geom.Polygon, x: Double, y: Double, d: Double): Boolean {
        val n = r.size
        val d2 = d * d
        for (i in 0 until n) {
            val ax = r.x(i).toDouble(); val ay = r.y(i).toDouble()
            val bx = r.x((i + 1) % n).toDouble(); val by = r.y((i + 1) % n).toDouble()
            val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
            val u = if (l2 == 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
            val ex = x - ax - u * dx; val ey = y - ay - u * dy
            if (ex * ex + ey * ey < d2) return false
        }
        return true
    }

    /** The grid the surface under a column is sampled on (mm), at most [MAX_BASE_SAMPLES] a side. plymeld's choice. */
    const val BASE_SAMPLE_MM = 0.5
    const val MAX_BASE_SAMPLES = 40
    private val baseCache = object : LinkedHashMap<String, Double>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Double>?) = size > 20_000
    }
    /**
     * A number per soup, never given to another while the process runs: [baseCache]'s keys name the model by it. Not its
     * identity hash code: two soups alive at once may share one, and a soup no longer used may leave its code to a new
     * one, whose regions would then read the other model's areas (two slices in one process, a pose search's candidates).
     */
    private val soupIds = java.util.WeakHashMap<TriangleSoup, Long>()
    private var nextSoupId = 0L
    private fun soupId(p: TriangleSoup): Long = synchronized(soupIds) { soupIds.getOrPut(p) { nextSoupId++ } }

    /**
     * The support interface's bottom: the model's cross-section just under the surface a region's column stands
     * on ([standsOnMm] above the model's bottom; null = the bed, 0), within the region's footprint: what the column lands on
     * and marks. Sampled on [BASE_SAMPLE_MM] (at most [MAX_BASE_SAMPLES] a side); cached by model, pose, and region
     * (the survey runs per candidate plan). [baseAreas] cuts every region of a survey in one sweep. At most the footprint of
     * the faces held ([faces], [footprintMm2]): the column goes straight down from them, and marks nothing in the rest of a box
     * they lie across.
     */
    fun baseArea(p: TriangleSoup, b: DoubleArray, region: Coordination.Volume.Region, standsOnMm: Double?, poseLabel: String, faces: List<Int>): Double =
        minOf(baseAreas(p, b, listOf(region to standsOnMm), poseLabel)[0], footprintMm2(p, faces))

    /** The area (mm²) of the triangles [tris] of [p] seen from below. */
    fun footprintMm2(p: TriangleSoup, tris: List<Int>): Double {
        val c = p.coords
        return tris.sumOf { i -> val o = 9 * i
            Math.abs((c[o + 3] - c[o]).toDouble() * (c[o + 7] - c[o + 1]) - (c[o + 4] - c[o + 1]).toDouble() * (c[o + 6] - c[o])) / 2 }
    }

    fun baseAreas(p: TriangleSoup, b: DoubleArray, regions: List<Pair<Coordination.Volume.Region, Double?>>, poseLabel: String): DoubleArray {
        val out = DoubleArray(regions.size)
        val id = soupId(p)
        val keys = regions.map { (r, so) -> so?.let { "$id|$poseLabel|${r.words}|${Math.round(it * 1e4)}" } }
        val todo = ArrayList<Int>()
        synchronized(baseCache) { for (i in regions.indices) { val k = keys[i] ?: continue; val c = baseCache[k]; if (c != null) out[i] = c else todo += i } }
        if (todo.isEmpty()) return out
        val areaAt = Cantilever.areas(p, todo.map { b[2] + regions[it].second!! - 0.02 })
        for (i in todo) {
            val (region, so) = regions[i]
            val a = areaAt.getValue(b[2] + so!! - 0.02)
            val x0 = b[0] + region.x0; val x1 = b[0] + region.x1; val y0 = b[1] + region.y0; val y1 = b[1] + region.y1
            val nx = maxOf(1, minOf(MAX_BASE_SAMPLES, Math.ceil((x1 - x0) / BASE_SAMPLE_MM).toInt())); val ny = maxOf(1, minOf(MAX_BASE_SAMPLES, Math.ceil((y1 - y0) / BASE_SAMPLE_MM).toInt()))
            var hits = 0
            for (ii in 0..nx) for (j in 0..ny) if (a.inside(x0 + (x1 - x0) * ii / nx, y0 + (y1 - y0) * j / ny)) hits++
            out[i] = hits.toDouble() / ((nx + 1) * (ny + 1)) * (x1 - x0) * (y1 - y0)
            synchronized(baseCache) { baseCache[keys[i]!!] = out[i] }
        }
        return out
    }

    /**
     * Where a ray straight down from (x, y) below [zTop] first meets the model's upward-facing surface: that height, or
     * null when it reaches the bed. Support's body goes straight down, so this is the column's base.
     */
    fun standsOn(p: TriangleSoup, x: Double, y: Double, zTop: Double): Double? {
        val c = p.coords
        var best: Double? = null
        // only the triangles whose footprint holds (x, y) can be hit: the posed model's grid of them ([Footprints])
        val g = footprints(p)
        for (i in g.at(x, y)) {
            val o = 9 * i
            val ax = c[o].toDouble(); val ay = c[o + 1].toDouble(); val az = c[o + 2].toDouble()
            val bx = c[o + 3].toDouble(); val by = c[o + 4].toDouble(); val bz = c[o + 5].toDouble()
            val cx = c[o + 6].toDouble(); val cy = c[o + 7].toDouble(); val cz = c[o + 8].toDouble()
            if (minOf(az, bz, cz) >= zTop - 1e-9) continue
            val nz = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)   // twice the signed XY area: positive = facing up
            if (nz <= 1e-12) continue
            // barycentric test in XY
            val d1 = (bx - ax) * (y - ay) - (by - ay) * (x - ax)
            val d2 = (cx - bx) * (y - by) - (cy - by) * (x - bx)
            val d3 = (ax - cx) * (y - cy) - (ay - cy) * (x - cx)
            if (d1 < -1e-9 || d2 < -1e-9 || d3 < -1e-9) continue
            val w1 = d2 / nz; val w2 = d3 / nz; val w3 = d1 / nz
            val z = w1 * az + w2 * bz + w3 * cz
            if (z < zTop - 1e-6 && (best == null || z > best)) best = z
        }
        return best
    }

    /**
     * The upward-facing triangles of a posed model by where they lie in XY: a grid over the model's footprint, each cell
     * listing every triangle whose box (grown by [FOOTPRINT_SLACK]) touches it. A ray down from a point can only hit those
     * of its cell, so [standsOn] tries a few triangles, not every one of a model for each region (a survey asks for every
     * region; scanning the whole model each time was a twentieth of a pose search). Built once per posed model and kept
     * while there is room ([SoupCache]).
     */
    private class Footprints(p: TriangleSoup) {
        private val x0: Double; private val y0: Double; private val cell: Double; private val nx: Int; private val ny: Int
        private val start: IntArray; private val tris: IntArray
        /** Its size, for [SoupCache]'s bound. */
        val bytes: Long get() = 4L * (start.size + tris.size)
        init {
            val c = p.coords
            var bx0 = Double.POSITIVE_INFINITY; var by0 = bx0; var bx1 = Double.NEGATIVE_INFINITY; var by1 = bx1
            var up = 0
            for (i in 0 until p.count) {
                val o = 9 * i
                for (k in 0 until 3) { val x = c[o + 3 * k].toDouble(); val y = c[o + 3 * k + 1].toDouble(); bx0 = minOf(bx0, x); bx1 = maxOf(bx1, x); by0 = minOf(by0, y); by1 = maxOf(by1, y) }
                if (facesUp(c, o)) up++
            }
            if (up == 0) { bx0 = 0.0; by0 = 0.0; bx1 = 1.0; by1 = 1.0 }
            x0 = bx0 - FOOTPRINT_SLACK; y0 = by0 - FOOTPRINT_SLACK
            val w = bx1 - bx0 + 2 * FOOTPRINT_SLACK; val h = by1 - by0 + 2 * FOOTPRINT_SLACK
            // about as many cells as upward triangles, square cells, at most FOOTPRINT_CELLS a side
            cell = maxOf(Math.sqrt(w * h / maxOf(1, up)), maxOf(w, h) / FOOTPRINT_CELLS, 1e-6)
            nx = maxOf(1, Math.ceil(w / cell).toInt()); ny = maxOf(1, Math.ceil(h / cell).toInt())
            // each upward triangle's cell range (its box grown by the slack), found once: 4 ints per triangle
            val ups = IntArray(up); val range = IntArray(4 * up)
            var u = 0
            for (t in 0 until p.count) {
                val o = 9 * t
                if (!facesUp(c, o)) continue
                var tx0 = Double.POSITIVE_INFINITY; var ty0 = tx0; var tx1 = Double.NEGATIVE_INFINITY; var ty1 = tx1
                for (k in 0 until 3) { val x = c[o + 3 * k].toDouble(); val y = c[o + 3 * k + 1].toDouble(); tx0 = minOf(tx0, x); tx1 = maxOf(tx1, x); ty0 = minOf(ty0, y); ty1 = maxOf(ty1, y) }
                ups[u] = t
                range[4 * u] = ix(tx0 - FOOTPRINT_SLACK); range[4 * u + 1] = ix(tx1 + FOOTPRINT_SLACK)
                range[4 * u + 2] = iy(ty0 - FOOTPRINT_SLACK); range[4 * u + 3] = iy(ty1 + FOOTPRINT_SLACK)
                u++
            }
            val count = IntArray(nx * ny + 1)
            for (q in 0 until up) for (j in range[4 * q + 2]..range[4 * q + 3]) for (i in range[4 * q]..range[4 * q + 1]) count[j * nx + i + 1]++
            for (k in 1 until count.size) count[k] += count[k - 1]
            start = count.copyOf()
            tris = IntArray(count.last())
            val fill = count.copyOf()
            for (q in 0 until up) for (j in range[4 * q + 2]..range[4 * q + 3]) for (i in range[4 * q]..range[4 * q + 1]) tris[fill[j * nx + i]++] = ups[q]
        }
        private fun ix(x: Double) = ((x - x0) / cell).toInt().coerceIn(0, nx - 1)
        private fun iy(y: Double) = ((y - y0) / cell).toInt().coerceIn(0, ny - 1)
        /** The triangles that can lie under (x, y), in index order; none outside the grid. */
        fun at(x: Double, y: Double): IntArray {
            val fx = (x - x0) / cell; val fy = (y - y0) / cell
            if (fx < 0 || fy < 0 || fx >= nx || fy >= ny) return IntArray(0)
            val k = fy.toInt() * nx + fx.toInt()
            return tris.copyOfRange(start[k], start[k + 1])
        }
    }
    /** Whether the triangle at [o] faces up (twice its signed XY area above standsOn's threshold): only those can be hit from above. */
    private fun facesUp(c: FloatArray, o: Int): Boolean {
        val ax = c[o].toDouble(); val ay = c[o + 1].toDouble()
        val nz = (c[o + 3] - ax) * (c[o + 7] - ay) - (c[o + 4] - ay) * (c[o + 6] - ax)
        return nz > 1e-12
    }
    /** A triangle's footprint grown by this much (mm) in the grid: wider than standsOn's barycentric tolerance (1e-9 over an edge's length) for any edge over a micron long, so the grid never leaves out a triangle the scan would hit. */
    private const val FOOTPRINT_SLACK = 1e-2
    /** The footprint grid's most cells a side: a bound on its size for a model of few large triangles, not a print value. */
    private const val FOOTPRINT_CELLS = 512
    private val footprintsOf = plymeld.mesh.SoupCache<Footprints>(plymeld.mesh.SoupCache.heapShare()) { it.bytes }
    private fun footprints(p: TriangleSoup): Footprints = footprintsOf.get(p) { Footprints(p) }

    /**
     * Each triangle's three vertex ids, positions within a micron sharing an id: how the survey joins faces into regions.
     * Kept by the soup's identity ([plymeld.mesh.SoupCache]): a posed model is surveyed under each plan measured in it.
     */
    fun vertexIds(p: TriangleSoup): IntArray = vertexIdsOf.get(p) { vertexIdsOf(p) }
    private val vertexIdsOf = plymeld.mesh.SoupCache<IntArray>(plymeld.mesh.SoupCache.heapShare()) { 4L * it.size }
    private fun vertexIdsOf(p: TriangleSoup): IntArray {
        val ids = IntArray(p.count * 3)
        val seen = HashMap<Long, Int>(p.count * 2)
        val c = p.coords
        for (i in 0 until p.count * 3) {
            val x = Math.round(c[3 * i] * 1000.0); val y = Math.round(c[3 * i + 1] * 1000.0); val z = Math.round(c[3 * i + 2] * 1000.0)
            val key = (x and 0x1FFFFF) or ((y and 0x1FFFFF) shl 21) or ((z and 0x1FFFFF) shl 42)
            ids[i] = seen.getOrPut(key) { seen.size }
        }
        return ids
    }
}
