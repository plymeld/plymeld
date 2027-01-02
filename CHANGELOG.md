# Changelog

What changed in plymeld, for people using it. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

Versions are `0.YYYYMMDD.N`: the release's date (UTC) as one number, and N counting the releases of that day
(`plymeld --version`). Changes collect under Unreleased; a release is a tag, and the change after it gives that
section the release's version and date.

## [Unreleased]

### Added

- `plan.mechanism.purge.tower.fill`: what the purge tower lays on layers that change no filament. `"solid"`, the new
  default, lays lines over the whole tower on every layer; `"sparse"` lays a wall and ribs there, as before.
  A tower that falls ruins the whole print, so it is solid unless you choose otherwise. Where many layers change nothing a
  solid tower takes about twice the filament of a sparse one, and up to a sixth more of the print's time on the small models
  measured. `plan.mechanism.purge.into` saves nothing of a solid one.
- A print is refused where the build plate named is not one its filament's first-layer settings are for. plymeld cannot see
  which plate is on the printer; it takes the one the config names (`hardware.machine.<key>.loadout.plate`), and where a
  filament that prints on the bed has first-layer settings for other plates (a first-layer window, or its own bed
  temperatures or first-layer speed there) and none for that one, `plymeld plan`, `plymeld slice`, and the window stop
  before deciding anything, where they printed on the plate's general values with a warning. The message names the
  filament, the plates, and the ways on: name the right plate, or give the filament first-layer settings for this one. The
  plate given for the run (`-cv hardware.machine.<key>.loadout.plate=<plate>`, Try in the window) prints with the warning.
  The calibration plates do the same, `--plate` naming the plate, but for the first-layer plate, which measures a filament
  on a new one. A filament with bed temperatures or a speed for other plates alone, and no window, is warned of too.
- A region's `support = "where_needed"`: support locked on like `"always"`, but only under the faces in the region too steep
  to hold themselves up. The limit is the one support has everywhere (the filament's `overhang.share` of the outer wall's
  line width, and `plan.support.column.width`); `plymeld plan` states it with each value's source. Where no face in the
  region needs support, none is laid and the plan says so; where faces need it and none can be laid, the plan refuses, as
  it does for `"always"`. Where the two overlap, `"always"` holds. `plymeld plan` also says each region's support rule.
- `plan.mechanism.motion.inner_walls.speed` and `plan.mechanism.motion.inner_walls.acceleration`: inner walls at a speed
  and an acceleration of their own, for the plate, an object, or a part, so outer walls, inner walls, and infill can each
  have theirs. Unset, inner walls print as the infill does, at the machine's print speed and acceleration, as before. They
  may go faster than the machine's print speed, up to its top speed (`hardware.machine.<key>.motion.speed.max`; the
  acceleration up to `motion.acceleration.max`), past which the check of the g-code refuses the file. They take the
  place of the switch `plan.mechanism.motion.inner_walls.as_visible`: a config that sets it reads as the speed and
  acceleration it stood for (on: the visible lines'; off: the machine's print values), with a note saying so, and
  `plymeld migrate` rewrites the file. An imported profile's inner wall speed and acceleration are read into them, where
  they were listed as not read.
- A wave overhang's consecutive fronts are laid back and forth as one path: at a front's end a short extruded link beside
  the overhang's edge leads to the next front, laid the other way, with no stop, retraction, or lift between them. Where
  the ends do not meet (a front splits, merges, or closes on itself, or the edge leans more than 45 degrees to the
  fronts), the path ends and the next front starts another, always after the fronts it leans on.
  `plan.technique.wave_overhang.fronts` = `"joined"`, the default, or `"separate"`, each front a path of its own as
  before; not yet measured against each other. The filament plate's waved shelves follow the setting.
- The fill right over a wave overhang's beads is their cover, a feature of its own (`Wave overhang, cover`): straight lines
  across the fronts, each from what is supported toward the free edge, laid before the layer's walls, where it was solid
  infill or top surface at the job's infill angle, after them. The beads are a sheet one layer thick held at one edge, so
  the lines over it are laid as over air: at `plan.technique.wave_overhang.cover.speed` (a lifted bridge's print speed
  unless set) and at most `plan.technique.wave_overhang.cover.acceleration` (the visible lines' unless set; it
  was the machine's print acceleration), the walls of that layer where they run over the beads too. Where the fronts bend
  or grow from several sides, each part's lines run across its own fronts. The layers after it are as before. Neither
  value is measured yet. A job without wave overhangs is unchanged.
- No comment line plymeld writes into g-code is longer than the machine's cap, `hardware.machine.<key>.gcode.comment.max`
  (160 characters unless set): some printers' firmware reads lines into a buffer of fixed size, which a long comment may
  overrun. A longer comment (a value in the source block, a calibration plate's conditions, a long model name) is
  continued on the lines after it, each starting `;+` and holding the characters that follow exactly, so joining them
  back gives the comment as it was (docs/gcode-format.md, "Long comments"). Every command that reads plymeld's g-code
  joins them back (`calibrate ... readings` and `values`, `render`, `render-plate`, `report`, `slice --from`, the
  window), and reads a file from before as it is. The pre-print check refuses a comment line over the cap, naming the
  line, its length, and the setting. Commands are not broken. Files differ from before only in those comment lines.
- The filament plate's wave shelves (`calibrate filament --tests waves`, on the plate by default): one-sided shelves off
  a spine at stepped reaches (a third to five thirds of the filament's reach, `plan.technique.wave_overhang.reach`, 4 to
  20 mm for the bundled 12 mm; `--wave-reaches` gives your own), each reach a pair on a piece of the spine of its own,
  10 mm from the next: a shelf laid with wave overhangs as a slice lays them (marked W on the base) and a stepped gauge
  right of it, the reach raised in front of the gauge. The gauge reads both ways: 5 steps down below the shelves'
  underside and 2 up above it, where the post is narrower, its 0 the shoulder between them, so a shelf whose free edge
  curls up reads as a curl, not as level. An as-laid control (marked C, right of the gauge) is laid only where
  `--wave-controls` asks (`none` by default, `all`, or a list of the plate's reaches): a control is expected to fail at
  any reach waves are needed for, and its loose strands may disturb the readings beside it. The layers above a shelf's
  first are the ones a slice of the spine and shelves lays with the job's settings: the walls round the shelf and its
  piece of the spine as one outline, the waves' cover, and over it straight fill and a top surface that cross it, each line
  at the speed and acceleration a slice gives it (slow over the waves, back to its feature's own over a few layers), the
  loops starting where the job's seam rule puts them. The layers above everything, which hold only the gauges, are
  printed slowly enough for the filament's minimum layer time, not in a fraction of a second and a wait. The shelves print at the
  nozzle temperature and part fan a slice lays wave overhangs at (the filament's print temperature, or `--print-temp`,
  and its part fan), in the band nearest that temperature with room for the gauge under them; the wave shelves alone are
  one band at those conditions, with no ruler post, and end at the gauges' top. `calibrate filament readings` writes
  the sheet to fill in (per reach: whether the waved shelf held, and where each shelf's free edge stands on its gauge,
  `0`, `2 down`, `1 up`, `failed`, or `above`, read from the front at the shelves' height), under the conditions the
  shelves were printed at, from the plate's g-code (the layer height, the bore, the band and the nozzle temperature and
  fan the shelves printed at, the waves' spacing, bead width, and speed, whether their fronts were joined and how far
  apart they lay, the gauge, which shelves have a control, the filament and tool), and `calibrate filament values` turns it into the filament's wave-overhang reach
  (`hardware.filament.<key>.technique.wave_overhang.reach`: the longest waved shelf within one step either way, every
  shorter one too) and, where a shelf at or below the reach has a control, its droop share (`.droop_share`, from the
  longest such control, an upper bound where it is shorter than the reach; without one, values says so and names
  `--wave-controls`), with the plate, those conditions, the readings, and the largest curl within the reach in the
  comment; a sheet whose conditions are missing or edited is refused. Where every waved shelf held, values prints the
  next plate's command, the wave shelves alone from the longest that held to three times it, or the longest of those
  that fit the bed. Undone with `plymeld journal --undo`. The plate's page says how to read them, with a picture of a
  pair from the front.
- The pre-print check reads whether support stands: a support or interface line with nothing laid under it within the
  filament's overhang step (support, the model, or the bed), read from the bed up, so a line on support that stands on
  nothing stands on nothing too; a stretch held at both ends no longer than `plan.support.spacing` counts as a bridge.
  `slice` warns, one line per object, with the length on nothing and the layer with the most, and draws that layer in
  its `.check` folder. A warning, not a refusal.
- A text size of the window's own, on its settings page (12, 14, 16, or 18 px of body text at 100 % display scaling;
  14 by default), kept like the theme and applied to the whole window on top of the system's display scale, which the
  page also shows.
- Wherever the window shows a formula (`= machine.motion.acceleration.max / 2`), it shows what it works out to beside it
  (`= 10000 mm/s2`), or what stops it; in the setup, from the answers so far, as they are typed. `plymeld init` shows a
  formula's value the same way, and `plymeld config` now shows what a true-or-false formula works out to too.
- `plymeld printer heat` measures how one tool heats and cools (tool 1, or `--tool N`) and writes its `heat.rate`,
  `heat.lag`, and `heat.loss` to every toolhead of the machine's model, in your config, so every tool that sets none of
  its own takes them; `--per-tool` writes each measured tool's own instead (`hardware.tool.<key>.heat.rate`, `heat.lag`,
  and `heat.loss`), for heads that differ. Undone with `plymeld journal --undo`. The tool is brought to the floor, heated to
  its printing temperature, let cool toward halfway, and heated again: both heats are shown beside the fitted model's
  time for them, and the cooling is read against the room (`hardware.machine.<key>.room.temperature`, or `--ambient`). On a
  Moonraker printer it drives these steps itself and reads the temperature; on a printer it can read but not command (the
  Creator 5's HTTP API), `--gcode` writes a heat program to print and `--watch` reads it while it runs; `--from-trace`
  fits a saved trace (`--trace` saves one).
- `hardware.machine.<key>.room.temperature`, the temperature of the room a machine stands in (23 C unset), which a
  parked nozzle cools toward, and settings written in a share per time (`"0.5 %/s"`, `"/s"`, `"%/min"`).
- The pre-print check refuses a tool picked up below the temperature it prints at, or reheated later than its heater's
  time plus the hold before its pickup, by its own reading of the g-code.
- `hardware.machine.<key>.motion.speed.max`, the machine's top speed (Klipper's max_velocity), and
  `hardware.machine.<key>.heater.<heater>.temperature.max`, a heater's highest temperature, for formulas to read; and a
  tool's `lid.height` and `gantry.distance`, beside its `head.radius` and `gantry.height`, which now reach one object at a
  time's clearances over its model's toolhead's. Each is its model's (or toolhead's) where unset.
- `hardware.tool.<key>.calibrate.pressure_advance.slow`: the pressure-advance plate's slow speed (each wall's lead-in and
  tail) as a share of its fast speed, 60 % unless set, a placeholder (the ratio of the plate's documented example speeds,
  100 and 170 mm/s). `--speeds SLOW,FAST` still gives both.
- A curved island stops at a crease of the top: it follows its cap across the top only where the top turns smoothly, and
  where the top's facing turns more sharply than `plan.technique.curved.island.crease` (25 deg by default, a placeholder),
  such as a cup's edge against a flat rim, the top beyond prints in flat layers. The island's layers and the flat layers
  each lay walls along the line between them, and the pre-print check reads both sides: where the line runs inside the
  model, one wall a side (`plan.technique.curved.island.boundary.walls`, 1 by default: the line never shows, and one wall
  bounds each side's fill), the deepest of the layer's loops there; where it meets the model's surface, the full count,
  as on a piece of a layer narrower than a line somewhere, or with a hole of the model beside the line, closer than the
  walls it would leave out. An area walled along the line by inner walls alone is an island to the travels, as one with an
  outer wall is (the travels routed round it, the strings measured), and its walls are laid apart from the nearest outer
  wall's, which they would otherwise cut off from its inner walls with a retraction. An island on a stand with a cup
  in its top used to take the stand's sloping side too, through its flat rim, and was refused at every height; it now
  stays within the cup. The plan says when an island is bounded, for a locked island and among the decision's candidates
  alike. On an object of parts in several filaments or settings the crease is not read yet: its island takes the top
  beyond a crease as before, and the plan says so.
- A curved island keeps only the top its layers can follow: where the top lies within the nozzle's height under the
  island's top. Down a concave top deeper than that (a cup), its layers used to cover the whole cup, level and only
  shifted down where they could not reach the surface, in a second stack of layers that cost time and laid the same
  stair-step as flat layers; that part of the top now prints in flat layers, and the island, bounded there as at a
  crease, lays its curved top layer over the ring it follows (down a convex flank to the model's side, it keeps the top as
  before). Where the flat layers' part between the line and the top rising beside it narrows to a sliver too thin for
  their walls, the island's layers take it, so it is not laid in crumbs of loops, each after a retraction. Where its layers lay no side of the model (every edge of it
  inside the model), its start is the highest that removes as much stair-step, in the fewest own layers. The survey takes
  only a start whose own layers the slicer can lay in a whole number within the tool's layer heights, and the plan's
  facts give the area along the island's layers seen or not, the surface its curved top layer lays.
- A shorter retraction for short travels, off until set. Where small pieces of wall lie a few millimeters apart, each
  travel between them retracted, lifted, and wiped as fully as a travel across the plate, though each piece lays only a
  little plastic. `hardware.filament.<key>.retract.short.travel.max` names the longest such travel (along its route);
  each one pulls back and pushes back `retract.short.length` instead of `retract.length`, and lifts and wipes by
  `retract.short.z_hop` and `retract.short.wipe.enabled` where they are set (the filament's own lift and wipe where they
  are not). A short length above `retract.length` is refused. The bundled filaments set none of them: no measurement
  gives their values yet. The pre-print check, the string and restart measures, and the time the retraction decision
  weighs read the shorter retraction.
- `plan.support.speed` and `plan.support.interface.speed`: support's own speeds, for the plate or an object. Unset, the
  support's body prints at the machine's print speed, as before, and its interface at the bridge speed (below). Neither
  prints faster than the machine's print speed.

### Changed

- A top or bottom in round rings (`concentric-inside-out`) lays its arcs, where a full circle does not fit, back and forth:
  each arc starts beside where the last one stopped, and one stretch of the surface (an oval's end, one side of a hole) is
  finished before the nearest next one. Before, every arc ran the same way round, ring by ring, so each stretch's arcs all
  stopped in one corner, where blobs and strings may collect, and the head crossed the surface between one arc and the
  next. The step from arc to arc retracts nothing where it is at most three line spacings long and crosses no wall; where
  the edge runs nearly along the rings it is longer, a travel like any other. A flat oval 24 by 14 mm prints with 17
  retractions and 0.18 m of travel where it took 53 and 0.68 m. The arcs themselves, whole rings (a round surface), and
  the other patterns are as before. Rings are laid from the middle out within a stretch, no longer over the
  whole surface at once, and neighboring arcs run opposite ways, which may catch the light differently.
- Support keeps its gaps from every part of the model near it. Under a sloped, rounded, or stepped underside a strip of
  support's roof reached half a line under the lower part of the face beside it, and there it had a layer or two less than
  `plan.support.gap.top` over it; and an interface line ran half a line nearer to a wall than `plan.support.gap.side`. Both
  gaps are now kept by the whole line, by the roof, the body, and support standing on the model alike: the top gap to
  whatever part of the model lies over the line, the side gap from the line's edge to the model's side. The gap over
  support is also counted on the layers as they are, so where layer heights vary (`plan.technique.flat.heights =
  "follow"`) it is never thinner than the least. Support under level undersides changes only at its edges beside the
  model; under slopes its roof is a little smaller there (2 to 6 % on small sloped, rounded, and stepped shapes), and the
  parts of a face a line can no longer hold right at the gap are held a layer or more lower.
  The model is read as it is laid: a line in a place thinner than itself, and a wave overhang's beads, which are round and hang
  under their own layer, count where they reach. No wave overhang is laid over a face that support holds up, also where the
  object has several parts.
- Support is laid only where it stands: its interface on a body that itself stands on the bed or the model, or beside such a body
  right over the model, never leaning on the strip of interface beside it. Over the model a body takes room for the gap under it, one
  layer of body, the interface, and the gap over it (0.72 mm at 0.08 mm layers, bundled values); a face lower than that got its
  interface alone, laid in the air, and a face close over a slope got a whole sheet of it wherever a scrap of body fitted somewhere
  under it. What hangs in the air beside support that stands is left out too. A strip of interface narrower than its lines lie apart
  gets one line along its middle; it could fall between two lines and get none. So a face may be held up in part: the plan says how much
  of it, by the lines laid (`support holds up 5.6 mm² of the 21.7 mm² of the face at z 2.40 mm`), why the rest is not, and what lays that instead, and the
  search scores the rest as laid over the air. A spot locked by a plan file or a region is counted the same way; its faces were
  counted as held whole. The area in the support decision and the one in the plan's sentence are read with the object in the same place on the bed; they could differ. The plan's summary (`support under N spot(s)`) counts only what is held, and a
  candidate whose support the search did not check to stand is listed with it as proposed. The mark support leaves on the model under
  it is weighed as no larger than the face it holds; it was the whole of the model under the face's box.
  A cantilever the search supports whatever the weights is no exception. A region of `support = "always"` or `"where_needed"` in which nothing can stand is refused by
  the plan with the room there is, the room support needs, and what lays the face without the rule; elsewhere the face gets
  no support, and the plan says so. Where nothing is laid in a chosen spot because its faces are narrower than a column of support, or
  because each of its layers holds on the one below, the plan says that. The warning for support switched off gives the area. With wave overhangs on, the plan and the
  warning for support switched off no longer say they lay a face they are not grown over.
- The search counts support standing on the model from the model's surface under it. It counted every column down to the bed, so
  support a few millimeters over a part of the model was weighed, and shown (`support ~N mm³`), as several times the plastic
  it is; a plan may now choose support, or a pose, it passed over for that.
- A support spot in a written plan is named for the part most of it is the underside of. In an object of several parts it was
  named for the smallest part whose box surrounded it, which may have no surface there. The name is for reading: a plan file
  written before keeps its spots, and planning again names them anew.
- The pre-print check warns of support laid closer to the model than its gaps: how much of it, over, beside, or under the
  model, and the nearest place, one line per object. It reads a line of varying width as wide as it is at each place, also where it is
  widest over very short moves alone, and no wider where a wide move meets a narrower one. Where it cannot judge a gap, a note says so:
  with curved layers or a lifted bridge, and beside the model with a fuzzy skin as thick as the gap.
- Support standing on the model keeps the same gap under it as on top: one layer, but never less than
  `plan.support.gap.bottom.min` (new; 0.2 mm bundled, as `plan.support.gap.top.min`, and following it unless set). It was
  one layer whatever the layer height, so at thin layers support was laid as close as 0.08 mm over the model's surface,
  where it fuses to it; at 0.08 mm layers it now starts three layers up, those layers left out. At layers of 0.2 mm and
  thicker nothing changes. A gap of your own is `plan.support.gap.bottom.value`, renamed from `plan.support.gap.bottom` (a
  config with the old name reads as before, with a note, and `plymeld migrate` rewrites the file); like the gap on top, it
  is rounded to whole layers, where it was rounded up. The pre-print check's reading of whether support stands knows the
  gap: support across it stands on the model, support further above the model rests on nothing.
- The seam plate (`plymeld calibrate seams`) lays its scarf seams at a slice's speed: the ramp and the ramp laid again at
  `plan.technique.scarf_seam.speed` and `.flow`, in steps no longer than `.step`. Both were laid at the outer walls'
  speed, whatever those settings said, so the plate graded another scarf than a slice prints. The plate's check, page, and
  conditions say the speed, flow, and step. Slices are unchanged.
- Objects plymeld arranges on the bed lie at least 5 mm apart, where they lay one outer wall line apart: room for fingers
  or a tool to take one piece off without touching the next. The gap is `plan.objects.gap`, which now has a bundled value;
  `0 mm` lays them one wall line apart as before, and a gap you set stands as it did. Objects that fit on the bed only
  closer than the gap are refused with a message that says so and names the setting. `plymeld plan -o` always writes the
  gap; a plan file or a g-code of several objects that records none is laid out one wall line apart, as it was.
- Planning and slicing large, detailed models is faster: the geometry under the walls, regions, bridges, and support does
  much less work for the same result. The g-code of a given plan is unchanged.
- The same job gives the same plan on any machine, however busy. The search for a plan stopped after 120 s of wall-clock
  time, so a faster or idler machine could get further and choose another plan. It is now capped by the work it does, and
  has no time limit unless you set one: `method.search.time.max` is unset by default, and a config that sets it keeps its
  value. Where a limit you set cuts the search short, `plan`, `slice`, the window, and the top of the plan file say what
  was not reached and that another machine or run may choose a different plan. A large job whose search used to reach
  120 s may take longer to plan, and may choose otherwise.
- How many of the best candidates are sliced in full before one is chosen is a setting, `method.search.finalists.max` (3,
  as before; 2 is the least that allows a comparison, and under 2 the quick estimates decide). They are sliced best first,
  and once two are, the next is left unsliced where it is not expected to win: where its quick score trails the best full
  score by more than any quick score was off so far. That is a rule of thumb, not a guarantee; `--explain` names each one
  left out with the numbers, and `method.search.finalists.early_stop = false` slices them all. A plan the search measured in several
  rounds used to take more than one of the three places; each now takes one, so a job may choose otherwise.
- Where one candidate is left, `--explain` says that nothing was sliced to choose. Where the search measured its baseline
  but sliced nothing, seams score a scarf's extra pass against the baseline's quick time estimate, where the pass went
  unscored before; with the pose and the layers both locked there is no baseline, and it is still not scored.
- Wave overhangs are weighed against support, overhang region by overhang region. A region they reach whole (anchored
  on one side, every layer's area over air at most `plan.technique.wave_overhang.reach` from what it grows from and at
  least `neck.min` across) is laid with them and gets no support with `plan.support.enabled = true` too: the switch on
  now means support only where nothing else lays the face. Unset, the search weighs each such region's support (scars,
  plastic, time) against the waves (their droop, a `droop_share` of as laid's, and their beads' time), and a region
  past their reach against as laid; a shelf the waves reach is no longer a cantilever that requires support. With the
  switch off, the warning that a region has nothing under it is said only past their reach. The new settings
  `plan.technique.wave_overhang.reach` (bundled 12 mm) and `.droop_share` (bundled 0) are placeholders until a
  calibration plate measures them. With `plan.faces.under.technique = "as_laid"` support is laid as before.
- Support is a roof of interface under each face over a sparse body that goes straight down to the bed or the model,
  in place of tree support. The body is a loop and lines `plan.support.spacing` apart, each line on the same line of
  the layer below, and the roof is the face's whole downward area: on a sloped face each layer's interface lies on
  the body and the interface under it, where a tree's interface leaned across air between its tips. Where the roof
  takes the body's edge a layer at a time (an underside sloping along the lines), the body's loop beside the roof is
  kept on one of its lines, over a line or the loop of the layer below, and what lies between it and the roof is laid
  as interface. It takes more plastic and time than the trees did. A face no body can stand under (a hole narrower than a column with the side gap
  on both sides) gets no support; a face that gets support gets all of its roof.
- `plan.support.tree.tip_spacing`, `tip_diameter`, `branch_diameter`, `widening`, and `branch_angle` are removed: the
  body has no tips or branches. A config that sets one reads with a note saying so; `plymeld migrate` drops it. An
  imported profile's `tree_support_*` keys are listed as not read. `plan.support.column.width` unset is now two support
  lines.
- Support interface lines print at the bridge speed (`plan.mechanism.motion.bridge.speed`) unless
  `plan.support.interface.speed` sets their own; they printed at the machine's print speed. An interface line spans the
  gaps between the support's lines under it, as a bridge spans air. Prints with support take longer by that.

- Internal solid infill is laid monotonically, as top and bottom surfaces are: on each layer all its lines one way
  across the part, each laid beside the one before it. Where holes, or parts of another filament inside the object,
  break its area into pieces, the pieces are laid in that sweep's order; before, they were laid nearest first, in runs
  in opposite directions. A broken layer costs some travel: a few percent more travel and retractions on such prints,
  and a fraction of a minute.
- A top or bottom surface whose lines fork round a hole no longer lays the fork's second side after the line beside it
  ahead: each piece of a surface is laid only once the lines just behind it are, also where neighboring pieces were
  filled apart, and the sweep runs the way that keeps every piece in that order.
- On a machine of several nozzles, a parked tool is set to the temperature that leaves its nozzle coolest when its
  reheat starts, and is at printing temperature `plan.mechanism.tool_change.heat.hold` before its next pickup (30 s
  unset): a lower setting lets it cool further but starts its reheat sooner, so a park of a minute or so drops part of
  the way, a park too short for any drop keeps it hot, and a long one sets its idle temperature, which is now the lowest
  it goes rather than where it always goes. How fast it cools is its `hardware.tool.<key>.heat.loss`, the share of its
  temperature above the room it loses a second, toward the machine's `room.temperature` (23 C unset); with no loss known
  it is set as low as it can heat back from in time. Its reheat is written ahead of the pickup by its heater
  (`hardware.tool.<key>.heat.rate`, `heat.lag`), planned from the temperature it was set to, which its heater holds it
  at or above, so a wrong cooling estimate costs heat but never makes the pickup late; each value is its machine model's
  toolhead's where unset (the Creator 5's are placeholders until measured), with
  `plan.mechanism.tool_change.heat.margin` for the time estimate running short (10 % unset); the pickup still waits.
  `slice` says how the parks were set, where the nozzle is expected when its reheat starts, and the least hold before a
  pickup.
- `hardware.tool.<key>.heat.time` and a model toolhead's `heat.time` are removed: the reheat is timed by the heater's
  values instead. A config that sets one reads with a note saying so; `plymeld migrate` drops it.
- First-time setup asks less. `plymeld init` and the window's **Set up a printer** ask first only what has no answer of
  its own: the model, a name, the connection, each tool's nozzle, and anything the model does not say (the generic
  Klipper printer's build area, highest acceleration, and fastest print speed, now required, as the motion formulas read them). The model's
  values and plymeld's starting values (speeds, g-code, limits) follow in one group: folded in the window, with their
  count; in `plymeld init`, listed and taken with one yes, or asked one by one.
- The window's start, end, and pause g-code are edited as lines, one command per line; the files they are written to
  are unchanged.
- The window's text is larger (14 px of body text by default, from 12), and a wrapped question or description is spaced
  like the rest of the text instead of with a tall gap.
- The setup's filaments say what they start from in plain words: "PLA, starting from plymeld's values for PLA
  (pla-generic)", in the window and in `plymeld init`.
- Step 3 (what matters) names the choice the weights match ("Balanced: every goal counts the same", "Quality first:
  quality counts 5, the others 1", or Custom with the goals that differ), and a measure's weight only where your own
  config sets one, by what it measures, instead of listing the settings' keys.
- Step 2 with no printer says what to add in words ("a config file that describes a printer") instead of a config key.
- `plymeld calibrate filament` and `plymeld calibrate melt` make and check their controls (the copies of the plate
  deliberately made wrong, which the checks must catch) one at a time rather than all at once: a tall plate takes about
  half the memory it did.
- Visible lines (outer walls, top and bottom surfaces) on a machine that sets no visible speed or acceleration of its own
  (`hardware.machine.<key>.motion.visible.*`, from its motion plate) print at a quarter of its top speed and of its
  highest acceleration, never above its print speed and print acceleration: plymeld's stand-ins
  `plan.mechanism.motion.visible.speed` and `.visible.acceleration` follow the machine instead of being one speed for
  every printer (100 mm/s) and half its print acceleration. On a Creator 5 or a QIDI Q2 (a top speed of 600 mm/s) the
  visible lines print at 150 mm/s where they printed at 100; their acceleration is unchanged where `plymeld init` wrote
  the machine (Creator 5: 30000 / 4 = 7500 mm/s2; Q2: 20000 / 4 = 5000 mm/s2), and moves where the print acceleration you
  set is not half the highest. What follows the visible speed moves with it: short walls and scarf seams' ramps at half of
  it (75 mm/s where 50), the purge tower above its first layer at it (150 mm/s on a Creator 5 where 100), the seam
  decision's cost of a scarf's extra pass, the visible surfaces of calibration plates (each still held to the filament's
  melt rate), and the time predicted. A machine plymeld ships no values for takes its travel speed and travel acceleration
  as its top speed and acceleration. A value of yours, in the job or on the machine, still wins.
- A machine takes every value it leaves unset from its printer model where the model has one (its top speed and
  acceleration, Z and corner limits, print speed, build area, start, end, and pause g-code, preview pictures), and a tool
  from its machine model's toolhead, the one of its index (the nozzle's cone and height, the head's outline and radius, the
  gantry and lid heights above the nozzle, the hottest nozzle temperature, the heater's rates): one rule, which formulas,
  `plymeld config`, and the slice all read, each such value shown with the model's line it came from (e.g. `[bundled
  03_models.toml:462 via the machine's model flashforge-c5]`). A machine of a bundled model no longer needs its build area
  set; one of your own setting still wins. On a Creator 5 whose tools set no head outline (as `plymeld init` writes
  them), travels now also rise over printed parts the head's body would reach, by its toolhead's outline (90 x 75 mm), as
  they did only for a tool with its own outline; a park-style dwell (`plan.mechanism.cooling.dwell.style = "park"`)
  parks clear of the layer by it. A time prediction shows a limit taken this way as the config's.
- `plymeld init` writes a new machine's top speed beside its highest acceleration (its model's limits, where the model
  gives them) and its travel speed as a formula of it (`= machine.motion.speed.max`), and its print speed too where the
  model gives no print speed of its own (a QIDI Q2), as it already wrote the accelerations.
- A formula that reads a machine's or tool's value nothing sets names the setting to add and what it means; for a top
  speed or acceleration, the travel value that would stand in for it, or why it cannot (a travel acceleration written as
  `= machine.motion.acceleration.max` is worked out from it).
- The pressure-advance plate's walls print their lead-in and tail at a share of their fast speed
  (`calibrate.pressure_advance.slow`, 60 %), where they printed at a visible wall's speed: the visible speed now follows
  the machine, and on a 600 mm/s machine it would reach the plate's fast speed under its flow cap, leaving no speed step
  to read. The plate's page and output say where both speeds come from. The plate's ceiling and the extruder's highest
  filament speed reach a tool from its machine model's toolhead by the rule above, so `plymeld config` shows them on the
  tool, and the plate names the toolhead and its evidence as before.

### Fixed

- The purge tower no longer lays purges over air, where it could break off partway up a print. Above a stretch of layers
  with no tool change, where the tower is a wall and a few ribs, purging began along the ribs, most of its lines with
  nothing under them, and the ribs themselves lay in different places from layer to layer. Now every line of the tower
  lies on the tower's own plastic or, in a sparse tower, is a bridge between its ribs, and a purge lands on solid. A
  sparse tower's ribs run along both diagonals on every layer, in the same places, no further apart than the filament bridges, so
  they pull no one way as they shrink, and all four of its walls are met by one that often and fused with it; the ribs before stopped short of every wall.
- A sparse purge tower is laid on every layer, at the layer's own height, and what it lays under a purge over its ribs is as thick
  as a top over sparse infill (`plan.layer.top.thickness`). It was left out of most layers without a change and laid in thicker
  lines on the others. This takes more time and some more filament. `plan.mechanism.purge.tower.layout`, which chose between the
  two, is gone; a config that sets it reads with a note.
- The purge tower's lines turn by 90 degrees from layer to layer, as solid infill does and in its directions
  (`plan.layer.infill.angle`). Nearly all of them ran along X on every layer, so the plastic shrank the same way all the
  way up. A sparse tower's ribs, and its lines laid as bridges between them, keep their directions.
- After a tool change the purge starts on the longest line of its place in the tower and goes outward from it. A nozzle that was
  parked can be short of its first plastic, and started in a corner, on the shortest lines, all of what was missing was
  missing there.
- A brim touches the object it goes round. With `plan.mechanism.adhesion.brim.gap` at 0 it was laid half a line from the
  model's outline while the first layer is drawn in from that outline (`hardware.plate.<key>.first_layer.squish`), which
  left a strip of bare plate between the two, as wide as the squish. Its first loop now lies as far
  from the first wall as two walls do from one another, and fuses with it. A gap you set is now the one laid: it is measured
  from the first layer as laid, so a brim with a gap lies closer than before by the squish. Set a gap for a
  brim that comes off more easily.
- A brim's loops start spread evenly round it, none beside the next one's and none at a corner. They all started in a row at one
  corner, a line for a brim to part along where it is pulled up hardest.
- The purge tower's brim is its own first layer laid wider, one solid sheet with a wall round its outside, not loops round the
  tower. A tower is thrown away, so nothing of it has to come off it, and a sheet has no loops to part from each other or from the tower.
  `plan.mechanism.purge.tower.brim.enabled` and `brim.width` are as before; the sheet counts as the tower, not as a brim, in the
  time by feature and in the window's picture, and is laid no faster than the tower's first layer.
  `plan.mechanism.purge.tower.brim.overlap`, how far the loops reached into the tower, is gone; a config that sets it reads with a note.
- The pre-print check says what it read of the flow of a file that passes: `flow: every line within what its filament melts;
  the most asked for is ...`, with the line's kind and height, and the limit. It said nothing.
- A line whose flow is set above 100 % (the filament's `flow`, `plan.layer.bridge.flow`, `plan.technique.scarf_seam.flow`) is
  held to what the filament melts as it is laid. The limit was read from the line at 100 %, so it could ask for more.
- The pre-print check reads the purge tower: a print with any tower line over nothing is refused, naming the
  layer, the length and area with nothing under them, where the longest stretch is, and what lies under the layer; so is one
  whose tower has a wall with no line beside it for longer than its ribs are apart. A tower that passes is said to
  ("purge tower, solid (plan.mechanism.purge.tower.fill): ..."), with how full its layers are. It did not read the tower's lines before.
- The pre-print check refuses a print with a line, the model's or the tower's, that asks for more plastic a second than its
  filament melts (`hardware.filament.<key>.melt.flow.max`, less `plan.mechanism.motion.melt.buffer`).
- A top or bottom in round rings (`concentric-inside-out`) no longer has a ring here and there laid twice, one path going
  round two full turns with twice the plastic, a raised ring. It took an area whose middle lies half way between two
  microns, so whether a model had one, and at which rings, hung on its size to the micron.
- The pre-print check's `laid twice:` line counts a path that goes round again over itself without stopping, as it counts
  two paths over each other. A line folded back over itself, a loop's end on its start, and a scarf seam still do not
  count.
- Solid layers no longer have small holes where a fill's lines do not come out even: in a corner the lines cross, beside
  a curved edge they run nearly along, in a strip between two solid areas, in the middle of a small round one, past the
  end of a wall's line, or where two lobes of a part meet at a narrow notch over another filament's part. Each spot wide
  enough for a line gets one as wide as the spot, on tops, bottoms, bridges, the cover over a wave overhang, and the
  solid layers under them; on hidden layers a spot too short for a line with a start of its own is filled by the line
  beside it, laid wider there. A corner of a sparse infill's ground that its lines do not reach is filled too, also where
  it is hardly wider than the pinch that joins it to them. Sparse infill's gaps are as before.
- The pre-print check reads a curved island's wave beads at the model's side as its wall there, and asks for no wall at the
  foot of a side the island's layer runs down onto: a ramp under the default settings was refused for both.
- The pre-print check no longer reads a coasted path end (`hardware.filament.retract.coast.distance`) as a hole beside a
  solid fill (the pressure left in the nozzle lays it), nor a line as narrower than it is where a restore is spread over
  its start after a retraction (`hardware.filament.retract.return.distance`).
- A sharp corner no longer has a pocket between the line down its tip and the solid fill: the walls' line runs on to where
  the fill begins, wherever a line fits between them. A top or bottom in round rings (`concentric-inside-out`) keeps a
  short arc in a corner's tip where leaving it out would leave a hole.
- The pre-print check, and `plymeld render --mark-bare`, find ground left bare beside a surface's or another solid fill's
  lines. The rule for a hole inside the walls passed over any spot such a line bordered, as if it were a sparse infill's
  gap, and read only as deep into the model as its walls lie: where a top's lines did not reach into a corner, the check
  said less was bare than was (0.10 mm where 0.38 mm lay bare). It now reads all the ground solid fills lie on, leaves
  out only what a sparse infill's line borders under more of the model, and names the kinds of line beside the hole. On the
  top of the model a bare patch is a hole however wide it is; a hole joined to a wide bare area only by a crack is judged
  on its own, and so is each island of a layer beside one with wave beads. The limit is as before
  (the narrowest place a line is laid in, `plan.layer.walls.feature.min` and the slicing tolerance a side), so files
  whose solid fills leave wider ground bare, which passed, are refused.
- Changing only `plan.technique.scarf_seam.step` between two slices of one session (the window's) lays the scarf seams'
  ramps in the new steps; the toolpaths made with the old step were used again.
- Where a top surface runs under other parts standing on it (`plan.layer.top.under_parts`), the solid under them is as
  deep as under the rest of the top: `plan.layer.top.thickness`, the top layer counted. It was one layer deeper, so the
  sparse infill, and the bridge layer over it, lay a layer lower there than beside it.
- A region with `support = "always"` gets support under every downward face in it when the slice reads a plan file, as it
  does when the slice decides its own plan. Read from a plan file, the region's spot supported only the faces too steep to
  hold themselves up, so a region over a steep underside got none and the pre-print check refused the slice. A plan file
  names such a spot after its region, keeps its column's order, and a region added after the plan file was written is
  supported too.
- In an `"always"` region, a steep underside is supported at thin layers. Right under `plan.support.gap.top` its faces lie
  within `plan.support.gap.side` of the model, where no support may be laid, and they got none; their support now starts
  lower, where its column is clear of the model's side. Where no line of support can be laid in the region at all,
  `plymeld plan` refuses, saying why, instead of the pre-print check once everything is sliced.
- An `"always"` and a `"never"` region that only touch are no longer refused as over the same faces, unless a level face
  looking down lies on the height they share. Regions over the same faces are refused before the search, not after it;
  with the pose left to the search, that is said before it where it holds in every pose, else once the pose is chosen.
- A surface in round rings (`concentric-inside-out`) no longer stops the slice with an error (`Index -1 out of bounds`)
  where the ground left for a ring between two of its arcs is so small that it holds a single point of the line. Nothing
  is laid there.
- A ring of such a surface that just touches the end of its region, as at a pointed corner's tip, stays inside the region.
  The rest of the ring was laid over the walls and a little past the model's outline.
- A calibration plate's first layer takes the filament's whole minimum layer time where that is longer than the layer. Its
  wait was short by one travel from the parking place, about a tenth of a second, which the first layer does not make, and
  the plate could be refused by its own check. The end g-code's moves no longer count as the last layer's time in that check.
- `slice`, `plan`, and the window's slice say when a config uses a setting's old name, or one that was removed. The
  note was lost on its way.
- A file that sets a setting under its old name and its new one reads as the new one says, whichever line comes first.
- The layers over a wave overhang keep their slow speeds on machines that read arcs. A path fitted to arcs was laid whole
  at its feature's speed, so inner walls and solid fill over the beads ran at full speed (111 mm/s on a Benchy where 4
  was planned); only outer walls and straight lines were slowed. A lifted bridge's layers after its first were open to the same.
  Such paths are now fitted to arcs stretch by stretch, each at its own speed. A wave bead over an earlier layer's beads
  is laid at the waves' own speed (it was laid at twice it), and ironing over the waves no faster than ironing.
- A wave overhang's fronts no longer lay more plastic than the strip each covers. The last front lay as close to the one
  before as the overhang's edge left it, with a whole bead's plastic: up to several times the others' along the free
  edge. Where that edge is equally far out all along, the fronts are now spaced evenly, a little closer than
  `plan.technique.wave_overhang.spacing`, so the last lands on the edge and all lay the same per area; elsewhere a
  bead is thinner by as much as its strip is narrower. A bead no longer turns back on itself at its ends, laying a
  short stretch twice. The filament plate's check holds each waved front to its strip.
- The filament plate's first layer prints at the filament's first-layer temperature (`temperature.first_layer`, or
  `plan.mechanism.temperature.first_layer` where a plan sets one, as a slice's first layer does), as every other
  calibration plate's does; the bases above it heat toward band 1's temperature as they print, and the head parks and
  waits for it before band 1's first layer, so nothing read prints before band 1's temperature. It printed at the
  hottest band's, so a first-layer window measured at the first-layer temperature was not used on the plate, and the
  warning said so naming `temperature.first_layer` for a temperature that came from the band. The wave shelves alone
  follow the same rule: the first layer at the first-layer temperature, then the shelves' own. The g-code's conditions
  block (`first_layer_temperature`), the plate's page, and its summary say the first layer's temperature, where it comes
  from, and where the plate changes to band 1's.
- A first-layer window is read at the temperature the first layer prints at: the plan's
  `plan.mechanism.temperature.first_layer` where it sets one, else the filament's. The warning for a window not used at
  that temperature names it and where it was set: the setting and its file, a calibration plate's own value (the band's,
  `--print-temp`, the filament's first-layer temperature), or the plan's; a formula with the values it reads and theirs.
- The search's estimate of support's plastic (`support ~N mm³` beside a decided technique, support.mass or support.volume
  in the scores, and the support time in the quick time estimate) is the plastic support lays: under each face, the
  interface layers below the top gap and the body's lines at `plan.support.spacing` and its loop below them, at the
  layer heights, line width, and interface spacing support is laid with. It was the whole column of air under the
  faces, several times the plastic support lays, and the estimate shown beside a decision was as far off. The scores
  weigh it against a unit of the same plastic: what support's body lays in one pad's column 10 mm tall (the pad
  `plan.support.spacing` squared), 5.95 mm³ with the bundled values for a 0.4 mm nozzle, where the unit was that
  column's air, 40 mm³. The plan's facts say how the unit is made.
- A plan file keeps its planned inserts. `plymeld plan -o` writes each insert it planned an object with under the object
  (`plan.object.<key>.insert.<key>`: its box and top). An insert given only on `plan`'s command line was not written, and
  a slice from the plan file printed with no pause and no cover over the socket. A slice given an insert the plan was not
  made with, or one changed since, is now refused, naming the insert, its values beside the plan's, and the plan's inserts.
- A plan file keeps the plate's layout. `plymeld plan -o` writes the gap between objects and the order one at a time
  where the config sets them (`plan.objects.gap`, `plan.objects.order`), and where it laid out each object
  (`plan.object.<key>.position`, the center of its box). A gap given only on `plan`'s command line was not written, and a
  slice from the plan file laid the objects out again at the default gap without saying so. A slice that would lay an
  object out somewhere other than where its plan file put it is now refused. The message says where each object lands
  against where the plan put it, and what the layout is worked out from.
- A wall loop is laid into an acute corner of the outline whose side curves near the corner, as it is into a straight
  one. There the loop's tip could stop a few hundredths of a millimeter short of the corner, which was then not read as
  a corner: the loop was cut across it and the corner's tip laid as a short line of its own, an outer wall with its two
  ends at the corner, on some layers and not others along a curving edge.
- Internal solid infill is no longer laid as scraps. A strip of it narrower than a line's spacing (the shell beside a
  steep face, a fraction of a line wide) was crossed by its lines as a zigzag of line ends a fraction of a millimeter
  each; it is now left out, as a hairline is, the walls beside it and the layer over it closing it. A path of internal
  solid shorter than two of its line widths (a stub at a corner, a loop round a corner's speck) is left out as a sparse
  stub is: each was a travel, often a retraction and its restart, for a dab of plastic.
- The pre-print check no longer refuses outline as bare where no line belongs or where a line already covers it. It
  read every line as the walls' usual width, so the outline beside a wider line (a band laid as one line as wide as it,
  ending on the outline) read as bare where that line's bead covers it. And it judged a point as holding a line where the
  disc a line needs fitted within its tolerance (0.1 mm) of the point, so a neck narrower than the narrowest line,
  where the planner rightly lays none, read as bare near its ends. Each line is now read by its own width, and a point
  holds a line only where that disc, set against it, lies inside the model and clear of every line.
- Where parts of two filaments meet at a junction (one part's sharp tip pointing at a third part's edge), the pocket each
  filament's walls leave there may each be narrower than the narrowest place a line is laid in, and together one hole
  wider, which the pre-print check refused. Each filament's pockets are now measured with the ground the other filaments'
  walls leave bare beside them, and one that is part of such a hole is given a line. Where the tips of two filaments meet
  at one hole, only the filament holding more of it lays the line, so no two lines lie over each other there. Each
  filament reads the others' walls as first built, so the result does not depend on which filament is planned first.
- A part's sharp tip set in another part: its outer wall, mitred into the tip, stops short of it, round, as a line does,
  and the pocket it leaves there (up to about a quarter of a millimeter across at 30 degrees) is now given a line as the
  inner walls' pockets are. It was left bare, closed in by the other part's walls, and the pre-print check refused it as
  a hole inside the walls. At the object's surface the tip is the outline's corner, open to the outside, and is left as
  it was.
- The pre-print check reads a scarf seam's ramp and the pass laid over it at the loop's end as one line. Each is as wide
  as the line and only its share of the layer thick; read alone on the layer's whole height, the ramp's start read a
  fraction of a line wide, and the ground beside it was refused as a hole inside the walls.
- The pre-print check's refusal counts every problem it found: `check: 41 problem(s) in FILE (...); 30 of them listed`.
  It lists the first 30 of each object's problems against the model, in layer order, and said only those 30, as if they
  were all. The window's slice step says the same count, and its Check pane says how many more it does not list.
- A travel's lift (`hardware.filament.<key>.retract.z_hop`, and a short hop's `retract.short.z_hop`) is made straight up
  where the head is, before it moves sideways. Made on the travel's move, the nozzle left at the layer's height and passed
  over what was laid beside its start (the rest of a top it had just finished, a thin post's top) with almost none of the
  lift under it. Each lift is now a move of its own, which the Z axis's speed and acceleration limit.
- A thin post's sparse infill is laid on every layer again where the hidden core is on (`plan.technique.flat.core.layers`
  above 1). The core gave each group of layers one pass of the pattern at the group's height, and a core narrower than
  the pattern's cell fell between its lines, leaving the post hollow inside its walls. What is too narrow for the
  pattern at the group's height (`plan.layer.infill.narrow.cells`) is now left to each layer, which lays it by the narrow
  rule (`plan.layer.infill.narrow.fill`).
- A part's own motion and cooling values now apply to its lines: its speeds and speed factor
  (`plan.object.<key>.part.<part>.mechanism.motion.speed.factor`), its accelerations, its part fan, and its minimum layer
  time, also where the part prints with its object's own filament or shares its tool with another part. The rest of the
  object keeps its own values; a part's minimum layer time holds the object's whole layer to it where the part has lines
  in it, on a plate of several objects as for one alone. `plymeld slice` warns about any value set for a part that
  nothing in the slice read. Parts that set the same values are planned together, and each part's own value counts as
  read for its lines.
- A travel's route (`plan.mechanism.motion.avoid_crossing` and `.detour.*`) is the plate's alone: the writer routes a
  layer's travels together, around every island on it, from one object or part to another. Set on objects of a plate
  of several, the first object's value routed every object's travels and the others' changed nothing; set on a part, it
  changed nothing. Either is now refused with that reason.
  Whether a travel retracts inside an island (`.no_retract_in_island`) is decided per object, so an object's own still
  applies and a part's own is refused.
- On a plate of several objects, the values the g-code writer applies come from the line they apply to, or from the
  plate, and no longer from the first object for every object. Each line's filament gives the part fan and the layers
  it stays off (`hardware.filament.<key>.cooling.fan`, `.cooling.fan_off_layers`), and the shortest travel that retracts
  (`.retract.travel.min`). The string and restart measures read the short hop (`.retract.short.travel.max`) and the
  restart lag (`.retract.restart_lag`) the same way; before, a part in another filament was measured by the first
  object's filament. Each object's own slow-down style and cooling dwell (`plan.mechanism.cooling.slowdown.style`,
  `.dwell.*`) apply to it. The start template's temperatures are the first printed line's, in the tool it selects. The bed is one per file:
when the plate's filaments disagree on its temperature, `plymeld slice` warns, naming each filament, its values, and
the ones used.
  Between objects and at the end of the file, the head retracts by the filament it has just laid. A travel clears
  what is printed by the widest nozzle bore among the plate's tools. The prime line is laid once per file, beside
  whichever object prints first, at that object's first-layer width. Its settings (`plan.mechanism.adhesion.prime.*`)
  are the plate's alone. Set on the first object, they used to apply to the whole plate; set on any other object, they
  did nothing. Either is now refused, with that reason.
- A travel left unretracted (inside its island, `plan.mechanism.motion.no_retract_in_island`; between interior fills; a
  step onto the outer wall; a speck's hop) retracts where it crosses the hidden core on a layer that does not lay it
  (`plan.technique.flat.core.layers` over 1): there it ran over open air, not over the layer's plastic, and drew strings
  inside the part. The string measure (`string_risk`) now counts such a travel as over open air; it took every travel inside
  an island as covered, and could not see these strings.
- An outer wall is one closed loop round a corner where one side curves away from it. Where the loop's fit (the
  outline shrunk to the loop's middle) turned sharper than 60 degrees, the loop was cut across the corner short of it,
  and the corner's tip was laid as a short line of its own with both ends at the corner. On a leaning part whose
  corner moves along a curved side from layer to layer, those ends lined up as a ragged edge. Each loop is now mitred
  into such a corner, within the loop's inset from the outline, down to the corner set by the new
  `plan.layer.walls.corner.angle.min` (30 degrees, a placeholder; 60 or more keeps the old cut). The corner's tip is
  added only where the outline turns by at least `plan.layer.walls.corner.turn.min` within it (60 degrees, a
  placeholder), so a band narrowing past a loop's end is not mistaken for a corner. Where two pieces of a loop point at
  each other across a pinch, they still stop short of each other.
- Tree support's interface is left out under a face nothing holds up: no branch, interface below, or model within the
  filament's overhang step, under any of its parts. Such a face (a narrow hole's rising ceiling, its slivers one layer
  wide each too narrow for a tip, between the tips' lattice points) had its interface laid in the air as dabs, each
  with travels to it, holding nothing up. A face held up somewhere keeps all of its interface, as before.
- A small overhang beside an undercut wall gets its tree support tip. A point of the tips' lattice inside the object on
  the tip's layer counted as the overhang's tip, though no tip can stand there, and the overhang got none.
- What the walls leave about two inner lines wide is laid by the line along it, not handed to infill as a piece too
  small for an infill line. A band between walls whose leftover hovers at that width (a ring between two faceted
  outlines, such as a flat rim beside a curved island's layers) gets its middle line all the way round: a speck a few
  microns wider than two lines was taken as infill, left bare, and cut the middle line short on each side of it. A
  channel about two lines wide between an island's wall loops is laid by its line where it bulges a little: a stretch
  just two inner lines wide between the walls' bands was handed to infill, no sparse line crossed so short a piece, the
  line along the rest of the channel stopped a line's width short of it, and the walls' beads, which reach a little past
  their bands, left the bare ground there narrower than two lines, a layer here and a layer there where such a channel's
  width wavers. The pre-print check refused both as holes inside the walls. What the walls leave goes to infill now only
  as pieces somewhere two inner lines wide between the beads beside them, and by the slicing tolerance a side more; a
  narrower piece is laid as a thin area. Larger infill regions keep their shape.
- The pre-print check reads a small loop written as arcs (G2 / G3, `hardware.machine.<key>.firmware.arcs` on) where it is laid. It read each
  arc as chords up to 0.5 mm long, which on a loop under a millimeter round lie a few hundredths of a millimeter inside
  it, so the middle of a small disc, wide enough for infill, read narrower and was refused as a hole inside the walls.
  It now reads arcs as chords lying no more than 0.005 mm inside them.
- A part's acute corner on the object's surface beside another part keeps its outer line. Where the line in the corner
  was a little shorter than it is wide (once its reach into the walls is set aside), it was left out as a dot beside
  another part, though laid it is longer than an outer wall is wide and the other part's walls lie well behind the
  surface there: the outline was left bare along half a millimeter, which the pre-print check refused. Such a dot is now
  left out only where it is laid shorter than the outer wall's width.
- A pocket where a notch pinches a wall loop gets a line. Where the notch (another part cut into the island) pinches a
  loop, the loop is cut back at the pinch and turns sharply beside the loop round the notch. A loop's band was read with
  mitred corners, which claim ground past a sharp turn that no bead lays, so the pocket between three beads was given no
  line, and the pre-print check refused it as a hole inside the walls (a quarter of a millimeter wide). The thin areas
  are now read from the loops' bands as their beads lay them, where that leaves a pocket as wide as the narrowest place a
  line is laid in.
- A narrow island's line between its walls is laid toward the outer wall's start where that saves a retraction. Where
  pockets cut a thin face into narrow islands (each laid as a loop with a line along its middle), the line, laid before
  the loop, was laid away from the loop's start whenever the head came from that side, and the travel back along the
  island to the start retracted: a restart, and its blob, on the outer wall's start, on such an island every layer or
  two. Of the two ways to lay the walls before an outer wall, the one whose step onto its start needs no retraction is
  now taken where only one of them does; otherwise the shorter, as before.
- `plymeld plan` and `plymeld slice` no longer stop with an error ("Collection contains no element matching the
  predicate") where a band filled with loops round a hole has a loop that touches the hole's edge without entering it:
  that loop is laid whole.
- In the setup, the end, pause, and picture g-code each say where their own value comes from; where a model's evidence
  did not name the value, the end g-code showed the start's evidence instead.
- In the window, dragging the 3D view on the stage's Plan tab turns it at full speed, as on the Model and Layers tabs.
  It turned only a little and then stopped following the mouse: each new picture of the view, drawn while you dragged,
  made the plan drawn over it lose the drag.
- `plymeld plan` no longer runs out of memory weighing curved islands on a wide model with a deep curved top, such as a
  stand with a large hollow dish in it: it needed several GB more than the usual heap, and now plans within it, with
  the same decisions.
- A curved island's lines follow its surface within the slicing tolerance along its whole length: a line crossing many
  of the surface's bends (a wall along the island's edge) could run out of splits and stray past the tolerance, and a
  short move at a bend whose plastic rounded to nothing was merged without regard to its height. The pre-print check
  refused such lines ("straying off the layer's surface").
- With flat tops ironed, the flat layer over a curved island's start irons only its own part of the top. Where a crease
  bounds the island, the ironing over the floor of a cup ran on over the ground the island's layers print, at the flat
  layer's height, and the pre-print check refused those lines as outside the model.
- The pre-print check's reading of a curved island's head clearance no longer takes time by the print's whole footprint
  for every few lines: on a wide model it took minutes, and now takes seconds.
- The pre-print check finds a curved island's start on the same flat layer as the slice: an island whose start lay a
  fraction of a µm under a layer's top was read from the layer under it, and every line of its layers was refused as off
  its surface.
- A curved island locked by a point on its cap (`plan.object.<key>.island.<key>.x` and `y`, no start) starts no lower
  than the first layer's top, as an island the plan decides does. With thin flat layers, the best start can be the
  lowest one read, and a locked island could start under the first layer, which `plymeld slice` then refused. A start
  locked under the first layer's top (`island.<key>.start`) is now refused when planning, saying why and the lowest
  start allowed.
- A curved island whose own layers are as thin as the tool allows where they dip most
  (`hardware.tool.<key>.layer.height.min`), as with flat layers little thicker than that, no longer has a layer
  refused by the pre-print check as a µm under the tool's thinnest. Its layers' tops are put on the file's µm grid,
  which could leave one up to a µm thinner than planned, and the check rounded the heights it read from the file
  again. The island's layers are now planned a µm over the tool's thinnest (and under its thickest), and the check
  reads each curved layer's height without rounding it again, judging a thickness within the file's µm step.

## [0.20261207.0] - 2026-12-07

### Added

- Pressure advance is written with the machine model's own command: `hardware.model.<key>.pressure_advance.command`,
  `{pressure_advance}` standing for the value, and `.unit` (`s` or `ms`), with its evidence. The bundled models carry
  Klipper's, `SET_PRESSURE_ADVANCE ADVANCE={pressure_advance}` in seconds, so their files are as before. A pressure
  advance set for a machine whose model has no such command is refused, with what to set, rather than dropped.
- The bundled Creator 5's and Q2's toolheads give the pressure-advance plate a ceiling of 0.2 s
  (`hardware.model.<key>.toolhead.<key>.calibrate.pressure_advance.max`): their extruders drive the filament at the
  nozzle, and values above about 0.2 s belong to a long filament path. The Creator 5's toolheads give the extruder's
  highest filament speed for a push, 50.7 mm/s (`toolhead.<key>.extrude.speed.max`), measured, its evidence in the bundled model; a tool's own values win over its toolhead's.
- `hardware.machine.<key>.firmware.own_pressure_advance = true`: the machine sets its own pressure advance, and plymeld
  writes none, whatever the machine, a tool, or a filament sets.
- The g-code check reads pressure advance back: every command setting it sets the config's value for the tool in hand,
  and none is set where the config sets none or the machine sets its own.
- `plymeld calibrate pressure-advance`: a plate of straight single-line walls on one base, each printed toward the back
  on every layer, a slow lead-in, a fast middle, and a 10 mm slow tail, at its own pressure advance set just before it.
  Too little leaves a groove up the wall just after the speed-up and a ridge just after the slow-down, too much the
  other way round; the value is where the grooves turn into ridges. Two rows, the same values rising and falling, a
  square corner beside each wall; the values 0, then from the tool's lowest value
  (`hardware.tool.<key>.calibrate.pressure_advance.min`, 0.01 s unless set) to the plate's top, each a fixed ratio below
  the next, so one plate brackets a short filament path and a long tube; or `--values`, or evenly inside `--bracket` for
  a finer plate. Every value is held to its label's resolution, 0.1 ms. The lead-in and the middle (at least 10 and 30
  mm) grow together until, by plymeld's pressure model, the pressure settles within them at the plate's highest value,
  so the slow-down mark reads opposite to the speed-up mark on every wall; their lengths depend on the plate's speeds
  and acceleration (at 100 and 170 mm/s and 10,000 mm/s2: 10 and 30 mm up to 0.1 s, 22 and 64 mm at 0.5 s, 43 and 127
  mm at 1 s). The first plate's top is the lowest of the tool's ceiling (`.max`: its machine model's toolhead's where
  that gives one, else 1 s, the top of the typical range in Klipper's guide), the highest value the extruder's push
  allows, and the highest value whose walls fit the bed; the plate and its page say which, and what the ceiling would
  need. Given values whose walls do not fit, or that would push the extruder past its limit, are refused.
  Every line the plate lays, its base, its labels, and its walls' slow and fast stretches, runs at no more than 75 % of
  the filament's measured maximum flow (`hardware.tool.<key>.calibrate.pressure_advance.share`), the labels at a visible
  wall's speed. Where the extruder's highest filament speed is known (`hardware.tool.<key>.extrude.speed.max`, or the
  machine model's toolhead's), every move at a wall's value, its step and its corner from rest, keeps the extruder within
  the same share of it, by the push the firmware's pressure-advance smoothing gives (Klipper's triangular weighting over
  `hardware.model.<key>.pressure_advance.smooth_time`, 0.04 s unless set); the plate's check reads each move's push back
  from the g-code. The first layer is laid at the first-layer line width, and the plate's conditions say so.
  The base is a strip per wall with a gap between neighbors, joined by break-off tabs, so the plate lifts in one piece
  and each wall snaps out on its own strip, which carries its row's number. A hole in the base marks each speed change, an arrow the way each wall
  prints, each value is written in front of its wall in milliseconds; the page draws the three readings and how to read
  a wall held against a light and in a raking light, a fingernail as a cross-check, and gives no levelling step.
- `--confirm VALUE --confirm-step S`: the value and its two neighbors, each at three flow steps; a machine that sets its
  own gets `--confirm machine`, its own value with no command written.
- `plymeld calibrate pressure-advance readings` and `values`: the sheet to fill in (groove, flat, or ridge at each mark;
  bulge, sharp, or round at a corner), and the value from it: the middle of the bracket between the highest groove and
  the lowest ridge, written as the filament's `pressure_advance` (the tool's with `--into tool`) with the plate, its
  conditions, and the bracket in the note above it. Refused, saying why, when nothing flips, the two rows disagree by
  more than one wall's place on the plate, the readings are out of order, or a wall reads the same at both marks. The
  corners are a reading of their own: where they flip from bulge to round, reported beside the walls' bracket with
  whether the two agree; the value is the walls'. It names the next plates as commands that run as printed: a fine plate inside the bracket, or
  the confirm plate with exactly the bracket's ends as the neighbors (`--confirm-step DOWN,UP` where the two steps
  differ by the labels' 0.1 ms); it names the fine plate's steps as the plate will print them. Where two or more walls
  in a row read flat at both marks (a flat span), any value in the span prints the same at the plate's flow step: the
  value is the geometric middle of the rows' overlapping spans (the plate spaces its values by a fixed ratio), the span
  is stated and written in the note, rows whose spans do not overlap are refused, and no finer or confirm plate is
  named, since neither would show more; the page says how to read a wall flat and what a flat span means.
- Support in another filament than the material it holds up, set by the job for the plate or an object:
  `plan.support.filament.petg = "pla"` lays the support under PETG in PLA, and `plan.support.interface.filament.pla =
  "pva"` lays the interface under PLA in PVA. The keys are the filaments' keys in your config (`hardware.filament.<key>`),
  not a model's filament numbers. A pair changes only the support it names: support under a filament with no pair, and
  the support body under one with only an interface pair, prints where it prints without the setting; an interface with
  no pair of its own follows its support's. Each support filament is laid with its own temperatures, flow, speeds,
  retraction, and cooling, with tool changes, the purge tower, and preheat as for any filament. A column of support under
  parts of several filaments takes the filament of the one it holds up most. A support filament must be loaded on a tool;
  `slice` and `plan` say which filament lays each object's support, and the pre-print check refuses support laid in
  another. With none set, support prints as before.

### Changed

- A calibration plate's refusal (a plate that does not fit, a value the config does not give, readings that give no
  value) prints as plymeld's other refusals do, its cause on one line (any details on lines of their own below it),
  without the command line's usage; a mistake in the command line's own form still shows it.
- A command reading the config folder's files (no `-cf`) says so once, where a calibration plate said it twice.
- A print's or a plate's prediction prints over several lines, one fact each: the time and filament, then the motion
  limits from each place they come from (the config, or the machine model with its evidence), then the tool changes,
  where it ran as one long line; the melt and flow plates print it so too, where they gave the time alone.
- Every calibration plate's output, and every `readings` and `values` report, keeps each line within 200 characters,
  a path counted as its file name, whatever the length of the config's own names: a longer line breaks where its facts
  part (between sentences, then clauses, then items; inside a parenthesis only where no break outside it is short
  enough), its later lines indented. The flow plate's patches and the melt plate's rows take a line per fact; a next
  plate `values` names is its command alone, on a line below what it makes.
- The note a calibration's `values` writes above a value in the config, the notes in the files the motion, ironing,
  and seam plates' `values` write, and those atop every readings sheet are wrapped between words at 120 columns, each line starting `# `, as the config
  files' own comments are, where each of their parts was one long line.
- No calibration plate tells you to level the bed: each says, in its output and on its page, what its file does where it
  runs the machine's levelling or was made with `--no-level`, and otherwise names levelling as the print starts as an
  option where the printer's connection can (`plymeld printer send --print --level`), as the pressure-advance plate does.
  The melt and flow plates say it too, where they said nothing.
- Every calibration plate's page has you set the printer's speed and flow to 100 % before printing, as the
  pressure-advance page does: the plate's speeds and the plastic it lays are the readings' conditions.
- A note in a values file or a readings sheet that ran over several lines is joined before it is wrapped, so it reads
  as one paragraph, its items each still their own.
- The stroke font's "1", in every plate's raised labels, has a base and a flat flag at its top, where a slanted flag
  made it read as an arrow; its decimal point is a short upright bar two lines long, where a dot was a single short line.

## [0.20261128.0] - 2026-11-28

### Fixed

- A Linux command line updated from 0.20261120.0 by `plymeld update` draws pictures. Every command that writes one
  stopped with "Fontconfig head is null, check your fonts or fonts configuration": the update left out the empty `lib/`
  folder beside the program, where the fonts of a picture's text look for their configuration. The command line no
  longer depends on that folder being there: where it is missing, the command line makes it, and where the program's
  folder cannot be written, it uses a folder in plymeld's cache instead.
- `plymeld calibrate first-layer values` writes a filament's window on one build plate when the file already holds its
  window on another (e.g. a first-layer plate printed on your own `cool` plate, with `first_layer.window.pei` for
  plymeld's bundled `pei` plate already there). It refused with "the window written does not read back (... there is no
  build plate 'pei' ...): nothing written": its check after the change knew no build plate but the one being written. It
  now checks the window it writes against the build plates a slice knows (your config's own and plymeld's bundled ones),
  and still refuses a plate that is in neither. Slicing read such windows correctly throughout.

## [0.20261127.1] - 2026-11-27

### Changed

- An outer wall is never widened or moved to share a slit behind it. Where a slit too narrow for a line lies between
  the outer wall (round the outline or round a hole) and the line inside it, the outer wall keeps its width and place
  along the face, and the inner wall beside the slit takes all of it (it took half, the outer wall the other half); two
  inner walls still share a slit between them half each. Where only the outer walls cross an area (a web between a hole
  and the side about two lines wide), the slit between them stays, inside the part: up to 0.12 mm wide on a web 1.0 mm
  wide, narrower than the pre-print check's hole floor.

### Fixed

- A part of another filament buried just behind a face no longer moves the face's outer wall. Where the area in front of
  it is too narrow for all its walls (its two outer walls and a line between them) and the inner walls turn away from the
  face to run behind the part, the line between the outer walls stopped short of that turn: its round end left a pocket
  0.1 to 0.15 mm wide behind the outer wall at each end of the part. It now runs on into the inner wall it meets across its way,
  reaching into it as a line's end reaches into a wall (`plan.layer.infill.wall_overlap`), as it already did where the
  wall's nearest point lay ahead of it. And a wall loop widened where a slit too narrow for a line lies beside it no
  longer widens along the whole of a long edge: it widens and moves over one step where the slit begins and ends. The
  pocket read as such a slit, and the face's outer wall was laid up to 0.045 mm wider and up to 0.023 mm further in,
  slanting along the whole face from one end of the part to the other on every layer the part spans, with a step at its
  end: the wall stepped in at the layer where the part begins and out at the layer after it ends, and sideways at the
  part's end on every layer between.
- The packaged Linux command line draws pictures. Every command that writes one stopped with an error before writing
  it: `plymeld render`, `plymeld render-plate`, `plymeld layers --png`, the instructions page's picture of
  `plymeld calibrate` (after writing the plate's g-code), and `plymeld slice` where the pre-print check draws a layer.
  The machine's preview pictures in the g-code were not affected. The command line's folder now holds a `lib/` folder,
  where the fonts of a picture's text find their configuration; `plymeld update` makes it in an install from the tar.
- The Windows command line draws pictures. As on Linux, every command that writes one stopped with an error before
  writing it (`plymeld render`, `plymeld render-plate`, `plymeld layers --png`, the instructions page's picture of
  `plymeld calibrate`, and `plymeld slice` where the pre-print check draws a layer).
- On Windows, a glob reaches plymeld as it was typed. `plymeld slice -cf config\0*.toml ...` in cmd or PowerShell, or
  through the window's program, stopped with "got unexpected extra arguments": the program's runtime replaced an
  unquoted glob by the files it matched before plymeld read it, so `-cf` got the first file and the others were left
  over. plymeld expands its globs itself on every platform, in natural order. `plymeld migrate` and
  `plymeld investigate slice` and `plan` take a glob of files too, where they took files only and the runtime expanded
  a glob for them on Windows.
- `plymeld updates --check` and `plymeld update` say in one line that they could not reach the update feed, naming its
  address, where they stopped with a Java stack trace.
- `plymeld schema --markdown` refuses a page that does not exist by name, where it stopped with a Java stack trace.
- Where undersides are laid as bridges (`plan.faces.under.technique = "as_laid"`), an area hanging off one side is now
  bridged outward from its supported edge, each line anchored on what is printed at one end. No line over such an area
  lands on printed material at both ends, and the bridge direction, which favors lines anchored at both ends, took the
  lines lying on its anchor (the strip where the bridge reaches into the material around it) for those: every such area
  got its supported edge's direction, its lines across it resting on nothing at either end, and areas hanging off one
  edge at different angles all got the same direction. Now, where no line over air can land on printed material at both
  ends, the direction is the one with the most of its lines over air anchored at one end at least, per area. A span
  between two printed supports is bridged across it as before, and undersides grown as wave overhangs (the default) are
  laid as before.
- The pre-print check reports a bridge line over air with nothing under either end: neither the model below it, nor
  support with no part of the model between (a line's end held where printed material lies under it or one line width
  past it). A warning line of the slice says the layer, how many lines and how long, and where the longest lies, with a
  picture of the layer; the file is not refused for it.
- With support decided per overhang, an underside level over air that a gently sloping underside leads up to from the
  bed is now supported whatever the weights, as any overhang hanging off one side further than a line width is. The
  faces needing support form one overhang region where they meet, and a region was read for hanging off one side at its
  lowest layer alone; one rising from the bed was not read at all, and the level underside at its top, however far it
  reached over air, was left to the weights. A region standing on the bed is now read at each level face of it higher
  up; a region above the first layer is read at its lowest layer, as before.
- The plan's figure for the overhang area support holds up counts the level faces on top of an overhang region: a face
  whose height a single-precision number holds only roughly read its middle a fraction of a micron above the region's
  top, outside the support spot under it, and was counted as unheld, in the figure and in the weights' droop.
- The AppImage runs every command: `./plymeld.AppImage --version`, `./plymeld.AppImage slice ...`, and
  `./plymeld.AppImage update` run the command line it holds, with the same arguments, input, output, and exit status,
  where they opened the window (and printed nothing). Its `update` updates the AppImage through its own updater, and
  leaves the command line's download (`plymeld-linux-x64.tar.gz`) as it was, as that download's `plymeld update`
  leaves the AppImage; the window's program that started it is not counted as another plymeld process running from the
  install, and the updater waits for it to exit. The same holds for the Windows window's program (`plymeld-ui.exe`),
  whose output shows where it is redirected. `--help` prints the command line's help and the window's own options.
- The window's program refuses an argument it does not know, naming it, with exit status 1, where it ignored it and
  opened the window.
- An AppImage installs the update it downloads (from the window's bar or `update`). Velopack's updater ran from inside
  the AppImage, whose files are readable only while it runs, and stopped as the AppImage exited, before it had changed
  anything; it now runs from a copy beside the downloaded packages (`/var/tmp/velopack/plymeld/updater/`).

## [0.20261120.0] - 2026-11-20

### Added

- `plymeld render FILE.gcode`: pictures of what any g-code file lays down, read from the file alone (no slicing, no
  printer). Layers seen from above (`--layer N`, the first layer 1; `--layer-at-z MM`; `--layer-range A..B` with
  `--layer-step K`; the middle layer when no view is given) and cuts through it: `--cut-y MM` (seen from the front),
  `--cut-x MM` (from the right), `--cut-line X0,Y0:X1,Y1`, and `--cut-plane PX,PY,PZ:NX,NY,NZ`, each line crossing the
  plane drawn as its bead's cross-section, heights stretched so a layer is at least 3 px tall (`--height-stretch`),
  `--z-range Z0..Z1` for some heights, `--cut-depth MM` for the lines beside the plane; `--cut-z MM`, a level plane seen
  from above, each bead it crosses as wide as it is at that height. The whole print: `--outside SIDE` (front, back,
  left, right, or top: the nearest bead at each point) and `--3d` (from the front-left above, or `--3d-from TURN,TILT`),
  each bead shaded as a tube; `--compare-with OTHER.gcode` makes each picture three panels, this file, the other in the
  same frame and scale, and where they differ. `--outline-of MODEL` draws the model's outline over a layer or a cut,
  placed as plymeld placed it for the file; `--mark-bare` and `--mark-laid-twice` mark, on a layer, the ground no line
  covers inside the walls, the outline left bare, and plastic laid twice, by the pre-print check's own rules with the
  settings in the file's source block (a file of one object on flat layers), their sizes in the caption. Each line as wide as the plastic it lays (`--line-width
  plastic`, the default; `declared`; `center`), colored by `--color-by` feature, tool, speed, flow, width, height, fan,
  temperature, order, or layer-time. `--only-object`, `--only-part`, `--only-tool`, and `--only-feature` choose lines,
  `--others faint` keeps the rest in gray; `--layers-below N` adds the layers under it; `--show` marks travels, seams,
  retractions, starts, and tool changes. `--around X,Y --span MM` or `--bed-window` frame a part of the bed,
  `--same-frame` one frame for a whole run. The default scale sets the closest lines at least 3 px apart; where it
  cannot, each feature's area is drawn as a flat region with its outline, at most 2048 px on its longer side, and the
  run names the `--span` that would resolve the lines (`--allow-unresolved-lines` draws them anyway; `--px-per-mm` or `--picture-size` set the scale).
  PNG or SVG (`--format`), into `<file>.render/` or `-o DIR`, with `--sheet` for all of a run's pictures in one image
  and `--print-files` for the paths alone; `--list-features` and `--list-objects` print a file's names. Arcs (G2, G3)
  are read; a file plymeld wrote gives its filaments' colors and diameters from its source block. Every caption says
  what was drawn; an option that applies to no picture asked for, or two that cannot both hold, is refused, naming them.
- The pre-print check finds plastic laid twice: a spot of a layer where two lines lie over each other further than
  neighboring lines overlap by plan (their beads' rounded flanks, the slicing tolerance, a line end's reach into the walls,
  `plan.layer.infill.wall_overlap`, and fuzzy skin's thickness allowed), wider than the narrowest place a line is laid in.
  Ironing, wave beads, a line over itself without stopping, and sparse infill lines crossing each other are not judged.
  `slice` reports it in a `laid twice:` line beside the seams and strings (the window's console too): the number of
  spots, their area, the layers holding one, and the widest (its layer, place, width, area, and the two kinds of line),
  with a picture of each such layer among the check's pictures. It does not refuse the file for them: the planner still
  lays some plastic twice itself, in places on ordinary models.
- A curved island over an object of parts in several filaments or settings (`plan.object.<key>.island.<key>`): every
  part inside the island follows its layers, each laid by its own filament, settings, and tool in its turn of the layer,
  the parts meeting in the island's layers as they do in flat ones. Each island layer is a layer among the flat ones: its
  filaments are ordered and changed as any layer's (each layer starts with the filament the one before ended with), a
  change there purges into the tower at the flat layer's height. It was refused ("an island is laid as one"). The
  pre-print check reads each island line against its own part's tool. Not yet on a plate of several objects (refused,
  saying so), and the plan does not weigh such an island unlocked: a plan locks it.
- A curved island locked with no start where no start removes stair-step by the survey's measure takes the start that
  steps least (it was refused: "no start removes stair-step from its top"); the plan's facts say how much more its own
  layers step than flat layers there. Unlocked, such a cap still gets no island.
- Short walls slower: with `plan.mechanism.motion.short_walls.length` set, a wall line or loop shorter than it prints
  no faster than `short_walls.speed` (bundled: half the visible lines' speed, a placeholder). With
  `short_walls.full_length` set too, a wall between the two lengths prints no faster than a speed rising in a straight
  line from `short_walls.speed` to its own, the whole wall at that one speed; unset, it is a single step at `length`. A
  scarfed loop counts as long as its loop. Unset, nothing changes.
- A line no faster than it can hold steady: with `plan.mechanism.motion.steady.share` set, every printed line is laid no
  faster than the speed at which that share of its length is laid at a steady speed, starting and stopping at rest at
  its acceleration: `sqrt(acceleration * length * (1 - share))`, the whole line at one speed. Not the purge tower, the
  prime line, a lifted bridge's own speeds over air, or a line of no length (it lays nothing). Unset, nothing changes.
- `plymeld printer send` refuses a file with a number a printer may refuse or act wrongly on, before anything is sent,
  naming each line: a value that is not a finite number, a move at a feed rate of 0 or below, a temperature, fan, or
  wait below 0, an acceleration of 0 or below. It reads the file it is given, sliced by any build or by hand.
- `plan.layer.sliver.width`: on an object of several filaments, how thin an area of one filament is handed to the
  filament beside it (along the object's surface, as `plan.layer.sliver.at_surface` says). Unset, it is the thinnest
  area the walls print, as before. The pre-print check allows a line that much further from its own tool's part inside
  the object.
- `plan.objects.gap`: the least distance between objects plymeld lays out on the bed. Unset, it is one outer wall
  width, as before.
- A note when an object stands on a small footprint with no brim: its first layer under
  `plan.mechanism.adhesion.small_footprint.area` (100 mm², a placeholder), or the object taller than
  `small_footprint.height_ratio` (3, a placeholder) times its first layer's narrower side. `plymeld slice` says so in
  one line per object; nothing is refused or changed.
- No wipe back along a line the head leaves below the line's highest point (a line or an edge strip laid sloping down
  over a waved bridge): the wipe ran at the head's height, into the line where it rises. A waved bridge's last bead on
  a layer is retracted and wiped before the layer change, on the layer it was laid on.
- The wall order holds after a tool change: on a layer where the incoming filament lays no infill, all its inner walls
  were laid ahead of its outer walls, whatever `plan.layer.walls.order` said. Its lines now keep their planned order there; where it lays infill, the infill
  still comes first and the walls follow in their order.
- Several multi-color objects on one plate: an object on several filaments was sliced on its own or refused. On each
  layer each filament now lays its lines of every object in turn, so the plate changes tool no more often than one of
  its objects would, with one purge tower beside them all. Copies of an object (`model.object.<key>.count`) can each
  take settings of their own (`plan.object."<key>#2".…`), for trying variations side by side. The objects print
  together, by height, each on its own flat layers; one object at a time is not written for such a plate yet.
- A section of a model printed on its own: `model.object.<key>.section.min` and `.max` give a box in the model's own
  coordinates, and only what is inside it prints. For trying a detail of a large model (one face, one small feature)
  without the hours of the whole. By default its cut faces are left open (`section.faces = "open"`): the whole model is
  planned as it would be, and only its lines inside the box are laid, so the section prints as that part of the whole
  print would, with no walls or top added where it is cut; on the bed it is laid out by its box, so several copies fit. With `faces = "closed"` the model itself is cut
  and its cut faces closed, and the section prints as an object of its own, standing on the bed; a part of a 3MF with
  nothing in the box is left out.
- Renamed settings are read under their new names: a config file, a plan file, or a g-code's recorded settings
  (`slice --from`) that uses a name a release changed reads as the new one, its value converted, with a warning naming
  both. `plymeld migrate FILE...` rewrites config and plan files to the current names, comments and the rest kept, each
  change recorded for `plymeld journal --undo`.
- `plan.technique.scarf_seam.speed`, `.step` and `.flow`: a scarf seam's ramp and its closing pass at their own speed
  (half the visible lines' by default) and flow (100 %), the ramp rising in steps no longer than `.step` (1 mm, the length
  that was fixed before).
- A machine model's toolheads may carry a heat time (`hardware.model.<key>.toolhead.<key>.heat.time`): a tool that sets
  no `heat.time` of its own heats ahead of a change by its model's. The Creator 5's is 15 s (a placeholder), so its tool
  changes heat the next nozzle 15 s of printing ahead instead of waiting for it.
- Z anti-aliasing (`plan.faces.sloped_top.technique = "z_antialiasing"`) on an object printed in several filaments or laid
  part by part (part settings), alone and on a plate; it was laid as laid there. Every filament's lines are lowered onto
  the object's whole top, all its parts together, so a part's face that another part covers is not lowered onto; on a
  plate each object as its own setting says, on its own layers. A lowered line is never thinner than the thinnest layer
  (`hardware.tool.<key>.layer.height.min`) of any tool the object's parts print with.
- `plan.mechanism.motion.speed.factor`: every printing speed plymeld decides, times this, for a slower (or faster) print
  without changing each speed: 75% for a print where finish matters more than time. Travels and retractions keep their
  speeds; above 100% no speed goes past the machine's printing speed. The filament's melt cap, the minimum layer time
  and the time prediction read the speeds scaled. Bundled 100%; set it for an object or a part as any plan value.
- The documentation's start, [docs/README.md](docs/README.md): installing plymeld, and a first print from setting up to
  sending the file. Every command a tutorial shows is run by the tests as written. The window's finder lists the pages.

### Changed

- Variable-width walls lay an island too narrow anywhere for all its walls (a lens, a wedge, a ring, a strip, an
  E-shaped area) by its local width: across each place as many lines as its width holds, each between
  `plan.layer.walls.line.width.min` and the new `plan.layer.walls.line.width.max` (unset: twice the inner wall's width),
  as near the set widths as can be; one line as wide as the place, two sharing it, from three the outer two at the outer
  wall's width and the rest sharing what is left. Every pair of lines is a loop built from the outline, so the outer
  loop is there on every layer where the island is two narrowest lines wide anywhere, closed, its seam placed as every
  loop's: it turns back where the island narrows below two lines (a neck, a sliver, a long tip, each getting a line of its
  own that meets the turn as a line meets a wall), and runs on into a short tip, out and back along its middle to the
  tip's end. A middle line starts where three lines fit, the loop beside it giving way to its round start. A lens growing
  from one line wide to three, which was laid as one line, then a small loop with a hole and two short end pieces, its
  front edge bare, is one closed loop a layer, edge to edge; a ring 1 mm wide, two loops with a strip bare between them
  all round, is two lines 0.51 mm wide. Each such island's lines are measured against its walls of before and kept only where no worse. Islands
  wide enough for their walls somewhere are laid as before.
- `seam_scar` counts an open outer-wall line's two ends as point seams (a line along the outline where no loop fits
  starts and stops on the surface), reads a loop's jog only from the seams of what lies under it (a loop over nothing on
  the layer below, a new island, has no jog), and counts open outer lines as hiding what lies behind them, as loops do.
- Each contour's walls are laid in the order `plan.layer.walls.order` names (it replaces the old switch, `inner_first`):
  `inner_outer_inner` by default, the walls past the one beside the outer wall, then the outer wall, then that one; so a
  layer's first line, its un-retraction and the travel's arrival land on hidden walls, not on the visible face, and the
  outer wall is still laid free. With fewer than three walls, or where the outer wall hangs out past the layer below,
  inner first. The inner wall laid just before the outer one, and the one laid just after it, start nearest the outer
  wall's start and end, so the head steps between them and the outer wall without a long travel. `inner_first` and `outer_first` (the order before) stay values.
  A config or plan file that still sets the old switch is read as `order = "inner_first"` (`inner_first = true`) or
  `"outer_first"` (`false`), with a warning; `plymeld migrate FILE...` rewrites it.
- An outer wall's restore after a retracted travel happens a line inside its start, and the head then moves onto the
  start with nothing pushed (`hardware.filament.<key>.retract.return.inside`, on in the bundled filaments). Restored at the
  start, the push left a blob on the visible face, where a scarf seam's ramp is thinnest.
- After a wall loop, the outer wall or an inner one, the wipe steps a line inside it before running back along it, the
  whole retraction spread over its moves (`retract.wipe.inward`, on in the bundled filaments), so its last ooze lands on
  hidden material; no wipe follows a line lowered below its layer.
- The bundled filaments wipe as they retract (`hardware.filament.<key>.retract.wipe.enabled = "true"`): the nozzle
  retraces the path it just laid by the wipe distance (1 mm), so what oozes lands along the line, not in a blob where the
  nozzle stopped. Off before; a filament of yours that sets it keeps its own.
- Prints are looked at from their front by default (`plan.view_from = "front"`: the model's own front, its small-y side
  as modeled, turned with its pose): quality's measures count its back less, and least-visible seams go there. Looked at
  from all around (the default before), a plain round wall's seams stayed wherever a feature first put them, even in a
  column up the front face from a detail low on it to the top edge. A model with no front of its own sets `all_around`.
- Tool and filament changes are made over where the incoming filament first prints (the purge tower when there is one),
  after the outgoing tool leaves the part with its usual retraction, wipe, and lift and travels there. The change was
  made standing on the outgoing filament's last line, which left ooze on the part: on a plate, every change stood on
  the last object's face.
- On an object of several parts, an outer wall whose seam is pressed against another part (that part within one line
  width of the seam on the layer) gets a point seam, not a scarf: the seam is hidden there, and the scarf's ramp and its
  closing pass ran on from it onto the faces that show. On a small island of one filament inside another's part,
  the ramp ran from a seam hidden against that part round the island's front corner and across its whole front, laying
  a thin line and a second over it there. Least-visible seams count such a seam as the
  point seam it is laid as, so they no longer avoid a covered spot because a scarf would be better elsewhere.
  `plan.technique.scarf_seam.covered = "scarf"` (per object or part too) scarfs a covered seam as before; seams that are
  not covered, and every seam of an object of one part, are laid as they were.
- On an object of several filaments, a sliver of one filament (thinner than `plan.layer.sliver.width`) lying along the
  object's outer surface stays its own part's: its own filament lays it where it is wide enough for a line
  (`plan.layer.walls.feature.min`), and it is left empty where it is not. It went to the filament beside it, whose
  plastic then showed in the wrong color on the surface, outside its own part, and whose outline stepped out over the
  layer below for the layers the sliver was thin: where one filament's wall leans out over another's face, starting at
  zero width on that face, the face's outer wall was laid 0.13 mm out over the leaning wall's place for a layer before
  that wall's first line. A sliver inside the object, and one meeting the surface only end on, still goes to its neighbor
  (it fills what would be a void), and between two parts of one filament with settings of their own every sliver does.
  `plan.layer.sliver.at_surface = "neighbor"` (per object too) hands a sliver along the surface over as before. The
  pre-print check refuses a line whose bead covers a stretch of the object's surface that is another tool's part
  (beyond its tolerance; with `neighbor`, beyond the width handed over), reading each line's width from its plastic. On
  an object with a curved island, it reads the flat layers' lines with the tool in force (an island layer's tool change
  was left out of the flat layers' reading, so the next flat layer's lines were judged as the other tool's).
- `slice` holds less in memory: the slicer's stages are let go once the file is written, before the pre-print check
  reads it; the check reads the file line by line rather than holding it as a list of lines, keeps its look-up of each
  layer's outline in flat arrays and lets it go once the layer is read. The file written is the same.
- An island laid by its width is planned with less work: its lines' simplification, their measure against its walls, and
  the grids its construction reads cost less. The file written is the same.

### Fixed

- A top or bottom in round rings (`concentric-inside-out`) no longer leaves a dashed slit along its edge. Where the rings
  run along a wall (an oval's sides and ends, a cylinder's edge), each arc stopped where its center met the edge of the
  area, and a wedge of ground between the ring inside it and the wall, up to nearly a line wide, was laid by nothing.
  Each ring now runs on past its arc there, its line narrowed to the ground left (its own reach into the wall a share of
  its own width, `plan.layer.infill.wall_overlap`), down to half a line; two arcs it runs between become one line, and a
  ring that fits all round narrowed becomes whole. Where a ring crosses the wall steeply, its arc ends as before. Nothing
  is laid twice where the rings run on; a path with a narrowed stretch is written as straight moves, not fitted to arcs.
- A line no longer runs out along a short dead end at a junction and back. Where a thin area too small to keep all its
  forks kept two of them, they were the two longest of those it was cutting, which could be a short trunk beside two
  longer forks: its line ran down the trunk and back. It now keeps its own two longest forks. And where a narrow island
  laid by its width has a short piece from a junction of its middle line to a dead end, covering nothing the line through
  the junction does not, the piece is now left out instead of joined, so the line no longer runs out along it and back.
  The lines in small corners follow their corners' longest forks. A dot of one
  part beside another, left out on the object's surface, is still judged on its line as it would have been joined with
  those dead ends, the lines that rule was set on.
- A narrow island's outer line no longer runs out to a short tip's end and back where that covers nothing its own line
  does not. Where the line of an island laid by its width runs into a tip narrower than the narrowest line, it went out
  along the tip's middle to its end and came back; where the tip ends within the line's own bead beside it (no further
  past it than an interior line's end reaches into the walls, `plan.layer.infill.wall_overlap`) and the line goes on
  past the tip, the run is now left out. A corner the line turns keeps its run into the corner.
- A narrow island's outer line no longer dips toward its outline where a slit is cut into it. Where an island laid by
  its width has a slit narrower than its outline is sampled (a sliver of another part between two narrow strips),
  its width read round the slit's inner corner came out a few tens of microns, a stretch too short to keep a count of
  its own; it took the two lines of its neighbors, and the outer loop's points there, drawn onto that narrow reading, ran
  0.1 mm in toward the outline and back. Such a place, narrower than the narrowest line, now keeps its count, and the
  loop turns at its mouth as at any place too narrow for it.
- A fill line passing a corner of a wall no longer stops at it and starts again beside itself. Where a line of a fill
  (a surface, internal solid, sparse infill, a bridge) only grazed the corner of what lies outside its area, it was cut
  there into two lines, their round ends both laid against the corner, over each other by up to a line's width. Now the
  two are one line laid past the corner wherever that lays less plastic twice: their ends closer together than a line
  is wide, and the line laid through coming off its area by less than the ends would overlap.
- Two wall loops no longer turn back over each other at a pinch. Where an area narrows between two notches (two pockets
  cut into a face, the corners of four cells of a pattern) below what a loop needs, the loop is laid as two loops, one each
  side; each turned back at the pinch, and their turns faced each other closer than a line apart, 0.25 to 0.4 mm laid
  twice. The smaller loop is now cut back from the larger one to a line's spacing, the two touching as neighboring lines
  do.
- Where the line of an area too narrow for two walls forks, one pair of its branches runs through the fork and the
  others give way to it. Where four branches met (two bands crossing, a corner of four cells of a pattern), both pairs
  were joined through the fork and two lines lay over each other across its whole width, up to 0.9 mm; now the ends left
  at the fork start where they reach into the line through it by `plan.layer.infill.wall_overlap` of their width. And the
  pair run through a fork is the straightest one that leaves no branch lost: a short branch that gives way to the other
  two along all its length was dropped, and where it led into a neck or a stub wider than the narrowest line, the neck
  was left bare (a hole inside the walls, 0.35 mm wide, at a neck between two notches in an outline).
- A narrow island's outer line no longer zigzags where a place about two to three lines wide gets a middle line. Where
  its count rises from two lines to three, the outer loop steps toward the outline within a few points, and it moves
  aside for the middle line's round start; each point moved across the line as read from its neighbors, which on that
  step points along the line, so the step's points moved along it and the line went back and forth over itself, a
  fraction of a millimeter, roughening its edge. The outer loop now moves across the outline at every point, the points
  where it stops short of a corner too. Where an inner line moves aside entirely at a single point, it is no longer cut
  into two ends lying over each other: the line goes on across.
- Two fills sharing an edge no longer lay their edges over each other. Every fill of a layer (internal solid, sparse
  infill, a bridge, a top) placed its lines against each edge of its area as against a wall: where two of them met, both
  did, and their line ends and linking runs lay over each other along the edge, 0.25 to 0.38 mm wide. Now one fill owns
  such an edge (a top, a bottom, a bridge, an internal bridge, internal solid, sparse, in that order) and lays its lines
  against it as against a wall, and the other lays its lines against the owner's as against a wall's, with the same
  line-end overlap (`plan.layer.infill.wall_overlap`). And a band of solid fill laid as loops (up to five lines wide, round
  a hole) kept its loops at the band's mean width all round: where the band is narrower they ran on over its hole, over
  sparse infill or a wall. They are now cut where they leave the band. Where the gaps between both fills' round line
  ends meet, holes up to about 0.3 mm across remain along the edge.
- Far fewer moves of a few microns in the walls of narrow areas. An area too narrow for its walls is laid by its local
  width, its lines built from points on the outline's samples, two or three points to a sample a few microns apart, each
  with a width of its own; the lines kept them all, so the printer was sent thousands of moves shorter than the slicing
  tolerance (`method.slicing.tolerance`) carrying steps in width. Points closer together than the tolerance are now one,
  its width keeping the plastic of the moves on either side; an open line's ends are left as they were.
- Walls no longer run across the tip of a sharp notch in an area, or end against each other at a narrow neck. A loop's
  place is found by shrinking the area's outline; at a notch sharper than 60 degrees that shrink cut the corner short,
  keeping ground nearer the tip than the line fits, and the loop ran across the notch over the loop inside it. It now
  keeps a line's distance from the tip. Where an area turns in beside a narrow neck, the shrink cut deeper at the turn
  than the line needs and cut the neck through, and the loops grown from the two sides ended against each other or
  crossed the cut twice; such a neck is now kept and one loop runs through it.
- On an object of several filaments, a sliver of one filament too thin for a line that goes over to the filament around
  it now takes the gap between them along. Parts meet a few microns apart, and that gap was left as a crack in the
  neighbor's area, a hole of its own or one opening onto its edge, which the neighbor's walls looped round: three or four
  lines over each other at the crack's end.
- A small area laid by its local width (one too narrow anywhere for the set walls, such as a tooth along an outline) could
  also get a bridge or solid infill across its own lines: where the walls laid no loop of theirs in it, they handed most of
  it to infill, and that piece was taken back only when its first corner lay inside the area (a mitred tip of it lay a few
  hundredths of a millimeter past the area's sharp corner). The area now hands nothing to infill.
- A move inside a line whose plastic rounds to nothing in the file is now merged into the next move instead of written
  as `E0`, where its point lies within the slicing tolerance of the straight move that replaces the two: a reader takes a
  move without plastic for a travel, and the line broke in two there. A scarf seam's closing pass over a small loop, so broken, read to the pre-print check as a line of its own at
  the line's full width over the loop's start; ironing lines broken the same way now read as one line.
- A bridge's lines, over air or over sparse infill, ended with their middle on the edge of the area they fill: every line
  end and every run linking two lines along that edge lay half a line over the walls and the infill beside it. They now
  end where their bead touches the wall's and reach on by `plan.layer.infill.wall_overlap`, as every other interior
  line does.
- A hole of an area was sometimes read as another area's: a hole whose first corner touched a smaller area beside it (a
  sliver a micron wide, as the space between two walls' lines can leave) was given to that area, and the area that does
  hold it was taken to have none. Variable-width walls then laid lines up to 0.9 mm wide along the middle of that whole
  area, over the infill, and none where they were needed: where a part of a second filament lies buried in an object,
  such lines over the infill, and the web between the object's side and the buried part's end left bare. A hole now goes
  to the smallest area that holds it, judged at its first
  corner not on that area's edge.
- A model could now and then be cut wrong where the mesh was sliced on several threads at once (a slice's own parallel
  work, the pre-print check's, or several slices in one process, as in the window): every thread wrote each cut
  triangle's crossing point to one shared place, and another thread could overwrite it before it was read, leaving a
  layer's outline missing pieces (walls absent along an outline, or a layer with nothing of the model on it). It
  showed mostly in a process's first work, while the slicer's code still runs interpreted. Each cut now keeps its own.
- The pre-print check refuses a hole inside the walls: a spot of a layer no line covers, closed in by walls alone (not
  reaching the outline, an infill or surface line, or the infill region), wider than the narrowest place a line is laid
  in (`plan.layer.walls.feature.min` and the slicing tolerance a side), reading each line's width from its plastic (on
  a curved layer, whose thickness varies along it, on its own thickness where the line lies) and, where fuzzy skin is
  on, its thickness wider a side. A lens laid as a loop and a line down its middle, its loop's turn and its line's end
  0.25 to 0.29 mm apart on layer after layer, passed.
- Variable-width walls keep a short line between walls where its area is wider than that narrowest place: a web between
  an opening and the outside, where the inner walls on both sides end, was left bare between its two outer walls (0.72 mm
  over 1.4 mm on a web 1.6 mm wide), its line dropped as too short; so were
  the pockets where the inner walls part. The voids a round bead leaves in a sharp corner, narrower than that, stay empty.
- Variable-width walls keep a thin area's fork into a corner where its area reaches out past the line's end by more than
  that narrowest place: a strip's line ending in a head 1 mm across left its point bare, and where
  three thin strips meet beside another part of the object the pruned forks left pockets 0.25 to 0.45 mm wide. A part's edge where another part of the object lies beside it counts as between walls, not as the surface. A
  third line from a junction starts where it reaches into the line the other two make by the infill's wall overlap,
  instead of laying the junction twice; ends on one point join the straightest pair first; and a junction's third line no
  longer joins another line's end across a gap (it ran back out and over that line's fork).
- Two loops with a slit between them too narrow for a line share it: each is half the slit wider and a quarter of it
  nearer, its other edge in place (the outer wall's on the outline), within `plan.layer.walls.line.width.max`. A web 1 mm
  wide between a hole and the side left a slit 0.12 mm wide between its two outer walls on every layer. A gap that opens
  onto the area the walls hand to infill (between a loop and a short line in that area's corner) is that area's corner,
  not a slit: a loop widened into it narrowed a ridge's infill pocket below what infill is handed and left it bare.
- An area too narrow anywhere for all its walls that keeps its walls (where its lines laid by width would leave it no
  better covered) now shares the slits between those walls too: a strip whose inner wall's two sides lay a slit apart
  was left bare along that slit. A loop takes no more of a slit than its
  own stretch across the slit is away, measured straight: where a lens-shaped loop's two sides converge, a side widened
  by the gap seen along its normal reached over the other side.
- On an object of several parts, a dot of one part's outer line (shorter than its width, beside another part) is left
  out only on the object's surface; along a part's edge inside the object it is laid: where a narrow strip of one
  filament met another part through a neck too narrow for its loop, the pocket there was left bare, 0.25 to 0.45 mm
  wide.
- Fewer retractions for the short lines walls by width keep: a wall or infill path whose travel in or out would retract
  is moved beside a path that ends within `hardware.filament.retract.travel.min` of it, a travel that never retracts; such
  a travel counts its length alone when paths are ordered; an open line is turned end to end where its far end lies
  nearer the next path; and lines meeting end to end within that travel are laid with one contour's walls (each went
  with its own nearest contour, and a thin area's pieces between two contours were laid apart).
- An outer line no longer steps back where the line beside it gives way to a middle line's round start: each point moved
  across the track on its own, and one moved farther than the point before it landed behind it, a spike 15 to 30 µm
  long turning about 159 degrees on every layer of a wedge. A point left behind, or
  moved to within the slicing tolerance of the one before it, is left out.
- Planning runs each layer as a task of its own on the cores: the slowest layers of a run (an object's first layers)
  ran one after another on one core. The g-code is unchanged; a few of the walls' and paths' measures skip what lies too far away to count.
- A loop's seam is aligned only with the seams of the loops under it on the layer below, as `seam_scar` reads a jog: a new
  island took the corner nearest another island's seam.
- A part narrowing to a ridge a line or two wide (variable-width walls) is laid as one line where two walls do not fit,
  joined to the two walls it continues from, and as two walls where they do, along the whole stretch. Where the ridge's
  width hovered at the width two walls need (its outline a little uneven, as a sliced curved face is), the wall loop came
  and went along it: a string of closed loops a millimetre or so long overlapping each other across the whole width, and
  fragments between them; where the loop ended, the single line started short of it, leaving a notch; a stretch of a
  ridge between two loops could be laid as a short stub across it (the line's corner forks were pruned first, then its
  trunk read as a fork of its own and went too); and on an object of several parts, a short line at such a ridge's end
  was dropped as a "speck" beside the other part, leaving the ridge's end with no line.
  Now pieces of a loop joined by an area at most the slicing tolerance a side narrower than the loop needs are one loop
  (`method.slicing.tolerance`); a loop piece shorter than `plan.layer.walls.transition_length` gives way to the line
  running through it; a line ending against a loop's turn reaches into it as an interior line's end does
  (`plan.layer.infill.wall_overlap`); a line's forks are pruned as the line stood before, never its trunk; the pieces of a
  band beside a stretch too thin for a line are kept, as wide as the band; a speck is left out beside another part only
  where it runs into a sliver thinner than the narrowest line; a thin leftover between walls gets the narrowest line where
  that line reaches into the walls no further than an interior line may (`plan.layer.infill.wall_overlap` of its width a
  side; narrower, it is left empty); and a line of no length (its ends on one point) is not written, saving a restart
  and a retraction for nothing.
- A line is never laid where the area is narrower than `plan.layer.walls.feature.min`, however short the stretch: a
  line 0.3 mm wide was laid through a gap 0.1 mm wide between a model's face and another part's tip, into that
  part's place; it now stops either side of the gap, and two lines' ends are not joined across such a place. A small
  area whose skeleton's forks all read as corners (its junction several points a few microns apart) keeps a line
  through its two longest forks (it got a line a few microns long); a "speck" beside
  another part is left out only where it is a sliver, not where it is wider somewhere than two narrowest lines; and a
  thin sliver in an acute corner of the model's outline, beside the infill region, gets its line (it was left to infill
  anchors that do not reach the outline).
- The pre-print check refuses a stretch of the model's outline longer than a line with no line beside it where the model
  holds one ("the model's outline has no line beside it"): it counted a wall within a whole line of the outline, so a
  hole in a band a line or two wide, with walls on either side of it, passed. The model holds a line where a disc as
  wide as `plan.layer.walls.feature.min`, and the slicing tolerance a side, fits against the outline (on the first layer,
  in the outline drawn in by `hardware.plate.first_layer.squish`): an acute corner's tip and a place narrower than that
  are not refused. Bare places on a band's two faces are one stretch, but not across a line lying between them.
- The pre-print check of a curved island reads a wall by its own width: a lip as wide as two lines, laid as one wall that
  wide, was refused as an unwalled side of the model.
- The nozzle's angle and height (`hardware.tool.<key>.head.nozzle.angle` and `.height`), where the tool sets none, are its
  machine model's toolhead's (`hardware.model.<key>.toolhead.<index>.head.nozzle.angle` and `.height`, as the bundled
  Flashforge Creator 5 gives them) everywhere the cone is read: a curved island a plan locks (it was refused, "a curved
  island needs hardware.tool.<key>.head.nozzle.angle"), the curved islands the plan weighs (not offered), the pre-print
  check of a curved band or island (refused for want of the cone), support's order (a column was never finished first),
  and the clearance every travel keeps over what is printed (the cone left out). The technique screen already read the
  model's. An object printed with several tools takes the strictest cone among them: the narrowest angle and the lowest
  tip. A value the tool sets still wins over its model's, and one it sets alone takes the other from the model.
- A dead feed: with `plan.mechanism.motion.steady.share` set, a line of no length (a thin area's center line whose
  points come out as one, at sharp tips) was capped to a speed of 0 and written `G1 F0`, a feed a printer may stop the
  print at, beside a preheat comment of "NaN s"; and the pre-print check passed the file. Such a line is no longer capped.
  The writer now fails the slice at any line holding such a number (the same rule as the send's), the templates' lines
  included, rather than write it; a feed above 0 that rounds to F0 is written F1. The pre-print check refuses such a
  line too, and a NaN or Infinity where plymeld's comments hold a number.
- On an object of several parts, what counts as another part beside a part's lines (for a seam pressed against one, and
  for a speck of outer wall left out in front of one) is the other parts as laid. It was the object's outline less the
  part, which is closed (`method.slicing.close_gaps`) and so left hairline slivers along a round open edge that read as
  another part there.
- A region's speed and acceleration caps (`mechanism.motion.speed.max` and `.acceleration.max` under
  `plan.object.<key>.region.<key>`) apply to an object printed in several filaments, alone or on a plate, and to the other
  objects on such a plate; they were ignored there.
- The step from an inner wall onto the outer wall's start, and from it onto the wall beside it, goes unretracted only
  within two line widths: in a narrow strip, a longer step crossed the pocket's edge and drew strands.
- A plate of several objects heats the next tool ahead of a change as one object does (`hardware.tool.<key>.heat.time`);
  it waited at every change.
- A retraction's wipe is written under the feature it wipes: the next path's `;TYPE:` and `;WIDTH:` lines came first, so
  a wipe along an inner wall was labelled as the outer wall that followed.
- A scarf seam is judged by its whole ramp, not its start alone, where it is placed and in the seam measure: the seam
  goes where the most-seen point of its ramp is seen least. Seams started hidden in a small pocket another part
  fills, and their 10 mm ramps ran out of it onto the face beside it. (A seam another part covers is now laid, and judged, as a
  point seam: under Changed.)
- Least-visible seams are planned up the whole wall, not layer by layer. Each layer's seam stayed in line with the one
  below rather than pay the move to a better place on its own, so a seam drawn to the front by a feature low on the
  wall ran up the front face above it to the top. Planned over all the layers a loop continues through, the move is
  paid once where it costs least: on a round column with a slot in its front, the seams above the slot go to the back,
  in one line, not up the front face. Least-visible placement also counts a scarf seam's blemish as the seam
  measure does (`method.quality.seam.scarf_share` of a point seam's); counted as a point seam's, a move to a less-seen
  point looked worth more than it was.
- `plymeld update` on the Linux command line's download gives the new files the permissions the download holds
  (rwxr-xr-x for the executable, rw-r--r-- for its libraries), where it gave them the shell's default (group-writable
  under a umask of 002). It says each check as it passes: the checksum, and the new executable's version.

## [0.20261109.1] - 2026-11-09

### Added

- `plan.mechanism.purge.tower.first_layer.speed`: the purge tower's first layer, its brim included, no faster than this.
  Unset in a config of yours, it is the object's first-layer speed, as before.

### Changed

- The purge tower stands beside the object by default: on its right, back, left or front, the first side with room on
  the bed, centered along it, `plan.mechanism.purge.tower.gap` (5 mm, a placeholder) clear of the object and its brim. It
  stood at 70 % of the bed's width and depth, wherever the object was, often far from it; beside it, its first layer
  holds where the object's does. A place you set (`plan.mechanism.purge.tower.x` and `.y`, both) is kept.
- The purge tower above its first layer is laid at `plan.mechanism.purge.tower.speed`, the visible lines' speed unless
  set (it was the hidden lines', the machine's print speed, often several times the walls' beside it). Set it faster
  where a tower is known to hold.

### Fixed

- After a pause, every nozzle's temperature is set back to what it was and the tool in hand waited for before printing
  resumes. A printer may turn its nozzles off while paused (the bed kept warm): where no tool change follows the pause
  to heat the tool, printing would resume with a cold nozzle. A printer that keeps them on resumes at once.
- A purge tower's tool changes start their purge at a different corner of their band in turn (four, layer by layer and
  change by change), where every change started at one point: a nozzle back from the dock lays its first plastic there,
  and every change put it in one spot. Each change purges as much as before; the rest of its band fills from the other
  side.
- A purge tower's first layer is laid at the first layer's line width and spacing, as the object's is: it was laid at
  the tower's own (the nozzle's) width, narrower and with less plastic per millimeter than the object's first layer
  beside it (0.4 mm against 0.5 mm with a 0.4 mm nozzle).

## [0.20261109.0] - 2026-11-09

### Added

- `plymeld updates`: whether plymeld checks for a newer release, off until you turn it on (`--set notify` or
  `install`), and `--check` to ask now. Turned on, every command run in a terminal asks the release feed in the
  background, at most once a day, and says a newer release in one line on stderr after the command; the command line
  installs nothing by itself (`plymeld update` does, when you run it). One setting for the command line and the window:
  the window's settings offer the same three.
- `plymeld update`: installs the newest release over this one. An install from the Windows installer, the portable zip
  or the AppImage is updated by its own updater as the command exits, the window included. The Linux command line's
  download has its files replaced where it was unpacked, once the download matches the checksum now published beside
  it (`plymeld-linux-x64.tar.gz.sha256`) and the new executable's `--version` says the expected version; otherwise
  nothing changes. On Windows, other plymeld processes running from the install (a window, a command in another
  terminal) keep its files from being replaced: the update names them and stops, and `--stop-others` stops them first.
  The window's own install does the same: its bar names them, and a second click stops them and installs.

### Changed

- The window checks for updates only once you turn it on (it checked by default). A choice made in its settings before
  is kept.

### Fixed

- A purge tower's hold on the bed. After a tool change the new filament lays its purge lines inside the tower first and
  its wall last, so its first, least even plastic goes inside, not on the edge: every change had started the wall at
  the same corner, piling a blob there each time. The tower's brim reaches into its outline
  (`plan.mechanism.purge.tower.brim.overlap`, a placeholder: a quarter of a first-layer line) so the two fuse; it only
  touched the tower, laid by another tool before it, and a brim that only touches can stay down while the tower lifts
  off it. The brim is twice as wide as the object's brim would be (it was as wide).
- Requests to a printer are plain HTTP/1.1. They asked the printer's web server to switch to HTTP/2 on each new
  connection (an upload's included), which printers' small servers do not speak, and a printer could refuse an upload
  for it.
- A printer refusing a request says why where it gives a reason: a Flashforge printer's answer other than HTTP 200 is
  quoted after the status. A refusal it cuts short (it answers, then closes the connection before its reason arrives)
  is said to be a refusal, where plymeld said it "could not reach" the printer.
- On a model of several parts in different filaments, a part's outer-wall speck (a wall line kept only because it lines
  the outline, where the part is too thin for a loop) shorter than a line width is left out where another part lies
  within a line of it: the other part fills the outline there. Each was a dot of filament stopped and restarted on the
  visible face every layer, stacking into a column of blobs.
- Least-visible seams on a model of several parts in different filaments: a part's edge pressed against another part is
  covered by it and hides a seam. Each part's seams were placed seeing that part alone, so such an edge read as an
  open wall, and the seams went to corners on the visible face instead.
- After a tool change, the new filament's first lines on the model are its infill on that layer, hidden inside it, then
  the rest in their usual order. Its outer wall had come first: a nozzle back from the dock lays its first, least even
  lines on the visible surface. On a layer where the filament has no infill, its inner walls come first, before any outer
  wall. A line laid after another than it was planned after retracts on the travel into it.
- The installed window's update check never ran: the release feed's address was packaged beside the executables, where
  the window did not look. It is now built into both executables.
- A Flashforge printer's "canceling" (a cancel under way) reads as busy, where plymeld called it a status word it does
  not know: `printer status` says busy, an upload waits, and `printer watch` keeps watching until the print has ended.
- A purge tower's first layer is solid wall to wall. Where the first layer is thicker than the layers above it, its purge
  takes fewer lines than the tower holds, and the rest was left empty: the tower stood on its outline, its brim and a
  strip of purge, and the next layer's purge lines over the empty part were laid in the air above the bed.

## [0.20261108.0] - 2026-11-08

### Added

- `plymeld report`: a problem report about what you are working on, as a zip, and a GitHub issue filled in for you to
  attach it to and submit (`--open` opens it in the browser). The zip holds plymeld's version and the system, the
  config as plymeld reads it, the plan for the models given (`-m`), a g-code file's header and source block
  (`--gcode`), and the printer's status (`--printer`). The models and the whole g-code only with `--include-model`;
  never credentials; network addresses and the home folder's path hidden. In the window, from the finder.
- `plymeld printer clear`: tells the printer its bed is clear, the last print removed. A Flashforge Creator 5 keeps
  showing a finished print and refuses an upload ("Printer is busy") until told; `printer send` now says so and names
  the command, and the window's Send step offers "The bed is clear" there. On a Klipper printer it sends nothing:
  nothing is held back.
- A region's support rule, `plan.object.<key>.region.<key>.support`: `"always"` supports every downward face in the
  region whatever the switch or the weights decide, `"never"` keeps support off it, even with `plan.support.enabled =
  true` (its droop counted as unsupported area). A blocker, which plymeld did not have. An `"always"` region and a
  `"never"` region over the same faces are refused.
- Regions of an object, chosen by geometry: `plan.object.<key>.region.<key>` with a box in the model's own coordinates
  (`min`, `max`, turned with the pose), a height range as printed (`from`, `to`), the faces its lines lay (`facing`:
  walls, tops, undersides), or several together. A region's values apply to the lines in it; the first are the new motion
  caps, `mechanism.motion.speed.max` and `.acceleration.max` (also for the plate, an object, or a part): the lines in a
  region print no faster and accelerate no more, segment by segment, and the object stays one, with no walls where the
  region ends. A region outside the object, or a value plymeld does not read per region, is refused.
- `hardware.machine.<key>.firmware.arc_segment`: the length of the pieces the firmware cuts an arc into (Klipper's
  `[gcode_arcs]` resolution). No arc shorter than one piece is written: the firmware would run it as a single chord
  across it, so the stretch keeps its own lines. Unset, every arc that fits is written, as before. On the 3DBenchy at
  1 mm: 3,616 arcs where there were 4,428 (857 of them shorter than 1 mm), the filament unchanged.
- `plan.mechanism.motion.inner_walls.as_visible`: inner walls at the visible lines' speed and acceleration, so a wall
  laid fast right behind the outer wall does not ripple through it. Off by default (whether it shows is not measured
  yet); the plan's time estimates follow it.
- Coasting and a restore made while moving, both off until set. `hardware.filament.<key>.retract.coast.distance`
  lays the last mm of a path before a retraction with no filament pushed, the pressure in the nozzle laying them.
  `retract.return.distance` spreads the push back after a travel over the path's first mm, rather than standing still at
  its start, as much of it as the tool allows (`hardware.tool.<key>.extrude.section.max`, the firmware's limit on a
  move's extruded cross-section, Klipper's `max_extrude_cross_section`); the rest is pushed back standing still first.
  Without that limit every restore stands still, since a move past it stops a Klipper print. The pre-print check refuses
  a move past the limit.
- A machine's Z step (`hardware.machine.<key>.motion.z.step`, its Z motor's step as configured): flat layers are held
  to it, their height a whole number of steps (the nearest) and every top on a step. A layer height between two
  multiples otherwise prints alternating between them, in bands. Unset, layers are as planned; curved bands, layers
  that follow the underside, and lifted bridges keep heights of their own.
- `plymeld slice` says where the predicted time goes: a `predicted by feature:` line, each feature's minutes and share,
  longest first, travel among them.
- A purge tower stands steadier: a brim around its first layer by default (`plan.mechanism.purge.tower.brim.*`, as wide
  as the object's brim would be, whether or not the object has one), and each side at least half its height
  (`plan.mechanism.purge.tower.side_share.min`): a tower its purge would leave narrower is widened and deepened, its
  bands' lines beyond the purge laid at the sparse spacing. Both are placeholders, not tested on a print. The tower's
  bed and overlap checks count its brim.
- A config may spell a setting's name or a chosen value the British way: `colour` names `color`, and `centre` is read
  as `center` (`plan.placement`, a machine's `build.origin`, `--placement`), wherever the American spelling is what
  the setting takes. A key of your own (a filament called `grey`) is never respelled.
- The pre-print check refuses a layer with wave beads that leaves part of its area over air unlaid (a gap wider than a
  line between beads), saying how much, where, and with the layer's picture.

### Changed

- The locked support spots (`locked.<key>` under `plan.support`) are gone: support is locked on a region of the object, `plan.object.<key>.region.<key>`
  with `support = "always"` (its box as `min` and `max` as before, or a height range). A locked spot for every object at
  once is no longer possible; each object names its own. Configs with the old key are refused.
- The minimum layer time counts a travel's detour (round the layer's other islands, or inside its own) as the head goes,
  not as the straight line it replaces, so a layer is slowed only by what it still falls short.
- A concentric top or bottom (outside-in or inside-out) is laid as one path where its rings lie side by side: each ring
  starts at its point nearest where the last ended and joins onto it, so the surface has one start and one end, not
  a radial line of starts and stops, one per ring. A ring cut by a hole is still its own piece.
- `plan.bridge_order = "one_at_a_time"` lays the bridges from the side the head reaches least (the tools' head size and
  nozzle position, else their machine model's), as objects printed one at a time are placed, so the head never passes
  over a finished bridge. It always went from +X, which suited only a head reaching least towards +X.
- G-code files are shorter: a line width or acceleration already in force is not written again, and no travel goes to
  where the head already is (a scarf seam's ramp, loop and down pass each wrote all three). The motion is unchanged:
  every move runs with the same width, acceleration and feed rate as before.
- One seam vocabulary. `plan.seam` says where wall loops start, in the same words everywhere: `corners`, `back`,
  `least_visible` (were `corner_seam`, `back_seam`, `least_visible_seam`). Scarf seams are a switch beside it,
  `plan.technique.scarf_seam.enabled` (was `plan.seam = "scarf_seam"` with `scarf_seam.plain_style`, now gone).
  Each is locked on its own, or decided when unset: `plan.seam = "corners"` alone leaves scarf seams decided (set
  `scarf_seam.enabled = "false"` for none). Configs and plan files in the old words are refused; `plan -o` writes the new.
- A part whose own settings only restate what it would have anyway (a project's per-part keys repeating the object's)
  is laid with the parts beside it, as one area, with no walls or seams where they touch. It was laid part by part, each
  part walled on its own. A config already left such values out.
- The bundled filaments' idle temperature (a parked nozzle on a machine with several) is 100 C below printing, was
  40 C below (170 C for the bundled PLA), where a parked nozzle may ooze onto the print and the bed. The rise back to
  printing is the next tool's pre-heat (`hardware.tool.heat.time`) or its wait.

### Fixed

- In a Windows console, plymeld's text shows as written: `init`'s chooser (`❯`, `↑ · ↓`), dashes, `°`, `²` came out as
  `Γ¥»`, `ΓÇö` and the like (UTF-8 shown in the console's own code page, 437 in many places). The console is put in UTF-8
  for the run and given its own code page back at exit; output to a file or a pipe is unchanged.
- A model thinner than one layer (most often a file in other units: a model file holds none, and plymeld reads
  millimetres) is refused in one line saying so. `plan` and `slice` crashed on it with an index out of bounds (#63). A
  pose in which the model is thinner than a layer is ruled out.
- `plymeld init` shows a Creator 5's serial number as it is typed (it is on the printer's screen, not a secret), and
  says "typing is hidden" where input is hidden (the check code, an API key; `printer credential` too): a user could not
  tell that typing went in. The README says where the portable zip's command line is (`current\cli\plymeld.exe`): its
  top `plymeld.exe` opens the window.
- A purge tower's first layer is laid at the first layer's speed, no faster than the model's own first layer. It was laid
  at the tower's own speed (the hidden lines', often twice the model's first layer or more), too fast for a first
  layer to hold the bed.
- Wave overhangs: where the fronts close in from two sides (the roof over a narrow slot), the strip they leave between
  them gets a bead along its middle. It was left unlaid and not bridged: on the 3DBenchy, a strip 0.6 mm wide and 6 mm
  long over the stern's slot.
- Several lifted bridges in one object: the flat layers above a strip's end are laid onto the strip as onto a printed
  surface. They were planned as if over air, so wave beads or bridge lines were laid onto solid strip.

## [0.20261107.1] - 2026-11-07

### Changed

- Choosing a pose takes a first look at every pose under one plan (flat layers at the baseline's layer height) and
  searches in full only the as-given pose and those scoring within `method.search.pose.shortlist_margin` (0.1 per unit
  of weight, a placeholder) of the best there. `plan` lists each pose left out with its first-look score; unset the
  margin to search every pose. On the test models every choice is the same as before.
- A model of many parts slices faster, with the same g-code: the parts' outlines are merged layer by layer side by
  side, and the pose search merges each cross-section it reads once, not once per candidate plan. The search reuses one
  placed copy of the model per pose across its measures, and the retraction decision routes its two sides at once.
- The pose search spends its time where a pose can still win: the overhangs of a pose are surveyed only when the pose
  is looked at in detail, and a pose whose best possible score cannot reach the best candidates (lying on its side,
  needing support under most of the model) is ruled out without its strength and time estimates. `plan` says which
  poses were ruled out and why. Where the search runs to completion it chooses as before.

## [0.20261107.0] - 2026-11-07

### Added

- A multi-color model printed with the filaments you have, without editing it: `model.slots` maps the filament numbers
  the model file gives its parts to the loadout's slots (`model.slots = { 4 = 1, 5 = 2 }`; `"*"` for every number; an
  object's own `model.object.<key>.slots` first), and `--slot N` on `slice` and `plan` prints every part from slot N. A
  part on a filament that is not loaded is refused with both named, and the window's Model step offers "Print every
  part from slot N". plymeld says which of the model's filaments print from another slot.

### Changed

- A 3MF whose parts are all on one filament is said to have its parts "all on one filament" (it said "sliced as one
  body", which depends on the config as well).
- Deciding how to print a model is faster, with the same decisions and the same g-code. The slicer prepares each posed model once rather than for each cut, and
  finding what an overhang stands on looks only at the faces under it. On a large model, where the search stops at its
  time limit (`method.search.time.max`), it measures more candidates in that time.
- `plymeld calibrate ironing` and `plymeld calibrate seams` print their first layer at the filament's first-layer
  temperature (`temperature.first_layer`), as a print does, and the rest at its print temperature: the head waits,
  parked in front of the plate, for the print temperature before the ironing plate's top and before the seam plate's
  pieces. Each plate's check and page name both temperatures.
- `slice` from a plan file plans each object's layers once: the in-island retraction the plan locks is no longer
  planned for again before the slice. Where the layers do not all fit the layer cache (a large model), this saves
  planning the whole model a second time.

### Fixed

- `plymeld plan -o` wrote the first layer's height twice in an object's table when a first-layer window decided it,
  and `slice` refused the plan file ("previously defined"); it is written once, with the window's reason.
- The prime line no longer follows the first object's edge in between two of its feet (an arch's, a bridge's piers),
  where it lay under the span: a side whose line would turn in there is skipped for the next.

## [0.20261106.3] - 2026-11-06

### Added

- Command-line docs: a guide to how the commands fit together (`docs/cli/README.md`: setup, the config, slicing,
  the printer, calibration), and a command reference (`docs/cli/reference/`), a page per command with every option,
  written from the commands themselves. `plymeld commands --markdown DIR` writes the reference.

### Changed

- The calibration plates run melt, flow, first layer, motion, then the rest: the first-layer plate now comes before the
  motion plate, whose tower needs a first layer that holds. `plymeld calibrate --help` and its recommendations list
  them in that order.
- `plymeld calibrate motion`: every face's speed stands raised on the slab in front of it, read from outside that face,
  so the plate is read without its page; the slab reaches 10.6 mm past the cross on every side (4 mm before) to hold them. The arm
  notches take the size every plate's tally notches have. The slab's first layer prints at the filament's first-layer
  temperature (`temperature.first_layer`, worked out from `--print-temp` when given), and the head waits, parked, for
  the print temperature before the tower.
- `plymeld calibrate first-layer` prints a table in one piece, like the melt plate: a column per temperature and a row per
  first-layer speed and nozzle height, every tile a 40 mm strip with its lines along it. Each column's temperature, each
  row's height, and each speed are raised two layers on a two-layer base along the plate's front and left (its
  front-left corner cut off, as on the other plates), where marker dots were. Every tile touches its neighbors and the
  base, and a frame of three layers over their walls, with as tall a border round the base, is the edge to peel the
  plate by on every side; the thin connectors between columns, which were hard to remove, are gone. The page adds a way
  to read the tiles: once peeled, held up to a light, gaps between a tile's lines show as bright streaks and pinholes. The defaults are tighter: the filament's print temperature up to its maximum at 10 C
  steps (210, 220, and 230 C for the bundled generic PLA), three speeds around the first layer's (half, as set, and half
  again), and four heights from its height up (three steps above it, a step a tenth of the nozzle: 0.2 to 0.32 mm for a 0.2 mm first layer on a 0.4 mm nozzle). The plate's
  conditions describe the new layout, so `first-layer values` reads only plates made from now on.
- The first-layer window is two readings per temperature, the lowest good nozzle height (every lower one bad) and the
  fastest good speed (`"210 C" = { height.min = "0.28 mm", speed.max = "120 mm/s" }`), in place of a grade per tile.
  `plymeld calibrate first-layer values 210=0.28,120 ... --plate-gcode PLATE` writes it into the filament's file, checked
  against the plate and recorded for `plymeld journal --undo`; it replaces `first-layer window`. A window in the old
  grid form is refused: enter its readings again.
- `--help` names every option's value (`-o FILE`, `--layer MM`, ...), and `plymeld --help` lists `printer credential`
  and `investigate predict`, which it left out.
- `--help` marks a required option `(required)`, a subcommand that may be left out `[<command>]` (a plate runs without
  its `values`), and every option with a default says it in its help (`--tool`'s 1,
  `layers --layer`'s 0.2, ...).
- The window shows each command as `--help` does: a form's fields are labeled with the option as `--help` writes it
  (`-cf, --config-file=FILE|GLOB`, `--machine=<key>`) and described in its words, an argument as the usage line writes it
  (`[<prefix>]`, `<temp=flow>...`); a group's form lists its commands, each opening its own form, and offers Run only
  where the command runs on its own. The command reference (`docs/cli/reference/`) writes them the same way.
- The window's console shows every command it runs as a terminal would, `$ plymeld ...`, the job's own steps included.

### Fixed

- `plymeld render-plate` crashed ("negative width") on a first-layer plate of many blocks, such as the default nine.
- On Windows, a config glob (`-cf "C:\printers\*.toml"`) was refused ("Illegal char <*>") by every command, and the
  window could not open a job given one; a glob now reads on Windows as it does elsewhere, and the window opens the
  files it names.
- In the window, `--help` and `--version` printed nothing (a form's Run, or a line typed in the console).
- The window's Slice & check wrote another file than `plymeld slice` on the same job: the same toolpaths, but its source
  block left out the seams and the in-island retraction decided (the plan was decided twice, the second time over the
  first one's answers) and listed the filament's color among the values the print used (the window reads it to tint the
  view). The window and the command line now write the same file, byte for byte.
- In the window, the bar's search box cut its hint off mid-word, and the finder cut each hit's description at a fixed
  length mid-word; both now end in an ellipsis where they do not fit. A command's form said the job's files were filled
  in when no job was open.

## [0.20261106.2] - 2026-11-06

### Fixed

- `plymeld calibrate --help` said every plate writes an instructions page (the melt and flow plates do not yet) and
  left `melt values` and `flow values` out of the plates' write-back commands.

## [0.20261106.0] - 2026-11-06

### Added

- `plymeld calibrate flow`: the flow ratio on a plate of its own, after the melt plate. A column per temperature, a
  square patch per flow ratio (`--flow-ratios`), each patch's ratio and each column's temperature printed on the plate;
  only the patches' top layer is laid at the column's temperature, after a wait.
- `plymeld calibrate melt values TEMP=FLOW...`: a read melt plate's results written into the config file that defines
  the filament, as its maximum flow on the machine: a formula through every reading, straight between neighboring
  temperatures and flat past the ends, with the readings in the comment above it. The change is printed and checked
  first, `--dry-run` writes nothing, and `plymeld journal --undo` takes it back.
- `plymeld calibrate flow values TEMP=RATIO...`: a read flow plate's results, the best patch in each column, written as
  the filament's flow ratio in the same way: one value when the columns agree, else a formula through every reading.

### Changed

- Every move's flow keeps a buffer below the filament's maximum flow: `plan.mechanism.motion.melt.buffer`, 10 % by
  default (moves capped at 90 % of `melt.flow.max`), 0 % for none. Moves the melt rate limits print 10 % slower; the
  melt plate's rows, which probe the limit itself, are not held to it.
- `plymeld calibrate melt` prints a table: a column per temperature (10 °C apart by default), a row per flow from half
  the filament's expected maximum flow to twice it (`--flow-step`), each row's flow and each column's temperature
  printed on the plate. Its base prints at the filament's own temperatures; the columns are waited for one by one.
- The filament plate no longer has flow-ratio patches (`--tests flow`, `--flow-ratios`): the flow plate measures the flow
  ratio before the plates that depend on it.

### Fixed

- The filament plate's recommendation named the key to enter a measured melt rate under as `melt.flow.maxw`; it is
  `melt.flow.max`.

## [0.20261104.3] - 2026-11-04

### Fixed

- `plymeld init` drew its choice lists blank in a terminal that reports no width (a pseudo-terminal whose size was
  never set); it now draws them 80 columns wide there.
- `plymeld init` said Esc stops it; Esc does nothing in its lists and prompts. It now says Ctrl+C, which stops it at
  any question with nothing written.
- `plymeld init --folder DIR` ended by saying no `-cf` is needed; that is so only for plymeld's own config folder. For
  another folder it now says to pass the files with `-cf 'DIR/*.toml'`.

## [0.20261104.2] - 2026-11-04

### Added

- `plymeld printer send --print --level` asks the printer to level the bed before it prints, where its API takes that
  request (a Flashforge printer); `connection.start.level = true` on a machine makes it that machine's default, and
  `--no-level` prints without. A printer that levels from g-code instead (a Klipper printer, over Moonraker) refuses it
  before anything is sent.

## [0.20261104.1] - 2026-11-04

### Changed

- `plymeld init` sets up a Flashforge Creator 5 with Flashforge's own start sequence (the first tool selected and
  heated, the fans off) and an end that lifts clear of the print and switches every tool's heater off; a print speed of
  300 mm/s and a travel speed of 600 mm/s (the maker's figures); `M25` to pause; the 140x110 preview its screen shows;
  a nozzle limit of 320 C; and the shape of its heads.
- For any printer without its own start and end, `plymeld init`'s start now selects the print's first tool and
  heats that one (on a printer that selects tools by `T`), and its end lifts the head 10 mm clear of the print,
  within the build height, and turns the fans off.
- `plymeld init` offers travel at the printer's top speed rather than its print speed, and asks for its pause
  command, its preview pictures and each nozzle's top temperature where the printer's model names them.

### Fixed

- `plymeld slice` no longer calls a machine's `motion.acceleration.max` unused: the print and travel accelerations
  `plymeld init` writes are formulas of it.

## [0.20261104.0] - 2026-11-04

The first public release. [README.md](README.md) says what plymeld does and [FEATURES.md](FEATURES.md) lists it feature by
feature. In short:

- **Plans each print**: the pose on the bed, layer heights, the technique for each region, support, and the order of
  objects, weighed against your priorities (quality, accuracy, speed, material, strength, and reliability);
  `--explain` shows the facts, the alternatives, and why each lost.
- **Every value is a setting** with its source, bundled printer and filament values included; lock any decision and
  the rest is planned around it.
- **Slices to Klipper g-code** and checks the result against the machine and the model before you print.
- **Calibration plates** for melt, motion, filament, first layer, ironing, and seams, whose readings go back in as your
  filament's and machine's values.
- **Talks to printers** over Flashforge's LAN API and Moonraker: status, camera, files, send, pause, resume, cancel,
  and the loaded filaments compared with your config (`loadout -o` writes what the printer has, empty tools included,
  as a config file). Credentials stay out of config files: `plymeld printer credential` sets one in a secrets file,
  never from the command line.
- **A desktop window** beside the command line: a Windows installer (or portable zip) and a Linux AppImage, with the
  command line for Linux as its own download.
