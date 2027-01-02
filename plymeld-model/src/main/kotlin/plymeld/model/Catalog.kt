package plymeld.model

import plymeld.model.Entity.INTENT
import plymeld.model.Entity.MACHINE
import plymeld.model.Entity.MATERIAL
import plymeld.model.Entity.MATERIAL_TOOL
import plymeld.model.Entity.SPOOL
import plymeld.model.Entity.TOOL
import plymeld.model.Kind.ACCEL
import plymeld.model.Kind.AREA
import plymeld.model.Kind.ANGLE
import plymeld.model.Kind.BOOL
import plymeld.model.Kind.CHOICE
import plymeld.model.Kind.COUNT
import plymeld.model.Kind.FLOW
import plymeld.model.Kind.FRACTION
import plymeld.model.Kind.LENGTH
import plymeld.model.Kind.SPEED
import plymeld.model.Kind.TEMP
import plymeld.model.Kind.TEXT
import plymeld.model.Kind.TIME

/**
 * Every setting plymeld knows, declared once: its id, the entity it lives on, its kind and unit, and
 * what it means. The pipeline reads settings by id; plymeld's config (plymeld-config's Schema) and the
 * importers set them. Adding a setting starts here.
 *
 * An id is exposed (it is shown by `investigate config`, in messages and provenance, and typed in
 * `--set`), so it follows the config keys: **an id is the config key that sets it, without
 * the names you give** (the entry key after `hardware.<kind>`, a filament's `bed.<plate>`, an object
 * or part scope): `hardware.tool.<key>.layer.height.min` sets `hardware.tool.layer.height.min`,
 * `plan.object.<key>.technique.scarf_seam.length` sets `plan.technique.scarf_seam.length`. A setting no one key sets (made
 * from several values, a constant, or read only from another slicer's settings) is named where its
 * key would be, in the group of the keys it is made from or belongs with (`hardware.machine.build.left`
 * beside `build.x`). Schema.conventionProblems holds the two to it.
 */
object Catalog {
    private val all = LinkedHashMap<String, Setting>()
    private fun s(id: String, e: Entity, k: Kind, meaning: String, default: Any? = null, reason: String? = null) {
        require(id !in all) { "duplicate setting $id" }
        all[id] = Setting(id, e, k, meaning, default, reason)
    }

    init {
        // ---- machine: the printer as built
        s("hardware.machine.model", MACHINE, TEXT, "the printer model, by its key: one plymeld ships (e.g. flashforge-c5) or one described in your config: its commands, head shape, and default g-code dialect")
        s("hardware.machine.firmware.flavor", MACHINE, TEXT, "firmware family the g-code is written for")
        s("hardware.machine.firmware.dialect", MACHINE, TEXT, "the g-code dialect (comments and acceleration command, by maker: flashforge, qidi) its files are written with; empty = its model's default", "", "optional: the model names its own")
        s("hardware.machine.tool_change.time", MACHINE, TIME, "time the machine spends on one tool change beyond the moves in the g-code (its own change routine); unset = not counted in time predictions")
        s("hardware.machine.pressure_advance", MACHINE, TIME, "pressure advance (seconds) every tool prints with unless the tool (hardware.tool.pressure_advance) or its filament (hardware.filament.pressure_advance) sets its own, written with the machine model's command; none set = the firmware's own, and plymeld writes none")
        s("hardware.machine.firmware.own_pressure_advance", MACHINE, BOOL, "true: the machine sets its own pressure advance, and plymeld writes none, whatever the machine, a tool, or a filament sets; unset = false")
        s("hardware.machine.room.temperature", MACHINE, TEMP, "the temperature of the air around the machine, the room it stands in: what a parked nozzle cools toward (hardware.tool.heat.loss)", 23.0,
            "plymeld's default for a room: a heated home or workshop in use (the 20 to 25 C a room is commonly kept at); a machine in a colder or warmer place sets its own")
        s("hardware.machine.build.z", MACHINE, LENGTH, "tallest printable Z")
        s("hardware.machine.build.left", MACHINE, LENGTH, "printable bed area: lowest X")
        s("hardware.machine.build.front", MACHINE, LENGTH, "printable bed area: lowest Y")
        s("hardware.machine.build.right", MACHINE, LENGTH, "printable bed area: highest X")
        s("hardware.machine.build.back", MACHINE, LENGTH, "printable bed area: highest Y")
        s("hardware.machine.gcode.start", MACHINE, TEXT, "start g-code template")
        s("hardware.machine.gcode.end", MACHINE, TEXT, "end g-code template")
        s("hardware.machine.gcode.layer_change", MACHINE, TEXT, "g-code template run at each layer change", "", "optional: most machines need none")
        s("hardware.machine.gcode.pause", MACHINE, TEXT, "g-code that pauses the print for the user (empty = the machine has none)", "", "optional: needed only when a pause is asked for")
        s("hardware.machine.gcode.level", MACHINE, TEXT, "g-code that levels the bed (e.g. a bed mesh), run after the start template when a print asks for levelling (a calibration plate does unless told not to); empty = none plymeld knows for the machine", "", "optional: a machine levels in its own way, or the user does")
        s("hardware.machine.gcode.pictures", MACHINE, TEXT, "the preview pictures the machine's screen reads from the g-code file, as pixel sizes WIDTHxHEIGHT separated by commas (e.g. 96x96, 300x300); each is written as a PNG in a `; thumbnail begin` comment block; empty = none", "", "optional: only some machines' screens show a picture of the file")
        s("hardware.machine.gcode.comment.max", MACHINE, COUNT, "the longest comment line, in characters, plymeld writes into the machine's g-code: a longer comment is continued on the lines after it, each starting `;+`, and the pre-print check refuses a file with a longer comment line", 160.0,
            "some printers' firmware reads a file's lines into a buffer of fixed size, and a long comment line may overrun it; 160 characters is a conservative cap for such a buffer that keeps most comments on one line; a machine whose firmware reads longer lines sets its own")
        s("hardware.machine.firmware.exclude_object", MACHINE, BOOL, "firmware can cancel single objects mid-print; emit object markers")
        s("hardware.machine.firmware.arcs", MACHINE, BOOL, "firmware accepts G2/G3 arcs; fit arcs to curved paths")
        s("hardware.machine.firmware.arc_segment", MACHINE, LENGTH, "the length of the pieces the firmware cuts an arc into: no arc shorter than it is written; unset = not known")
        s("hardware.plate.first_layer.squish", MACHINE, LENGTH, "shrink the first layer's outline by this (the bed squashes it outward)")
        s("hardware.machine.motion.travel.speed", MACHINE, SPEED, "speed of non-printing moves")
        s("hardware.machine.motion.print.speed", MACHINE, SPEED, "the machine's fastest printing move (travel: hardware.machine.motion.travel.speed): hidden lines (infill, solid, the inner walls unless plan.mechanism.motion.inner_walls.speed sets their own, and the support's body unless plan.support.speed does) print at it unless the filament's melt rate caps them first")
        s("hardware.machine.motion.speed.max", MACHINE, SPEED, "the machine's top speed: the fastest an inner wall's own speed (plan.mechanism.motion.inner_walls.speed) may be; unset = the faster of its print and travel speeds")
        s("hardware.machine.motion.acceleration.max", MACHINE, ACCEL, "the machine's highest acceleration: the most an inner wall's own acceleration (plan.mechanism.motion.inner_walls.acceleration) may be; unset = the higher of its print and travel accelerations")
        s("hardware.machine.motion.print.acceleration", MACHINE, ACCEL, "acceleration when no feature sets one")
        s("hardware.machine.motion.travel.acceleration", MACHINE, ACCEL, "acceleration of non-printing moves")
        s("hardware.machine.motion.z.speed.max", MACHINE, SPEED, "fastest Z move, for time predictions; unset = the machine's model's")
        s("hardware.machine.motion.z.acceleration.max", MACHINE, ACCEL, "highest Z acceleration, for time predictions; unset = the machine's model's")
        s("hardware.machine.motion.z.step", MACHINE, LENGTH, "the smallest Z move the machine makes (its Z motor's step as configured: Klipper's rotation_distance / (full_steps_per_rotation x microsteps)): flat layers' tops are held to its multiples; unset = layers as planned")
        s("hardware.machine.motion.corner.speed", MACHINE, SPEED, "speed kept through a square corner, for time predictions; unset = the machine's model's")
        // ---- tool: one hotend
        s("hardware.tool.bore", TOOL, LENGTH, "nozzle bore")
        s("hardware.tool.layer.height.max", TOOL, LENGTH, "thickest layer this nozzle prints (bounds a purge tower's gap between visits, flat layers' layer height, and the layers that follow the surfaces)")
        s("hardware.tool.layer.height.min", TOOL, LENGTH, "thinnest layer this nozzle prints (bounds flat layers' layer height and the layers that follow the surfaces)")
        s("hardware.tool.head.nozzle.angle", TOOL, ANGLE, "the nozzle's cone: the angle of its side from horizontal, so a surface no steeper than it clears the cone (curved layers); unset = its machine model's toolhead's (hardware.model.<key>.toolhead.<key>.head.nozzle.angle)")
        s("hardware.tool.head.nozzle.height", TOOL, LENGTH, "how far the nozzle tip sits below the lowest other part of the loaded head (heater block, sock, duct, carriage): a curved band's whole rise must stay under it; unset = its machine model's toolhead's (hardware.model.<key>.toolhead.<key>.head.nozzle.height)")
        s("hardware.tool.head.size.x", TOOL, LENGTH, "the loaded head's size along the machine's X axis, seen from below")
        s("hardware.tool.head.size.y", TOOL, LENGTH, "the loaded head's size along the machine's Y axis, seen from below")
        s("hardware.tool.head.nozzle.x", TOOL, LENGTH, "the nozzle's position within the head along X: its distance from the head's edge on the machine's -X side")
        s("hardware.tool.head.nozzle.y", TOOL, LENGTH, "the nozzle's position within the head along Y: its distance from the head's edge on the machine's -Y side")
        s("hardware.tool.head.radius", TOOL, LENGTH, "the loaded head as a circle around the nozzle, its radius: one object at a time keeps objects this far apart where the head's outline is not known; unset = its machine model's toolhead's")
        s("hardware.tool.gantry.height", TOOL, LENGTH, "how far the gantry's rod sits above the nozzle tip: one object at a time keeps every object but the last below it; unset = its machine model's toolhead's")
        s("hardware.tool.lid.height", TOOL, LENGTH, "how far the machine's lid sits above the nozzle tip (with the gantry's height, what one object at a time needs known); unset = its machine model's toolhead's")
        s("hardware.tool.temperature.max", TOOL, TEMP, "hottest this tool's nozzle may be set (the machine maker's figure); above it plymeld warns")
        s("hardware.tool.extrude.section.max", TOOL, AREA, "the largest cross-section a move may extrude, filament pushed per mm of head motion times the filament's cross-section, as the firmware checks it (Klipper's max_extrude_cross_section): a restore spread over a path stays within it; unset = not known, and every restore stands still")
        s("hardware.tool.pressure_advance", TOOL, TIME, "pressure advance this tool prints with (seconds) unless its filament overrides it (hardware.filament.pressure_advance); unset = the machine's (hardware.machine.pressure_advance)")
        s("hardware.tool.calibrate.pressure_advance.max", TOOL, TIME, "the highest pressure advance this tool's filament path plausibly needs: the pressure-advance find plate tries values up to it; unset on a tool whose machine model's toolhead gives one (hardware.model.<key>.toolhead.<key>.calibrate.pressure_advance.max) = that", 1.0,
            "the top of the typical range in Klipper's pressure advance guide (klipper3d.org, Pressure_Advance: typical values 0.050 to 1.000, the high end usually only with a long tube to the nozzle)")
        s("hardware.tool.calibrate.pressure_advance.share", TOOL, FRACTION, "the share of a measured limit the pressure-advance plate keeps within, for both its limits: every line it lays (the base, the labels, the walls' slow and fast stretches) at no more than this share of the filament's measured maximum flow (hardware.filament.melt.flow.max), and every move at a wall's value at no more than this share of the extruder's highest filament speed (hardware.tool.extrude.speed.max)", 0.75,
            "the lines a plate is read by laid well inside the limits they were measured at, stricter than the general melt buffer (plan.mechanism.motion.melt.buffer)")
        s("hardware.tool.calibrate.pressure_advance.slow", TOOL, FRACTION, "the pressure-advance plate's slow speed (each wall's lead-in and tail) as a share of its fast speed (the wall's middle: the machine's print speed held to the plate's share of the filament's maximum flow), so every wall steps up and down by the same ratio; below 1, or the plate has no speed step to read and is refused", 0.6,
            "placeholder: the ratio of the plate's documented example speeds, 100 and 170 mm/s; not measured (how large a step reads best is not known)")
        s("hardware.tool.extrude.speed.max", TOOL, SPEED, "the extruder's highest filament speed (mm/s of filament) for a pressure-advance push before it slips or squirts: the pressure-advance plate keeps every move at a wall's value within its share of it (hardware.tool.calibrate.pressure_advance.share); unset = its machine model's toolhead's (hardware.model.<key>.toolhead.<key>.extrude.speed.max), else not known: the plate applies no push limit and says so")
        s("hardware.tool.calibrate.pressure_advance.min", TOOL, TIME, "the lowest value above 0 the pressure-advance find plate tries: its values run from the ceiling down to this, each a fixed ratio below the next, and 0", 0.01,
            "a hundredth of the default ceiling, so one find plate spans two orders of magnitude: a short filament path's values and a long tube's")
        // how the nozzle's temperature moves: a parked tool's temperature and its reheat before the next pickup (ToolHeat)
        s("hardware.tool.heat.rate", TOOL, Kind.TEMP_RATE, "how fast the heater raises this tool's nozzle once it is heating (the reheat takes heat.lag plus the rise over this); unset = its machine model's toolhead's (hardware.model.<key>.toolhead.<key>.heat.rate); `plymeld printer heat` measures it")
        s("hardware.tool.heat.lag", TOOL, TIME, "the time a reheat takes beyond its rise at heat.rate: the heater's start and its settling at the target; unset = its machine model's toolhead's (hardware.model.<key>.toolhead.<key>.heat.lag)")
        s("hardware.tool.heat.loss", TOOL, Kind.SHARE_RATE, "how fast this tool's nozzle cools with the heater off: the share of its temperature above the room (hardware.machine.room.temperature) it loses each second; it picks a parked tool's temperature, never when its reheat starts; unset = its machine model's toolhead's (hardware.model.<key>.toolhead.<key>.heat.loss); `plymeld printer heat` measures it")
        // ---- material: the plastic
        s("hardware.filament.diameter", MATERIAL, LENGTH, "filament diameter")
        s("hardware.filament.density", MATERIAL, Kind.DENSITY, "filament density (mass per volume): the decisions compare material by mass with it; unset = by volume, and the decision says so")
        s("hardware.filament.bed.temperature.print", MATERIAL, TEMP, "bed temperature after the first layer")
        s("hardware.filament.bed.temperature.first_layer", MATERIAL, TEMP, "bed temperature for the first layer")
        s("hardware.filament.cooling.slowdown.enabled", MATERIAL, BOOL, "slow down layers that would print faster than the minimum layer time")
        s("hardware.filament.cooling.layer.time.min", MATERIAL, TIME, "a layer should take at least this long, so it cools")
        s("hardware.filament.cooling.speed.min", MATERIAL, SPEED, "never slow below this for layer cooling")
        s("hardware.filament.cooling.fan_off_layers", MATERIAL, COUNT, "part fan stays off for this many first layers")
        s("hardware.filament.cooling.fan", MATERIAL, FRACTION, "part fan speed once it is on, a share of its full speed")
        // ---- spool: one physical reel
        s("hardware.filament.color", SPOOL, TEXT, "filament color as #RRGGBB")
        // ---- material x tool: values that depend on both the plastic and the hotend
        s("hardware.filament.temperature.print", MATERIAL_TOOL, TEMP, "nozzle temperature after the first layer")
        s("hardware.filament.temperature.first_layer", MATERIAL_TOOL, TEMP, "nozzle temperature for the first layer")
        s("hardware.filament.temperature.min", MATERIAL_TOOL, TEMP, "lowest nozzle temperature the filament is meant to print at (the spool's label); below it plymeld warns")
        s("hardware.filament.temperature.max", MATERIAL_TOOL, TEMP, "highest nozzle temperature the filament is meant to print at (the spool's label); above it plymeld warns")
        s("hardware.filament.flow", MATERIAL_TOOL, FRACTION, "extrusion multiplier")
        s("hardware.filament.pressure_advance", MATERIAL_TOOL, TIME, "pressure advance for this filament in this tool (seconds), overriding the tool's (hardware.tool.pressure_advance); written when its tool starts printing")
        s("hardware.filament.melt.flow.max", MATERIAL_TOOL, FLOW, "fastest the hotend can melt this plastic; every move is capped to it")
        s("hardware.filament.bridge.span.max", MATERIAL_TOOL, LENGTH, "the longest span this filament bridges cleanly between two anchors (mm): a bridge longer than this needs support under its middle")
        s("hardware.filament.overhang.share", MATERIAL_TOOL, FRACTION, "how far this filament's outer wall line may hang past the line below and hold, as a share of the line's width, cooled as it prints in this tool; the flattest face that holds follows from each layer's height (flatter faces get support, with support on, and count as unsupported in planning)")
        s("hardware.filament.overhang.fan", MATERIAL_TOOL, FRACTION, "part fan (a share of its full speed) while a line hangs past the one below: the cooling hardware.filament.overhang.share holds at; the fan returns to the layer's own after")
        s("hardware.filament.overhang.speed", MATERIAL_TOOL, SPEED, "fastest a line that hangs past the one below prints: the speed hardware.filament.overhang.share holds at; unset = not known (only the slow-down graded toward the bridge speed)")
        s("hardware.filament.retract.length", MATERIAL_TOOL, LENGTH, "filament pulled back before a travel")
        s("hardware.filament.retract.speed", MATERIAL_TOOL, SPEED, "retraction speed")
        s("hardware.filament.retract.return.speed", MATERIAL_TOOL, SPEED, "speed pushing filament back after a travel")
        s("hardware.filament.retract.return.distance", MATERIAL_TOOL, LENGTH, "the push back after a travel spread over the path's first this many mm, as the head moves, not standing still at its start; as much as the tool's extrude.section.max allows over them, the rest standing still first; unset = all standing still")
        s("hardware.filament.retract.coast.distance", MATERIAL_TOOL, LENGTH, "the last this many mm of a path before a retraction laid with no filament pushed, the pressure in the nozzle laying them; a path no longer than this is laid whole; unset = none")
        s("hardware.filament.retract.travel.min", MATERIAL_TOOL, LENGTH, "travels shorter than this do not retract")
        // a short hop: no default (unset = none); nothing has measured one (a retraction calibration plate would)
        s("hardware.filament.retract.short.travel.max", MATERIAL_TOOL, LENGTH, "a retracted travel no longer than this along its route is a short hop: it retracts retract.short.length, lifts retract.short.z_hop and wipes as retract.short.wipe.enabled says (each the filament's own where unset); not a tool change's travel, a layer's first, or one into a path printed exactly as given; unset = none")
        s("hardware.filament.retract.short.length", MATERIAL_TOOL, LENGTH, "filament pulled back before a short hop and pushed back after it, above 0 and at most retract.length; unset = retract.length")
        s("hardware.filament.retract.short.z_hop", MATERIAL_TOOL, LENGTH, "lift the nozzle this much for a short hop; unset = retract.z_hop")
        s("hardware.filament.retract.short.wipe.enabled", MATERIAL_TOOL, BOOL, "wipe along the path while retracting for a short hop; unset = retract.wipe.enabled")
        // the lift goes with the retraction (it was the plan's hardware.filament.retract.z_hop, a tool setting)
        s("hardware.filament.retract.z_hop", MATERIAL_TOOL, LENGTH, "lift the nozzle this much for a travel that retracts")
        s("hardware.filament.retract.return.inside", MATERIAL_TOOL, BOOL, "an outer wall's restore after a retracted travel a line inside its start, then onto the start with nothing pushed")
        s("hardware.filament.retract.wipe.inward", MATERIAL_TOOL, BOOL, "a wall loop's wipe a line inside it, then back along it, the whole retraction spread over it")
        s("hardware.filament.retract.wipe.enabled", MATERIAL_TOOL, BOOL, "wipe the nozzle along the path while retracting")
        s("hardware.filament.retract.wipe.distance", MATERIAL_TOOL, LENGTH, "length of the wipe")
        s("hardware.filament.retract.wipe.speed", MATERIAL_TOOL, SPEED, "speed of the wipe")
        s("hardware.filament.retract.wipe.retract_before", MATERIAL_TOOL, FRACTION, "share of the retraction done before the wipe starts")
        // the restart after a retraction: how far the line runs thin before the flow is back
        s("hardware.filament.retract.restart_lag", MATERIAL_TOOL, LENGTH,
            "how far a line prints starved after a retraction before the flow is back (the restart measure, restart_starved: this length per visible path started after a retraction)",
            5.0, "placeholder: the band after the seam on a photographed base read 20-30 mm with a scarf's thin start on top of the restart; a plain restart's starved length is shorter; not measured — a restart coupon would")
        // ---- intent: what the user wants from the print (overridable per object/part)
        s("job.priorities", INTENT, TEXT,
            "non-negative weight per goal (quality, accuracy, speed, material, strength, reliability), any total, e.g. quality=10,speed=3,strength=5,material=1; and per measure, its share of its goal relative to the goal's other measures (default 1, e.g. layer_lines=4)",
            "quality=1,accuracy=1,speed=1,material=1,strength=1,reliability=1",
            "equal weights: the earlier 5/2/0/1 were made-up values (use whatever makes sense); set per intent or object")
        s("method.search.pose.shortlist_margin", INTENT, FRACTION,
            "the first look at every pose (one plan each: flat layers at the baseline's height) shortlists the poses searched in full: the as-given pose and those scoring within this of the best there, PER UNIT OF WEIGHT in effect (as keep_margin); a pose left out is not searched; unset = every pose searched",
            0.1, "placeholder: on the bundled test models (3DBenchy, the overhang and bridge coupon, the test plate, the hole block) under six weightings, the pose the full search chose sits at most 0.068 per unit of weight from the first look's best (the coupon); 0.1 keeps every one of those choices")
        s("method.search.pose.keep_margin", INTENT, FRACTION,
            "the model's own orientation has standing: another pose must beat the as-given pose's best candidate by more than this score PER UNIT OF WEIGHT in effect (the score gap divided by the sum of the goal weights the decision measures, so the margin means the same at any total: a weight is a share) to turn the model",
            0.1, "placeholder: a tenth of a point per unit of weight, about a 10 % difference on one fully weighted measure")
        // the visibility map: how much a face counts toward quality's measures by how much it is seen on the finished
        // print. The underside share is MEASURED (the seam plate); the bed and turned-away shares are PLACEHOLDERS
        // (plymeld's choice), and the plan names them among its stand-ins
        s("method.quality.visibility.under", INTENT, FRACTION,
            "how much a face seen only from below counts toward quality's measures (surface_step, layer_lines, unsupported_area, support.interface): a horizontal underside counts this share, a face leaning a little below level nearly in full (1 - (1 - underside) x its downward lean); the visibility map every quality measure is weighted by",
            1.0, "measured: a seam plate (`plymeld calibrate seams`) printed in PLA and graded by eye from the front (the plate's shares are the shipped defaults); one plate, one filament, grades in whole steps (hidden, faint, plain, glaring). A point seam on a face leaning out 30 degrees read as plain as one on a vertical wall, one leaning out 45 degrees plainer, so an underside counts in full (the share is never above 1; the extra roughness of a leaning face is the overhang's)")
        s("method.quality.visibility.bed", INTENT, FRACTION,
            "how much a face standing on the bed (the first layer's contact faces) counts toward quality's measures: the visibility map every quality measure is weighted by",
            0.0, "placeholder: the print stands on it; not measured")
        s("method.quality.visibility.away", INTENT, FRACTION,
            "how much a face turned squarely away from where the print is looked at from (plan.view_from) counts toward quality's measures; a face turned part way counts between this and 1 by how squarely it faces away; nothing with plan.view_from = all_around. Not a seam's: its viewing directions are weighed by quadrant (method.quality.visibility.quadrant.*)",
            0.25, "placeholder, not measured: how much a print's back counts is a preference, which no plate reads. Held equal to the seam measure's corner share until the corner share was measured; no longer linked, the value kept (0.25, plymeld's choice then)")
        // a seam's viewing directions weighed by the quadrant they look from: 90-degree quadrants (front, right,
        // back, left), front 8, left and right 2 each, back 1; with no side given, every side alike
        for ((side, w) in listOf("front" to 8.0, "left" to 2.0, "right" to 2.0, "back" to 1.0))
            s("method.quality.visibility.quadrant.$side", INTENT, FRACTION,
                "the least-visible seam (the seam placement and the seam measure): how much the sampled viewing directions from the $side quadrant count, the 90 degrees around the print's $side as seen from plan.view_from (front = the viewer's side; a direction on a quadrant's edge counts the mean of the two); the most-seen open wall reads 1 (with the bundled weights, one facing the viewer squarely). With plan.view_from all_around or above every direction counts alike. Seams only: the other quality measures weigh a face turned away by method.quality.visibility.away",
                w, "front 8, left and right 2 each, back 1")
        // what hides a seam nearby (plymeld.core.decide.Exposure): the least-visible placement accounts for nearby geometry,
        // sampled from a spread of horizontal and vertical angles rather than by a heavy visibility computation.
        // PLACEHOLDERS: coarse enough to stay cheap, not tuned against a print
        s("method.quality.visibility.sample.azimuths", INTENT, COUNT,
            "how many viewing directions around the print a seam's point is sampled from (evenly spaced), for what hides it nearby: the seam placement and the seam measure",
            16, "placeholder: every 22.5 degrees; not tuned")
        s("method.quality.visibility.sample.elevations", INTENT, COUNT,
            "how many heights each viewing direction is sampled at, evenly from level up to method.quality.visibility.sample.elevation.max (1 = level only)",
            3, "placeholder: level, halfway, and the highest; not tuned")
        s("method.quality.visibility.sample.elevation.max", INTENT, ANGLE,
            "the highest viewing direction sampled above level for what hides a seam nearby",
            60.0, "placeholder: a print looked at from a little above eye level down to a desk; not measured")
        s("method.quality.visibility.sample.reach", INTENT, LENGTH,
            "how far from a seam's point a viewing ray is followed for material that hides it (0 = nothing hides it: every wall open)",
            20.0, "placeholder: nearby geometry only, to stay cheap; not measured")
        s("method.quality.visibility.sample.cell", INTENT, LENGTH,
            "the grid each layer's outline is read on when following a viewing ray (one step of the ray)",
            0.25, "placeholder: about half a line width; not tuned")
        s("method.quality.visibility.show_through", INTENT, LENGTH,
            "how deep behind a visible surface a seam still shows through it: a seam whose viewing ray meets only material it leaves within this distance counts 1 - that distance / this (a bead's bulge behind a thin wall pushes the wall out); 0 = any material hides a seam",
            2.0, "placeholder: not measured")
        // the stair-step measure (surface_step): each face's terrace edges per mm x each edge's depth
        // to this power. PLACEHOLDER: how fast a shallower edge fades from view is not measured
        s("method.quality.stair_step.depth_power", INTENT, FRACTION,
            "the stair-step measure (surface_step): each face's terrace edges per mm (the sine of its angle to its layer / the layer's height) x each edge's depth to this power: 2 = an edge half as deep counts a quarter, so thinner layers score better while a face that follows its layer (a curved island's cap) shows few edges; 1 = depth and spacing trade evenly (the layer height no longer matters); the measure is in mm to this power less one",
            2.0, "placeholder (edges x depth squared): how fast a shallower terrace edge fades from view is not measured; a graded plate of domes in flat and curved layers at several heights would read it")
        s("method.quality.seam.scarf_share", INTENT, FRACTION,
            "the seam measure (seam_scar): a scarf seam's blemish as a share of a point seam's (one line width squared), whatever the scarf's length: the joint spread over the length, not a line that long",
            0.0, "measured: a seam plate (`plymeld calibrate seams`) printed in PLA and graded by eye from the front (the plate's shares are the shipped defaults); one plate, one filament, grades in whole steps (hidden, faint, plain, glaring). Scarf seams read hidden on a round wall and on a flat face, where point seams on the same walls read plain and faint")
        s("method.quality.seam.corner_share", INTENT, FRACTION,
            "the seam measure (seam_scar): a point seam tucked into a corner (a turn of at least plan.technique.corner_seam.corner_angle) as a share of a point seam on a smooth wall",
            0.0, "measured: a seam plate (`plymeld calibrate seams`) printed in PLA and graded by eye from the front (the plate's shares are the shipped defaults); one plate, one filament, grades in whole steps (hidden, faint, plain, glaring). A point seam in a 90 degree corner read hidden, where one in the middle of a flat face read faint")
        // the bond between layers as the strength goal measures it (bond.strength): the weakest bond's area times a
        // factor for how it was laid. PLACEHOLDERS: not measured
        s("method.strength.bond.fan_loss", INTENT, FRACTION,
            "how much of the bond between layers a full part fan costs, against no fan, the loss growing with the fan's share: the bond factor's fan term is 1 - fan_loss x fan",
            0.3, "placeholder: part cooling weakens the bond between layers (widely reported for FDM, magnitude varies); not measured here")
        s("method.strength.bond.temperature_gain", INTENT, FRACTION,
            "how much the bond between layers gains for each 10 C the nozzle runs above the filament's print temperature (and loses below it): the bond factor's temperature term is 1 + temperature_gain x (nozzle - print temperature) / 10 C",
            0.1, "placeholder: a hotter nozzle bonds better (widely reported for FDM, magnitude varies); not measured here")
        s("method.strength.bond.cooling_loss", INTENT, FRACTION,
            "how much of the bond between layers is lost when the layer below has cooled for bond.cooling_time or longer before the next goes on: the bond factor's cooling term is 1 - cooling_loss x min(1, the layer time / cooling_time)",
            0.2, "placeholder: a layer laid on a colder one bonds less; not measured here")
        s("method.strength.bond.cooling_time", INTENT, TIME,
            "the layer time after which the layer below counts as fully cooled for the bond (bond.cooling_loss)",
            10.0, "placeholder; not measured here")
        s("method.strength.bond.enough_area", INTENT, AREA,
            "a weakest bond between layers this large (after the bond factor) counts as strong enough: bond.strength gains nothing above it, so cooling is given up for the bond only on objects whose thinnest section is smaller",
            50.0, "placeholder: without it the plan traded cooling for bond strength on every object under equal weights, a 10 x 10 mm block included; not measured here")
        s("method.search.time.max", INTENT, TIME,
            "how long the search for how to build (poses, techniques) may run, wall-clock, before it settles on its best plan so far; unset = no limit: the search is capped by the work it does (method.search.finalists.max, layer.heights, settle_rounds), so the same input gives the same plan on any machine. A search this cuts short says so, and may choose another plan on another machine or run")
        s("method.search.finalists.max", INTENT, COUNT,
            "how many of the best candidates by the quick estimates are at most sliced and predicted in full before one is chosen (the baseline beside them); also how many sets of techniques the search keeps per layer height, and the rank a pose's best possible score is held to before its estimates. 2 is the least that allows a comparison: under 2 none is sliced and the quick estimates decide",
            3, "plymeld's choice of search effort: each finalist costs one full slice of the object; not measured against other counts")
        s("method.search.finalists.early_stop", INTENT, BOOL,
            "whether a finalist is left unsliced once it is not expected to win: with two predicted, the next is sliced only if its quick score is within the largest correction seen so far (how far a predicted finalist's full score was from its quick one) of the best full score; a rule of thumb, not a guarantee; false = every finalist is sliced",
            true, "plymeld's choice of search effort: a full slice is the search's most expensive step; the rule has no number of its own, it reads how far the quick scores were off in this run")
        s("method.search.layer.heights", INTENT, COUNT,
            "how many layer heights of flat layers (one height throughout) the search tries per pose across the tool's range (its thinnest to thickest layer), coarse to fine: the range's ends and the baseline (else the middle) in every pose, then, round by round, the midpoint of the interval next to the leading candidate that could still win; unset = the layer height as set")
        s("method.search.settle_rounds", INTENT, COUNT,
            "how many refinement rounds of layer height in a row may leave the winner as it was before the search stops there; 0 = rounds go on until nothing could win, the time limit, or method.search.layer.heights",
            2, "search effort only")
        s("method.search.log.enabled", INTENT, BOOL,
            "whether every technique decision appends one line (date, model, stop reason, time, rounds) to the search log, so how often the search short-circuits is counted over real use",
            true, "keep a log of how often the short-circuited path is taken; whether a satisfaction threshold is needed is read off it")
        s("method.search.log.file", INTENT, TEXT,
            "the search log's file; empty = search.log in plymeld's state folder; a leading ~/ is the user's home directory; made with its directories when missing",
            "", "plymeld's state folder, the system's place for a log a program keeps for itself (was ~/.cache/plymeld/search.log); point it elsewhere, or switch the log off")
        s("method.search.zero_scale", INTENT, TEXT,
            "reference scales for scoring a count whose baseline value is 0, as metric=value in the metric's unit (e.g. unsupported_area=500); unset = derived from the model")
        s("method.search.baseline.layer.height_share", INTENT, FRACTION,
            "the baseline every decision's differences are measured against: flat layers of one height, this share of the nozzle diameter of the tool that prints the object (its own filament's tool); each measure's scale is its value for that baseline",
            0.5, "flat layers at 50 % of the nozzle diameter (0.20 mm for a 0.4 mm nozzle)")
        s("plan.technique.flat.layer.height", INTENT, LENGTH, "layer height")
        s("plan.mechanism.adhesion.first_layer.height", INTENT, LENGTH, "first layer height")
        s("plan.technique.flat.step.max", INTENT, LENGTH,
            "flat layers following the surfaces (what adaptive layers were): the deepest stair-step a layer may leave on a sloped face; unset = the layer height (plan.technique.flat.layer.height)")
        s("plan.technique.flat.core.layers", INTENT, COUNT,
            "the hidden core in thicker layers: every this many layers, the sparse infill the layers share is laid once on the last of them, the layers' height thick; 1 = off; bundled: as many layers as fit the tool's thickest layer")
        s("plan.technique.flat.height_ratio", INTENT, FRACTION,
            "the transition between layer heights: no layer after the first more than this much thicker than the one below it, and the layers before a band whose layers start thinner stepping down by about this much each; 0 = no limit (the bundled 1.5 is a placeholder)")
        s("method.slicing.tolerance", INTENT, LENGTH, "outline simplification tolerance; variable-width walls: how much narrower (a side) than a wall loop needs an area may be where the loop joins pieces of itself across it")
        s("method.slicing.close_gaps", INTENT, LENGTH, "close gaps in slices narrower than twice this")
        s("plan.layer.walls.count", INTENT, COUNT, "wall loops")
        s("plan.layer.walls.style", INTENT, CHOICE, "wall style: fixed_width (loops of one width) or variable_width (loops only where they fit, variable-width center lines in thin areas); another slicer's file says classic or arachne",
            "classic", "a file from another slicer without the key: fixed-width walls, what plymeld always did")
        s("plan.layer.walls.line.width.min", INTENT, LENGTH, "variable-width walls: narrowest line a thin area's center line is printed at; between walls (not at the model's surface) a leftover gets a line only where it is at least this less what the line may reach into the walls on each side (plan.layer.infill.wall_overlap of this width, at least the bead's rounded flank, layer height x (1 - pi/4)), a thinner one left empty rather than overlapped (min_bead_width); with either wall style, also the narrowest line that fills what a solid fill's lines leave bare")
        s("plan.layer.walls.line.width.max", INTENT, LENGTH, "variable-width walls: widest a wall line may be: a thin area's single line, and each of the lines an area too narrow for all the walls is shared among, is laid no wider (the number of lines across a place follows its width, every line between line.width.min and this, as near the set widths as can be); at least twice line.width.min, so one line can become two; unset = twice the inner wall's width, and at least twice line.width.min; with either wall style, also the widest line that fills what a solid fill's lines leave bare, and the widest a hidden line swells to over such a place")
        s("plan.layer.walls.feature.min", INTENT, LENGTH, "variable-width walls: thinnest area at the model's surface that still gets a center line; where an area is narrower, however short the stretch, no line is laid (min_feature_size); with either wall style, a place a solid fill's lines leave bare is filled where it is wider than this and the slicing tolerance a side")
        s("plan.layer.walls.length_factor.min", INTENT, FRACTION, "variable-width walls: an open center line shorter than this times its narrowest width is dropped; in an area too narrow for all its walls, a middle line shorter than this times its width is not laid, the loop round it widening to fill its place (min_length_factor); with either wall style, also the lines that fill what a solid fill's lines leave bare",
            0.0, "a profile without min_length_factor applies no such filter: 0 = off, not a chosen value")
        s("plan.layer.walls.transition_length", INTENT, LENGTH, "variable-width walls: center lines stay continuous through thinner stretches and pinches up to this long, and a wall loop's piece shorter than this gives way to the center line running through it; in an area too narrow for all its walls, a stretch with a line count of its own shorter than this takes its neighbors' count, and where the count rises to an odd number the middle line starting there is laid as it is within this of the change, the lines beside it giving way to it (wall_transition_length); with either wall style, the lines that fill what a solid fill's lines leave bare stay continuous as center lines do")
        s("plan.layer.walls.corner.angle.min", INTENT, ANGLE, "variable-width walls: the sharpest corner a wall loop is laid out into. Where the outline shrunk to a loop's middle turns sharper than 60 deg at one of the outline's corners (a side curving away from the corner, an acute corner), the loop is still laid into the corner, no nearer the outline than its place, down to a corner of this angle; sharper, the loop is cut across the corner and the tip it leaves is laid as a line of its own, its two ends at the corner. 60 or more: every such corner cut across (read only with variable_width)",
            30.0, "placeholder: half the 60 deg past which a loop's corner is otherwise cut across; loops laid into corners down to 10 deg ran along bands narrowing past their ends; not measured")
        s("plan.layer.walls.corner.turn.min", INTENT, ANGLE, "variable-width walls: how far the outline must turn in all, within the tip a loop is laid out into past a 60 deg corner (plan.layer.walls.corner.angle.min), for the tip to be a corner of the outline and laid as part of the loop; where a side curving near the corner stops the tip short of it, a corner within half the loop's spacing past the tip's end counts too where the outline itself turns that far there; a band narrowing past the loop's end turns less, and the line along the band lays it (read only with variable_width)",
            60.0, "placeholder: a corner of 120 deg or sharper counts, where a band's side turns by a few degrees; not measured")
        s("plan.layer.walls.outer.line.width", INTENT, LENGTH, "outer wall line width")
        s("plan.layer.walls.inner.line.width", INTENT, LENGTH, "inner wall line width")
        s("plan.layer.walls.order", INTENT, CHOICE, "the order each contour's walls are laid in: outer_first, inner_first, or inner_outer_inner",
            "inner_outer_inner", "a layer's first line, its un-retraction and the travel's arrival land on hidden walls, not on the visible face, and the outer wall is still laid free (inner_first where there are fewer than three walls or the outer wall overhangs)")
        s("plan.seam", INTENT, CHOICE, "where wall loops start, a scarf seam's too (locked, or decided): corners (at a corner when the loop has one, inside corners first, each layer's seam nearest the one below), back (the back-most point) or least_visible (the point the seam measure counts least: its visibility, from the sampled viewing directions weighed by the quadrant they look from (method.quality.visibility.quadrant.*, around plan.view_from) and what hides it nearby (the object's other parts included), or an underside, times method.quality.seam.corner_share in a corner; ties to the point the viewer sees least first (a turned-away face before a front corner), then to a corner, then to the seam below, then the back); either way never on an edge hanging over the layer below when the loop has another place")
        s("plan.view_from", INTENT, CHOICE,
            "where the finished print is looked at from, for quality's measures (the visibility map): all_around (no face counts as turned away), front, back, left, right, above: the model's own sides as given (front = its small-y side, the side toward the printer's door when it prints as given), turned with whatever pose the plan gives it; a face turned away from the viewer counts method.quality.visibility.away by how squarely it faces away; a seam's viewing directions count by the quadrant they look from (method.quality.visibility.quadrant.*: front, left, right, back as the viewer sees them; alike with all_around or above); per object plan.object.<key>.view_from",
            "front", "most prints have a front, the side they are modeled facing: looked at from all around, a plain round wall's seams stayed in line wherever a feature first put them, up the front face too; a model with no front of its own sets all_around (plymeld's choice)")
        s("plan.technique.corner_seam.corner_angle", INTENT, ANGLE, "the smallest turn of a wall loop that counts as a corner for its seam")
        s("plan.technique.scarf_seam.where", INTENT, CHOICE, "scarf seams on outer walls (the loop starts thin and low, rising to the layer over plan.technique.scarf_seam.length, and ends re-printing that stretch thinning to nothing): none (plan.technique.scarf_seam.enabled false), smooth (only loops whose seam does not land on a corner: with plan.seam = corners, the loops with no corner), all; a seam another part covers as plan.technique.scarf_seam.covered says")
        s("plan.technique.scarf_seam.covered", INTENT, CHOICE, "what an outer wall gets where its seam is covered (pressed against another part of the object, within one line width of it, so hidden): point (a point seam: no ramp, no closing pass) or scarf (a scarf seam there too)")
        s("plan.technique.scarf_seam.length", INTENT, LENGTH, "how long a scarf seam's ramp is (at most half the loop)")
        s("plan.technique.scarf_seam.start", INTENT, FRACTION, "a scarf ramp's starting thickness, as a share of the layer")
        s("plan.technique.scarf_seam.speed", INTENT, SPEED, "a scarf seam's ramp and its closing pass no faster than this")
        s("plan.technique.scarf_seam.step", INTENT, LENGTH, "a scarf ramp's longest step")
        s("plan.technique.scarf_seam.flow", INTENT, FRACTION, "a scarf seam's ramp and its closing pass laid with this times their plastic")
        s("plan.mechanism.adhesion.first_layer.line.width", INTENT, LENGTH, "line width on the first layer")
        s("plan.layer.top.under_parts", INTENT, BOOL, "a top surface that is mostly exposed runs under the OTHER parts standing on it (not under its own part rising further): its pattern unbroken, the top shell solid under those footprints too; objects of several parts only",
            true, "the top surface in the same pattern as with nothing printed on top of it")
        s("plan.faces.sloped_top.z_antialiasing", INTENT, BOOL, "the sloped tops' surface technique is Z anti-aliasing (plan.faces.sloped_top.technique = \"z_antialiasing\"), flat layers only: where the object's top (all its parts together) lies within a layer, that layer's lines are lowered onto it with as much less plastic (never thinner than the thinnest layer of any tool its parts print with), and the layer reaches out to where the top is that thin above its bottom, so a slope keeps no stair step of a whole layer",
            false, "built opt-in, off until a print decides it")
        s("plan.layer.top.thickness", INTENT, LENGTH, "solid shell thickness under a top surface (the number of layers follows from the layer heights)")
        s("plan.layer.bottom.thickness", INTENT, LENGTH, "solid shell thickness over a bottom surface (the number of layers follows from the layer heights)")
        s("plan.layer.infill.density", INTENT, FRACTION, "sparse infill density")
        s("plan.layer.infill.pattern", INTENT, CHOICE, "sparse infill pattern")
        s("plan.layer.top.pattern", INTENT, CHOICE, "top surface pattern: line patterns (monotonic or rectilinear, one pattern: lines laid in one monotonic sweep, as every solid fill of lines is, internal solid too), concentric-outside-in, concentric-inside-out (its arcs, where a full circle does not fit, laid back and forth, one stretch of the surface before the next), or archimedeanchords",
            "monotonic", "files from slicers without the key; the line pattern plymeld always used")
        s("plan.layer.bottom.pattern", INTENT, CHOICE, "bottom surface pattern: line patterns (monotonic or rectilinear, one pattern: lines laid in one monotonic sweep, as every solid fill of lines is, internal solid too), concentric-outside-in, concentric-inside-out (its arcs, where a full circle does not fit, laid back and forth, one stretch of the surface before the next), or archimedeanchords",
            "monotonic", "files from slicers without the key; the line pattern plymeld always used")
        s("plan.layer.infill.area.min", INTENT, Kind.AREA, "a sparse infill piece smaller than this is printed as internal solid infill instead",
            0.0, "files from slicers without the key: off, as plymeld always printed them")
        s("plan.layer.infill.narrow.cells", INTENT, FRACTION, "a sparse piece narrower than this many cells of its pattern (the spacing of one family of lines) is narrow: the pattern cannot form there",
            1.0, "plymeld's rule: a pattern needs about one of its cells to form; an option")
        s("plan.layer.infill.narrow.fill", INTENT, CHOICE, "what a narrow sparse piece gets: loop (one loop at bead contact inside its walls) or solid",
            "loop", "keep things sparse by default, solid as an option")
        s("plan.layer.infill.line.width", INTENT, LENGTH, "sparse infill line width")
        s("plan.layer.solid.line.width", INTENT, LENGTH, "internal solid infill line width (internal solid is laid in lines, in one monotonic sweep, as a top's or bottom's lines are)")
        s("plan.layer.top.line.width", INTENT, LENGTH, "top surface line width")
        s("plan.layer.infill.angle", INTENT, ANGLE, "infill line direction")
        s("plan.layer.infill.chord_tolerance", INTENT, LENGTH, "curved infill chord tolerance")
        s("plan.layer.infill.wall_overlap", INTENT, FRACTION, "how far infill reaches into the walls, as a share of its width; a thin area's center line ending against a wall loop's turn reaches in as far, and a leftover between walls gets the narrowest line only where that line reaches into them no further than this share of its width a side; a concentric-inside-out ring narrowed along a wall reaches into it this share of its own width, and at half a line over the ring inside it by up to this share")
        s("plan.layer.infill.anchor_length.max", INTENT, LENGTH, "longest walk along the boundary that joins two infill lines: another slicer's (investigation); unset = plymeld's rule, three line spacings")
        // speeds: visible lines are capped by a speed of their own,
        // hidden ones print at the machine's fastest move; every move is capped by the melt rate
        s("plan.mechanism.motion.visible.speed", INTENT, SPEED, "speed of visible lines: outer walls, top and bottom surfaces")
        s("plan.mechanism.motion.speed.max", INTENT, SPEED, "the fastest any line prints, whatever its own speed; unset = no cap")
        s("plan.mechanism.motion.speed.factor", INTENT, FRACTION, "every printing speed plymeld decides, times this (travels and retractions as they are; above 100 % never past the machine's printing speed)")
        s("plan.mechanism.motion.acceleration.max", INTENT, ACCEL, "the most any line accelerates, whatever its own acceleration; unset = no cap")
        s("plan.mechanism.motion.inner_walls.speed", INTENT, SPEED, "speed of inner walls: every wall but the outer one, whose ripple may show through it; unset (an imported profile without one) = the hidden lines' (hardware.machine.motion.print.speed)")
        s("plan.mechanism.motion.inner_walls.acceleration", INTENT, ACCEL, "acceleration of inner walls; unset (an imported profile without one) = the machine's printing acceleration (hardware.machine.motion.print.acceleration)")
        s("plan.mechanism.cooling.slowdown.style", INTENT, CHOICE, "how a layer is slowed to its minimum layer time: hidden_first (the hidden lines first, the visible only for the rest) or even (every line by one factor)",
            "hidden_first", "plymeld's rule (a gap found reviewing a slice): a visible line's speed changing layer to layer shows as bands; a hidden line's does not")
        s("plan.mechanism.cooling.dwell.enabled", INTENT, BOOL, "a layer still short of its minimum layer time at the minimum speed: the head waits out the rest (true) or not",
            true, "a lift dwell by default")
        s("plan.mechanism.cooling.dwell.style", INTENT, CHOICE, "how the head waits: lift (straight up where the layer ended) or park (beside the layer)",
            "lift", "'lift head (lower bed). Keeps distance from the model and might reduce stringing/ooze'")
        s("plan.mechanism.cooling.dwell.lift", INTENT, LENGTH, "how far the head rises for a lift dwell",
            5.0, "'5mm default is fine' (plymeld's figure, accepted)")
        s("plan.mechanism.motion.first_layer.speed", INTENT, SPEED, "speed of everything on the first layer (adhesion)")
        s("plan.mechanism.motion.bridge.speed", INTENT, SPEED, "bridge speed; a wall line slows toward it as more of it hangs over air")
        s("plan.mechanism.motion.melt.buffer", INTENT, FRACTION, "the share of the filament's maximum flow kept unused: every move's flow is capped at the maximum flow less this share")
        s("plan.technique.ironing.speed", INTENT, SPEED, "ironing speed")
        s("plan.mechanism.motion.visible.acceleration", INTENT, ACCEL, "acceleration of visible lines (outer walls, top and bottom surfaces); inner walls have their own (plan.mechanism.motion.inner_walls.acceleration), the rest print at the machine's printing acceleration")
        s("plan.mechanism.motion.detour.margin", INTENT, LENGTH, "avoid_crossing: how far outside an island's outer wall a detour runs (beyond the wall's center line plus half its width)",
            1.0, "a placeholder ('hard-code good default sub options for now'); a setting with provenance")
        s("plan.mechanism.motion.detour.ratio.max", INTENT, FRACTION, "avoid_crossing: a detour longer than this many times the straight travel plus detour.extra.max is not taken",
            2.0, "a placeholder")
        s("plan.mechanism.motion.detour.extra.max", INTENT, LENGTH, "avoid_crossing: the length added to detour.ratio.max times the straight travel that a detour may still have",
            20.0, "a placeholder")
        s("plan.mechanism.motion.detour.speck.ratio.max", INTENT, FRACTION, "avoid_crossing: a travel to or from an outer-wall speck routed along the wall it lines (where combing finds no way inside) is not taken when longer than this many times the straight travel plus detour.speck.extra.max; such a route runs over printed wall, so it may be longer than other detours",
            5.0, "5 x the straight travel + 50 mm (travel at the machine's speed: 100 mm is about 0.2 s at 600 mm/s)")
        s("plan.mechanism.motion.detour.speck.extra.max", INTENT, LENGTH, "avoid_crossing: the length added to detour.speck.ratio.max times the straight travel that a route along the wall to or from a speck may still have",
            50.0, "plymeld's choice")
        s("plan.mechanism.motion.detour.inset", INTENT, LENGTH, "avoid_crossing: how far inside an island's outer wall (its center line) a travel within the island runs, so it stays over the island's own walls and fill; unset = the widest outer wall's line width on the layer (plymeld's choice: over the inner walls, clear of the outer one)")
        s("plan.mechanism.motion.avoid_crossing", INTENT, BOOL, "travels go around the layer's other islands (their outer walls' convex hulls, detour.margin outside the wall) rather than straight over them, so a string lies over nothing, and a travel within one island stays inside it (detour.inset inside its outer walls: never out over an edge or across a notch in its outline;); a travel to or from an outer-wall speck that no route inside reaches runs along the outer wall the speck lines, retracting as usual, within detour.speck.ratio.max and detour.speck.extra.max (straight, travels between narrow tips string across the gaps); an island the travel leaves or enters cannot be avoided; a detour or route over detour.ratio.max times the straight travel plus detour.extra.max is not taken",
            true, "on by default: a travel straight over another island leaves a string the next layer embeds in it, and one straight across a notch within an island strings too; the margin and the cap are the detour.* settings (their bundled values placeholders, not measured)")
        s("plan.mechanism.motion.no_retract_in_island", INTENT, BOOL, "a travel whose straight path stays inside the island being printed (the layer's piece it is on), crosses no wall line already laid on the layer nor any outer wall of the layer, and neither leaves nor enters a top surface or ironing, does not retract or lift; off = it retracts and lifts like any travel over hardware.filament.retract.travel.min; unset = decided per object by the plan on its planned layers, by the job's weights (the strings those travels risk, string_risk, against the restarts and the time of retracting them), said in the slice's output (off, a small island's runs each retract, lift, and restore for 1-2 mm moves inside it)")
        s("plan.layer.bridge.flow", INTENT, FRACTION, "bridge extrusion multiplier")
        s("plan.mechanism.adhesion.brim.where", INTENT, CHOICE, "brim placement: no_brim (plan.mechanism.adhesion.brim.enabled off) or outer_only")
        s("plan.mechanism.adhesion.brim.width", INTENT, LENGTH, "brim width")
        s("plan.mechanism.adhesion.brim.gap", INTENT, LENGTH, "gap between the brim and the first layer's outline as it is laid, drawn in by the plate's first-layer squish (hardware.plate.first_layer.squish), from one line's edge to the other's; 0 = none: the brim's first loop lies against the first wall as that wall's neighbor does, and the two fuse")
        s("plan.layer.sliver.width", INTENT, LENGTH, "an area of one filament thinner than this, touching another filament's, is printed by that neighbor, unless it lies along the object's outer surface (plan.layer.sliver.at_surface); unset = the thinnest area the walls print")
        s("plan.layer.sliver.at_surface", INTENT, CHOICE, "a sliver (plan.layer.sliver.width) lying along the object's outer surface: own = it stays its own part's, laid by its own filament where a line fits and left empty where none does; neighbor = it goes to the neighboring filament like a sliver inside the object",
            "own", "no filament is laid outside its own part where it shows: given to the neighbor, its plastic would show in the neighbor's color on the surface, and the neighbor's outline would step out over the layer below for a layer or two where nothing is modeled")
        s("plan.mechanism.motion.short_walls.length", INTENT, LENGTH, "a wall line or loop shorter than this prints no faster than short_walls.speed; unset = none")
        s("plan.mechanism.motion.short_walls.speed", INTENT, SPEED, "the fastest a short wall prints")
        s("plan.mechanism.motion.short_walls.full_length", INTENT, LENGTH, "a wall between short_walls.length and this prints no faster than a speed rising in a straight line from short_walls.speed to its own; unset = short_walls.length (a single step)")
        s("plan.mechanism.motion.steady.share", INTENT, FRACTION, "a line prints no faster than the speed at which this share of its length is laid at a steady speed, starting and stopping at rest at its acceleration; unset = no cap")
        s("plan.mechanism.adhesion.small_footprint.area", INTENT, AREA, "a first layer under this area is a small footprint: an object standing on one with no brim gets a note when it is sliced")
        s("plan.mechanism.adhesion.small_footprint.height_ratio", INTENT, FRACTION, "a footprint is small for its height when the object is taller than this many times the footprint's narrower side")
        s("plan.mechanism.adhesion.prime.line", INTENT, CHOICE, "the prime line: near the print, near it on a peel tab (alongside the brim), or none (plan.mechanism.adhesion.prime.enabled off); unset = by the print: none with a prime tower, tab otherwise. One per file, beside the object printed first, at its first-layer line width: the plate's alone")
        s("plan.mechanism.adhesion.prime.length", INTENT, LENGTH, "the prime line's length")
        s("plan.mechanism.adhesion.prime.gap", INTENT, LENGTH, "how far the prime line lies from the print")
        s("plan.technique.bridge.ramp_speeds", INTENT, TEXT, "an arched bridge's speeds over air in its layers after its first, in mm/s separated by commas; then ramp_growth; the usual speeds once the bridge speed is reached")
        s("plan.technique.bridge.ramp_growth", INTENT, FRACTION, "after ramp_speeds, an arched bridge's speed over air in each layer this many times the last, up to the bridge speed (1 = none)")
        s("plan.technique.bridge.temperature", INTENT, TEMP, "the nozzle temperature of an arched lifted bridge's own layers (above or below straight between its supports), waited for; the rest of the object at the print temperature")
        s("plan.technique.bridge.print.speed", INTENT, SPEED, "an arched lifted bridge's first layer over the hollow at this speed (its segments over the supports at the usual speeds), its next layers ramping up from it (bridge.ramp_speeds); unset = the usual speeds")
        s("plan.technique.bridge.travel.speed", INTENT, SPEED, "every head move that extrudes nothing in an arched lifted bridge's layers (travels, lifts, drops; not retractions) at most this fast; unset = the usual speeds")
        s("plan.technique.bridge.layer.height", INTENT, LENGTH, "a lifted bridge's own layer height (several lifted bridges in one object); unset = the object's")
        s("plan.technique.bridge.top_layer", INTENT, CHOICE, "an arched lifted bridge's top layer: normal (usual speeds, the print temperature) or bridge (the bridge's own)")
        s("plan.bridge_order", INTENT, CHOICE, "objects printed together: by_height = every layer merged by height; hot_to_cold = every object's layers below its lifted bridge first, then the bridges one bridge temperature at a time, hottest first; one_at_a_time = the layers below first, then each bridge whole, from the side the head reaches least (unknown: from +X)")
        s("plan.technique.bridge.first_layer", INTENT, CHOICE, "a lifted bridge's first layer: lines (bridge lines) or wave_overhang (wave beads grown from every support at once, one side then the other)")
        s("plan.technique.bridge.wave.sides", INTENT, CHOICE, "a waved first layer's sides: one_then_other (one side whole, then the other), alternate (front by front) or one_support (grown from one support over the peak to the other)")
        s("plan.technique.bridge.wave.edges.order", INTENT, CHOICE, "when a waved first layer's edge pieces are laid: with_each_side (after that side's beads) or last (after both sides')")
        s("plan.technique.bridge.wave.edges.enabled", INTENT, BOOL, "whether a waved first layer's edge pieces are laid at all; unset = laid")
        s("plan.technique.bridge.wave.line.direction", INTENT, CHOICE, "which edge a waved first layer's beads start from: mirrored, matched, or zigzag")
        s("plan.technique.bridge.wave.crossing", INTENT, CHOICE, "how the head travels between a waved first layer's beads: over, beside, or away (round the object at a distance)")
        s("plan.technique.bridge.wave.away.distance", INTENT, LENGTH, "how far from the object the head goes after each bead with wave.crossing = away")
        s("plan.technique.bridge.wave.wait_zones", INTENT, TEXT, "waits after a waved first layer's beads by zone along the span, in percent from the first support")
        s("plan.technique.bridge.wave.second_pass.zones", INTENT, TEXT, "a waved first layer's lines laid a second time over it, by zone along the span: height above and share of plastic")
        s("plan.technique.bridge.wave.second_pass.speed", INTENT, SPEED, "the speed of a waved first layer's second pass")
        s("plan.technique.bridge.wave.second_pass.approach", INTENT, LENGTH, "how far above each second-pass line's start the head comes straight down from")
        s("plan.technique.bridge.wave.x_layer.enabled", INTENT, BOOL, "Xs over a waved first layer, laid after it, from the supports to the middle")
        s("plan.technique.bridge.wave.x_layer.raise", INTENT, LENGTH, "how far above a waved first layer's top its Xs are laid")
        s("plan.technique.bridge.wave.x_layer.share", INTENT, FRACTION, "the Xs' plastic as a share of the waved layer's lines'")
        s("plan.technique.bridge.wave.x_layer.inset", INTENT, LENGTH, "how far in from the span's edges the Xs' ends stop")
        s("plan.technique.bridge.wave.x_layer.middle", INTENT, CHOICE, "when a waved layer's middle X is laid: after the sides' Xs, or first")
        s("plan.technique.bridge.wave.x_layer.speed", INTENT, SPEED, "the speed of the Xs over a waved first layer")
        s("plan.technique.bridge.wave.span_layer.enabled", INTENT, BOOL, "a full layer of lines along the span over a waved first layer, laid after it")
        s("plan.technique.bridge.wave.span_layer.raise", INTENT, LENGTH, "how far above a waved first layer's top its layer along the span is laid")
        s("plan.technique.bridge.wave.span_layer.speed", INTENT, SPEED, "the speed of the layer along the span over a waved first layer")
        s("plan.technique.bridge.wave.spacing", INTENT, CHOICE, "a waved first layer's line spacing: as grown, or even along the bridge's surface with a middle line laid last")
        s("plan.technique.bridge.wave.crossing_clearance", INTENT, LENGTH, "how far past the span's edge a crossing beside the bridge goes")
        s("plan.technique.bridge.wave.retract", INTENT, LENGTH, "the retraction before each travel between a waved first layer's beads (unset = the filament's)")
        s("plan.technique.bridge.wave.wipe", INTENT, BOOL, "whether to wipe before each travel between a waved first layer's beads (unset = the filament's)")
        s("plan.technique.bridge.wave.wait", INTENT, TIME, "a wait before each bead of a waved first layer but its first (unset = none)")
        s("plan.technique.bridge.wave.layers", INTENT, CHOICE, "how many of a lifted bridge's first layers are laid as waves, together: 1 or 2")
        s("plan.technique.bridge.wave.second_layer", INTENT, CHOICE, "with two waved layers: the second full, or only an X over each section of the first")
        s("plan.technique.bridge.wave.x_length", INTENT, LENGTH, "the section of the first waved layer each X of the second covers, along the span")
        s("plan.technique.bridge.wave.start", INTENT, CHOICE, "the region a waved first layer lays first, the rest filled with waves after: whole, edge strips, triangles, or opposite triangles")
        s("plan.technique.bridge.wave.strip.width", INTENT, LENGTH, "each edge strip's width when a waved first layer starts with edge strips")
        s("plan.technique.bridge.wave.front", INTENT, CHOICE, "the shape of a waved first layer's fronts: straight, or chevrons")
        s("plan.technique.bridge.wave.chevron.lead", INTENT, LENGTH, "how far a chevron front's leading part leads the rest along the span")
        s("plan.technique.curved.island.crease", INTENT, ANGLE, "where a curved island's area stops: the turn of the top's facing between neighboring points that makes a crease")
        s("plan.technique.curved.island.boundary.walls", INTENT, COUNT, "the walls each side lays along the line between a curved island's layers and the flat layers, inside the model")
        s("plan.technique.curved.top_order", INTENT, CHOICE, "the order of a curved band's top lines: one sweep, or uphill from each side to the highest line")
        s("plan.technique.bridge.wave.chevron.leading", INTENT, CHOICE, "which part of a chevron front leads: the edges, or the middle")
        s("plan.technique.bridge.wave.chevron.lines", INTENT, CHOICE, "how a chevron's lines run: along the fronts, or across, parallel to the support's edge")
        s("plan.technique.bridge.wave.after_supported", INTENT, BOOL, "a waved first layer's lines after the strip it lays over the supports")
        s("plan.technique.bridge.fill_angles", INTENT, CHOICE, "a lifted bridge's fill directions: along and across its span, its top along it; or the object's own")
        s("plan.technique.bridge.fill_along", INTENT, BOOL, "a lifted bridge's layers all along its bridge: every fill at its first layer's bridge angle, no crossing lines")
        s("plan.technique.bridge.tack.layers", INTENT, COUNT, "a lifted bridge's layers after its first that are tacked to it (0 = none): each dips to where the first would lie pulled straight, fuses, and rises")
        s("plan.technique.bridge.tack.length", INTENT, LENGTH, "how long a tack runs at its low height")
        s("plan.technique.bridge.tack.rise", INTENT, LENGTH, "how far along the line a tack rises back to the layer")
        s("plan.technique.bridge.tack.spacing", INTENT, LENGTH, "how far apart tacked lines lie across the bridge (its outermost lines first)")
        s("plan.support.enabled", INTENT, BOOL, "support: true = only where nothing else lays a face too steep to hold itself up (an overhang wave overhangs reach gets them instead), false = never, unset = decided per overhang")
        s("plan.support.gap.side", INTENT, LENGTH, "horizontal gap from a support line's edge to the object's side; unset = plymeld's rule, one support line")
        s("plan.support.gap.top.value", INTENT, LENGTH, "vertical gap between support's top and the object over it (every part of it), rounded to whole layers; unset = one layer, at least gap.top.min; 0 = laid touching")
        s("plan.support.gap.top.min", INTENT, LENGTH, "the least gap between support's top and the object when gap.top.value is unset (one layer, at least this)",
            0.2, "one layer with a minimum; 0.2 mm the top gap that held in another slicer's print where 0.1 mm fused")
        s("plan.support.gap.bottom.value", INTENT, LENGTH, "vertical gap between support standing on the model and the model's top under it, rounded to whole layers (the support's lowest interface.bottom_layers above it bottom interface); unset = one layer, at least gap.bottom.min; 0 = laid onto it")
        s("plan.support.gap.bottom.min", INTENT, LENGTH, "the least gap between support standing on the model and the model's top under it when gap.bottom.value is unset (one layer, at least this)",
            0.2, "as gap.top.min: the same gap, between a line and the plastic it is laid over and must come off")
        s("plan.support.column.width", INTENT, LENGTH, "the narrowest column of support laid: the narrowest overhang that gets support, judged with the overhang within this height above and below it (a sloped face is a stack of thin strips); narrower = no support, a speck; unset = plymeld's rule, two support lines")
        s("plan.support.interface.top_layers", INTENT, COUNT, "interface layers under the object, the roof the support's body holds up; laid only where it stands: on a body that stands itself (within the filament's overhang step of it) or, beside one, straight over the model across plan.support.gap.bottom; a face, or the part of one, with neither under it gets none")
        s("plan.support.interface.bottom_layers", INTENT, COUNT, "interface layers on top of what support stands on")
        s("plan.support.spacing", INTENT, LENGTH, "gap between the lines of the support's body, laid inside its loop on one phase on every layer, so each line lies on the line below")
        s("plan.support.interface.spacing", INTENT, LENGTH, "gap between interface lines; unset = plymeld's rule, lines at bead contact")
        s("plan.support.speed", INTENT, SPEED, "speed of the support's body (its loop and lines), at most the machine's print speed; unset = the machine's print speed, as the other hidden lines")
        s("plan.support.interface.speed", INTENT, SPEED, "speed of the support interface's lines, at most the machine's print speed; unset = the bridge speed (plan.mechanism.motion.bridge.speed): an interface line spans the gaps between the body's lines under it")
        s("plan.support.from_bed_only", INTENT, BOOL, "only support from the build plate")
        s("plan.support.line.width", INTENT, LENGTH, "support line width")
        s("plan.support.angle", INTENT, ANGLE, "support line direction")
        s("plan.support.slot", INTENT, COUNT, "filament slot that prints support (0 = whichever filament is loaded)",
            0, "by default print support with whichever filament is currently loaded; allow one to be specified")
        s("plan.support.interface.slot", INTENT, COUNT, "filament slot that prints support interface (0 = whichever filament is loaded)",
            0, "by default print support with whichever filament is currently loaded; allow one to be specified")
        // made from plan.support.filament.<key> (ConfigSetup): one text per object, its pairs in the keys' order
        s("plan.support.filament", INTENT, TEXT, "the filament that lays the support holding up each filament the object prints, as held=support pairs of filament keys (hardware.filament.<key>) separated by commas (e.g. petg=pla,pla=pva); a filament not named: laid as without this setting (plan.support.slot, else whichever filament is loaded)")
        s("plan.support.interface.filament", INTENT, TEXT, "the filament that lays the support interface holding up each filament the object prints, as held=interface pairs of filament keys (hardware.filament.<key>) separated by commas; a filament not named: the one plan.support.filament names for it, else laid as without this setting")
        s("plan.technique.fuzzy_skin.where", INTENT, CHOICE, "fuzzy skin on: none (plan.faces.side.technique not fuzzy_skin), external (outside outlines), all (+ holes), allwalls")
        s("plan.technique.fuzzy_skin.thickness", INTENT, LENGTH, "fuzz amplitude (points move up to ± this)")
        s("plan.technique.fuzzy_skin.point_distance", INTENT, LENGTH, "average spacing of fuzz points")
        s("plan.technique.fuzzy_skin.first_layer", INTENT, BOOL, "fuzz the first layer too")
        s("plan.technique.fuzzy_skin.mode", INTENT, CHOICE, "how fuzz is made", "displacement", "the only mode implemented; files from older slicers omit it")
        s("plan.technique.fuzzy_skin.noise", INTENT, CHOICE, "fuzz noise", "classic", "the only noise implemented; files from older slicers omit it")
        s("plan.technique.ironing.type", INTENT, CHOICE, "which surfaces are ironed (none, top: plan.faces.flat_top.technique = \"ironing\")")
        s("job.faces.sloped_top.look", INTENT, CHOICE, "how a rounded top should look where a curved island could print it: no_preference (the weights decide per island), lines_follow_curve (every island, unweighed), concentric_steps (no island)",
            "no_preference", "no preference as the default")
        s("job.part_overlap", INTENT, CHOICE, "where parts on different filaments overlap, who prints the shared volume: started_first (the part that starts lowest: a part embedded in another prints only where it comes out), lower_filament, higher_filament, earlier_part, later_part",
            "started_first", "by default simplify the print and stick with the filament already printing there (no cut-outs for embedded parts); overridable, e.g. for translucency (before: lower_filament)")
        // purge tower (multi-color): read only when a print changes filament
        s("plan.mechanism.purge.tower.enabled", INTENT, BOOL, "print a purge tower for filament changes")
        s("plan.mechanism.purge.into", INTENT, CHOICE, "where the purge after a tool change goes: tower; infill = the new filament's own sparse infill on the layer first, the tower taking what is left; infill_and_object = its sparse then its hidden solid infill first",
            "tower", "the behavior before the choice existed; a purge into infill shows through thin walls of a light part, so it is chosen per print or per part")
        s("plan.mechanism.purge.tower.fill", INTENT, CHOICE, "what the purge tower lays where no change purges into it: solid = lines over the whole of it on every layer, turned by layer as the solid infill's; sparse = its wall and ribs, a solid layer where purging resumes",
            "solid", "a tower that falls ruins the whole print; sparse saves filament where many layers change nothing")
        s("plan.mechanism.purge.tower.layout", INTENT, CHOICE, "how often a sparse purge tower is laid. compact: visit the tower only on layers with a change (or when a gap would exceed the nozzle's max layer height), wall counted in the purge; banded: wall and every band on every layer",
            "compact", "compact by default, overridable")
        s("plan.mechanism.purge.tower.x", INTENT, LENGTH, "purge tower position: X of its lower-left corner; unset (with y) = beside the object (plan.mechanism.purge.tower.gap)")
        s("plan.mechanism.purge.tower.y", INTENT, LENGTH, "purge tower position: Y of its lower-left corner; unset (with x) = beside the object (plan.mechanism.purge.tower.gap)")
        s("plan.mechanism.purge.tower.gap", INTENT, LENGTH, "with plan.mechanism.purge.tower.x and .y unset, the purge tower stands beside the object (its right, back, left or front, the first with room on the bed), this far from the object and its brim, its own brim included")
        s("plan.mechanism.purge.tower.speed", INTENT, SPEED, "the purge tower's speed, never faster than the machine prints; its first layer and its brim no faster either")
        s("plan.mechanism.purge.tower.first_layer.speed", INTENT, SPEED, "the purge tower's first layer, its brim included, no faster than this, nor than plan.mechanism.purge.tower.speed")
        s("plan.mechanism.purge.tower.brim.enabled", INTENT, BOOL, "a brim around the purge tower's first layer, for its hold on the bed (whatever the object's brim)")
        s("plan.mechanism.purge.tower.brim.width", INTENT, LENGTH, "the purge tower's brim width")
        s("plan.mechanism.purge.tower.brim.overlap", INTENT, LENGTH, "how far the purge tower brim's inner loop reaches into the tower's outline, so the two fuse; 0 = they only touch")
        s("plan.mechanism.purge.tower.side_share.min", INTENT, FRACTION, "each side of the purge tower at least this share of its height (a tall, thin tower sways); 0 = no minimum")
        s("plan.mechanism.purge.tower.width", INTENT, LENGTH, "purge tower width (along X): another slicer's (investigation); unset = plymeld's rule, a square tower sized by the purge (PurgeTower.square)")
        s("hardware.filament.purge.volume", MATERIAL_TOOL, Kind.VOLUME, "plastic purged into the tower after a change to this filament in this nozzle (hardware-owned)")
        s("hardware.filament.temperature.idle_drop", INTENT, TEMP, "the most a parked nozzle on a multi-nozzle machine may cool below its printing temperature: its floor while parked (above it, it is set where its nozzle is coolest when its reheat starts and never lower than it can heat back from before the next pickup, plan.mechanism.tool_change.heat.hold); 0 = kept at printing temperature")
        s("plan.mechanism.tool_change.heat.hold", INTENT, TIME, "on a multi-nozzle machine, how long the next tool is at its printing temperature, by the print's time estimate, before it is picked up: a parked tool's reheat starts this long before the pickup plus the time its heater takes (hardware.tool.heat.rate, heat.lag)", 30.0,
            "plymeld's choice, not measured: half a minute at temperature for the nozzle and the filament in it to settle before the tool prints")
        s("plan.mechanism.tool_change.heat.margin", INTENT, FRACTION, "the share added to a parked tool's reheat lead (its heater's time and the hold) for the print's time estimate running short", 0.1,
            "a placeholder, not measured: how far the time estimate between two tool changes may run short is not measured yet")
        s("plan.faces.under.wave_overhang", INTENT, BOOL, "the undersides over air are wave overhangs (plan.faces.under.technique = \"wave_overhang\"): each flat layer's bottom over air hanging off one side grown outward from the supported material beside it, bead by bead, each leaning on the last; a span (every bridge line landing on what is printed at both ends) stays a bridge, an area with support under it is the support's; what no front reaches is bridged",
            false, "off without the bundled config (an imported profile alone has no wave_overhang values to lay beads with); the bundled config turns it on (wave overhang, support, or nothing for an underside hanging off one side)")
        s("plan.faces.under.from", INTENT, LENGTH, "the underside surface technique only on layers whose top is above this height (from the object's bottom); unset = from the bottom")
        s("plan.faces.under.to", INTENT, LENGTH, "the underside surface technique only on layers whose bottom is below this height (from the object's bottom); unset = to the top")
        s("plan.technique.wave_overhang.spacing", INTENT, LENGTH, "wave overhangs: how far each front lies from the last (the beads' center spacing, under a line width)")
        s("plan.technique.wave_overhang.overlap", INTENT, LENGTH, "wave overhangs: how far the first bead reaches back over the supported material")
        s("plan.technique.wave_overhang.neck.min", INTENT, LENGTH, "wave overhangs: a neck of the overhang narrower than this is not spanned")
        s("plan.technique.wave_overhang.area.min", INTENT, Kind.AREA, "wave overhangs: growth stops when a front adds less than this")
        s("plan.technique.wave_overhang.line.area", INTENT, Kind.AREA, "wave overhangs: the plastic per mm of a bead, as its cross-section (laid in the air, the layer height does not set it)")
        s("plan.technique.wave_overhang.fronts", INTENT, CHOICE, "wave overhangs: joined (consecutive fronts laid back and forth as one path, linked beside the edge where their ends meet) or separate (each front a path of its own)")
        s("plan.technique.wave_overhang.speed", INTENT, SPEED, "wave overhangs: every bead at this speed")
        s("plan.technique.wave_overhang.cover.speed", INTENT, SPEED, "wave overhangs: the lines of the layer right over the beads, its fill there and its walls where they run over them, at this speed; the layers after it ramp up from it as a bridge's do")
        s("plan.technique.wave_overhang.cover.acceleration", INTENT, ACCEL, "wave overhangs: the most those lines accelerate")
        s("plan.technique.wave_overhang.reach", INTENT, LENGTH, "wave overhangs: how far they hold out over air from the material they grow from; an overhang region within it (anchored on one side, at least neck.min across) is laid with them, not supported, with the support switch on as well as unset")
        s("plan.technique.wave_overhang.droop_share", INTENT, FRACTION, "wave overhangs: the share of as laid's droop left where they lay an overhang (0 = held up as support would hold it, 1 = no better than as laid), what the search weighs them by")
        s("plan.technique.ironing.spacing", INTENT, LENGTH, "gap between ironing lines")
        s("plan.technique.ironing.flow", INTENT, FRACTION, "ironing flow, as a share of a full line")
        // bond-first cooling: what an object gets when the search (or plan.bond_cooling = on) chooses the bond between
        // its layers over the filament's own cooling; bundled as shares of the filament's values, placeholders
        s("plan.technique.bond_cooling.fan", INTENT, FRACTION, "bond-first cooling: the part fan (a share of its full speed) for the object's lines (overhangs keep the filament's overhang fan)")
        s("plan.technique.bond_cooling.layer.time.min", INTENT, TIME, "bond-first cooling: the object's minimum layer time (its layers stretched to it less than the filament's asks)")
        s("plan.technique.bond_cooling.temperature", INTENT, TEMP, "bond-first cooling: the object's nozzle temperature after the first layer (capped at the filament's temperature.max where set)")
        s("plan.technique.ironing.inset", INTENT, LENGTH, "keep ironing this far inside the edge (on top of half a line)")
        s("plan.technique.ironing.angle", INTENT, ANGLE, "ironing line direction")
    }

    operator fun get(id: String): Setting = all[id] ?: error("unknown setting '$id'")
    val settings: Collection<Setting> get() = all.values
}
