# Decisions

Decisions about plymeld's design, from the first public release on, newest last. A decision is changed only by a new
entry that says which one it replaces.

The reasoning behind what plymeld already is lives with the code it explains. This file records what is decided from
here on.

Each entry:

```
## <number>. <the decision, in one line> (<date>)

**Context.** What prompted it.
**Decision.** What was decided.
**Rejected.** The alternatives, and why each lost.
**Consequences.** What changes, and what it costs.
```

## 1. A calibration plate's temperatures print coolest first side by side, hottest first stacked (2026-11-05)

**Context.** Plates that test several nozzle temperatures (the melt plate's columns, the first-layer plate's blocks, the
filament plate's bands) each chose their own order. A new plate needs a rule, with its reason, to choose by.

**Decision.** Where the temperatures stand side by side (columns, blocks), they print coolest first, with a wait (M109)
before each. A hotend heats under power but mostly cools on its own, so cooling is the slow direction. The nozzle has to
reach the coolest temperature from the one the plate's base prints at in any order, and coolest first makes that the only
cool-down. Where they are stacked (a tower of bands), they print hottest first. A band that fails (the extruder driven
past what the filament melts, most likely at the coldest temperatures) spoils everything above it, so the riskiest bands
go last, where a failure spoils only what remains.

**Rejected.** Hottest first side by side: it starts nearer a hot base's temperature, but every step after that is a
cool-down, so the plate cools from the hottest temperature to the coolest instead of from the base's temperature. Coolest
first in a tower: a failed cold band at the bottom ruins the whole tower.

**Consequences.** The melt and first-layer plates print coolest first and the filament plate's tower hottest first, as
before. A flat plate that replaces a tower, such as a flow-ratio plate split off the filament plate, prints coolest
first.

## 2. A calibration test read on one surface gets a column per temperature; the flow ratio is its own plate (2026-11-05)

**Context.** The filament plate read its flow-ratio patches in its tower of temperature bands: each band's row of patches
stood on a sparse pedestal as tall as the bands below it, so most of its plastic was never read, and the flow ratio, which
the plate's other tests depend on, was read alongside them instead of before them. The melt plate had just become a flat
plate with a column per temperature.

**Decision.** A test read on one surface (the melt rate's rows, the flow ratio's patch tops, the first layer's tiles) lays
its temperatures side by side, a column (or block) each, on one low plate. Where the surface stands on layers of its own,
those layers print at the filament's own temperature in every column, and only the read surface is laid at the column's
temperature, after a wait. The flow ratio leaves the filament plate for a plate of its own, `calibrate flow`, run after the
melt plate and before the plates that rely on it. Tests that need height at their own temperature (overhangs, bridges,
stringing) stay in the filament plate's tower.

**Rejected.** Each column printed whole, one after another, every layer at its own temperature: the nozzle would print
beside finished columns, which is safe only where the head clears them, and it travels more; the read surface is what
the temperature decides. Keeping the patches in the tower: tall pedestals of unread plastic, and a flow ratio read with
the tests that depend on it. Columns for the tall tests: the pieces are too tall for the print head to clear on many
machines.

**Consequences.** The flow plate prints in minutes instead of riding a tower; its patches below the top share one
temperature, so a difference between columns is the read surface's. The filament plate loses `--flow-ratios` and its flow
patches; the flow plate takes the option.

## 3. Every move's flow keeps a buffer below the filament's maximum flow, 10 % by default (2026-11-05)

**Context.** A measured maximum flow is the highest flow that printed without gaps on a melt plate: a move run at it
has nothing to spare. A calibration plate's supporting parts on a fast machine come close to it, and ordinary slicing
capped hidden lines at the maximum itself.

**Decision.** Every move's flow is capped at the filament's maximum flow less a buffer,
`plan.mechanism.motion.melt.buffer`, bundled at 10 % (capped at 90 % of it); a config may change it, 0 % for none. It
applies wherever the maximum flow caps a speed: slicing, the pose decision's time estimate, every calibration plate's
supporting parts and first layer, the first-layer plate's per-block limit, the motion plate's fastest speed. The tests
that probe the limit itself are left out: the melt plate's rows run from half the maximum flow to twice it, as the
config has it. The start template's `max_filament_flow` stays the filament's maximum flow, the filament's property.

**Rejected.** The buffer on the calibration plates' supporting parts only: two meanings of the usable melt rate,
depending on where it is used. No buffer (the rule before): no margin at a measured limit. A buffer per filament: a
filament with a reason for its own can be given one later; one setting first.

**Consequences.** Any job a melt rate limits prints those moves 10 % slower than before, the rest unchanged. The
regression jobs differ in speeds only. The motion plate's six speeds come out lower where the melt rate holds its
fastest.

## 4. The calibration plates run melt, flow, first layer, motion, then the rest (2026-11-06)

**Context.** Each plate prints within values the plates before it measured, so the order is a chain of dependencies.
The motion plate came before the first-layer plate. But the first-layer plate uses only the melt rate, the flow ratio,
and the machine's own speeds; the motion plate's 30 mm tower is shaken at up to the machine's full acceleration on a
slab that has to stay down.

**Decision.** The plates run melt, flow, first layer, motion, filament, ironing, seams: `calibrate`'s subcommands, its
help, and its recommendation list them in that order.

**Rejected.** Motion before the first layer (the order before): the tower's results would lean on a first layer not yet
measured, while the first-layer plate needs nothing from the motion plate.

**Consequences.** The flow plate prints its patches at a visible surface's speed, which the motion plate measures later:
a flow ratio read before the motion plate is read at the configured speed, not the measured one. Small for a flow
ratio; `calibrate flow` states the speed its patches print at.

## 5. The first-layer window is two readings per temperature: the lowest good height and the fastest good speed (2026-11-06)

**Context.** The window recorded a grade per tile (good, marginal, or bad) in a table per temperature, and the first
layer was worked out from the grid. Only "good" ever counted: a marginal tile was treated as a bad one, so the third
grade was work that changed nothing, and grading every tile takes longer than reading the two values that decide the
first layer.

**Decision.** Per temperature, the window holds the lowest nozzle height graded good, every lower one bad, and the
fastest speed graded good (`"210 C" = { height.min = "0.28 mm", speed.max = "120 mm/s" }`). The first layer takes that
height, raised to the lowest the tool lays and not used when above the highest, at that speed; between two measured
temperatures, the higher height and the slower speed. `calibrate first-layer values` takes them as arguments, as the
melt and flow plates' readings are, checks each against the plate's g-code (a height and speed it tried, a tile it
printed), and writes them into the filament's file, recorded for `plymeld journal --undo`.

**Rejected.** The grid of grades (the form before): more to grade, a grade that counted for nothing, a sheet to fill in
and add to a config by hand. The lowest good height alone, the speed left as configured: the plate measures the speed
too, and a filament's first layer can need a slower one. A lowest good height per speed: more to read, and the first
layer is laid at one speed.

**Consequences.** A window in the grid form is refused; its readings are entered again with `first-layer values`. The
window no longer records a range of good heights that narrows as speed rises. `first-layer window` (the blank grid) is
gone.

## 6. A command reads the same in the window, the reference, and --help; the window's tests drive it as a user does (2026-11-06)

**Context.** The window's command forms, the command reference, and `--help` each wrote an option their own way
(`--config-file=FILE|GLOB`, `` `-cf FILE|GLOB` ``, `-cf, --config-file=FILE|GLOB`), named arguments differently
(`<PREFIX>`, `PREFIX`, `<prefix>`), and only two of the three said which options were required or what their defaults
were. The window's own checks read its code, not what it shows: `--help` typed in its console printed nothing, and no test
saw it.

**Decision.** `--help` is the one rendering. The command model carries each option's term and description and each
argument's term as Clikt's help formatter writes them, and the window's forms and the reference show those, nothing of
their own beyond what a form needs (several values in one field). `--help` tags required options, and an option with a
default says it in its help (a test holds every option to it). The window is tested by driving it through its own
controls, with Compose's UI test framework (JetBrains, Apache-2.0, test-only): every command opened from the finder and
its form read against `--help`; forms filled and Run, and the job's steps sliced, against the CLI given the same words.
The same tests run on Windows' JDK (`tools/windows-ui-tests.ps1`).

**Rejected.** Each surface rendering from the model's raw names: three renderings drift, as they had. Clikt's default
tags appended for defaults: many helps already say their default, so it would be said twice. Testing the window by
reading its code: it missed what a user sees.

**Consequences.** A new option shows the same everywhere with no work of its own; its help must state its default.
The window's tests take minutes (they slice), run with the UI module's tests.

## 7. A model's filaments reach the loadout through a slot map; `--slot N` prints every part from one (2026-11-06)

**Context.** A 3MF puts each part on a filament number. A number the machine's loadout lacks was refused, and the only
way round it without editing the model was a slot for each part (`model.object.<key>.part.<part>.slot`): a line for every
part of a many-part, many-color model printed in one filament.

**Decision.** `model.slots` maps the model file's filament numbers to the loadout's slots (`{ 4 = 1, 5 = 2 }`, `"*"` for
every number), and `model.object.<key>.slots` does the same for one object, over it. A part's own slot wins over both, a
number's own entry over `"*"`, and a number in no map prints from the model's own. `--slot N` on `slice` and `plan` is
`model.slots."*" = N` for the run, after the `-cv` values. The refusal of an unloaded filament names both, and the
window's Model step offers the refusal's `--slot N`. The setup and the pre-print check's tool list read a part's slot
through one function (`ConfigSetup.partSlot`).

**Rejected.** One slot per object only: it prints one color and cannot fold five colors onto two filaments or renumber
a model to the loadout. An option alone: it lives in no config file. Folding unloaded numbers onto slot 1 by itself:
it guesses which color matters, where a refusal that names the fix lets the user choose.

**Consequences.** Like `-cv`, `--slot` is not written into a plan file: a plan made with it is sliced with it again, or
with `model.slots` in a config file. Parts mapped onto one filament are sliced as one body where their settings agree.

## 8. The pose search surveys a pose's overhangs only when it details it, and screens poses by their best possible score (2026-11-07)

**Context.** On a large model of many parts and millions of triangles, the pose search took most of the plan's time. Its
first round surveyed support's overhang regions in every pose under every plan, though its candidates hold no chosen
support and their scores do not read the regions; only the poses it details use them, and it details few of those it
measures. Then it detailed poses best first until the time limit, with no test of whether a pose could still win: poses
lying on their side, needing support under most of the model, were detailed like the upright one.

**Decision.** The first round leaves the survey for later where support is decided per overhang; a pose is measured
again with it when it is detailed, the same plans giving the same values. Before a pose is detailed, its best possible
score is worked out: its own measures as they are (bed contact, tip, slenderness, height, the first layer's islands);
every measure a plan or support changes at its best (stair-step, height error, border, rough top, support's plastic at
0; layer lines at the thinnest layer; time at one minimum layer time per layer at the thickest; the weakest bond at most
the footprint's box); and what needs support at the thinnest layer costs at least the smaller of droop's and scars'
weights times ln(1 + area / unit), since each face droops or scars, its droop counting at least its scar, and the unit
log is subadditive. A pose whose best possible score is not below the third candidate's among those detailed (the
finalists' full slices reorder the top three) is ruled out, with the bound and the bar in its reason. The as-given pose
is never ruled out (it has standing under method.search.pose.keep_margin).

**Rejected.** Comparing with the best candidate only: a pose that could be second or third would miss the finalists'
slices that reorder them. The first round's best value of each plan-dependent measure as its bound: a mix of techniques
can do better than any single plan the first round measured, so that bound could rule out a pose that wins. A search on
a simplified copy of the mesh: faster still on large models, but its measures would no longer be the model's.

**Consequences.** Where the search runs to completion it decides as before: the bound is a lower bound
(PoseScreenTest checks every ruled-out pose against the search without the screen). Where the time limit cuts it short,
the time goes to poses that can still win. The explanation lists the poses ruled out and why.

## 9. A first look at every pose shortlists the poses the search measures in full (2026-11-07)

**Context.** Choosing a pose took minutes on a large model: every pose was measured under every plan, and the screen
(decision 8) cannot rule out a pose whose sound bound is weak, which on a large model leaves tilted poses to be detailed
at length. Choosing a pose by the faces alone takes seconds; plymeld's search weighs far more, but most of it is wasted
on poses that are plainly worse.

**Decision.** Before the search, every pose is measured under ONE plan (flat layers at the baseline's height, no
support chosen, no overhang survey) and scored against the baseline. The search measures in full only the as-given pose
and the poses scoring within `method.search.pose.shortlist_margin` of the best there, per unit of the weight in effect,
as `keep_margin` is read. The pose decision says how many poses the first look shortlisted and each one's score there,
and lists the poses left out with theirs. Unset, every pose is searched.

**Rejected.** A shortlist of a fixed count of poses: on a model with few usable poses (the rest have no flat face on the
bed) every usable pose would be in it, so it saves nothing where it is most needed; a margin follows the scores. Scoring support's
droop and scars as one area, so the screen's bound grows strong enough to rule the tilted poses out soundly: it changed
the support chosen under quality-heavy weights (13 support spots on a 3DBenchy where none were chosen), a change to
what the search prefers, not only to its speed.

**Consequences.** A heuristic, unlike the screen: a pose that looks poor under one plan but would win with its own plans
and support is not searched. The placeholder 0.1 is set from the bundled test models under six weightings: the chosen
pose sits at most 0.068 from the first look's best (the coupon), and every choice is kept. Where the first look measures nothing a
weighting cares about (speed and strength: no time or bond estimate yet), every pose ties there and all are searched.

## 10. One seam vocabulary: `plan.seam` says where loops start, scarf seams are a switch beside it (2026-11-07)

**Context.** Where wall loops start was said three ways: the lock `plan.seam` took styles (`corner_seam`, `back_seam`,
`least_visible_seam`, `scarf_seam`), scarf seams' plain style (`plain_style`) took the same styles, and the
pipeline read a third setting (`seam_start`), with yet other words (`corners`, `back`, `least_visible`). Scarf seams
were one of the styles, so locking them also locked a placement (through the plain style), and locking a placement
locked scarf seams off: neither could be locked while the other was weighed.

**Decision.** One word per placement, `corners`, `back`, `least_visible`, used alike by the lock, the plan file and the
pipeline: `plan.seam` holds it, locked or decided. Scarf seams are a switch, `plan.technique.scarf_seam.enabled`, beside
their `where`, as the other techniques' switches are. Each is a lock of its own: unset, it is decided per object, and the
seam decision weighs only what is not locked, against the same baseline (the back, no scarf). `plain_style` and
`seam_start` are gone: a scarf seam starts where `plan.seam` starts the loop.

**Rejected.** Keeping scarf seams as a style of `plan.seam`: it ties two independent choices into one lock. Old names
kept as aliases: plymeld has no users to migrate yet, and two names for one value is the inconsistency being removed.

**Consequences.** `plan.seam = "corners"` alone no longer means "no scarf seams": scarf seams are then decided; set
`plan.technique.scarf_seam.enabled = "false"` for none. Configs and plan files in the old words are refused as unknown
values or keys.

## 11. A region of an object is chosen by geometry, and its values apply segment by segment (2026-11-07)

**Context.** A value could be scoped to the plate, an object (or one copy), or a part by its 3MF name. Nothing pointed at
part of an object the file does not name: slowing one side, a surface technique on one face, support under one ledge.
And a part with settings of its own is laid as its own unit, walled on its own, even for a value that changes no geometry.

**Decision.** A region is `plan.object.<key>.region.<key>`, chosen by geometry and never by index: a box in the model's own
coordinates (turned with the pose, the turned box's bounding box), a height range as printed from the object's bottom,
the faces its lines lay (`facing`, in the words of `plan.faces`: `flat_top`, `sloped_top`, `side`, `under`), or several of these, a line being in it where every
one given holds. Its values are a scope of their own (`Schema.Scope.REGION`): only the values the code reads per region
may be set there, the motion caps for now; any other is refused, as a value under any scope the code does not read.
A region's caps apply segment by segment: a path crossing a region's side gets a vertex there, and each segment carries
the caps of the regions holding it. A path stays one path and a loop a loop.

**Rejected.** Cutting each path into pieces at the region's sides, the pieces in it capped: simpler in the writer, but a
first layer's outer wall split into open pieces was no longer a loop, and the prime line, which looks for one, was left
out (found by the test's plastic count). A region as a part (a mesh volume): the geometry of a box, a height range, and
the faces covers the cases asked for without a modeled volume, and a part as a region is a later step (#31's remaining
case). Facing by a direction vector: the faces' kinds are the words the config already uses for surfaces.

**Consequences.** Lines in a region are written segment by segment, not fitted to arcs. The quick time estimates and the
minimum-layer-time estimate do not count a region's caps (the full prediction, from the g-code, does). A line does not
say whether the top it lays is flat or sloped, so `flat_top` and `sloped_top` both select top surface lines. More values
per region come one by one, each with the code that reads it.

## 12. Support rules are region values; the switch keeps its three states (2026-11-07)

**Context.** Support could be locked on a box (a locked spot, `locked.<key>` under `plan.support`) but never kept off one, and the region
selector (entry 11) now chooses parts of an object by geometry. The switch `plan.support.enabled = true` supported every
face that needs it, with no way to spare one.

**Decision.** A region's `support = "always"` replaces the locked spot (every downward face in it supported, a
requirement); `support = "never"` keeps support off a region, whatever the switch or the weights say, and its faces'
droop is counted as unsupported area. The switch keeps its three states: unset = weighed per region, `true` = every face
that needs support, `false` = none (with an `"always"` region refused). Exceptions are regions, never another switch.
An `"always"` and a `"never"` region over the same faces are refused (what "the same faces" is, and where an `"always"`
region's support starts: decision 118). `facing` is not read with a support rule.

**Rejected.** Keeping the locked spots beside the regions: two ways to say the same thing. `true` meaning "allowed,
weighed": it nearly repeats unset, and loses the plain "support on". A second support setting choosing "weighed" beside
the switch: unset already weighs.

**Consequences.** A config with a locked spot is refused (no other users yet, so no migration). A plate-wide
locked spot is gone: each object names its own regions. A blocker keeps support off its faces, but a tree branch may
still pass through the blocked region's air (not routed around it yet).


## 13. The purge tower stands beside the object unless placed; its first layer has a speed of its own (2026-11-09)

**Context.** The purge tower stood at a fixed share of the bed (70 % of its width and depth) unless a config placed it,
wherever the object was. A tower far from the object, at a corner of the bed, stands where the bed may hold worse than
under the object, though its brim has the object's first-layer height, flow and speed: the place is the difference. Most
beds are flattest, and best leveled, near the middle, where objects go.

**Decision.** With `plan.mechanism.purge.tower.x` and `.y` unset (the default), the tower stands beside the object: on
its right, back, left, then front, the first side where it fits on the bed, centered on the object along that side and
moved along it to stay on the bed, `plan.mechanism.purge.tower.gap` clear of the object and its brim (its own brim
counted in the tower). Set, both are kept as given; one without the other is refused. The tower's first layer, its brim
included, has its own fastest speed, `plan.mechanism.purge.tower.first_layer.speed`, the object's first-layer speed by
default.

**Rejected.** Keeping a fixed place on the bed: it puts the tower wherever the bed is worst for a given object's place.
Placing it by the bed's measured flatness: plymeld has no bed mesh to read. Slowing the tower's first layer by default:
no measurement says by how much; the setting allows it where a print needs it.

**Consequences.** Prints with a tower move it next to the object (the plate's g-code changes where it has one). The
gap's 5 mm is a placeholder. The order of the sides is plymeld's choice, untested against a print.

## 14. A print is looked at from its front unless it says otherwise (2026-11-09)

**Context.** `plan.view_from` was unset by default: looked at from all around, every side of a print counted alike. On a
plain round wall no point hides a seam better than another, so each layer's seam stayed in line with the one below,
wherever an earlier feature had put it. On a print with a detail low on its front, the detail drew the seams there, and
the column carried on up the plain wall above it to the top edge, on the face the print is made to show.

**Decision.** `plan.view_from` is `front` in plymeld's bundled defaults: the model's own front, its small-y side as
modeled, turned with whatever pose the plan gives it. Its back counts less in quality's measures, and least-visible
seams go there. `all_around` stays a value, for a model with no front of its own (a vase, a figure on a turntable).

**Rejected.** Keeping all around and changing the seams' tie-break to fall back to the back: it moves seams without
saying a print has a front, but the other quality measures would still count a print's back as much as its front.
Deciding the front from the model's geometry: no rule tells a print's face from its back reliably yet.

**Consequences.** Least-visible seams and other quality-weighted decisions change on prints that leave `view_from`
unset: seams move toward the back, and a decision whose benefit lies on faces turned away (a curved top on a round,
symmetric part) may lose. A model modeled facing another way sets its own `view_from` (or `plan.object.<key>.view_from`).
The technique samples and the curved-island tests, round and symmetric, set `all_around`.

## 15. Least-visible seams are planned across layers (2026-11-09)

**Context.** Least-visible seams were placed layer by layer: each loop's seam at its cheapest point, counting a jog
from the seam below. On a plain wall no one layer saves enough to pay the move to a better side, so a seam a feature
drew to the front low on the wall stayed in line on the front face all the way up, to the top edge, even with the print
looked at from its front.

**Decision.** The outer walls' least-visible seams are planned over each run of layers where a loop continues one to
one (each loop linked to the loop below whose bounding box matches its own best, by overlap over union: by overlap
alone, a pocket's loop linked to the outside loop round it and broke every run): the line of points through the run
whose cost in all is least, each point as `seam_scar` charges it (how much it is seen times its blemish, a scarf's
where the start gets one) and each move from the point below its length times the line width, times how much the new
point is seen. A run is planned when the placement reaches its first layer, its first move from the seams placed
below it. Each loop is then placed with its planned point as the seam below, so corners, overhangs, and the ramp are
still judged where it is placed. A run of one layer is placed on its own. At most 160 candidate points per loop (every
n-th and the cheapest), a bound on time.

**Rejected.** Looking ahead a fixed number of layers: the move a plain wall needs may pay off only over a hundred
layers. A penalty for the front alone: the view already says which side is seen; the fault was paying the move layer
by layer. Planning where loops split or merge: those layers keep the placement layer by layer.

**Consequences.** Seams on prints with least-visible seams move (the regression cases' outer walls start elsewhere;
nothing else changes). Where loops split or merge, a run ends and a new one starts, so a seam may move there.

## 16. A retraction wipes by default (2026-11-09)

**Context.** The bundled filaments left the wipe off, with no reason recorded. Without a wipe, each outer wall's
retraction stands still where its loop ends, on the visible face, and leaves a mark there beside the seam.

**Decision.** Every bundled filament wipes as it retracts (`retract.wipe.enabled = "true"`): the path just laid is
retraced backwards by the wipe distance, `retract_before` of the retraction first and the rest spread over the wipe.
The distance (1 mm) and the share (70 %) stay placeholders.

**Rejected.** Wiping outer walls only: the same ooze leaves a blob at the end of any line where a retraction follows, and
a hidden line's blob can still lift the nozzle's next pass. Leaving it to a calibration: no plate reads it yet.

**Consequences.** Every print that retracts changes: each retraction after a path takes the wipe's moves and time.

## 17. An outer wall's ends land their ooze on hidden material (2026-11-09)

**Context.** A scarf seam laid as planned (its ramp and closing pass making one layer) can still show far more than a
scarf seam should. The outer wall was laid first in each contour (the old switch `inner_first`, false, an inherited
value with no reason recorded): the head comes down from a travel onto the visible face, pushes its retraction back
standing at the seam, where the ramp is meant to be thinnest, and at the loop's end retracts standing on the face again,
with no wipe. Both of the scarf's ends carry a blob.

**Decision.** Three rules, each a setting:
- The walls' order is a choice, `plan.layer.walls.order`: `inner_outer_inner` by default (the walls past the one beside
  the outer wall, then the outer wall, then that one), so a layer's first line and the travel's arrival are on hidden
  walls and the outer wall is still laid free; inner first with fewer than three walls, or where the outer wall hangs out
  past the layer below (the overhang slow-down's start, the same rule the seams read), where it needs the wall beside it.
  The wall beside the outer one, laid after it, starts each loop at its point nearest where the outer wall ended (an
  inner wall's start is not seen), and the step onto it does not retract, as the step from an inner wall onto the outer
  wall's seam never has: kept at its own seam, the step can be a travel of tens of mm with a retraction on the visible
  face. Likewise the inner wall laid just before the outer one starts nearest the outer wall's start (left at its own
  seam, the step onto the outer wall can be an unretracted travel of tens of mm along the inside of the face).
- An outer wall's restore after a retracted travel is made one line width inside its start, at the layer's top, and the
  head then moves onto the start with nothing pushed (`retract.return.inside`).
- A wall loop's wipe steps one line width inside it before running back along it (`retract.wipe.inward`), with the whole
  retraction spread over its moves. The outer wall's wipe, and the inner walls' too: the wall beside the outer one can
  end right behind the outer wall's scarf, in line with the seams, and a retraction standing there, a line width behind
  the face, every layer, shows through as a column of scars.
- A step between an inner wall and the outer wall goes unretracted only within two line widths: in a narrow
  strip, a longer step crosses the pocket's edge unretracted and draws strands.

The scarf's own speed, step and flow became settings beside them (`plan.technique.scarf_seam.speed`: half the visible
lines' speed, a placeholder; `.step`: 1 mm, the constant it was; `.flow`: 100 %).

**Rejected.** `inner_first` as the default: the outer wall is then laid pressed against the wall beside it, at some cost
to its surface, and the nozzle still arrives on it from inside, which `inner_outer_inner` keeps. Restoring during the
travel's last stretch: the plastic would land along the travel's path, which may cross the visible face. Leaving the order
inherited and fixing only the restore: the layer's first line would still start on the visible face.

**Consequences.** Every print with three or more walls is laid in a new order; every outer wall reached by a retracted
travel, or left with a retraction, moves its restore or wipe inside it. None of it is measured yet.

## 18. Renamed settings are migrated; a setting's kind matches its dimension (2026-11-10)

**Context.** Settings were renamed with no fallback while plymeld had no other users: a file with an old name was
refused. With public releases, a rename breaks people's config and plan files, and every g-code's recorded settings,
which `slice --from` replays with plymeld's own values among them (the old `inner_first`, renamed
`plan.layer.walls.order`, made every earlier g-code unreadable by `--from`). Separately, each setting is declared twice,
in the schema (its dimension, how a value is parsed) and in the catalog (its kind, what the pipeline gets); a share
declared PERCENT in the catalog reached the pipeline times 100 (a scarf's flow, 100 % read as 100), and the test
comparing the two declarations allowed either for a ratio.

**Decision.** One table of changes (`Migrations`): each renamed setting's old path, its new path, how its value converts,
and the last release that read it; each removed one with why. Every config source passes through it as it is read
(`ConfigStack`, before the later source wins), so an old name reads as the new one, under an object's or a part's scope
too, with a warning naming both. `plymeld migrate` rewrites config and plan files in place (`TomlEdit.rename`, comments
kept), journaled. A g-code's recorded settings are migrated as they are read and never rewritten: they reproduce the
print they recorded (`inner_first = false` reads as `outer_first`). An entry stays at least until a release whose version
starts a new year. The catalog's PERCENT kind is gone: every share is FRACTION, 0 to 1, and only the two fan values the
fan commands read are turned into percentages, where `SliceSettings` reads them; the schema test now allows FRACTION
alone for a ratio.

**Rejected.** Dropping a g-code's recorded plymeld values in favor of today's bundle on `--from`: it would no longer
reproduce the print it recorded. Refusing old names with a message: every user would have to edit files by hand on every
release. A fake unit (`1.2x`) for multipliers: the value was parsed right; the second declaration scaled it.

**Consequences.** A rename is now a table entry plus its test, and an old file keeps working with a warning; `migrate`
is a new command (in the window, its form). A JSON config is read with the new names but not rewritten.

## 19. A section of a model: its planned lines cut to a box, or the mesh cut as it is read (2026-11-10)

**Context.** Judging a change to how a detail prints (a small feature on one face) took a print of the
whole model, hours each time. A section of the model, printed with the same settings, shows the same lines in a
fraction of the time.

**Decision.** `model.object.<key>.section.min` / `.max` give a box in the model's own coordinates, and
`section.faces` says what its cut faces are.

*Open* (the default) answers "how will this part of the print come out": the model stays whole through the plan, the
pose, and the slice, and the object's planned lines are cut to the box last (`SectionClip`), the layers above the
box's top left out. On the bed the object is laid out, spaced, and held to the bed by its box, what prints of it
(`Placed.printed`): the rest of its model may lie over other objects or off the bed, so several sections of a model fit
where few whole models do. The purge tower stands beside the boxes. A line wholly inside is laid as planned; a line the box cuts is laid as its pieces
inside, ending on the box's side, the travel into each later piece (and into the line after a cut one) retracted. The
box travels to the slice as a region of the object, so it is posed with it. The pre-print check reads the model inside
the box only, from the parts cut to it (`SectionCut`, a mesh the size of what prints), and asks for no wall along the
box's sides. A multi-filament object's lines are cut per filament before
its filament order and purge tower are worked out.

*Closed* cuts the model's parts as they are read (`SectionCut`): triangles a side crosses are cut, and each cut face
is closed with a cap triangulated from the cut's own points (hole bridging and ear cutting, no point added on an edge,
so the result is a closed mesh sharing its edges exactly). Everything after reads the section as the object: the plan,
the layout (it stands on the bed), the slice, the pre-print check, the preview. A part with nothing in the box is left
out, and the config is read again over the object as cut. A model not closed where the box cuts it is refused.

**Rejected.** Closed only: a closed section's cut faces get walls and its cut-off top a top surface, with the seams,
wall order, and infill of a different object, so it does not show what the whole print would do there. Clipping each
layer's outlines to the box before planning: the same objection (the planner walls whatever outline it is given), and
the mesh is cut in more than twenty places, each of which would need the clip. A separate command writing a cut model
file: the section would drift from the model it samples, and a 3MF's parts and filaments would have to be written
back.

**Consequences.** An open section starts at the model's bottom (what is under a higher one would not be printed: that
is a closed section) and prints on flat layers; with a curved band, a curved island, or a lifted bridge it is refused
until those are cut too. The string measure reads an open section too high: it takes a layer's islands from its closed
outer walls, and a cut outer wall is an open line, so every unretracted travel inside the section counts as over open
air. The predicted time and the
measures are of the lines laid. A closed section is planned as an object of its own: a plan made for the whole model
still applies as locks (with the note that the model changed), and unlocked decisions are made for the section. In
both, the layers take less time than the whole model's, so the section cools less between layers.

## 20. A plate with multi-filament objects is laid per filament (2026-11-10)

**Context.** An object on several filaments was planned and written by its own slicer, alone: a plate of two was
refused. Comparing two settings on such an object (how its two filaments meet on its face) meant a print each, every one
paying all its tool changes.

**Decision.** `MultiFilament.steps`, which put one object's filaments in order layer by layer, became `plateSteps` over
several objects: on each layer each filament in turn lays its lines of every object (each in its own object block), so
a layer costs one change per filament whatever the number of objects. `Job` uses it when any object on the plate is
laid per part; an object on one filament joins with its planned layers under its spool. The objects' layers are merged
by height as on any plate: layers topping at one height, as thick, are one layer of the plate, and an object on other
heights has layers of its own between; layers topping at one height share one layer of the tower. One purge tower, sized
by the plate's changes, stands beside the box round every object (or where it is placed), clear of each. Each object keeps
its own settings (the writer's per-object and per-part settings, as on any plate).

**Rejected.** Each object's layer complete before the next object's (an object's two filaments, then the next object's):
two changes per object per layer. Requiring every object on the same layers: a shorter object's last layer already
differs from the taller's at that height, so only copies of one object would have passed.

**Consequences.** Such a plate prints together, by height, on flat layers; a curved island, a curved band or a lifted
bridge on it is refused, as is one object at a time (each object would need a tower of its own from the bed). Objects each on one filament but not the same one
are still refused. One object on several filaments is written as before, by the same code with one object.

## 21. A tool change is made over where the incoming filament first prints (2026-11-14)

**Context.** A tool or filament change was written with the nozzle standing where the outgoing filament's last line
ended, on the part, at print height: between the last printing move and the T command there was only a standing
retraction and the outgoing tool's idle temperature, and the travel to the incoming filament's first line came after
the change. On a plate printed per filament the outgoing filament's last line on a layer is on the last object, so
every change stood on that object's face, and that object collected the plate's strings and blobs. The nozzle that stops
there and is pulled away leaves its ooze on the face,
and on machines that bring the new tool back to where the old one was, the incoming nozzle arrives there too and
waits for its temperature over the part.

**Decision.** Before a change the outgoing tool leaves the part as it leaves for any retracted travel: the same
retraction and wipe (the writer's one departure, `departForTravel`: the inward wipe after a wall loop, none after a line
left below its highest point, by the settings the outgoing line was laid with), then the lift (the outgoing filament's
`retract.z_hop`), then the travel to where the incoming filament's first line starts (its purge on the purge tower, or,
with the purge into infill or no tower, its first line on the part), routed and cleared like any other lifted travel
(`travelTo`). The change (the outgoing tool's idle temperature, the T command, the incoming tool's wait) is written
there, with the head still lifted. The incoming line then starts as before: the head's place after a change is not
known, so it rises clear of what is printed, goes over the line's start, and comes down. Where no line follows the change
directly (a wait, a pause, a swap by hand) or the head's place is not known (the print's first tool selection), the change
is made where the head is, retracted, as before.

**Rejected.** A fixed park position: a setting nobody can choose well for every plate, and a travel away from where the
tool is needed next. Changing in place with only a lift: the incoming nozzle still arrives over the part, and waits for
its temperature there, on machines that return to the old position. A setting to choose the old behavior: no case for it
is known.

**Consequences.** Every print that changes tools changes: the travel from the part to the incoming line moves ahead of
the change, and the outgoing tool wipes before it (no change wiped before). After the change the head rises and returns
over the same point, a move of no length on a machine that brings the head back, a travel on one that leaves it
elsewhere. The predicted time reads the g-code, so it counts the travel and the wipe where they now are; what the
machine itself moves during a change is its `tool_change.time`, as before. The incoming tool's wait happens over the tower, or over
the part's hidden infill where the purge goes into infill.

## 22. A seam another part covers is a point seam (2026-11-14)

**Context.** A scarf seam lays a closed outer wall as a ramp climbing from a share of the layer to its full thickness,
the loop, and a closing pass back over the ramp: it softens a seam on a wall that shows. On an object of several parts,
a part's seam can land on an edge pressed against another part, where it is hidden. The scarf was decided by whether the
seam lands on a corner (`plan.technique.scarf_seam.where`), not by where its ramp and closing pass run, so such a seam was
scarfed like any other, and from the hidden point the ramp and closing pass ran on along the loop onto the faces that
show. A small island of one filament inside another's part starts its wall against that part, then ramps round its
front corner and across its whole front: its only visible faces get a thin line with a second over it, a hump. The point
needs no softening; the scarf puts a double pass on the faces that show.

**Decision.** Where a closed outer wall's seam is covered, another part of the object within one line width of the seam
on that layer, the wall gets a point seam: it starts and ends there, with no ramp and no closing pass. "Another part" is
the object's other parts as laid on the layer (the other filament groups' areas), the one definition the planner already
judges a speck of outer wall in front of another part by (`Planner.near`). It is the default and a setting,
`plan.technique.scarf_seam.covered`: `point`, or `scarf` for a scarf there too, as before; per object or part like the
other scarf values, so one plate can lay both side by side. The least-visible placement costs a covered point as the
point seam it is laid as (seen at the point itself, a point seam's blemish), not as a scarf seen along its ramp.

**Rejected.** Keeping the scarf but confining its ramp to the hidden stretch: it needs the loop's direction and the hidden
stretch's length, and a short loop may have no room for a ramp there at all. No scarf on any short loop: length is not
what makes the scarf wrong here; a long loop's ramp from a covered seam runs onto the faces that show as well. Judging the
whole stretch the ramp and closing pass run over in the seam's cost, and laying a scarf only where all of it is hidden: a
larger change to the planner, for what a point seam at a covered point already gives. "Another part" as the object's
outline less the part's own: that outline is closed (`method.slicing.close_gaps`), and along a round open edge the closing
leaves hairline slivers outside the part, which read as another part covering points of an open wall.

**Consequences.** Only objects of several parts change, and only their walls whose seam is covered: an object of one part,
and a seam not covered, are laid as before. With least-visible seams, a part's seams go more readily to edges another
part covers (they cost a point seam's blemish there, hidden, with no ramp seen), where before a scarf's ramp counted
against them. A covered seam is a point seam whatever its loop's length, so its blemish, hidden, is a point's; the seam
measure counts it as one. The speck rule now reads the other parts as laid too, not the closed outline less the part.

## 23. Two speed caps by a line's length, one speed for the whole line (2026-11-14)

**Context.** A line laid fast is laid at its set speed only once the head has reached it: it starts at rest, accelerates,
and brakes to a stop at its end. A short line set fast is mostly its start and its stop, and its plastic is laid at
speeds that change from one end to the other. The short walls' cap (`plan.mechanism.motion.short_walls.length` and
`.speed`) was a single step: a wall just under the length printed at the short walls' speed and one just over it at its
own, a jump between two walls of nearly the same length. Nothing capped the other kinds of line by their length.

**Decision.** Two caps, both off until set, each a cap: it never raises a speed, and the lowest of it and every other
speed and cap wins (the region caps, the first layer's, the melt cap, a scarf seam's ramp).

- Short walls slide: with `short_walls.full_length` set, a wall of length L between `length` and `full_length` prints no
  faster than `speed + (own - speed) * (L - length) / (full_length - length)`, own being the wall's speed without the
  cap; at `full_length` and over, no cap. Unset, `full_length` is `length`, the single step as before. A `full_length`
  under `length` is refused. A scarfed loop's length is its loop's, the closing pass left out (the wall is the loop).
- A line's steady share (`plan.mechanism.motion.steady.share`): starting and stopping at rest at acceleration a, a line
  takes v²/(2a) of its length to reach v and as much to stop, so at v it is laid steadily over L − v²/a. It is laid no
  faster than the speed at which that is at least the share of L: v ≤ sqrt(a · L · (1 − share)), with L the line as laid
  (from where it starts pushing plastic to where it stops: a scarfed loop with its ramp and closing pass; the piece laid
  inside an open section's box) and a the lowest acceleration it is laid at (its feature's, under its object's and its
  regions' caps). Every kind of line, except the purge tower and the prime line (purges, laid to push filament through at
  speeds of their own), a lifted bridge's own speeds over air (laid exactly as set), and a calibration plate's lines
  (printed as specified).

The writer applies both, after the program is planned, cut to an open section, and capped by region: they read each line
as it is laid. The whole line gets the one capped speed: a cap is what the line's length allows, so it holds for all of
the line, and a speed changed inside the line would add a change of speed where the cap is meant to remove them.
Within that, the line's own variations stay (a scarf ramp's own speed, a wall slowed where it hangs over air), each no
faster than the cap. The time predicted reads the g-code, so it counts the capped speeds; the minimum layer time's
slow-down is figured from them.

**Rejected.** A cap at the speed the line can reach (v ≤ sqrt(a · L), the share 0): the head reaches that speed only at
the line's middle and brakes at once, so the line prints as it would with no cap. A speed that changes along the line
(slow at its ends, fast in its middle): that is the firmware's own acceleration, already there. The steady share as a
length (every line under it capped): one line holds its speed on a machine that accelerates hard and not on one that
does not, so the acceleration is in the formula and one share means the same on both. A floor under the caps (the
filament's `cooling.speed.min`, which bounds only the slow-down for the minimum layer time): it would let the shortest
lines, the ones the caps are for, print faster than they can hold.

**Consequences.** Unset, nothing changes. Set, short lines print slower and the print takes longer; there is no floor,
so a line a few mm long may be capped far below its own speed. The pose search's quick time estimate does not count
either cap; the time of the written file does. The caps read the plate's, the object's, or the part's tool's settings
as the writer does: a value set on a part that prints with the object's own tool is the object's.

## 24. No number a printer may refuse leaves plymeld: one rule, where it writes, checks, and sends (2026-11-14)

Amends 23: a line of no length gets no steady-share cap.

**Context.** A program can hold a line of no length: its points all one, so it lays nothing (a thin area's center line
along the outline whose points come out as one, at sharp tips such as a star's). Its steady-share cap was
sqrt(a · 0 · (1 − share)) = 0, written `G1 F0`, and its time in the preheat's walk back was 0 / 0, written "NaN s". A
printer's firmware stops the job at a zero feed, mid-print, and the pre-print check passed the file: it read feeds only
to compare them with the machine's top speeds.

**Decision.** Three layers, each enough on its own for a dead feed:
- At the source: a line of no length gets no steady-share cap (a cap for a length it does not have), and takes 0 s in
  every time estimate (the minimum layer time's, the preheat's), whatever its speed.
- Where plymeld writes: one rule for the numbers of a g-code line (BadNumbers): a parameter that is not a finite
  number where a number stands, a value missing where one is needed, a move at a feed of 0 or below, a temperature, fan,
  or wait below 0, an acceleration of 0 or below. Every line the writer emits passes it (CommandCheck, the templates'
  lines too), or the write fails at that line, naming the feature, object, and layer. Numbers the writer rounds to a
  whole one (a fan's speed, a wait, an acceleration) are refused before rounding when not finite (rounded, NaN reads 0,
  a wrong command that looks right); a feed rate that is not above 0 is refused where it is formatted; a feed above 0
  that rounds to F0 is written F1, the slowest the format writes; a template placeholder that is not finite fails the
  render. A comment of plymeld's that holds NaN or Infinity where a number stands is refused too: a broken estimate.
- Where plymeld checks and sends: the pre-print check applies the same rule to every line of the file, and `plymeld
  printer send` applies it to the commands of the file it is given, of any origin (an older build's, another
  slicer's), before it reads the config or reaches the printer. The window sends through the same command.

**Rejected.** A floor under the steady share's cap (the slowest feed, or the filament's minimum speed): an invented
number, and a line of no length has no length to cap by. Removing lines of no length from the program: it changes every
print that has them, a change of its own to weigh (where they come from is the walls' center lines). A send that
refuses comments too: a firmware ignores them, and a file that would print right would be refused. A separate rule per
place (the writer's, the check's, the send's): three rules drift apart, and the send would refuse what the check passed.

**Consequences.** A slice that would write a bad number fails, its message naming the line, where a file used to come
out; the g-code written up to that line stays on disk, unfinished, and the message says not to print it. With the
steady share unset, the g-code is unchanged. A command the rule does not know is judged only where its values are
written as numbers, so a macro's text arguments, lists, and names pass.

## 25. A curved island over parts in several filaments: every part inside it follows its layers, each by its own tool (2026-11-14)

**Context.** A curved island a plan locks on an object of parts in several filaments or part settings (laid per part)
was refused when its area covered parts of more than one of them ("an island is laid as one"). An island's area is
every cell of the top above its start joined to its cap (CurvedRegions.islandAt): on a small ledge in front of an inlay
(a pocket's lower wall on a block's sloped face) that is the whole object above the start, block and inlay
alike, since both rise behind the ledge. So the island over the ledge could not be laid at all.

**Decision.** The island is laid over every part inside its area. Each part is warped by the island's warp and sliced
in the island's own layers on its own, all in one warped space, so where two parts meet they meet as they do in flat
layers; the parts' loops the island holds are planned part group by part group as flat layers are (MultiFilament.plan:
the areas split by `job.part_overlap`'s precedence, read from the flat layers, each group with its own walls, regions
and paths, judged against the whole object), over the flat layers under the island for what its shells and bottom
read. Each island layer then becomes a layer of the per-part program among the flat ones, after the last flat layer
whose top is under its own warped top: its filaments are ordered, changed and purged as any layer's
(MultiFilament.layerOrder: each layer starts with the filament the one before ended with, then the rest in the
spools' order), each part's lines by its own tool, each path laid back from the warped space as an island layer of an
object laid whole is. The purge tower keeps the flat layers' heights: a change on an island layer purges into the tower
layer of the flat layer before it. The pre-print check reads the tower's lines on an island layer at that flat layer's
top, and each island line against its own part's tool in the island's warped frame.

A lock with no start, where the survey finds no start that removes stair-step from the island's top, takes the start
that steps least (it was refused); the plan's facts say by how much its own layers step more than flat ones. The
unlocked survey and the islands decision are unchanged: they still refuse such a cap, and the decision does not weigh an
island over several tools or part groups (a plan locks it).

**Rejected.** The island as one part's alone (the cap's), the other parts in its area left in flat layers: the island's
area is not a strip round the cap but every part above the start joined to it, so a part beside the cap would have to be
cut along a line inside the material, flat on one side and curved on the other, with walls along a seam no surface
shows; laid together, the parts meet as in flat layers. An island layer's lines laid in the flat layers' turns of each
filament (its block's lines in the flat layer's block turn, its inlay's in the inlay's), to save its changes: a layer
would then be read in two pieces (each with its own layer start), and on the ledge the island takes the whole object's
cross-section over its height, so its layers have no flat layer beside them to share a turn with. A tower layer of its
own for each island layer: it would be as thin as the gap between the island's warped top and the flat top under it.

**Consequences.** Island layers holding two filaments change tool once each, as flat layers do; on the ledge (flat
layers 0.08 mm, the island's own about 0.11), the island's 7 layers over 0.75 mm take 5 changes where the flat layers
there took 7 (44 against 48 over the object: CurvedIslandLedgeTest's reading). Such an object on a plate of several objects is refused, and support
inside the island's own layers on such an object is refused, both saying so. With no island locked, nothing changes.

## 26. A thin area is laid as one line where two walls do not fit, as two where they do, with no flicker between (2026-11-14)

Amends 24: lines of no length are removed from the program, at the walls.

**Context.** A part narrowing to a ridge a line or two wide, then to nothing over a few layers, came out ragged: on one
layer a stretch of the ridge with no line (with walls on both sides of the gap), on the next ones the crest as fragments
(a short wavy line, a tiny closed loop, a blob), and in places two wall lines nearly on top of each other. The pre-print
check passed the file. On a synthetic ridge (ThinRidgeTest) the causes were, in variable-width walls (Walls.arachne):
a wall loop is laid wherever its bead fits, a hard threshold, and where the area's width hovers at it (an uneven outline:
a sliced curved face, the slicing tolerance) the fit came and went in dots, each a closed loop about 1.2 mm round,
overlapping its neighbors; where a loop ended, the single line beyond it started where the skeleton's fork was pruned,
its round end touching the loop's turn at one point (a notch); the skeleton's dead-end forks were pruned one by one as
the graph changed under the loop, so a short band's two corner forks went first, its trunk then read as a fork of its
own and went too, and one corner fork was left as the band's line (a ridge 0.75 mm wide between two loops, 1.2 mm of it,
laid as a 0.4 mm stub across it); a band cut where it dipped thinner than a line lost the pieces beside the dip as
corner voids; between walls, a leftover thinner than the narrowest line got that line anyway, over-full into both
walls; and on an object of several parts, a short line along the outline
beside another part was dropped as a "speck" (a rule for a sliver of one filament in front of another), though here it
was the whole width of a 0.78 mm ridge for 0.9 mm. The check counted a wall within a whole line of the outline as
walling it, and a run under 2 mm as nothing, so a hole a line or two wide between walls passed.

**Decision.**
- Hysteresis: pieces of a loop's fit region that the looser fit (the slicing tolerance, `method.slicing.tolerance`, a side
  further out: the outline is known no closer) joins are one loop, laid round the looser fit there, its beads that much
  closer. A fit piece alone keeps its loop exactly as before: grown from the looser fit everywhere, loops moved by microns
  at every corner, and what the walls leave to center lines and infill changed by far more (a curved layer's infill
  became center lines).
- A loop piece shorter than `plan.layer.walls.transition_length` (its extent) is no loop: the line through the area takes
  its place, unless no line reaches it (an isolated small disc keeps its loop).
- A center line's end against a loop's bead (ahead of it, not beside it) reaches into it by `plan.layer.infill.wall_overlap`
  of its width past bead contact, as an interior line's end does: where two lines become one, the line meets the loop's
  turn with a lens of overlap rather than a notch.
- Dead-end forks shorter than the line's width are pruned in rounds, each decided on the graph as it stood at the round's
  start, and only forks that end where the skeleton ended; then a dead end that pruning left (the trunk of a fork whose
  own forks went) goes too only where it is a side branch of a line running on through its junction, never the line.
- A band cut where it dips thinner than a line for longer than the transition length keeps the pieces beside the dip
  (each at least as long as it is narrow): they are the band, not corner voids.
- Between walls (where the line's circle does not reach the model's outline), a leftover gets the narrowest line where
  that line reaches into the walls on each side no further than an interior line may: `plan.layer.infill.wall_overlap` of
  its width, or at least its own rounded flank (h (1 − π/4), the bead model's), whichever is more. At the model's surface
  `plan.layer.walls.feature.min` (half the narrowest line by default) stays the floor: there an over-full line overlaps
  nothing.
- Where the area is narrower than `plan.layer.walls.feature.min` no line is laid, however short the stretch (it was
  printed through at the narrowest line when shorter than the transition length): the line is cut at such a point, and
  at a step of the skeleton that passes the model's surface closer than half that (a neck between two of its points,
  much closer than either), and two lines' ends are not joined across such a neck. Rule 2 along a line, not only for
  whole areas.
- When a round's cuts would take every fork of a junction, or leave a small area less of its skeleton than its own widest
  line (its junction can be several skeleton points microns apart), its two longest forks stay: one line through it, not
  a hook into one corner and not a dot.
- A sliver left between the outer loop and the infill region in an acute corner of the model's outline is a thin area of
  its own (gets its line); elsewhere such corner slivers stay to the infill's anchors, as before.
- A speck (an outer line kept for walling the outline) is left out beside another part only where it runs into a place
  thinner than the narrowest line (its narrowest point widened to that line) and is nowhere wider than two narrowest
  lines (a patch, not a sliver), and its length for that is the thin area's own, not what its ends reach into the walls.
- A center line of no length is dropped where it is made: it lays nothing, yet cost a restart and a retraction.
- The pre-print check probes each outline point where its outer bead's middle belongs (half a wall in): bare when the
  model holds a line there and no line of the model lies within half a line and the tolerance of it. The model holds a
  line where a disc as wide as `plan.layer.walls.feature.min`, and the slicing tolerance a side (a place that close to
  the floor may go either way), fits against the outline; on the first layer against the outline drawn in by
  `hardware.plate.first_layer.squish`, where the walls lie. Bare points within two lines of each other, on one face or
  across a band, and with no line between them, are one stretch, its length the stretch's extent; a stretch longer than
  the layer's walls are wide (their width weighted by length, the middle one: a few wide center lines do not set it) is
  refused. A convex corner (a turn over 45 deg within a line) and a layer laid with wave beads are not judged.

**Rejected.** Laying the two walls of a band narrower than two walls plus the narrowest line as two wider lines (full
Arachne bead redistribution): the loops are fixed-width polygons, and a wider outer bead with the same center line
would stand out past the outline; a change of its own. Opening the fit region (dropping slivers thinner than twice a
margin): the threshold moves but stays a threshold, and noise at it still makes dots. Bridging loop pieces only within
the transition length: two pieces of a loop meeting at a pinch then ended in two turns facing each other, overlapping.
Keeping the narrowest line in every leftover down to `feature.min` between walls (as at the surface): with the infill's
wall overlap at 25 % the floor is the same, but it follows that setting rather than standing apart from it. The rounded
flanks alone as the floor between walls (0.02 to 0.03 mm a side): it left a leftover 0.29 mm wide between two inner
walls empty along 9 mm (the Benchy test model), where the narrowest line, 0.36 mm, reached 0.035 mm into each wall.
Carrying a line on past a junction where pruning would end it, into the fork reaching farthest past its round end: on a
band's slanted end the fork into the acute corner was taken, a hook that left the obtuse corner's face bare. Cutting one
part's center line wherever its bead would reach into another part's place (beyond the slicing tolerance): a sliver of
one part between `feature.min` and the narrowest line wide beside another part then had no line at all, and the model's
face there was bare (4.7 mm along a test ridge's crest); the narrowest line laid in the narrowest place a line is laid in
still stands out of it by half their difference a side, (0.3 − 0.15) / 2 = 0.075 mm by default. Not joining two lines'
ends where the join turns back over one of them (to stop a spur 0.085 mm long laid out and back): it also refused joins
two lines met at an angle needed, and left a ridge's crest under-laid. A check reaching a whole line (the old rule) with
a shorter run: a 1.3 mm hole between two wall turns still reads as walled.

**Consequences.** On the synthetic ridge (0.4 mm lines, 0.08 mm layers), every crest station at least the narrowest
feature wide is laid to at least three quarters of its width (two-wall stretches: within the narrowest line), with no
fragment and no overlap beyond the stated allowances; before, 0.9 mm with no line, 45 short loops and fragments, and
up to the full width laid twice. A ridge lowest in its middle (two loops at its ends, one line between) is laid along
its whole length; before, 10 to 15 stations together with nothing across them. Between walls, a leftover narrower than
the floor is left empty. On the Benchy test model interior wall lines are 67 mm longer (0.2 %) in 34 fewer paths: tiny
loops and the short lines beside them became one line or one loop. Line ends meeting walls are a little longer (the test
plate: 2 mm a layer). Lines cut at necks and not joined across them start and stop more, with more visible restarts
and retractions. Still open: where a line ends against a loop's
end, its round end leaves the loop's corners a notch about 0.1 mm deep; a band's line ending at a fork whose branch on
down a taper is shorter than the line's width there stops at the fork (the taper's last 0.2 to 0.4 mm, 0.2 to 0.4 mm
wide, unlaid); a Y-shaped leftover's line can still bend into one arm; fixed-width loops leave up to a narrowest line
unfilled where a band is between two and three lines wide; a joined line can run out and back over a short spur; and
an outer loop cuts across a sharp concave corner of its area (into a neighboring part's place there).

## 27. A sliver along the object's surface stays its own part's; the check refuses one filament laying another's surface (2026-11-15)

**Context.** On an object of several filaments, an area of one filament thinner than the walls print
(`plan.layer.sliver.width`, unset: `plan.layer.walls.feature.min` with variable-width walls) where it touches another
filament's went to that neighbor wherever it lay. Inside the object that fills what would be a void. On the surface the
neighbor's plastic shows in its color outside its own part, and its outline steps out over the layer below for the
layers the sliver is thin, an overhang nobody modeled. Where one filament's wall leans out over another filament's
face, starting at zero width on that face (ExposedSliverTest's exposed wedge, leaning out at 55 deg over a face leaning
back), the face's outer wall was laid out of its face over the leaning wall's place on the layer where that place is
under `feature.min` at the layer's middle, its front edge stepping out from the layer below while its own face leans
back; the leaning wall's first line came on the next layer. The pre-print check passed the file: its tool rule reads
where a line's middle lies, and that line's middle lay in its own part.

**Decision.**
- `plan.layer.sliver.at_surface`: `own` (bundled) keeps a sliver lying along the object's outer surface its own part's,
  laid by its own filament where it is wide enough for a line and left empty where it is not; `neighbor` hands it over
  as before. Per object, like `sliver.width`.
- Along the surface, told on each layer: the object's outline is the outline of all its parts' areas together, gaps
  narrower than 0.04 mm closed (the seams of parts sliced one by one are not surface). Of a sliver, the pieces within the
  hand-over width of that outline whose stretch of it (the 0.02 mm band round the piece outside the object, by its width)
  is longer than the hand-over width are along it: they stay. The rest of the sliver goes over. So one partly along the
  surface keeps the part along it and hands over the part inside; one that meets the outline only end on (a tongue
  between two parts reaching the surface, whose stretch of it is its own width, under the hand-over width) goes over
  whole, and the neighbor's walls run across its end on the true outline.
- Between two settings groups of one filament every sliver goes over, wherever it lies: nothing of another color shows.
- The pre-print check's tool rule gains a surface rule: no stretch of the object's outline (its cut at the layer's
  middle) longer than 1 mm that belongs to other tools' parts alone (beyond the check's tolerance; with `neighbor`,
  beyond the tolerance and the hand-over width) is laid by one tool's beads, a bead laying an outline point within half
  its width and 0.02 mm of its middle. Each line's width is read from its plastic, its share of its path's widest
  extrusion per mm (the file's `;WIDTH` is a variable-width line's widest).

**Rejected.** Handing every sliver to the neighbor, as before: the wrong color on the surface, and the outline stepping
out where nothing was modeled. Keeping every sliver its own: inside the object, where a sliver is too thin for a line, it leaves a
void the width of the sliver (a thin tongue of one part under another's edge, too thin for a line, is left
unprinted). Laying an
exposed sliver at the narrowest line anyway: under `feature.min` the line stands out of the sliver into the neighbor
and out of the model further than decision 26 allows. Counting any contact with the outline as along it: a tongue meeting
the surface end on would leave a notch in the surface and a void behind it. A refusal by the covered outline's total on
a layer (0.5 mm, as the tool rule): where features narrower than a line meet another part (a tip of one part reaching
into another's face, a wall passing over it, a center line's round end in the narrowest place a line is laid in), such
pieces add up to millimeters on a layer; one stretch a handed-over sliver lays is what shows. Reading the bead from
`;WIDTH`: a variable-width line read as its widest everywhere, refused where it lays nothing of the kind.

**Consequences.** On ExposedSliverTest's wedge, the face's outer wall stays on its own face on every layer, the
wedge's place is left empty where it is too narrow for a line, and the leaning wall's first line comes where it did; the
file's check passes on that object and refuses the earlier behavior there (the test's control, `neighbor`). On the
two-color Benchy
(0.2 mm layers, the split alone) the filaments' areas differ on 85 of 240 layers: 24.5 mm² in all, summed over the
layers, of slivers along the surface stays its own and is left empty where it is narrower than `feature.min`, a
recess in the surface where the neighbor's color filled it before; 0.2 mm² inside the object still goes over. The
check reads the flat layers of an object with a curved island with the tool in force: an island layer's tool change
was left out of the flat layers' reading, and the new rule refused a correct file on it (the curved-island ledge test).
Still open: a narrow tip of one part reaching into another's face is passed over by that part's wall (that face's wall,
dipping round the tip, lays a millimeter or more of the tip's surface in its own filament, as before this change; the
check now refuses it); a sliver along a top or bottom face only (the layers above or below
leave it showing) is judged inside the object, the layer's outline alone telling the surface; and a part's own
`plan.object.<key>.part.<part>.layer.sliver.*` is not read (the object's is), as for `sliver.width` before.


## 28. An island too narrow anywhere for its walls is laid by its local width, every pair of lines a loop (2026-11-15)

Amends 26: in such an island the loops, the center lines and their rules give way to this construction.

**Context.** An area of a layer between about one and three lines wide was laid badly. A lens about 2.4 mm long,
growing layer by layer from 0.7 to 1.2 mm deep against another part's straight edge, was one line along it while one
line filled it; one layer higher, a small loop in its middle and two short lines at its ends: a hole in the loop's middle,
gaps between the loop and the end pieces, the lens's long edge bare by up to 0.25 mm, an end piece 0.1 mm outside the
model, the lines chopped into moves of hundredths of a millimetre. The cause was 26's construction: a loop is laid where
its fixed-width bead fits, the rest of the area gets center lines, so the change from one line to two is a loop appearing
whole, and a band between two and three lines wide holds two fixed-width beads and a gap. A ring 1 mm wide had a strip
0.12 mm wide bare between its two loops all round. The pre-print check passed the lens.

A first construction (lines traced along each side, one line carrying on as the other side's line where one became two,
the new line starting beside it) covered the lens but laid such an island as open lines on some layers and a loop on
others: an open line has no seam, so the next layer's loop read its jog from a seam elsewhere, and the seam measure
counted a jog at every such change.

**Decision.**
- An island (an outer polygon and its holes) where the set walls nowhere all fit (the innermost loop has no fit region in
  it) is laid by bead count from its local width (Beads). The walls of 26 are still computed for the whole outline and
  what they laid in such an island dropped: every other island's walls are the same objects as before.
- The width: the island's medial axis from the Delaunay triangulation of its outline samples, each node's distance to the
  outline its half-width.
- The count: across a place W wide, the n lines (n up to twice the walls' count) whose widths are all between
  `plan.layer.walls.line.width.min` and `plan.layer.walls.line.width.max` and nearest the set widths (the largest ratio
  between a line's width and its set width, smallest). The sharing: one line is as wide as the place (down to
  `feature.min`, as before); two share it equally; from three on, the outer two keep the outer wall's width (they are what
  shows) and the inner ones share the rest equally. Neighboring lines overlap by the bead's rounded flank, h (1 - π/4).
- `plan.layer.walls.line.width.max`, new: the widest a wall line may be; unset, twice the inner wall's width (the cap the
  center lines already had, so nothing else changes), and at least twice `line.width.min`; set below that, refused, since
  one line could not become two each at least the narrowest. No measured value: a bound for the count.
- Every pair of lines is a loop, built from the outline: loop k (0 the outer) runs wherever a place holds 2k + 2 lines or
  more, at its share's distance from the outline on each rib (node to outline sample), traced sample by sample round each
  ring of the outline. Where the ring passes to a place too narrow for it (a tip, a neck, a sliver) the loop turns back
  across that place's mouth (its two sides there about one narrowest line apart) and carries on along the other side: the
  run of the outline beginning on the same node's rib to the other end of the triangle edge the narrow part hangs from. So
  the outer loop exists on every layer the island is two narrowest lines wide anywhere, whatever the count does inside it,
  and goes through the ordinary seam path (alignment, visibility, scarf). Where its pair is the innermost, each line takes
  its share no narrower than the narrowest line; elsewhere its set width.
- Where 2k + 1 lines fit, the middle line of loop k lies along the axis; it never runs across a loop's turn (only along
  places of its own count). Its ends meeting a loop (a tip's or a neck's line where the outer loop turns) stop where the
  round end reaches into the loop's line by `plan.layer.infill.wall_overlap` of its width past bead contact, as an interior
  line's end reaches into the walls; a middle line between two turns close together is shortened before anything gives
  way to it, and is gone where nothing is left of it.
- A tip the loop runs into: a part with one line across (or 2k + 1) hanging off the loop at one mouth, no longer than
  twice its middle's width at the mouth, where running into it lays twice no more than half the disc of the mouth's width
  (what a separate line's round start over the loop's turn would): the loop runs on into it, its two sides at the narrowest
  width at least, then out and back along the axis to where the place is `feature.min` wide. A lens's tip so: a separate
  line there was shorter than it is wide (Planner drops such a speck beside another part) and a turn without the run-in
  left the tip's last 0.11 to 0.14 mm bare. A longer tip, a neck, a sliver: the loop turns at its mouth, the part gets its
  own line.
- Where the count rises from even to odd (two lines to three), the middle line starting there is new within
  `plan.layer.walls.transition_length` of the change: it starts with its round end and the lines beside it give way to it
  across their own track (the outer loop on its inner side only, its outer edge staying on the outline, no narrower than
  the narrowest line, never cut). So the outer line's width changes from its share of two lines (about 0.59 mm at the
  switch for 0.44 mm lines) to the set width along the middle's round start and the transition length after it, not in a
  step. A loop inside another gives way to the one outside it where they meet (a fast narrowing puts an inner loop's turn
  close behind the outer loop's), and may be cut there.
- Hysteresis: the count where the width lies within the slicing tolerance of a threshold is that of its decided
  neighbors; a stretch with a count of its own shorter than `transition_length` takes its neighbors' count; a middle line
  with fewer lines all round it shorter than `plan.layer.walls.length_factor.min` of its width takes the count below (the
  loop round it widens to fill it: a lens just deep enough for three lines in its middle laid a dot-like 0.24 mm line), and
  so does a short inner loop with fewer lines all round it (a ring round nothing at an L-shaped post's corner).
- Corners: a dead-end branch of the axis shorter than the width where it joins, narrowing at least 0.6 of its length
  (about 74 deg), runs into a corner; it keeps the count and places of its junction, so the loops turn the corner, ending at
  the point of the axis that far from the outline.
- A self-check: each such island's lines and its walls of 26 are measured on a 15 µm grid (IslandCheck: the widest
  uncovered spot, the uncovered area wider than the floor, plastic outside, plastic laid twice); the lines are taken
  where they leave nothing wider than the floor bare, no spot wider than 0.105 mm, nothing farther than 0.09 mm outside,
  no more than 0.06 mm² laid twice, or else where they are no worse than the walls (limits in Walls); otherwise the island
  keeps its walls. Islands over 4 million cells are not measured (kept as walls). The decision is cached by the island's
  exact outline (an extruded shape repeats it layer after layer): the same output, decided once.

**Rejected.** Assembling the outer loop from the traced pieces afterwards (joining side pieces across a narrowing): the
joins doubled the spur's start and the trimming ate lines in contact with the loop. The walls' own fixed-width outer
loop with lines inside it: where the island is two to about 2.7 lines wide it leaves an inside 0 to 0.3 mm wide, 26's
hole again. Blending the lines' places and widths over the transition length where the count changes (the published
framework's transition): where an area's two sides are not parallel, as a lens's, a node's ribs meet the two sides at
different places along it and the lines overlapped by up to 0.23 mm; the outer line narrowing from two lines' share to the
set width over the transition length before the middle line exists: a gap up to 0.3 mm wide, or a middle line narrower
than the narrowest. A flat turn and a separate line in every tip: see the tip rule. Laying every island this way: a
classic loop's mitred corners and its seam alignment would change on every ordinary island.

**Consequences.** On the catalog's synthetic models (0.44 mm lines, 0.08 mm layers, three walls), against 26's walls: a lens over 12 layers, uncovered
0.26 mm² against 1.11, its widest spot 0.064 mm against 0.29, nothing uncovered wider than the floor (0.28 mm² before);
one closed loop a layer (the shortest 4.4 mm) against up to three paths (0.43 mm); the largest shift between layers 0.039
mm against 0.29; plastic laid twice beyond the usual overlap 0.70 mm² against 0.05, where the loop runs into its tips at the
narrowest width and out and back along their ends. A lens 1.4 mm deep: one loop a layer, widest spot 0.036 mm. A ring 1 mm
wide: 0.91 mm² uncovered against 17.8 (widest 0.020 against 0.135), two loops 0.51 mm wide. A wedge to 2 mm: 1.19 against
1.89 mm² (widest 0.100 against 0.112), laid twice 0.26 against 1.24 mm². A strip in steps from 0.2 to 2 mm: 1.18 against
6.62 mm², laid twice 0.61 against 1.20 mm², plastic outside 3.95 against 2.98 mm² (the narrowest steps' lines at the
narrowest line). The ridges of 26 stay laid edge to edge.

Planning takes longer where many narrow islands are laid: each one's lines are built and measured, and some measured
both ways. On the 3DBenchy regression case the walls alone change: inner wall +1.5 % plastic, outer wall +0.3 %; its
cabin posts are such islands, each a loop and a middle line as before (a ring of four lines where an L-post's corner
reaches four lines wide was taken back to three by the short-stretch rule above).

Closed from 26: the notch where a line meets a loop's turn (in such an island a line ends against a turn reaching into it
as an interior line does), a line stopping short on a taper (a short tip is the loop's), fixed-width loops leaving up to a
narrowest line between them (the ring, the band between two and three lines), an outer loop cutting across a sharp
concave corner (the loop follows the outline at its share's distance). Still open: an island wide enough for its walls
somewhere keeps 26's construction throughout, its narrow parts too (a fin off a block, a hairline between two loops);
where an area narrows fast from four lines to one (two blobs joined by a neck), the inner loop's turn close behind the
outer's and the neck's line reaching into the outer's turn lay up to 0.24 mm² a layer twice, and the self-check keeps the
walls on such layers; a loop's seam is placed against every seam of the layer below (Seams.place), while the measure reads
only what lies under it; between layers the count has no memory, so an area whose width hovers within the tolerance of a
threshold over many layers can switch more than once; and the pre-print check has no rule for an area left uncovered
inside the walls (it passed 26's hole in the lens).

## 29. seam_scar counts what is physically a seam: open lines' ends, and a jog only over what lies under it (2026-11-15)

**Context.** The measure read only closed outer-wall loops. An open outer-wall line (a line along the outline where no
loop fits) starts and stops on the surface, two blemishes, yet counted nothing; a loop's jog was read from the nearest
seam anywhere on the layer below, so a loop over a place where the layer below had only an open line, or nothing, read a
jog from a seam centimetres away on another island; and what hides a seam was read from the loops alone, so an open line
in front of a seam hid nothing. A construction that lays narrow islands as lines on some layers and loops on others
read a jog of centimeters on a single loop, and scored worse than one laying the same islands as many short open lines,
whose ends counted nothing.

**Decision.**
- An open outer-wall line's two ends are point seams: a line width squared each (on a shelf, as wide as the shelf), seen
  as the face there is (the larger of its two sides' exposure: a line's outline side is not known), with no jog.
- A loop's jog is read from the seams (a loop's start, a line's two ends) of the paths under it on the layer below in its
  stack: an outer loop whose inside it lies on, or a loop or line whose bead its bead overlaps or comes within a line width
  of (its points within half its width, half the other's and a line of the other's center line). Nothing under it: no jog.
- Open outer lines' beads are material for what hides a seam (the exposure raster ORs their footprints into the layer's
  loops) and part of the layer's printed area for the layer above (shelf, step out).
- The seam placement (Seams.place) still weighs a jog to every seam of the layer below: there the jog keeps the seams of a
  column of loops together, and a new island's candidates are all far from the seams of other islands alike.

**Rejected.** Counting an open line's ends as a scarf or at a share of a point seam: an end is a start or a stop on the
surface, the same blemish as a point seam. Reading the jog from every seam below within some distance: a seam on another
island close by is no step on this wall.

**Consequences.** Walls laid as open center lines score far more than before (their ends now count). Tests with controls in SeamScarTest (a loop over
nothing, a line's ends, a line hiding a seam; each control run and seen to fail without the rule). A seam decision on an
unlocked object may choose differently where its candidates' jogs were read from unrelated seams.

## 30. The pre-print check refuses a hole inside the walls (2026-11-15)

**Context.** The check's outline rules read the model's outline: a spot no line covers, closed in by the walls, passed.
A lens laid as a loop and a line down its middle left a hole 0.25 to 0.29 mm wide between the loop's turn and the line's
end on layer after layer, and the check found no problem.

**Decision.** On each layer the check reads the uncovered spots on a 25 µm grid over the band the walls lie in (each line a
bead of its width from its plastic). A spot is a hole when walls alone close it in: it reaches no point outside the
cross-section (the outline's rules, a first layer's drawn-in edge), no infill or surface line (an infill's gaps and its
corners against the walls are by design), not the edge of the band, and is narrower than two inner wall lines (what the walls hand to infill: a stretch of the infill region that no line of a sparse infill crosses on
that layer). A hole wider than the narrowest place a line is laid in (plan.layer.walls.feature.min and the slicing
tolerance a side) and two grid cells is refused, where it is. Where fuzzy skin is on, each wall line reads its thickness
wider a side (its points move in and out by up to it). A layer laid with wave beads is left to the over-air rule.

**Rejected.** Reading the planner's infill region to tell infill from walls: the check would trust what it checks. A floor
of the line's width: a hole a line could not have filled is still bare plastic missing; the floor is the walls' own.

**Consequences.** The old lens (the file that version wrote for the test model, kept as a test fixture) is refused at its
top layers; a hand-written print with a stretch of a loop left out is refused where it is; fuzzy skin passes with its
allowance and is refused without it (both on a hand-written print and on the planner's). Over the regression models, as
first run, every refusal read was a real hole, all present before walls by local width too: webs between an opening and
the outside where both sets of inner loops end (decision 31), pockets inside an inner loop, the gap between an outer and
an inner loop's turns at a sharp end; benchy 83 layers, the test plate 30. A stretch of a two-part ridge's sparse-infill region read as a hole
until the infill-width rule.

Amended by 122: a spot a solid fill's line borders is a hole too; only a sparse infill's gaps are left out.

## 31. A short line between walls is kept where its area is wider than the narrowest place a line is laid in (2026-11-15)

**Context.** The walls drop an open center line shorter than plan.layer.walls.length_factor.min times its width, and one
shorter than twice its width as a "corner void", the void round beads leave in a sharp corner between loops. A web 1.6 mm
wide between a hole and the block's side, where the inner loops of both end, left 0.72 mm bare between the two outer loops
over 1.4 mm: its line, 0.68 mm long, was dropped as short; the V where the inner loops part left pockets the same way.
The check of decision 30 refused them.

**Decision.** A short open line (and a piece of a band cut by a thin dip) is kept where its area is wider somewhere than
the narrowest place a line is laid in (feature.min and the slicing tolerance a side, the check's floor): a spot that wide
left empty is a hole, not a corner void. Narrower voids stay empty as before.

**Rejected.** Laying the web by local width as narrow islands are (decision 28): the larger change, to be done (open
items below). Lowering length_factor.min: every short line everywhere, not the ones that leave holes.

**Consequences.** Regression models: benchy 83 refused layers to 1, the test plate 30 to 0; what is left are small
pockets (0.25 to 0.45 mm) where a center line's fork into a corner is pruned. More short lines: more retractions and a
longer print. Open: the pruned forks' pockets; a slit narrower than the floor between two
outer loops in a web just over two lines wide (0.12 to 0.14 mm on test webs of 1.0 and 1.6 mm), where a line is barred
by the interior minimum; the narrow-island pocket at a ridge's end (ThinRidgeTest's dipped ridge, 0.30 mm).

## 32. A seam is aligned only with the seams of what lies under its loop (2026-11-15)

**Context.** Decision 29 made seam_scar read a loop's jog only from the paths under it, and kept the placement weighing a
jog to every seam of the same wall on the layer below. A new island beside another object's column aligned its seam with
that column's, a step the measure does not count and no surface shows.

**Decision.** This replaces 29's last point. The placement (Seams.alignAll, and the first move of a planned column) gives
each loop only the seams of the same wall's loops below that lie under it, by the measure's own test (SeamScar.isUnder).
Nothing under it: the loop is placed as on a first layer (its sharpest corner, ties to the back; or least-visible).

**Rejected.** Keeping every seam below as a weak pull: what the measure does not count, the placement should not chase.

**Consequences.** Loops with nothing under them take a corner; fewer seams are scarfed (decision 35). Test in SeamsTest,
with its control.

## 33. A thin area's fork is pruned only where no hole is left; a third line from a junction gives way to the other two (2026-11-15)

**Context.** The center lines of a thin area drop a dead-end fork shorter than its width: the fork into a corner, where a
line would only add a start and a stop. Where the area is wide at the fork, pruning it left a hole the pre-print check
(decision 30) refuses: pockets 0.25 to 0.45 mm wide where three thin strips meet beside another part, in the Benchy a
strip's line ending in a head 1 mm across with its point bare (0.34 mm), and the
pocket at a ridge's end in ThinRidgeTest (0.30 mm). Kept, a fork is a third line from a junction the other two run through,
laid from the junction over the others' plastic; and joining ends across a gap then joined that branch to another fork's
far end, laying it out and back.

**Decision.**
- A fork is kept where its area reaches out past the line at its junction by more than the narrowest place a line is laid
  in (feature.min and the slicing tolerance a side, the check's floor): a node's reach is how far its disc lies beyond the
  junction's line end, at most the disc's width; a junction stands for the forks pruned at it before. Only between walls:
  at the model's surface what is bare is the outline's (kept there, the forks round a loop's turn at a ridge's tip laid a
  line over the loop).
- Ends on one point join straightest first; an end that springs from another line (on its center line, away from its
  ends) joins nothing across a gap, and is cut back to reach into that line by the infill's wall overlap of its width past
  bead contact, as an end against a wall does; a line within that reach throughout is dropped.

**Rejected.** Lowering the prune length: every corner fork everywhere. Laying the third fork out and back from the
junction: twice over its own length.

**Consequences.** Fewer of the check's hole refusals; some pockets 0.25 to 0.45 mm wide stay open, and planning takes
longer. Tests: JunctionPocketTest (a
strip into a head, a triangle of three forks; controls: the exception off leaves the pockets, an end reaching in fully lays
plastic twice), ThinRidgeTest's dipped ridge (its pocket at the narrow end, 0.30 mm, gone). The walls of one filament's
areas read the object's whole cut (Planner.walls `whole`), and a narrow island's cached decision is keyed by it too.

## 34. Two loops with a slit between them too narrow for a line share it (2026-11-15)

**Context.** Between two loops (a hole's outer loop and the block's beside it, in a web just over two lines wide) the
leftover narrower than the interior minimum gets no line, as an interior line there would overlap both walls by more than
an infill line may. A web 1 mm wide (WallsByWidthTest's web 1.0) left a slit 0.12 mm wide along 2 mm, layer after layer.

**Decision.** Where a loop's band and another band (a loop's, or a center line's) leave such a slit between them, seen from
both sides (along each line's normal), each of the two lines takes half of it: half the slit wider, a quarter nearer it,
its other edge where it was (the outer loop's on the outline), within plan.layer.walls.line.width.max. A loop so widened
carries its widths (laid as every loop is: seams, scarf over varying width). Not in a narrow island (its walls are judged
against its beads as laid).

**Rejected.** A line in the slit: wider than the slit, it overlaps both walls. One side alone (the nearest band): a loop's
sharp inner corner and the next loop's round turn leave a void only one side sees; widened there, every corner of every
block changed.

**Consequences.** WallsByWidthTest's web 1.0: widest bare 0.120 to 0.020 mm; the block control unchanged byte for byte.
Open: a pocket 0.13 mm wide where three lines meet at the end of a web 1.6 mm wide's center line (no slit: three sides).

Amended by 66: an outer wall takes no share of a slit; an inner loop beside one takes all of it, and the web 1.0's slit
between its two outer walls stays.

## 35. The scarf seams decision 32 gave up are covered seams, point seams by decision 22 (2026-11-15)

**Context.** Decision 32 put the fall in scarf seams down to loops with nothing under them taking a corner. Counted per outer loop, with the alignment of 32 on and off: the loops that lost their scarf are small
loops laid by width whose seam now lies where another part of the object covers it.

**Decision.** No change: a covered seam is a point seam (decision 22), and the placement of 32 finds such hidden points.
This corrects 32's consequence, not its decision.

**Consequences.** None beyond 32's: the seams that lose their scarf are hidden points, where a scarf's ramp would run
onto the faces that show.

## 36. A dot of one part's outer line beside another part is left out only on the object's surface (2026-11-15)

**Context.** On an object of several parts, the paths leave out an outer-wall speck shorter than its own width where
another part lies within a width of it: on the object's surface such a dot, stopped and restarted every layer, makes a
column of blobs, and the part behind fills the outline there. The rule read the part's own outline, so it held along a
part's edge inside the object too. Where a narrow strip of one filament between two pockets of the other meets a wider
band of its own through a neck too narrow for its loop, the pocket between the band's loop, the strip's loop and the
pockets is laid by one short line, which the rule left out: the pre-print check (decision 30) refused a hole there.

**Decision.** The speck is left out only where it runs along the whole object's outline (its surface), as
Walls.alongOutline reads it; along a part's edge inside the object it is laid. The paths' layer cache reads the whole
object's outline.

**Rejected.** Leaving the rule out altogether: on the surface the dots return, with their restarts and seams.

**Consequences.** A few more seams and restarts inside the object. Test: WallsByWidthTest's finger of one part inside
another (a neck 0.36 to 0.58 mm wide and 0.5 mm long, a layer each): with the rule as before, holes on 6 of 23 layers;
control, its lines taken out, refused on all.

Amended by 63: the rule reads each line as it was joined with the stubs at junctions that were left out of it
(`CenterLine.withStubs`), the lines its bounds were set on. A known limitation, kept for that calibration; it may be
revisited.

Amended by 90: the dot is left out only where its line as laid is shorter than the outer wall's width.

## 37. A gap opening onto the area handed to infill is not a slit (2026-11-15)

**Context.** Decision 34 widens two lines that leave a slit between them too narrow for a line. In ThinRidgeTest's ridge
beside a second part, an inner loop round a triangle 0.80 mm across (the area its walls hand to infill, with a short line
in its corner) was widened 0.02 mm toward that corner line: the triangle, left bare by the sparse infill as an infill gap,
became 0.79 mm, narrower than the walls hand to infill (two inner lines), and the pre-print check read it as a hole
inside the walls.

**Decision.** A gap whose middle lies in a piece of what the loops' bands leave that holds some of the infill region is
that region's corner, not a slit, and is not shared.

**Rejected.** Changing the check's two-inner-lines limit: the area is the infill's by the walls' own rule; the loop was
widened into it after that rule was read. A distance from the infill region: the gap here lay 0.6 mm from it, in the
same leftover.

**Consequences.** ThinRidgeTest passes; WallsByWidthTest's web 1.0 keeps its shared slit (0.020 mm), web 1.6 unchanged.
Benchy and the test plate lay a few slits fewer shared (the regression's walls differ slightly from 34's).

## 38. Each unit of parallel work is a task of its own (2026-11-15)

**Context.** Decisions 28 to 35 made planning slower. Timed per layer, the walls of each part ran as long as their
slowest stretch: an object's few slowest layers, several times slower than the rest, fell in one chunk of the parallel
stream and ran one after another on one core.

**Decision.** Parallel.map runs each index as a task of its own (the range split in halves down to one index), results
in index order as before. And, the output unchanged byte for byte: joining center line ends keeps whether an end springs
from another line from one join to the next (redone only near the join) and passes over lines far from the end; a
travel's island is found among the islands whose box holds the point; a wall's overhang share measures only the edges of
the layer below within half the bead, read once per layer; a thin piece's lines are kept from the walls' first build for
their second; a slit's neighbours are read once per range of cells. No unit starts parallel work while it holds a lock
other units wait on: with single-index tasks, the pre-print check's model cuts (a synchronized lazy that cut every layer
in parallel, first read from inside a layer's task) stopped the pool, a worker joining the cuts' tasks having taken up a
layer's task that waited on the lock; the cuts are now made before the layers' tasks, under no lock.

**Rejected.** Ordering the layers by expected cost: a guess where splitting to single units needs none.

**Consequences.** Planning is faster where a few layers are slow, the g-code byte for byte the same. Test: ParallelLockTest (the
check of 2 to 200 layers of two parts finishes; control: with the cuts a synchronized lazy again, 16 layers hung).

## 39. A path whose travel would retract is laid beside a path that ends within a travel that never retracts (2026-11-16)

**Context.** The short lines kept by decisions 31, 33 and 36 close holes, and each costs retractions (a section's cut
pieces, each entered by a retracted travel, add their own). Read by the path on each side of a retracted travel: the lines in a thin area's chain were reached one by one from far off, the order
greedy (nearest-first) left a short line for last and crossed the part to it, a line was entered at its nearer end
whatever that left for its exit, and the pieces of one thin area between two contours went with each one's nearest
contour, laid apart. The order costed every travel that crosses a wall a retraction, the ones no longer than
`hardware.filament.retract.travel.min` too, which the writer never retracts.

**Decision.**
- Ordering takes that travel: no longer than it, a travel costs its length alone.
- The improvement pass over the greedy order also turns a single open path end to end, and moves a path whose travel in
  or out costs more than its length beside a path that ends within that travel of it (an open one either way round),
  when the total cost falls. Only such places are tried.
- Open inner-wall lines whose ends meet within that travel go with one contour's walls (the longest line's contour).

**Rejected.** Trying every place in the group for every path: the right order, at a large cost in planning time.
Joining a short line to the line it touches into one path: a fork starts in from the middle of the line it meets
(decision 33), not at an end. Laying a center line after the outer wall with the wall beside it: with two walls, the
contour's first line would be the outer wall (inner_outer_inner keeps the first line and its restart on hidden walls).

**Consequences.** Fewer retractions; planning time unchanged. What is left: chains of a thin area each entered once;
isolated pockets and corner forks with nothing within the travel; and lines a section's cut leaves. Test: OrderingTest (a short line beside a long line's end, left for last by the greedy order;
control: no free travel, the retracted travel stays).

## 40. A loop giving way to a middle line goes on forward (2026-11-16)

**Context.** Where a middle line starts (decision 28: the count rises from two lines to three) the loop beside it gives
way to its round start: each point of the loop moves across the track by what it gives way, on its own. A point moved
farther than the one before it can land behind it along the track: on the test wedge the outer line stepped back and
out again, 15 to 30 µm, turning about 159 degrees, on every layer (22 such turns). Taken alone, a move shorter than the
slicing tolerance remained after it.

**Decision.** After giving way, a moved point that lies behind the last point kept (along the track) or within the
slicing tolerance of it is left out; the line goes on to the next point ahead.

**Rejected.** Simplifying every line of a narrow island again at the tolerance: the narrow islands' lines are already
simplified once (Walls.narrowBeads); twice, the errors added, the wedge's uncovered area went from 1.19 to 3.0 mm² and
the pre-print check refused its first layer. Smoothing the shifts along the track: the giving way is what keeps the two
lines from laying plastic twice.

**Consequences.** The wedge: no such turn (22 before), no move shorter than the tolerance on its outer line; its
coverage unchanged by the self-check's measure. Such turns outside the narrow islands are not read here, and a tip's
run-in turns back by design. Test: WallsByWidthTest (no such spike
on the wedge; control: the old layer's line is counted).

## 41. The pre-print check reads a curved layer's line widths on the layer's own thickness where they lie (2026-11-16)

**Context.** The check reads each line's width along it from its plastic per mm: the path's widest is its stated
width, the rest scaled by their plastic on one layer height (decision 30's hole rule and decision 27's surface rule read
these widths). A curved layer, read flat in warped space, is not one height: the Benchy's bow island is 0.13 to 0.20 mm
thick along one loop, and the planner lays its walls 0.44 mm wide there with less plastic where the layer is thinner.
Read on one height, those walls were 0.32 mm wide where it was thin, and the hole rule refused slits 0.29 to 0.32 mm
wide between them on three island layers.

**Decision.** The curved check hands the model's check each curved layer's real thickness at a point (from its own
warp: the layer's surface less the surface it is laid on, as its thickness rule reads it), for the island frames, the
band's layers, and the lifted bridges' frames. A segment's cross-section is its plastic per mm times one factor, t (w -
t (1 - pi/4)) on its own thickness t; the factor makes the path's widest bead its stated width. On one thickness
throughout it is the reading as before.

**Rejected.** Leaving the hole rule out of curved layers: the rule reads them, and a wall left out of an island layer is
a hole there as anywhere. Rewriting the warped g-code's E to one thickness: the g-code rules read the same text, and
its flow is what prints.

**Consequences.** CurvedIslandBenchyTest reads back clean again; its control, a stretch of an inner wall 3 mm long left
out of an island layer, is a hole. CurvedBeadTest: a wall on a layer 0.2 mm thick along half and 0.1 mm along the other
reads 0.44 mm all along; control: on the stated height, the thin half reads under 0.3 mm.

## 42. The hole rule's grid is a byte a cell over the layer's own extent (2026-11-16)

**Context.** Decision 38 made every layer of the pre-print check a task of its own, so each core reads a layer at once.
The hole rule (decision 30) kept four arrays a cell (7 KB a tile of 32 x 32 cells) in a map of tiles with boxed keys,
and every cell of every uncovered piece in boxed lists, an infill region's piece most of the band. On a model of two
parts the band is most of the cross-section (the walls between the parts lie far inside the outline): on the dual
Benchy up to 3,400 tiles a layer. On 18 cores the check alone no longer fit beside the plan in a 384 MB heap (it had),
and in a 512 MB test JVM it ran with dozens of full collections or out of memory.

**Decision.** A cell is a byte of flags; the tiles are an array over the layer's outline and the band's depth round it,
made where the band is; a piece's cells are kept (in a primitive stack) only while it may be a hole, cleared once it
opens onto the outline, an infill line or the band's edge. The band's depth is read for each wall end within the depth
found so far first. The holes found are the same; of two equally wide, the first in row order is named.

**Rejected.** Fewer layers at once for the check: the rule's memory is what grew. A larger test heap: the tests' 512 MB
is the limit that catches this.

**Consequences.** The check alone of the dual Benchy (18 cores), its model rules' time and the heap's collections: at
512 MB, 2.1 s and 82 (before: 4.0 s and 344; the version before the hole rule: 1.4 s and 69); at 352 MB, 3.1 s and 407
(before: out of memory at 384 MB; the version before the hole rule: 2.2 s and 315). The rule's allocations on that
model fell from about 2.5 GB to under 0.2 GB of the check's 7.5 GB.

## 43. One catalog of small models, held to their own limits and to a recorded baseline of every measure (2026-11-16)

**Context.** Each technique's test models were built inside its own test, and each test read only what its technique
is about. A change to the walls moved retractions, seam counts and planning time on other models, and nothing showed
it until a large model was sliced.

**Decision.** The slicing tests' small models live in one catalog (plymeld-check's tests, `catalog/`), each with a
stable name, what it is for, the rig it is sliced with and a few rows of settings that matter to it; the technique
tests build their models from it. `CatalogTest` slices every model under every row and records every measure a side
effect could move (the pre-print check, the walls' coverage for the walls cases, the seam scar, stringing and
restarts, retractions, filament, predicted time, and each feature type's paths and length) in a committed text file,
one line per model, row and measure. A run that differs from it fails, listing each measure old -> new; the baseline
changes only through `-Pplymeld.refreshCatalogBaseline`, so the change shows in the commit's diff. Every measure is
exact: the slice is deterministic. Absolute limits stay where they are known, in the technique tests; the catalog
itself asserts only the pre-print check, with a model's known refusal named in its entry so the test turns red when
it is fixed.

**Rejected.** Comparing the files byte for byte (as the regression cases do): every change to a file would fail with
nothing said about what moved or how much, and a reviewer would read g-code diffs. Tolerances on the measures: a
deterministic slice needs none, and a tolerance would hide the small moves that are the side effects looked for.
Recording planning time: it varies from run to run on a shared machine; its own test holds it. Absolute limits for
every measure of every model: most have no known right value; the baseline makes their movement visible instead.

**Consequences.** Every change that moves a model's slice fails the catalog until it is explained and accepted, and
the accepted diff says what moved. The baseline is measured one model after another: side by side on the parallel
pool, as a test JVM's first slices, a few models' files can change from run to run (an open finding, printed
by the test). A JDK whose math functions round differently in the last place could move a slice; the baseline would
show that too.

## 44. Slices side by side read exactly as one after another; a thread-safety test runs its code interpreted (2026-11-16)

**Context.** Decision 43's open finding: the catalog's models sliced side by side as a JVM's first work changed other
models' files in a third to a half of the runs (a two-color piece with no walls along an outline, a wedge with nothing
printed on 18 layers), from before decision 38's tasks too. The mesh slicer, one object for the whole process, wrote
each cut triangle's crossing point to one buffer of its own and read it back: two threads slicing at once overwrote
each other's points. Once compiled, the JIT kept the point in registers and the fault vanished, so it showed only
while the code ran interpreted, mostly in a process's first slices.

**Decision.** A function plymeld runs on several threads keeps its working buffers per call, never on an object or a
companion; a cache shared by slices is keyed by everything its result depends on, a model by a number never reused
(not its identity hash code). `CatalogTest` asserts that every unit sliced side by side on the parallel pool as the
JVM's first work reads exactly as one after another. A test of code run on several threads at once also runs it in a
JVM of its own with that code kept interpreted (`-XX:CompileCommand=exclude`), where a shared buffer shows on every
run instead of now and then: `SlicerThreadsTest`.

**Rejected.** Slicing the catalog's units one after another only: it hid a fault that slices in one process (the
window, a plate's objects, the parallel work of one slice and its check) can meet. A lock around the slicer: the
buffer has no reason to be shared. Running the whole test JVM interpreted: minutes for what one class needs.

**Consequences.** The side-by-side pass is an assertion (the catalog's units read the same in 6 cold runs of 6, where
2 of 6 differed with the shared buffer); the slicer test's control counted 5743 to 5755 wrong layers of 5760 in each
of 6 runs. Also fixed by the same reading: the support survey's base areas were cached by the model's identity hash
code; a printer connection's HTTP clients sat in an unsynchronized map; the planner kept a figure of every plan's
dropped slivers on its shared object, which nothing read (removed).

## 45. A hole belongs to the smallest outer that holds it, read off that outer's boundary (2026-11-16)

**Context.** The catalog's inlay on a leaning face (decision 43) was refused on its buried plate's first layer: a hole
0.65 mm wide in the first filament's web, 1.5 mm wide, between the block's side and the plate's end. The walls laid
there an outer line on each side; the inner lines, with no room for two, turned back at both ends of the web; the
0.65 mm between them got no line. A block with a slot of the same size, its outline exactly square, did get one. The
difference was in the leftover the walls' bands leave: on the model's slightly slanted side the bands of the outer and
inner lines missed each other by a few microns, and the leftover was a hairline ring round the block, with the web's
pocket on it, plus a sliver a micron tall along the slot. Polygons.group gave each hole to the smallest outer
containing its first vertex, a point on an outer's boundary counting as inside; the ring's hole started at a corner of
the slot's sliver, so it went to the sliver. The ring was read as a solid area 15 by 8 mm with no hole, and its center
lines (up to 0.9 mm wide, 63 mm of them on that layer) were laid along its middle, over the infill; the sliver with the
ring's hole as its own was a region whose skeleton held nothing in the pocket.

**Decision.** A hole goes to the smallest outer at least as large as it that holds it, judged at the hole's first
vertex that is not on that outer's boundary (inside or outside, exactly); a hole lying wholly on the boundary is that
outer's. Polygons.contains is unchanged: a point on the boundary still counts as inside.

**Rejected.** Cleaning the walls' leftover of slivers thinner than a micron or two before its pieces are grouped: it
would hide this case and leave the rule wrong for every other caller (the boolean results of the whole planner are
grouped by it). Testing the hole's centroid: a hole's centroid can lie outside it, and in an outer's other hole.

**Consequences.** The inlay passes the pre-print check under both its rows. Only its plate's first layer changes: the
inner and outer wall lines over the block's infill go (inner wall 137.6 to 74.1 mm on that layer, its lines 0.8 mm wide
or more from 106 segments to none), the web gets its line; on the whole model filament 659.5 to 654.7 mm, seams 155 to
141, retractions 335 to 328. No other model of the catalog moves, and the regression cases write the same files. The
pre-print check did not refuse the lines laid
over the infill (plastic laid twice is not among its rules): open.

## 46. An island that keeps its walls shares their slits, a loop no wider than its own facing stretch allows (2026-11-16)

Amends 34.

**Context.** Decision 34 left the slits of a narrow island (decision 28: the set walls fit nowhere all in it) unshared,
its walls being judged against its beads as laid. Where the beads were not taken, the island kept those walls with
their slits: a strip whose inner wall's two sides lie about a line apart left a slit bare between them. Sharing those slits too, the catalog's two blobs joined by a neck (walls kept on
four layers) laid more twice than the slits it closed: in a lens-shaped inner loop the two sides converge toward its
ends, a side's normal there meets the other side at a slant, and a bead widened by the gap seen along it reached over
that side.

**Decision.**
- The slits are shared after the narrow islands are decided, in every island but those laid by their beads. The
  islands' beads are still judged against their walls unshared.
- A loop takes no more of a slit than its own stretch facing it is away, measured straight: the nearest point of the
  loop's edges more than its line's width away along it, turned more than a right angle from the edge read, ahead on the
  slit's side.

**Rejected.** Limiting the share by the straight distance to every line ahead: a slit between two loops beside a center
line's end is shared less (tried with another change at once; on the web 1 mm wide the widest bare spot went from 0.020
to 0.110 mm). Limiting it by the distance to the line the normal hits: the converging stretch is the loop's own, within
the stretch the normal skips (the two blobs laid as much twice as without a limit).

**Consequences.** The two blobs: uncovered 0.681 to 0.664
mm², laid twice 0.983 to 0.984 mm² over its read layers. Elsewhere the catalog moves by a few hundredths of a
millimetre of line on five models (finger in a second part, inlay, four ridges), where the limit trims a share. Test:
SlitSharingTest (the planner's cut of the two blobs on a layer that keeps its walls: bare inside the lens 10,650 to 4,375
µm², laid twice unchanged; controls: the walls unshared leave 10,650 µm²; without the limit, the bare area went to 0 and
6,300 µm² more was laid twice).
Open from 34: a pocket with three sides (WallsByWidthTest's web 1.6 mm, up to 0.14 mm where its middle line turns
into the corner) is not shared: a ray from the hole's loop through the pocket's middle leaves through its mouth to the
wider area beyond, and where a ray does meet the line's turn, the line seen back along its last segment's normal touches
the hole's loop.

## 47. The pre-print check finds plastic laid twice beyond the planned overlaps (2026-11-16)

**Context.** Decision 45's walls laid 63 mm of lines up to 0.9 mm wide across a layer's infill, and the check passed
them: it had rules for plastic missing (outline, bare outline, holes) and none for plastic laid where plastic of the same
layer already lies.

**Decision.** On each layer the check reads, on the hole rule's 25 µm grid, where the beads (each line's width from its
plastic) of two runs lie over each other; a run is what the nozzle lays without stopping. Each bead is narrowed by the
overlaps the planner makes on purpose, each from the settings: half the rounded flanks of two touching beads a side
(t (1 - pi/4), on the line's own thickness), the slicing tolerance a side, fuzzy skin's thickness for a wall line, and
`plan.layer.infill.wall_overlap` of its width off each end of an open run (a line end's reach into the walls). Not read:
ironing (laid over a top on purpose), wave beads (the over-air rule's), one run over itself (a scarf's ramps, a tip's
run-in, a loop's end over its start) but where it goes round again (decision 131), and two sparse infill lines (a grid's
families cross). A spot laid twice wider than the narrowest place a line is laid in (the hole rule's floor) and two
cells counts, with its layer, place, area and the two kinds of line (reported, not refused: decision 48). The layer is
read in windows of 256 x 256 cells, one at a time; only the doubled cells are kept, at most 100,000 a layer (62.5 mm²,
far past a spot that counts; at a million the curved Benchy's check ran out of a 512 MB test heap); a layer with more is
read that far and said to be cut short.

**Rejected.** Narrowing an interior line's sides by its reach into the walls too: a whole interior line laid over another
then read narrower than the floor (the control on a hand-written print passed). Judging every overlap however thin: a
thin area's center line between walls overlaps them by up to `wall_overlap` of the narrowest line a side by design, and
an interior line's linking runs lie that far past contact along the walls; a sliver thinner than the floor is left.

**Consequences.** Controls: a hand-written box with a loop laid again, a wall line along an infill line, and infill ends
laid through the innermost loop are found, and the file the inlay's walls of decision 45 were written to (its one layer,
a fixture) is found at that layer (29 spots, 45.9 mm²). The first reading of the catalog found spots on 27 model rows,
nearly all on the internal bridge layer: a bridge's lines were clipped with their middle on the edge of the area they fill, half
a line over the walls and the infill beside it (the planner's own rule for every other interior line places them at bead
contact); fixed, for bridges over air too (a bridge laid across a tooth's own wall loop). Still found,
and recorded in the catalog's baseline: where an internal bridge meets the internal solid or sparse infill of its own
layer, both fills place their lines against the shared edge as against a wall's bead, and their linking runs lie over each
other along it (the bridges and the sloped top). It also finds teeth along the outline laid as loops of their own over
the main outer loop, and wall junctions in narrow webs. Decision 48 lists what is still open.

## 48. Plastic laid twice is reported, not refused, until the planner lays none (2026-11-16)

**Context.** Decision 47's rule, as a refusal, refused what the planner has always laid: a plain Benchy, a two-part
Benchy, and dozens of the test suite's own slices, at overlaps of 0.25 to 0.55 mm between
lines the planner placed. They are real overlaps, to be fixed in the planner one cause at a time; a slicer that refuses
an ordinary model in the meantime cannot be used.

**Decision.** The check reads the rule on every layer as before, and its spots are a measure, not problems: `slice` does
not fail on them and writes the file. The slice's report says them in one line beside the seams and strings, `laid
twice:` the number of spots, their area, the number of layers holding one, and the widest (its layer, place, width, area,
and the two kinds of line), with a picture of each layer that has one beside the check's others; a layer whose reading
stopped at the rule's 100,000 cells says so in the line, so a count cut short does not read as whole. The window's
console shows the same line. The test catalog records the measure for every model and row (`laid_twice.spots`,
`.area_mm2`, `.layers`, `.widest_mm`, and `.capped_layers` when any), so each later fix shows as a movement of the
baseline and a new overlap fails it. One switch in the code decides report or refuse (`DoubledCheck.REFUSES`), turned
on when the catalog, the regression cases, and the slow suite's models all read zero spots; `DoubledCheckTest` holds
its effect. It is not a user setting: whether a file with plastic laid twice may print is not a preference, and a
setting would outlive the planner's fixes.

**Rejected.** Keeping the refusal and naming each known overlap as an expected finding (the catalog's `expect`): a
refused Benchy is not landable, and the tests that slice real models would each need the same list. Raising the rule's
floor until the planner's overlaps pass: they are 0.25 mm and wider, as wide as the faults the rule is for.

**Consequences.** Open, each a planner cause the rule finds:
- two fills sharing an edge (an internal bridge beside internal solid or sparse infill, a top beside internal solid):
  both place their lines against the edge as against a wall's bead, and their linking runs and ends overlap by 0.25 to
  0.30 mm along it (the commonest);
- teeth along an outline (protrusions about a line wide) laid as outer loops of their own over the main outer loop;
- wall junctions in narrow webs, where loops and center lines meet;
- a concentric solid ring laid over an inner wall along a side;
- two parts' fills over each other on a two-part model (not yet read);
- a curved island's rising rim: its outer wall over its inner wall.

## 49. An island laid by its beads hands nothing to infill; a line's move whose plastic rounds to nothing is merged (2026-11-16)

Amends 28 and 48.

**Context.** Decision 48 listed teeth along an outline laid as outer loops of their own over the main outer loop among
the planner's causes of plastic laid twice: spots read "outer wall over outer wall", "bridge over outer wall" or
"internal solid over outer wall" at small teeth of one filament, a couple of millimeters long, hanging off another
filament's edge. Read path by path, neither was a loop over a loop:
- Each tooth is an island too narrow for the set walls, laid by its beads (decision 28): one loop. Where the walls of 26
  laid no loop in it (its loop's fit shorter than the transition length, a center line in its place), they handed most of
  the tooth to infill, and that piece was taken back only when its first point lay inside the tooth. Its first point is a
  mitred tip, a few hundredths of a millimetre past the tooth's sharp apex: the piece stayed, and a bridge (the tooth's
  first layers hang over air; its overshoot past the outline reads as over air on every layer) or solid infill was laid
  across the tooth's own loop.
- The tooth's loop is scarfed. Its closing pass ends in segments a few microns long at a sliver of the line's width, whose
  plastic the file's E (5 decimals) rounds to 0: written as `G1 X.. Y.. E0`. The pre-print check, like any reader, takes
  a move without plastic for a travel: the closing pass broke there, and its last stretch, a path of its own, was read at
  the line's full width (a path's widest plastic per mm is its stated width) over the loop's start.

**Decision.**
- What the walls hand to infill in an island laid by its beads is the beads': it is kept only within the islands not so
  laid, by area (Walls.arachne), not by a piece's first point. A piece that loses nothing is kept as it was.
- A move inside a line whose plastic rounds to nothing in the file is not written where its point lies within the
  slicing tolerance (`method.slicing.tolerance`: the path is known no closer) of the straight move that replaces it and
  the next; its plastic goes with the next move (KlipperWriter). A point farther off is kept however little plastic its
  move carries (an ironing line's step to the next line: merged, the next line would run askew), and a line's last move
  is always written. The `E0` moves left are at a line's end, or off the straight move.

**Rejected.** Reading an `E0` move inside a line as part of the line in the check: the check would read the file
otherwise than the printer and every other reader do, and the file would still say a travel there. Carrying every
move's rounding into the next (the written E summing to the exact plastic over a path): moves of a few microns still
round to nothing, and every E in every file would move by a digit. Testing a piece's membership by a point inside it
rather than by area: the piece also pokes past the outline at the tip, which the area rule takes off too. Merging only
moves shorter than the slicing tolerance: closing passes still break at moves a few microns longer.

**Consequences.** The catalog's new model, small teeth under a second part (WALLS rig, with and without scarf
seams), reads no spot; taken out by first point it read 33 spots, 6.5 mm², bridge over outer wall, on 19 of the teeth's
20 layers (BeadIslandInfillTest, with a control on each tooth's walls). ZeroPlasticMoveTest writes a scarf-like closing
pass and reads it back: no `E0` move inside the line and its plastic kept, and nothing laid twice; control, the merged
moves written as `E0`: outer wall over outer wall, 0.4 mm wide. Elsewhere in the catalog only the domed top's ironed row
moves: its ironing read as 3 paths, now 1 (19.74 to 19.75 mm long: the merged moves now count as laid).
Still open from 48: two fills sharing an edge, wall junctions in narrow webs, a concentric solid ring on an inner wall,
two parts' fills over each other, a curved island's rising rim.

## 50. A sliver handed over takes the gap to its neighbor along (2026-11-16)

Amends 27.

**Context.** The laid-twice measure (decision 48) reads spots where lines of one filament converge at the tip of a thin
sliver of the other. Read spot by spot, with the planner's areas per filament at those layers, one cause is the
largest: a tongue of one part too thin for a line,
inside the other filament's area, goes over to that neighbor (decision 27), and the parts meet a few microns apart
(sliced one by one), so the gap between the tongue and its slot went to no one. In the neighbor's area it was a crack 5 to
10 µm wide and a few tenths of a millimetre long, a hole of its own or opening onto the neighbor's edge, and the
neighbor's walls looped round it: its outer loop ran up the crack and back, its inner loops on both sides met at the
crack's end, three or four lines over each other.

**Decision.** A sliver handed over takes the gap between it and the area it joins along: the places within twice the
touching distance of the sliver (the distance at which it counts as touching that area, 20 µm) that a closing by that
distance fills, where no other area lies (FilamentAreas.handOverSlivers).

**Rejected.** Closing each filament's whole area by the slice's closing radius (`method.slicing.close_gaps`) where no
other area lies: where the closings met another area's edge at a corner they left spurs a few microns long in the
outline, and the walls' mitred offsets spiked out of them, laying more twice; with only the gaps no other area touches,
the cracks opening onto an edge stayed. Cutting each wall loop to its inset of the outline less the slicing tolerance,
for the next cause below: it removed more spots, but in the catalog's two blobs and a neck it left a spot 0.134 mm wide bare at the neck (the walls' tests allow 0.105) and failed the slit-sharing test.

**Consequences.** The cracks' spots go. The catalog's new model, slivers ending inside a second part (tongues 0.10 and 0.13 mm wide, straight and wedged, 5 µm from
their slots, and blunt spikes the other way), is held by SliverTipTest: no slot left to no area (control, the tongue
handed over alone: 0.002 to 0.013 mm² a slot); sliced, it reads 24 spots, 20.7 mm², on 13 layers, none along a tongue
(the spikes' case below, not read further there). Elsewhere in the catalog two models move: the buried fin 0.1 mm thick
(handed over, now with its gap) by a few hundredths of a millimetre of line; the exposed wedge handed to its neighbor
lays one outer loop fewer on a layer (the sliver now joins it with no gap), and that loop's seam jogs 18.8 mm (seam scar
1.41 to 3.13 mm²).
Still open: a blunt spike of one filament into the other's area leaves a narrow notch, and the walls (decision 26),
growing a loop back from its fit by a mitred offset, run it across the notch's tip, in places a little outside the area,
over the loop inside it; wall junctions in narrow webs between pockets (inner loops of two pieces of an inset meeting at
a neck, and two outer loops at a V between two pockets); small inner loops of a narrow island; two outer loops of one
narrow island crossing; fills; one short inner line beside a long one.

## 51. What a slice no longer needs is let go: the check streams its file, keeps its grids flat, and holds a layer only while reading it (2026-11-16)

**Context.** A test slicing and checking a two-part model of 262k triangles in the tests' 512 MB heap
(`ToolAssignmentTest`) ran past its time limit on CI, ran out of memory locally once in four runs, and took 213 s here
with 45 full collections and 5,776 young ones; the most the heap held after a full collection was 410 MB. Read in heap
histograms and dumps, what was held and need not be:
- `slice` kept its slicer (every stage: each layer's outlines, walls and paths) through the pre-print check, for a next
  run it never makes (a session kept across runs is the window's);
- the check's g-code rule held the whole file as a list of line strings (tens of MB) beside the model rules' own;
- the model rules kept a look-up grid of every layer's outline and of each part's for the whole check, as maps of boxed
  indices and an array a segment (about 70 MB on this model);
- the test itself held the file as lines across its next check, renumbered the whole file three times for its control,
  and decided the job again (planning its walls and paths) for each of its two checks.

**Decision.** The readers stream and each structure lives as long as its step: `slice` lets its slicers go once the file
is written (SliceSession's `keepSlicers`; the window keeps them, for its re-slicing); the g-code rule reads the file in
passes over its lines (GcodeCheck), never as a list; the check's grid is flat (sorted primitive arrays of cells, rows
and segment indices: ModelCheck.Grid) and a layer's grids and its cut below are let go once its rules have read it
(made again where asked for later). The file written is byte for byte the same. The test (not the product) holds one
whole file at a time, swaps the tools in one pass, and slices with SliceSession's two halves, as `slice` does, with the
job decided once for the file and both checks; its other cases keep the command's own parsing.

**Rejected.** A larger test heap or time limit: 512 MB is the limit that finds this, and the time limit was passed by
waste. Pictures of laid-twice spots only on request: they are drawn one at a time (one image's memory, about 1 s on this
model) and decision 48 gives them with the line; not the cause. One merged copy of a several-part object shared by the
steps that merge it: tried, and the heap dump during planning held as many copies as before (the steps merge different
lists: the parts as read, and as placed). A shared bound over all the soup caches (five, each an eighth of the heap):
their contents are what the planner reuses; left for a measure of what each saves in time.

**Consequences.** The test's case, here (18 cores): 213 s to 85 s, full collections 45 to 9, young 5,776 to 1,575, the
most held after a full collection 410 to 241 MB (under half the heap); its two checks take about 5 s each with no full
collection. `CurvedIslandBenchyTest`: 49 s to 43 s, full collections 11 to 6, the most held after one 386 to 353 MB
(both at its last check; a heap dump there held a curved frame's refined copy of the model, 70 MB, and about 20 of the
check's picture images, 4 MB each, still reachable after they were written: open). `plymeld slice` of the dual model
alone at 512 MB: 79 s for 81, the heap after its full collections before the check 194 to 271 MB for 277 to 290, the
check's young collections 92 to 42, the file the same byte for byte. What the planning holds is the rest, about 220 to
270 MB after a full collection: the mesh as read and as placed, the slicer's prepared forms of the parts and of the
whole (about 45 MB), the overhang survey's footprints (about 20 MB), and each layer's stages. Held by tests: `CheckMemoryTest` (a grid under 64 bytes a segment retained, 49 measured, the boxed
form 94; a layer's grids let go after the model check) and `SliceSessionSlicersTest` (`slice`'s session holds no slicer
after writing; the window's holds and reuses them).

## 52. A loop's fit keeps a line's distance from a sharp notch's tip, and the necks its mitred shrink cuts (2026-11-16)

Amends 26.

**Context.** Decision 50 left spots of plastic laid twice. The catalog's slivers ending inside a second part read 24
spots, 20.7 mm², on 13 layers. Read loop by loop, two causes were in the
walls' fit regions (decision 26: loop k is laid round the outline shrunk by its inset and half its spacing, mitred so its
corners stay sharp):
- Past the miter limit (twice the shrink) the offset joined the two moved edges with a bevel. Shrinking at a notch
  sharper than 60 degrees, the bevel keeps ground d cos(a/2) from the tip (a the turn): 0.21 mm for a shrink of 0.8 mm
  at a tip of 30 degrees. The loop grown back from that fit ran across the notch's tip, over the loop inside it.
- At a turn into the area within the limit the mitred shrink cuts deeper than d, to the miter point. A band narrowing
  past such a turn was cut through where the exact shrink (every point at least d from the outline) keeps a neck: the
  fit fell into two pieces, or two holes' grown outlines met, and the loops grown from them ended against each other
  across the cut, or crossed it twice, closer than a line.

**Decision.**
- The offset takes `roundBeyondLimit`: past the miter limit (a reversal too) a round arc instead of the bevel, the rest
  mitred as before; every other caller's offset is unchanged. The walls' fits use it.
- A fit's necks are joined again (Walls.necksJoined), in the strict fit and in the looser one: each piece of the exact
  (round) shrink that the mitred one leaves out and that meets it along two separate stretches (an edge of the piece lying
  along the mitred fit's, within 3 µm, the two shrinks' grid rounding) is added. A lune in one corner meets it along
  the two moved edges through the corner, one stretch, and stays out: elsewhere a loop keeps its sharp corners. A loop
  the hysteresis (decision 26) joins round the looser fit is cut to the inset less the tolerance round, not mitred,
  where its fit had a neck joined.
- The exact shrink is made only where a neck can be: a turn within the limit whose miter reaches more than 3 µm past d,
  whose lune (in the triangle of the moved edges' ends and the miter point) another edge comes within d of or another
  turn's kite overlaps, with the mitred fit within the miter's reach. A turn on a smooth curve is none: its neighbors'
  edges stay more than d from its lune.

**Rejected.** Rounding every join of the fit: an inner loop's concave corner would pull away from the sharp corner of
the loop outside it, and their beads overlap there. Telling a cut neck by the exact and mitred shrinks' numbers of
pieces and holes, each mitred piece assigned to the exact piece holding its first point (as first written): the two share
their moved edges, a mitred piece's first point can lie on the exact piece's boundary, and spots stayed (one read layer
by layer: an inner loop cut in two at a V between two pockets). Joining necks in the looser fit alone: the hysteresis
then made one loop round the looser fit, and its mitred cut to the inset less the tolerance cut it again beside the neck
(spots came back, one an outer loop broken there). Making the exact shrink of the outline cut to boxes round the turns:
hundreds of overlapping boxes made the booleans the slowest step (planning nearly twice as long), and one spot appeared
that the whole shrink does not make. A neck only where the miter point itself is cut from the fit: an edge inside the
kite can part the lune with the corner kept (spots stayed). Cutting every joined loop to the round inset, as first
written: arcs at every turn of the outline (and, the exact shrink made on every layer, a longer planning).

**Consequences.** The catalog's slivers inside a second part: 24 spots, 20.7 mm², to none. A spike's tip beyond its
notch, which the loop ran across, is laid by a short outer line of its own on each of its 13 layers (outer wall paths 39
to 52, seams 52 to 78, visible restarts 15 to 28, seam scar 0.68 to 1.17 mm²); the loops that ended at the neck are one
(inner wall paths 131 to 118). Elsewhere in the catalog walls move by up to 0.026 mm on a few layers of the web 2.2 mm,
the finger in a second part and the inlay, where a neck at a polygon's vertex is kept; on one layer of the inlay a neck
joins two inner loops into one, whose round turn there lies nearer the loop outside it (no spot). Planning takes a little
longer: the exact shrink and its difference with the mitred one (where narrow islands are many, most layers have a turn
the gate keeps; a cache of the necks by outline found almost no outline repeated, and was dropped). Open: that cost. Tests: OffsetTest (a thin
triangle grown past the limit, its area in closed form, the bevel's as the control; a notched square shrunk, nothing of
it nearer the outline than d less the arc's chord sag, the bevel 0.21 mm from the tip as the control; random polygons
against the sleeve method with the arc), NecksJoinedTest (a band round a square corner whose inner fit's neck the mitre
cuts: one inner loop, its sides a spacing apart; control, the necks not joined: two loops whose ends lie 0.305 mm apart).
Still open: a loop crossing a web between two pockets twice, not a neck the mitre cut (the exact and
mitred shrinks agree there); outer loops at a V between two pockets; small inner loops of a narrow island; two outer
loops of one narrow island crossing; two fills sharing an edge; one internal solid line over another.

## 53. A line's points closer together than the slicing tolerance are one, its width keeping the plastic (2026-11-16)

**Context.** Extruding moves shorter than `method.slicing.tolerance` gathered on the outer wall, with outer-wall
vertices turning by more than 150 degrees beside a move shorter than the outer line. Read move by move: nearly all of the
outer wall's short moves lay in lines whose plastic per millimeter varies, the lines of narrow islands laid by their
beads (decision 28), none in an arc and none at an arc's join. Such a line takes a point on every rib of an outline
sample, at its bead's distance from the outline: a sample touches two or three triangles, so the loop had two or three
points to a sample a few microns apart, every few tens of microns, each with its own node's width. Walls.simplified drops a point only where
the width stays within the tolerance, so it kept every one. The sharp turns were mostly the designed run-in of a tip
(out along the axis and back), and some steps back and forth across the track where a place is two to three lines wide.

**Decision.** Before simplifying a line by its edges, each run of neighboring points within the slicing tolerance of
one another is made one point (Walls.merged): halfway between the run's ends, or on a closed line's first vertex where
the run holds it (it keeps its place); its width is the one that keeps the plastic of the moves on either side (each
move is extruded at the mean of its ends' widths), within the run's widths. An open line's end and the points beside
it are left as they are. The fix is in the walls stage (the lines' points), not in the writer: no point moves as far as
the tolerance, the outline being known no closer.

**Rejected.** Moving an open line's end too: where open lines meet at a junction, which ends join reads the way each
runs out at its end (joinEnds), and a junction can then choose otherwise and lay two outer lines over each other.
Turning a closed line to start elsewhere for the merge, its first vertex moved: its scarf seam's closing pass got a move
with no plastic in a step back across the track that decision 49's merge cannot take (off the straight move), read as a
line over the loop's start. Keeping the loop's points in order along the outline (the fewest left out so that each lies
no farther back than the one before): the steps back went, but more plastic was laid twice, and the tips' turns
sharpened. A filter in the writer:
the cause is the line's points.

**Consequences.** Far fewer moves shorter than the tolerance, plastic laid twice the same. The outer wall's sharp turns
beside a short move, counted vertex by vertex, rise: a tip's turn back that was spread over moves of a few microns now
lies on one vertex. Planning time unchanged; the file a little smaller. What is left: the steps back and forth in narrow places two to three lines wide (their cause in the beads'
ribs is not fixed), an open line's last move, the infill's links along a round outline (a link starting a few microns
from the outline's vertex: 307 on the catalog's holes), and outline jogs of a few microns where two parts meet. The
catalog records, per model and row, the moves shorter than the tolerance (all and the outer wall's) and the outer
wall's kinks, and holds the outer wall of its models of straight sides and true arcs to none of either; a hand-written
square with a short move and a spike inserted is counted (control). Test: CenterLineSimplifyTest (a narrow island's rib
pairs, open and closed: no move shorter than the tolerance, no point moved as far, the plastic within half a micron of
width; control: without the merge the moves of 5 µm stay).

## 54. Where two fills share an edge, one owns it; a band's loops stay in the band (2026-11-16)

Amends 47 and 48.

**Context.** Decision 48 named two fills sharing an edge as the commonest cause of plastic laid twice. Read spot by spot on
a plain Benchy (92 spots, 58.6 mm², 19 layers) and a two-part Benchy (52 spots, 45.8 mm², 12 layers), with each layer's
regions dumped:
- Every fill of a layer (internal solid, sparse, an internal bridge, a top, a bridge over air) placed its lines against
  each edge of its region as against a wall's bead: bead contact, then the line-end overlap
  (`plan.layer.infill.wall_overlap`). Where two fills meet there is no wall, and both did so: their line ends and linking
  runs lay over each other along the edge (top beside internal solid, internal solid beside sparse, a bridge beside
  internal solid; 0.25 to 0.38 mm wide).
- The largest spots were another cause. A band of internal solid up to five lines wide with a hole (round a sparse core,
  or between a deck's top and a cabin's walls) is laid as loops; they were the band's outer edge moved in, so where the
  band is narrower than its mean width they ran on over its hole: over the sparse infill (12.9 mm² on one layer of the
  Benchy, 13.8 mm² on the two-part one: the same place, not two parts' fills) and over a cabin's inner walls (9.1 mm²).
  Decision 48's "concentric solid ring over an inner wall" and "two parts' fills over each other" are this.

**Decision.**
- The fills of a layer are decided before any is laid. Where two share an edge, one owns it, in the order a top, a bottom,
  a bridge over air, an internal bridge, internal solid, a narrow sparse piece laid solid, sparse infill. The owner lays
  its lines against the edge as against a wall's bead; the other lays its lines against the owner's beads as against a
  wall's: bead contact with them, then the line-end overlap (Planner.reachUm). A sparse piece's single loop runs along
  the owner's beads at bead contact. A top gives a bridge's anchor area up, as internal solid and sparse do.
- A band's loops are cut where their middle leaves the band (SurfaceFill.outOfHoles: the cut the outside-in concentric
  pattern makes at a hole grown by half a spacing, here with none, so a loop is kept wherever it covers more of the band
  than of the hole).

**Rejected.** Both fills at bead contact with each other and no overlap (each line half a spacing from the edge, the first
version): where the gaps between both fills' round line ends met, it left holes about 0.3 mm across along the edge (a
seam: 1.07 mm² bare along 20 mm between two fills hatched at 45 and -45 degrees). Both fills reaching the line-end
overlap past bead contact with each other: the linking runs along the edge lie over each other by that overlap twice,
more than a fill and a wall overlap by plan. A line of its own along the shared edge, laid as a wall between the fills:
it would close the gaps between line ends too, at a path and its ends more on every such edge; not built.

**Consequences.** The plain Benchy: 92 spots, 58.6 mm², on 19 layers to 16, 4.4 mm², on 8 (no fill over another fill or a
wall left); the two-part Benchy: 52, 45.8 mm², 12 layers to 14, 4.0 mm², 6. What is left there: internal solid over
internal solid where a narrow piece's loops (each the piece's edge moved in) come within a spacing of one another, and
two bridges' lines at one place on the first bridge layer. Filament: Benchy 4060 to 4022 mm (internal solid -4.7 % of
its length, of it 3.6 % the band loops' stretches outside their band, sparse -3.0 %); the two-part Benchy internal solid
-3.3 %, sparse -2.0 %. The catalog: the bridges' 7 spots and the sloped top's 28 to none; sparse infill shorter on
most models (up to half on the narrow ridges, where a narrow sparse piece beside solid shells gives up its edge to them);
no wall, seam, or check measure moves. Its new model, a stepped top (a top beside internal solid, an internal bridge
beside internal solid and sparse), reads none. FillContactTest: a stepped block and a table, no plastic laid twice
between fills; controls on two fills side by side: both placed against the edge lay 1.12 mm² twice, both at bead contact
leave 1.07 mm² bare. Planning time within the runs' spread (a layer with one fill makes no extra boolean). Open: where both fills' gaps between line ends meet, holes up to 0.275 mm across remain (0.15 mm
where the same fill meets a wall on that layer; the hole rule's floor there is 0.176 mm, and the rule does not read
infill).

## 55. A narrow island's beads and their measure take less work, with the same output (2026-11-16)

**Context.** NarrowIslandTimeTest (a 55 mm strip laid by its beads and measured against its walls, decision 28, at most
3.5 times the same call answered by the narrow-island cache) failed once in CI. Measured over 150 islands after 60 to
warm up, the ratio had not moved across the commits since the test was written (2.45 to 2.68 at each); the test's own
reading, 15 islands after 30, varies by about 0.3 from run to run (2.3 to 3.1 on the development machine), and a CI
runner reads it on fewer cores. Profiled, the uncached call spent 60 % of its time on the narrow island: the island's
measure 27 % (both measures run on this strip: the beads alone exceed the absolute limits, so the walls are measured too;
almost all of it whole-grid passes over about 550,000 cells, not the distance searches), the beads' construction 26 %
(a third of it the Delaunay triangulation the cached path's skeleton uses too), the simplification of the beads' lines
7 %.

**Decision.** The same results, with less work:
- IslandCheck.measure finds each row's crossings edge by edge over the rows the edge spans (flat arrays, not a list of
  boxed numbers per row scanning every edge), fills the covered area straight into the cover, marks a cell's owner as
  the line's number plus one (zero: none, the array's own zeros), counts the cells two lines own as each is first
  found, and makes one pass over the grid for the uncovered cells inside and the covered cells outside, in order.
- Walls.simplified keeps the narrowest and widest width of a move's points as the move grows (every width lies within
  twice the half-tolerance of the move's exactly where these two do), reads the points between newest first, and settles
  a point whose distance from the move is clearly within or beyond the half-tolerance (by more than a millionth of its
  square) from the exact whole-µm cross and dot products, the full computation as before for the rest.
- The beads' grids (the middle lines' ends against the loops, giving way, the loops' turns) are primitive hash tables of
  cell lists, not maps of boxed keys to lists; each look-up's result does not depend on the order it reads a cell's items.

**Rejected.** Raising the test's limit or measuring over more islands: the limit is the measure of the narrow path's
cost, and the test is not to change. A faster triangulation: it takes as much off the cached path's skeleton as off the
beads, so it moves the ratio the wrong way (an option for planning time on its own).

**Consequences.** The strip, over 150 islands after 60: 27.5 ms an island against 10.5 cached (2.6 times) to 22.2 against
10.6 (2.1 times); the test's own reading, ten runs: 2.39, 2.29, 2.43, 2.53, 2.75, 2.51, 2.53, 2.29, 2.52, 2.61 (2.6 to 3.1
before), and 2.4 inside the fast suite, beside the other tests. The regress cases and the catalog are byte for byte the
same; planning time moves no more than the runs' spread shows.

## 56. The outer loop of a narrow island gives way across the outline; a cut whose ends would overlap is not made (2026-11-17)

Amends 28 and 40.

**Context.** A narrow island's outer line stepped back and forth over itself where a place is two to three lines wide:
kinks on the outer wall (a turn of more than 150 degrees beside a move shorter than the outer line's width) where the
line goes on the way it came, besides those where it turns back out of a tip by design (decision 28). Read point by point, from the construction's own points:
- Loop 0 lies at half the place from the outline where the place holds two lines, at half the outer line's width where
  it holds three or more. Where the count rises from two to three, the loop's points step that difference (60 to 80 µm)
  toward the outline between two ribs of one outline sample, a step across the track with almost nothing along it.
- There the loop gives way to the middle line's round start (decision 28), each point along the way across from the
  points beside it. On the step that way runs along the track: the points before the step moved toward the outline, the
  points resampled along the step moved along it or not at all, and the line went down, back up the step and down again.
  Decision 40 leaves out a moved point that lands behind, not an unmoved one ahead of it.
- Where the loop stops short of a corner (a corner's end, on no rib), its points had no outline sample, and the outer
  loop's points of no sample were not moved at all (the side to give way on was read from the sample): beside a corner's
  node, its points moved and the corner ends between them stayed.
Why only two to three lines wide: only there does the outer loop's distance from the outline change with the count (from
two lines' share to the outer line's own width); from three lines on it stays half the outer width (loop 1 likewise only
at four to five).

**Decision.**
- The outer loop gives way across the outline at the point's outline sample (the direction from the sample before it
  to the sample after), at every point: so the step's points move across the track as their neighbors do, and decision
  40's "behind or within the tolerance of the last point kept" reads along the outline. A corner's end takes the sample
  of the rib beside it. An inner loop and a middle line keep the way across from the points beside them.
- A cut (decision 28: where a bead gave way entirely, it is not laid) whose two ends would lie within half the narrower
  one's width of each other is not made: each end's round reaches past the other, so the two lay each other twice and
  cover the gap anyway. The points given way are left out and the line goes on across.

**Rejected.** Keeping only the longest run of a loop's points that never steps back along the outline (tried with
decision 53): it works on the points before they give way, where the step has no point behind another, so most of the
zigzags stayed, while more plastic was laid twice. Read layer by layer, the new spots lay in narrow islands that had kept their walls: the island's self-check (decision 28) now took
their beads, which lay twice elsewhere (an outer line still zigzagging, a line over the outer loop). Giving every loop
the outline's way across: an inner loop gives way on both sides to the loop outside it near a turn, where its own track
leaves the outline's direction (a tip, a corner); there it gave way entirely to the outer loop at a slant and left a bare
area (an island then kept its walls). Hysteresis on the count along the outline: the count already changes
once where the width passes a threshold (decision 28); the step is the loop's place changing with the count, not the
count flickering.

**Consequences.** Most outer-wall zigzags go. Fewer narrow islands keep their walls (none newly keeps them; their beads
had been refused mostly for the plastic their own zigzags laid twice), so there are a few more tip run-ins and moves
shorter than the tolerance; plastic laid twice the same; planning time within the runs' spread. On the 3DBenchy regression cases the walls alone change, on 16 layers of
its cabin posts (inner wall +7 mm of 40 m). What is left: an unmoved point beside
moved ones at a tip's run-in (the ray from it misses the middle line's round start that its neighbors' rays meet), and in
the catalog the two blobs and a neck, the dipped ridges, the finger in a second part and the exposed wedge. The catalog
records the outer wall's zigzags per model and row (lines.outer_zigzags) and holds the narrow islands' models to none; a
new model, a strip bent round three quarters of a circle about as wide as two lines become three, had two such zigzags
on one layer and has none. Tests: WallsByWidthTest (no zigzag on the bent strip; control: that layer's outer line as it
was is counted), CatalogTest (a spike in a square's side is a zigzag, a run in and back out over itself is not).

## 57. A junction of a thin area's line joins one pair through it, the straightest that leaves no branch's pocket bare (2026-11-17)

Amends 33.

**Context.** On a layer holding a fine pattern of square cells of one part among bands of another, the pre-print check
refused a hole inside the walls, and plastic was laid twice. Read on the walls alone, from the layer's own outline:
- The cells, and the bands of the other part between them, are areas too narrow for two walls, laid as center lines.
  Where four branches of the skeleton meet (a cell's middle, where its corner forks all reach out; a crossing of two
  bands), the ends on one point were joined pair after pair, the straightest first, with no test of whether a line already
  ran through the point: both pairs were joined, and two lines lay over each other across the junction's whole width
  (up to 0.9 mm). A cell's branches also joined across the gap between two of its corners after one pair ran through the
  middle, so the line came back to the middle as its own branch and joined there again.
- A tooth of the outline between two notches, its neck too narrow for the second loop: the leftover inside it is a
  blob running into the neck. Its skeleton forks in the blob: two branches into the blob's corners, one up the neck. The
  corners' pair runs on straighter through the fork, so it was joined, and the neck's branch, shorter than the junction is
  wide, gave way to it along all its length (decision 33: a line within that reach throughout is dropped). Nothing was
  laid in the neck.

**Decision.**
- On one point, as across a gap, an end joins nothing where a line already runs through the point: one pair of a
  junction's branches runs through it, every other one gives way to it (decision 33's cut back). A line counts as running
  through where it was joined through the point before, the end's own line too (a branch joined at its far end to the line
  through the junction is still a branch there).
- The pair is the straightest of those that leave no other branch lost. A branch is lost where it would give way to the
  pair along all its length while, where it is wider than the narrowest line, its bead reaches out past theirs by more
  than the narrowest place a line is laid in and the slicing tolerance a side (decision 31's floor): left bare, a hole. A
  branch into a corner narrows to the narrowest line at its end: what it leaves is a corner void, as where a fork is pruned.
- Across a gap nothing changes.

**Rejected.** Cutting a lost branch back less (into the pair's bead past the wall overlap): its end laid over the junction
twice, and in a short neck the branch has no length left to lay. Reaching the lost branch's far end into the band ahead
of it (where the neck meets the next loop): it fixes a neck between walls, not a crossing's stub against another part.
Weighing every branch's pocket without the narrowest-line condition: a branch into an acute corner was taken for a hole,
and the corner pair given up laid the line in two paths and another seam a layer (a catalog model's seams 120 to 168).
The same rule in a narrow island's beads (Beads): not needed by any known case, and it moved a narrow island to its
beads, which lay a loop over itself.

**Consequences.** The hole refusal and most of the plastic laid twice go. The catalog moves nowhere; the regression
cases (tools/regress.sh) are byte for byte the same. Left: the outer loops of two fit pieces of a level turning back at
a pinch narrower than the loop's fit (between two pockets, between four cells); a bottom surface's line over its own on
the first layer. Tests: JunctionJoinTest (a crossing with a
stub, a blob into a short neck; control: a junction's ends joined pair after pair lay the crossing twice and leave the
neck bare).

## 58. Two loops of a level turning back at a pinch are kept a spacing apart, the smaller cut back (2026-11-18)

Amends 26 and 52.

**Context.** After decision 57, plastic was still laid twice, outer wall over outer wall: between two pockets cut into a
face (on layers where the pockets' lowest parts are holes just inside the face), and where four cells of a fine pattern
meet at a corner. Read on the walls alone: the area narrows between two notches to less than the outer loop's fit
needs, so the fit is cut there into two pieces, each with its own loop. Each loop is its piece grown by half a spacing,
and two pieces less than two spacings apart grow loops that come closer than a line: their turns face each other, the
mitred tips reaching into the pinch. Decision 26 named this ("two pieces of a loop meeting at a pinch then ended in
two turns facing each other") as what joining loop pieces across a short gap left; nothing kept pieces too far apart to
join from overlapping.

**Decision.** A level's loops are read as islands; each island that comes within a spacing of a larger one (by area) is
cut back from it: its parts within a spacing of the larger island taken out, so its line turns against the larger
loop's bead, the two touching with the overlap of neighboring beads. A loop shorter than a circle of the spacing after
the cut is dropped as before. Where no island is cut the loops are the same polygons.

**Rejected** (reasoned, not tried). Cutting both loops back from each other: both would retreat up to a spacing and
leave a slit across the pinch, a line there over both. Joining the two pieces through the
pinch as one loop: its two sides would lie closer than a line through the pinch, the same plastic twice.

**Consequences.** Such pinches lay nothing twice. The catalog moves nowhere. Of the regression cases the 3DBenchy's two change, on their first two layers only:
on the first, a small loop beside the hull's loop at a pinch is cut back from it; on the second, the scarf seam of the
loop above it moves with it (seams follow what lies under them, decision 32). Tests: PinchLoopsTest (a band pinched between two V notches: the outer
loops of its halves 0.419 mm apart at the pinch and nothing bare; control: not cut apart, 0.186 mm).

## 59. A fill line only grazing a corner outside its area is laid through it as one line (2026-11-18)

Amends 54.

**Context.** A bottom surface's line can be laid over another of its own. Read on the g-code: one diagonal line of the
surface passes the corner of a wall loop. The fill's area there (its region pulled in to bead contact with the wall, then
out by the line-end overlap, decision 54) has that corner reaching a few microns across the line, so the hatch cuts the
line in two at it: one line ends there and runs along the wall to the next line, another starts a few microns on. Both
round ends lie against the corner, over each other by nearly a line's width. Any line of a
fill that passes a corner of a wall, or of the fill that owns an edge it shares, closer than a few microns is cut so.

**Decision.** Two lines of one scanline whose ends are closer together than the line is wide are made one line where that
lays less plastic twice: laid through, the line's center comes off its area by at most its farthest point's distance from
the area's edge (read every micron along the gap, among the area's edges near it); cut, the two ends overlap by the line's
width less the gap; they are made one where the first is less (Hatch.throughGrazes). The surfaces, internal solid, sparse
infill and bridges do this; support lines and ironing do not (support is placed and joined by its own rules, ironing is
laid over a top on purpose). The comparison takes no number of its own: both sides are plastic laid twice, measured
across the line, and the lesser is laid. Since the line laid through is never farther from the area than half the gap,
every gap shorter than two thirds of a line is laid through, and a longer one only where the corner is flat.

**Rejected.** A gap shorter than the slicing tolerance only (the line off the area by less than the outline is known):
it fixes a cut a few microns deep, but a line passing a corner 20 to 100 microns deep lays its two ends over each other
as much. Pulling both ends back until their round ends no longer meet: it leaves a bare spot at every such corner, up to
a line wide, where the line laid through covers the corner at a few microns more overlap with the wall.

**Consequences.** Regression cases: the plain and ironed Benchy 16 spots (4.429 mm²) on 8 layers to 13
(4.119 mm²) on 6, the test plate 8 spots (1.309 mm²) to none, filament 1 mm less each; the hole block and its fuzzy-skin
case lay one line of a layer through where it was cut (12 paths to 10). The catalog: no measure of the check, plastic laid
twice or the walls moves; the holes' bottom surface 13 paths to 11 (4 fewer visible restarts), the round posts' top 12 to 11;
the overhang ladder's top 9 paths to 12 (2 more visible restarts, 31 mm more travel): its top's lines graze the corners
of four square holes' walls with thin strips of the top between the holes and the outline, and a line laid through
changes where the monotonic sweep's chains split and merge (Linker.link). Tests: HatchTest (a line grazing a diamond
hole's corner by 5 microns is one, the lines crossing the hole two; a line 0.4 mm short of a flat corner is one, across a
slot as wide it stays two; controls: clipped alone, the grazing lines are two with their ends closer than a line; with the
depth not compared, the slot's lines would be one).

## 60. The catalog's zigzag measure does not count a square end's corners (2026-11-18)

Amends 56.

**Context.** The catalog's outer-wall zigzag (decision 56: a kink where the line's direction over a line width before and
after it stays within 120 degrees, the line going on the way it came) counted the corners of a narrow island's square end.
Where a loop turns a tip's square end (a bar 0.65 mm wide, laid by its beads), decision 28's corners run it into each of
the end's two corners and back, 0.07 to 0.09 mm, turning a right angle there: the turn over a width is 100 to 105 degrees,
so each read as a zigzag.

**Decision.** A kink is no zigzag where the loop turns a square end's corner: its direction over a line width turns more
than 60 degrees there (about a right angle, not going on straight), over two widths it goes back the way it came (more
than 120 degrees: the end's second corner within a line or so), and the spike points out of the turn, into the corner.
60 degrees and two widths are plymeld's choice, bounds of the measure's geometry, not print values. A spike at a single
corner, the line not turning back within two widths, stays a zigzag: a center line's stub at a junction where the line
turns a right angle (the pattern's square cells) reads so, and is a defect.

**Rejected.** Exempting every spike at a right-angle turn: a center line's stubs at a right-angle junction turn the same
way and would no longer count. Reading the path's being closed: a narrow island's loop is closed, but so is a loop that
spikes onto a node a few tens of microns from the outline, which is a defect.

**Consequences.** A square end's corners no longer count. A spike that does not turn a right angle (the loop going on
past it, as where a loop spikes onto a node at an acute tip's mouth, close beside the outline) still counts. The
catalog: no measure moves. Test:
CatalogTest's control (a bar's square end run into at both corners: two kinks, no zigzag; a spike at the square's
corner: a kink and a zigzag; controls: the exemption taken out, the bar reads two zigzags; the two-width reach taken out,
the corner spike reads none).

## 61. A neck a narrow island's axis reads narrower than the narrowest line never takes a count of loops (2026-11-18)

Amends 28.

**Context.** A narrow island's outer loop dipped toward the outline and back where a slit narrower than the outline's
sampling (75 microns) is cut into the island from its edge (a sliver of another part between two strips). Its medial
axis, from the triangulation of the samples, ran round the slit's inner corner through nodes a few tens of microns from
the outline, between wider junctions: a stretch one line wide by its width, shorter than the transition length. Decision
28's smoothing gave it its neighbors' count of two, so the outer loop ran over its ribs, each point at its place from
the outline but no further than the node, and was drawn onto the node.

**Decision.** A short stretch takes its neighbors' count, as before, except a count of loops (two lines or more) in a
neck that the axis reads narrower somewhere than the narrowest line (`plan.layer.walls.line.width.min`): a stretch the
axis leaves at two places or more, not an end. A loop's two sides cannot both lie in such a place, each at its place from
its own side; the stretch keeps its count, and the loop turns at its mouth, as at any place too narrow for it. A short
narrow end still takes the two lines beside it, a little narrower than the narrowest, so they turn round it. No number of
its own: the narrowest line is the bound.

**Rejected.** Leaving out a loop's point on a rib whose node lies nearer the outline than its place (as a corner's end
is): where hysteresis keeps two lines across a short dip a little narrower than they need, the loop's two sides are drawn
toward each other there by design, and without those points the loop would run straight across the dip, past the
outline. Sampling the outline finer near a narrow slit: a change to every island's axis for one reading of it.

**Consequences.** Only such islands change. The catalog and the regression cases: unchanged. Test:
NeckLoopTest (a band 2 by 1 mm with a slit 40 microns wide cut 150 microns into it, its inner corner carrying a 1 micron
step: the outer loop's nearest point to the outline 154 microns, nothing bare wider than the floor, no plastic outside;
control, the neck taking its neighbors' count: 16 microns, 34 microns of plastic outside; the test's own check seen to
fail with the rule taken out).

## 62. A narrow island's loop leaves out a run into a tip's end that reaches no further than a line's end overlap past its bead (2026-11-18)

Amends 28.

**Context.** Outer-line zigzags appeared as spikes in the loops of narrow islands, read one by one on the islands as the
walls hand them over. A narrow island's loop runs into a tip (decision 28: the tip's two sides at the narrowest width,
then out and back along the axis where the tip is narrower than the narrowest line), and where the tip ends within the
loop's bead beside it, the run goes tens of microns out and back, its bead reaching past the loop's by less than an
interior line's end overlap of its width, while the loop goes on past the tip, turning less than 60 degrees over a line
width either side. A sliver's center line of the walls can spike the same way near its end: a stub at a junction
(decisions 33 and 57), left with those.

**Decision.** A loop's run of points on the axis of a tip it runs into (the tip's place narrower than the narrowest
line) is left out where every point of it lies within the bead of the loop's point beside it, the nearer of the two,
but for `plan.layer.infill.wall_overlap` of its own width (no further past it than an interior line's end reaches into
the walls, the bound a junction's third line and a middle line's end give way by), and the loop turns no more than 60
degrees from the way it runs in to the way it runs out, over a line width each. Where it turns more, it turns a corner
there (a square end two lines wide turns a right angle within a line width), and its run into the corner fills the
outside of its turn, as decision 28 meant (decision 60 found those to be no zigzag). 60 degrees is plymeld's choice, the
square-end bound of decision 60's measure; read across the runs' joins (a tip's end lies where one run of the loop ends
and the next begins).

**Rejected.** The end overlap alone, every run within it left out: the square end's corners of a band 0.6 mm wide were
dropped too (corners the loop turns). Reading the loop's turn at the run's two neighbors
only, without the line width (reasoned, not tried): a loop can turn more than 60 degrees between the points beside its
run while going on past the tip, and would keep its spike.

**Consequences.** Such spikes go; nothing else moves. The catalog and the regression cases: unchanged. Test: TipRunInTest (a band 2 by 0.7 mm tapering over 0.6 mm to a blunt end 0.24 mm wide:
no zigzag, nothing bare wider than the floor; control, the run laid: one zigzag; the test seen to fail with the rule
taken out; a band 0.6 mm wide keeps its runs into its square end's corners, seen to lose them with the turn's bound
taken out).

## 63. A small thin area keeps its own two longest forks; a narrow island's stub at a junction is left out (2026-11-18)

Amends 28, 33 and 36.

**Context.** Most of the remaining outer-line zigzags were one thing: a short dead end at a junction that the line ran
out along and back, tens of microns, in the walls' center lines (in small cells, and in narrow islands) and in a narrow
island's middle beads.
- The walls (decision 33): where a round of pruning would leave a small area less of its skeleton than its widest line,
  the two longest of the forks that round cut stayed. In a cell about half a millimeter across (JunctionStubTest's),
  those were a short trunk whose own corner
  forks went in an earlier round, beside two longer forks that stay anyway: the line ran down the trunk and back.
- The beads (decision 28, step 6): a piece from a middle line's junction to a dead end was joined as any end, closest
  first: it joined one of the other pieces there, and the third piece's end then joined its dead end, so the line ran out
  along it and back.

**Decision.**
- A small area keeps its own two longest forks (of all its forks with a dead end), not the two longest of those cut.
- A narrow island's piece is a stub at a junction where one end lies where two or more other pieces end and the other on
  no other piece, within the joins' reach, its bead within the junction's (the widest of the others' ends there) but for
  `plan.layer.infill.wall_overlap` of its own width at every point (the bound a junction's third line gives way by,
  decision 33), and its side of the axis reaching no further past the junction's bead than the narrowest place a line is
  laid in (decision 31's floor, read on the axis's nodes beyond its dead end as decision 33's pruning reads a fork's
  pocket). A stub is left out, not joined; at a junction the shortest go while two of its ends stay.
- Decision 36's rule for a dot beside another part reads each line as it was joined with the stubs left out of it
  (`CenterLine.withStubs`, carried through every change made to the line after: its ends reaching into the walls, its
  simplification). The rule's bounds were set on those lines: without its stub a short line it kept laid becomes a dot
  (a V-shaped line on a ridge's dipped crest beside a second part, 0.4 mm long, left a hole when left out). This is a known
  limitation, kept for that calibration, and may be revisited. The paths' layer cache reads those lines too.
- Beads' joins no longer mark a piece closed in place when it joins round on itself (the pieces are joined twice, with
  the stubs and without); the line still closes on its first point.

**Rejected.**
- Cutting the walls' stub where its ends join (decision 33's give-way): the line through the junction gave way to the
  stub first (a catalog model's finger lost a 0.22 mm line).
- Leaving out every narrow island's stub whose bead lies within the junction's, with no reading of the pocket beyond it:
  a middle bead's run into a corner arm went too (an island's widest bare spot grew), and more islands fell back to their
  walls.
- Reading the dot rule on the line as laid: the ridge's crest left bare. On the span of its medial axis instead: the
  crest faults where the line is curved; read as the extent of the axis's discs, many more dots laid, with more visible
  restarts and a new spot laid twice.
- One reading of covered ground for both the walls' bands and IslandCheck (below), either by moving the walls' band half
  a flank toward the loop (small cells stayed bare by IslandCheck, and the catalog's wall reading of one model grew
  worse: doubled 0.95 to 1.06 mm², outside 0.19 to 0.24 mm²), or by IslandCheck reading a line at its full width (the
  narrow islands decided under it opened a hole 0.30 mm wide in the Benchy, which the pre-print check refused).

**Consequences.** Most such zigzags go (left: a loop turning across a tab a little wider than a line, and beads stubs
whose pocket reaches past the floor); planning time as before. The catalog: zigzags fewer (an exposed wedge 1 to 0, a finger inside a second part 15 to 0, a dipped ridge 5 to 0, one
beside a second part 6 to 1), lines through small areas laid as one where a trunk and a fragment were (fewer paths), no
check, laid-twice or wall-reading measure moved. The regression cases: the Benchy's and the test plate's short corner
lines follow the area's two longest forks (most 0.05 to 0.6 mm shorter); the Benchy passes the check, laid twice as
before, filament 4022 to 4021 mm.

Open inconsistency: IslandCheck reads a line narrower than the pre-print check's hole rule (HoleCheck) and the catalog's
wall reading (WallCoverage) do, its bead less half its rounded flanks a side against their full width. By IslandCheck
alone the walls can leave small cells bare wider than the floor where WallCoverage reads nothing wider than the floor and
HoleCheck no hole. Those slivers are accepted for now.

Tests: JunctionStubTest (a cell 0.52 by 0.58 mm between walls, laid by its center line; an L of a strip 0.34 mm wide with
a stub 0.1 mm long at its corner, laid by its beads: no line turning back, nothing bare wider than the floor, each
line's `withStubs` turning back where the stub was; controls, each rule off, lay the stub out and back; the test seen to
fail with each rule taken out); ThinRidgeTest seen to fail with the dot rule reading the line without its stubs.

## 64. A ring of a concentric-inside-out surface runs on past its arc along a wall, narrowed to the ground left (2026-11-19)

**Context.** A top in round rings (`concentric-inside-out`) printed a dashed slit along its edge. Each circle is cut
where its center leaves the area a line's center may lie in (bead contact with the walls, then the line-end overlap,
decision 54), and where the walls run nearly along the rings (an oval's sides and ends, a cylinder's edge) the arc inside
the last one cut was left as the line nearest the wall: between its bead and the wall lay a sawtooth of wedges, each from
nothing to nearly a spacing wide, that no line covered. On a quarter of the catalog's oval (24 by 14 mm, its top in
rings), the top layer read 0.298 mm² bare beside the walls, the widest spot 0.120 mm (RingTopTest's reading of that
code). The pre-print check passed it (its hole rule leaves out ground a surface line borders, decision 30).

**Decision.** Each circle runs on past where its arc ends, its line narrowed to its own bead's cross-section (taken
across the circle) within the ground a line may lay plastic on (the area grown by the line's reach past the walls,
`Planner.reachUm`, less the slicing tolerance, the wall known no closer), its center moved to that part's middle: the
circle's bead with what lies past the walls' reach shaved off, so it lays nothing over the ring inside it beyond what two
neighboring lines share. A narrower line reaches into the wall the line-end overlap's share of its own width
(`plan.layer.infill.wall_overlap`, as the walls' narrow lines and the laid-twice rule read it). It runs on while that is
at least half a line (the hatch's own bound for slivers), and where the ground is narrower than half a line by no more
than half a line's end overlap, at half a line reaching over the ring inside it by the difference, as a line end reaches
into what it meets. Where it runs round to its next arc the two are one line; round the whole circle, the circle is
whole (and is joined with the rings beside it into one path, as whole rings are); where its band reaches the ground with no arc of its circle
there (past an oval's tip), it is a piece of its own. A free end is narrowed until its round end reaches past that ground
by no more than the slicing tolerance, the points before it no wider than the next by more than twice the tolerance (the
file lays a move at its ends' mean width); points are taken a quarter of a line apart, more where the width changes
faster (at most 16 between two, a work bound). Where a circle crosses the wall steeply its round end already fits and the
arc ends as before, as a hatch line's. plymeld's choices: the quarter-line step and the 16-point bound (work bounds, not
print values); half a line is the planner's sliver bound, the overlap and tolerance are settings.

**Rejected.** A loop round the surface's edge, the circles laid against it: the same wedges, one line in. Filling the
wedges afterward with lines of their own: a short line per wedge (hundreds on a large top), each a start and a stop on the
top. Running each cut circle on along the wall at its full width: up to a whole line laid over the ring inside it where
the two come close. Reaching a narrowed line as far into the wall as the full line (its end overlap of the full width):
the catalog's oval read specks of plastic laid twice all along its walls by the measure that reads the overlap of each
line's own width. Narrowing to the tool's narrowest line (`plan.layer.walls.line.width.min`, three quarters of the bore
as a stand-in) instead of half a line: it stops each run where the wedge is still about 0.19 mm wide with 0.44 mm lines (computed
from the bead model, not measured), and that setting is the variable-width walls'. Fitting arcs to a path's runs of one width in the writer (so a
narrowed ring keeps its arcs): a change to every variable-width wall's file, outside this fix.

**Consequences.** A path with a narrowed stretch is written as straight moves, not fitted to arcs (the writer fits only a
path of one width); a run of whole rings that a narrowed ring joins is too, so the file grows. Line patterns leave the
same wedge where their lines run nearly along a wall: not changed here (decision 129 fills it). The regression cases: unchanged (none lays this pattern). The catalog: a new model, an oval 24 by 14 mm
with its top in rings (its top layer read by the walls' measure on 0.02 mm cells: the whole oval on the walls' 5-micron
cells ran the catalog out of memory); no other measure moves. Tests: RingTopTest (a quarter of the catalog's oval, its
top layer by WallCoverage against the model's cut: 0.087 mm² uncovered, hairlines where beads meet, the widest 0.020 mm,
within 0.15 mm² and a quarter line; control, its narrowed moves left out: 0.293 mm², the widest 0.120 mm, as the code
before read 0.298 mm² and 0.120 mm; plastic laid twice no more than the control's but for hairlines; the check passes
with nothing laid twice; the test seen to fail on the code before); SurfaceFillTest (circles on an oval with a square hole
run on beside both, each narrowed point's cross-section within the reach, none narrower than half a line; control,
without the reach: none narrowed).

## 65. `plymeld render` draws any g-code, its options held to seven rules (2026-11-19)

**Context.** Every picture of a g-code was a test's or a calibration plate's (`render-plate`, the techniques' sample
toolpaths, the check's failure pictures), each with its own reader, scale, and words. Looking at a layer, a spot a check
message names, or a feature of any file meant writing code. A general command needs options a stranger can read without
the code beside them.

**Decision.** `plymeld render FILE.gcode` draws what a file lays down, from the file alone: no slicing, no printer, any
file, plymeld's or not. Its options follow seven rules. (1) One option, one meaning: no option takes two kinds of value, and no
value has a language beyond a list, a range (`A..B`), or a point (`X,Y`). (2) The name says what the number is: a layer
number and a height never share an option (`--layer` against `--layer-at-z`, as `slice` has `--pause-at-layer` and
`--pause-at-z`). (3) Three families told apart by their first word: a view option makes a picture (`--layer...`), an
`--only-...` option chooses lines, everything else styles or frames every picture of the run. (4) Order never matters.
(5) Nothing is silently ignored: an option that applies to no picture asked for is refused, naming it and what it needs,
and two that cannot both hold are refused, naming both; a default the file cannot honor falls back and says so (a file
naming no features is drawn in one color, with a note), where the same value asked for explicitly is refused. (6) Units
and numbering are fixed and in the help: lengths in mm (a bare number or `5mm`), the first layer 1, tools by the file's
own numbers. (7) Every caption states exactly what was drawn: the layer and its height and thickness, the side it is
seen from, the scale, the frame, and how lines are drawn, colored, chosen, and marked.

A line is as wide as the plastic it lays: the bead model's cross-section (one definition, `plymeld.program.Bead`, which
the techniques' sample pictures now use too) from the filament the move feeds, on its declared height or its layer's
thickness. The default scale sets the closest lines in view at least 3 px apart (beads side by side at the bead model's
spacing, leaving out a move that lays less than half its path's declared width and then the narrowest 1 % of the length
laid in view: a scarf's ramp or a line's tapered end, which lie on or into a line rather than beside it), the drawing between 1000 and 4096 px on its longer side; where 3 px cannot be
had, each feature's area is drawn as a flat region with a darker outline and the run names the `--span` at which the
lines would resolve; `--allow-unresolved-lines` draws them anyway. Such a picture at the default scale is at most 2048
px on its longer side (plymeld's choice, half the largest drawing's): a region and its outline read at that size, and
the largest size drew four times the pixels for nothing finer (a whole-print 3D view's command took about two thirds of
the time at 2048 px); a scale given (`--px-per-mm`, `--picture-size`) or `--allow-unresolved-lines` keeps its own size, and a
picture seen from the side whose layers alone are too thin to resolve is made no larger either. Consecutive moves of one color turning
less than 60 degrees are drawn as one stroke, its edge darker and drawn round the stroke as a whole, so neighbors (a
fill's next pass, a stroke of its own) read apart at their true width; in flat regions each bead is widened by a pixel
and a half, so lines too close to show close up into one area rather than a pattern of gaps. Arcs are chorded through the
check's own arc code (`ModelCheck.arcChords`) to within half a micron of the curve. The file is streamed: read once
to index its layers (each layer's byte offset and the reader's state there), then each picture reads only the layers it
draws. A
file plymeld wrote gives its filaments' colors and diameters from its source block. Pictures go to `<file>.render/` (the
file's name without `.gcode`), one file a view named from it (`layer-0060.png`); PNG by default, SVG on request, from
the same drawing code.

**Rejected.** Growing `render-plate` into the general command: its pictures are built for one plate's layout (a front
by temperature, an isometric labeled from the plate's page); it stays as it is and may become views of `render` later.
One `--view` option with a small language (`--view layer:60`, `--view cut:y=110`): every view's values in one string,
read by rules a stranger has to learn. Accepting a layer or a height in one option (`--layer 60` or `--layer 12.4mm`):
a number alone could be either. A fixed scale or picture size: a large part's layer drawn too coarse for its lines to
read, aliased into patterns that look like defects. Drawing lines at a share of their width so neighbors read apart (the
sample pictures' way): the gaps shown are not in the print; a darker edge keeps the true width. The strict minimum
spacing for the scale: a scarf's ramp, laid on the wall at nearly no width, asked for 800 px per mm on a 30 mm part.
Reading the whole file into memory: a file of hundreds of megabytes would need gigabytes for its moves.

A cut draws each line crossing its plane as its bead's cross-section where the plane meets it: the bead model's section
swept along the line and cut by the plane (an affine image of the section, so a line crossing at a slant is drawn as
wide as the plane meets it); a line meeting the plane at less than 3 degrees runs along it and is drawn only within
`--cut-depth`, from the side. A cut seen from the side has its heights stretched so the thinnest layer crossed is at
least 3 px tall (the factor in the caption); a level cut (`--cut-z`) is seen from above, each bead whose height range it
crosses drawn as wide as the bead is at that height, whichever layer laid it. A cut seen from the side reads every
layer it may cross, in pieces of 8 layers on the processors available, put together in print order: the moves one
reading gives, the picture the same bytes on any number of threads.

The outside (`--outside`) and 3D (`--3d`) views are orthographic and drawn into a depth buffer: every chosen move a
round bead swept along it (as wide as its plastic, as tall as its layer, stretched as the heights are), the nearest kept
at each pixel and shaded as a tube, the file read a run of 64 layers at a time; where the lines cannot be resolved, flat
colors with an outline at every change of color and every step in depth of more than 1 mm. Each pixel shows the
nearest bead, and of beads at exactly the same depth the one printed first, so the picture does not depend on the order
the beads are drawn in. They are drawn nearest first where print order allows it: seen from above, in exactly the
reverse of print order (the top layers first), from below in print order; a coarse map of 16 px tiles holds each tile's
farthest depth drawn, and a bead behind the whole of a tile (its middle line's nearest depth over the stretch beside the
tile, less its bulge) passes the tile over without reading its pixels. Seen level from a side, print order is not
nearest first and no tile is passed over: working out a tile's farthest depth again after every bead cost more than it
saved (an outside view from the front took three times as long). The work is shared out over the processors available:
the file is read in pieces of 8 layers, 8 pieces at once (each from its own offset through the index, so 64 layers are
in memory at a time as before, and the pieces are the same whatever the number of threads), and each batch's beads are
drawn by bands of 16 rows (one tile) at once, every band drawing the beads that reach it in the same order; a pixel belongs to one
band, which draws into it in the order a single thread would, so the picture is the same bytes on any number of threads
(no option sets the number: plymeld has none for such work, and the result does not depend on it). Rejected: a buffer
for each thread merged by depth at the end, a whole picture's buffers again for every thread, which a 256 MB heap does
not hold at 18 threads. The first pass a whole-print view needs (the extent it draws as it sees it, the gradient's
range, the closest lines' spacing and the thinnest layer) is made in the index's own reading, so the file is read once
before it is drawn rather than twice. The index reads before it knows all the file states, so those sums are made on
what is known at each move and kept only where that held to the end; the view reads the file again for its first pass
where a filament diameter is stated after moves of its tool (a settings block at the file's
end), where a layer's thickness changed while it was read (a height declared after moves that declare none), where a
layer counted from is one the view does not read (`--z-range` against a layer's own heights), or for a tool numbered 64
or more. A bead that runs at least 4 brush widths across and up is drawn along each row's span, the columns its stadium
(the brush swept along the move) reaches on that row worked out exactly, one more each side, and only those pixels
tested, not its whole bounding box, which is mostly empty; a shorter or level bead takes whole rows of its box, which
cost less than its spans (plymeld's choice of 4: spans for every bead drew a small print's 3D view slower, and a large
file's faster). A row of tiles the bead is hidden in all through is passed over before its spans are worked
out. The shading is kept in 256 steps a pixel (a byte, so a
whole-print picture's buffers stay under 11 bytes a pixel); against the floating shade it replaced, a shaded pixel's
channel moves by at most one level (the step is 1/510 of the bulge, a quarter of a level at most before rounding), and
flat pictures are unchanged. `--compare-with` draws the
other file with the same options, both in the frame that holds the two at the finer scale, and compares them pixel by
pixel (alike within 24 levels a channel, for an edge's smoothing).

`--mark-bare` and `--mark-laid-twice` are the pre-print check's own readings, not a second measure: ModelCheck.marks runs
the check's layer reading (the bare-outline, hole, and laid-twice rules) on the layers drawn, with the settings the check
reads for the object (resolved from the file's source block and the model, planned again with every decision locked as
`slice --from` does). Both need the model (`--outline-of`): the bare rules read its cross-section, and the settings the
check reads are the object's. A file of one object on flat layers only: the check reads a plate's objects and a curved
band each in its own frame, not built here yet, and refused. `--outline-of` cuts the model's triangles by the picture's
plane; a file without a source block takes the model as its file places it, and says so.

**Consequences.** Every view, framing, choosing lines, coloring, marks, the model's outline and the check's measures,
the sheet, PNG and SVG are built. `--only-part` is refused for every file plymeld reads today: none names its parts. `render-plate`
and its pictures are unchanged; the techniques' sample pictures are unchanged (the bead width they read is the same
number by the same formula). Tests on synthetic g-code only: RenderLayerTest (lines where they lie and nowhere else,
control: a line left out; widths from the plastic, control: as declared; arcs against the same path in 4000 short lines,
fewer than 0.1 % of pixels differing, control: a half circle, and the test seen to fail with the arc reader taken out;
the lines `--only-object` chooses; the legibility rule's regions and `--span`; a file that marks no layers and names
nothing; `--layer-at-z`; the sheet; the same bytes for the same options, PNG and SVG), RenderRefusalTest (every refusal,
naming its options; control: each option accepted where it applies), RenderCutTest (a cut through a box of two walls
shows four bead sections a layer at the walls' places, three layers tall, control: one wall, two sections; the side
each cut is seen from, control: a line drawn the other way; a level cut meets a lowered line of the layer above,
control: a higher cut does not meet the layer below; `--cut-depth`; the cut options' refusals), RenderSolidTest (the
outside from the front shows the front wall's tool, control: from the back the other; from the top the top layer, and 3D
from straight above draws the same, control: from the front-left above it does not; `--compare-with` marks the line two
files differ by, control: a file against itself differs nowhere; the refusals), RenderMarksTest (on the generated hole
block sliced with the sample config: the model's outline along the block's sides, control: none without
`--outline-of`; a wall move laid again marked laid twice and one left out marked bare, control: the file as sliced marks
neither; the refusals), RenderSolidBytesTest (eight whole-print views of a synthetic print, PNG and SVG, the same bytes
as recorded from the plain one-pass depth buffer; seen to fail with the tie rule for beads at the same depth taken out;
five views and a cut of a 40-layer print, and of the same print marking no layers, the same bytes on 1, 3, and 8
threads, seen to fail with the pieces used out of order on several threads, for the views and for the cut), IndexSurveyTest (the first pass made in the index's reading is the view's own pass, bit for bit, for
every coloring, both line widths, lines chosen and kept, several views, and a file marking no layers, seen to fail with
the part fan taken at double precision; a diameter stated at the end and a height declared late give none, control: the
same print stating them first gives one), CapsuleSpanTest (4000 random beads, of no length, under a pixel, off the
picture, steep, shallow, and long, and 300 heaps of them with beads at the same depth: the same pixels and values as
the bounding-box routine drawn in print order, drawn in print order, in reverse, with tiles passed over, and by bands;
seen to fail with one round end left out of the span; control: in reverse without the same-depth rule, two beads at
one depth differ), RenderLargeTest (a slow suite: 2500 layers, 15 MB, drawn in 3D in a JVM of its own with a 64 MB
heap within 30 s, 1.5 s measured; control: a 24 MB heap runs out).

## 66. A line between two walls meets a third across its way as a line meets a wall; a loop widens only beside its slit; an outer wall shares no slit (2026-11-20)

A fix to two rules that the code fell short of: decision 26's (a center line's end against a loop reaches into it by
`plan.layer.infill.wall_overlap` of its width past bead contact) and decision 34's (two loops share a slit too narrow
for a line, each half of it wider where it lies).

**Context.** Where a part of another filament lies buried just behind a face, the area in front of it can be too narrow
for all its walls: about three lines across holds the face's outer wall, the buried part's (the area's hole), and a
center line between them, while the face's inner walls turn away from the face at each end of the part and run behind
it. The center line ran on toward that turn and stopped at bead contact: Walls.reachInto read the band nearest its end,
which is the outer walls' beside it, found it not ahead, and left the end as it was. Its round end, the turn, and the two
outer walls closed in a pocket behind the outer wall at each end of the part, on every layer it spans (0.13 to 0.15 mm
across by IslandCheck's measure on BuriedPartFaceTest's section, under the pre-print check's hole floor). shareSlits read
that pocket as a slit beside the face's outer wall and widened the wall there; along an edge it kept only the edge's
start and the points beside the slit, so the widening ran from the start of the face's long edge to the pocket at its
far end: the face's outer wall laid wider (up to 0.045 mm) and further in (up to 0.023 mm), slanting along the whole
face on every layer the part spans, with a step at its end, and back to its place on the layers above and below.

**Decision.**
- Where the band nearest a center line's end lies beside it, and a band lies within the same reach (half its width and
  the skeleton's sampling) straight out from each side of the end (a line between two walls), the end reads straight on
  along its own way: a band whose edge that way crosses within that reach, entering the band and within 60 deg of head
  on, is the wall it ends against, and it reaches in by the same overlap as against a wall ahead. A side wall the line
  runs along, or one closing in on it at a slant (a line thinning out between two walls), is not crossed so, and such an
  end stays as it was; so does the end of a line along the outline (the outer line of a narrow tip), with a wall on one
  side only. Only in an island wide enough for its walls somewhere: a narrow island's walls (decision 28) stay as they
  were, so its beads are judged against the same walls as before.
- Along a loop's edge, shareSlits keeps the last point read before a slit as well as the first after it: the loop widens
  and moves over one step (the skeleton's sampling) where a slit begins and ends, and keeps its place and width elsewhere.
- An outer wall is never widened or moved for a slit (amends 34). The outer wall is the level-0 loop, the wall seen from
  outside: round the outline's outer edge and round each of its holes alike (a hole's surface is seen through the hole),
  a narrow island's outer loop laid by its beads included (its widths are its own construction's, never a slit's). It
  keeps the width and place the walls gave it along a face, whatever lies behind it. An inner loop beside a slit whose
  line across is an outer wall takes the whole slit (all of it wider, half of it nearer, its other edge in place, within
  `plan.layer.walls.line.width.max` and its own facing stretch as before); two inner loops share one half each as before.
  What the inner lines cannot take stays a slit inside the part, and the pre-print check's hole rule judges it: where only
  outer walls cross an area (a web about two lines wide between a hole and the side), the whole slit between them.
- The catalog's wall reading measures the shift between layers only at the points inside its window (a long move reaching
  out of a fixed window was read out to its far end, against the other layer's moves inside the window: a move one layer
  ends at a point the other runs straight through read as a shift of millimeters).

**Rejected.** Joining the center line into the inner loop it meets as one path (the line a chord of the loop, laid as
one path from one end of the part to the other): the walls keep loops and open lines apart (seams, order, scarf), and
the line's end reaching into the loop covers the pocket. Laying the line in front of the part at the inner wall's place
and width so the line behind the outer wall does not change where the part begins: the narrow area's leftover then
holds a slit between it and the buried part's wall (about 0.03 mm at three lines across), which only that wall could
take; the center line's face-side edge already lies where the inner wall's did (within 0.01 mm), its far side
taking the rest. Spreading a shared slit's widening over `plan.layer.walls.transition_length`: started before the slit,
the loop overlaps its neighbor where there is no slit; started inside it, it leaves the slit's ends bare.

**Consequences.** BuriedPartFaceTest (the catalog's plate behind a leaning face, its section on a layer below the plate
and one through it): the face's outer wall straight and even through the part's ends and between the two layers (no
change of its distance from the face or its width between points or layers, against 0.023 and 0.045 mm with both rules
as before, the control); along the face's middle 6 mm, beside a slit at the edge's end, unchanged against 0.020 and
0.040 mm without the point before the slit (control); the widest uncovered spot in front of each end of the part 0.085
and 0.067 mm, against 0.150 and 0.127 mm reaching in only where the nearest band is ahead (control). The pre-print
check's hole rule is unchanged: the pocket was narrower than its floor, a spot a line could not have been laid in. The
catalog: more center lines reach into the walls they meet (inner walls a few tenths of a millimeter longer a layer on the
ridges, webs, lens, round posts, sliver tips, and inlay); the web 2.2 mm's widest uncovered spot 0.045 to 0.014 mm, the web
1.0 mm's plastic laid twice 1.16 to 0.79 mm²; loops widen only beside their slits (a little less filament on the
buried fin, exposed wedge, speck, finger, and ridges). Where line ends moved, paths are ordered differently: the web
2.2 mm has one more retraction on most layers (87 to 98) and 1.7 s more, the steep and pointed ridges one more each,
the inlay two fewer, the web 1.0 mm four fewer. Read on along its way in a narrow island too, a line made that island's
walls measure better than its beads on the wedge's first layer, which then kept walls that leave its tip's outline bare
(the pre-print check refused it): hence only in wide islands. The outer wall's rule: BuriedPartFaceTest's face wall with
the pocket left behind it (line ends as before) keeps one width and one distance from the face exactly, against 0.023
and 0.045 mm with the outer wall sharing (control); the web 1.0 mm's two outer walls leave its slit (widest uncovered
0.020 to 0.120 mm, nothing wider than the floor, no problem from the pre-print check; plastic outside 0.165 to 0.097 mm²
and laid twice 0.79 to 0.64 mm²), held now to the floor as the web 1.6 mm is; the 1.6 and 2.2 mm webs and decision 34's
lens pass as before. Outer walls that took a share are laid at their own width: a little less filament on the finger,
inlay, ridges, speck, and webs; the sliver tips' outer wall keeps the points its outline's offset gives it closer than the
slicing tolerance (26 moves; a loop that shared a slit was rebuilt and simplified to the tolerance, which merged them),
and its predicted time is 4 s longer; the wobbly ridge beside a second part has six more such moves on its outer wall.
Seams moved with the outer walls' points: seam scar lower on the webs and dipped ridges, the dipped ridge beside a second
part's jogs 0.4 mm longer in all; the speck model two more retractions. Still open: the line behind the face's outer wall
changes from an inner wall to the narrow area's center line where a buried part begins (its face-side edge in place,
its middle about 0.02 mm further in, 0.03 mm wider); a shared slit's widening still changes width over one step. The
buried part's underside is not a surface of the object (the regions are classified against the whole object, all its
parts together), so the shell rules put no solid layers under it and none as its bottom: its first layer and the first
filament's lines beside it lie over the sparse infill below, as the interior of a part of one filament does.

## 67. Every executable the release ships runs every command before the draft; the command line carries traced metadata (2026-11-20)

**Context.** The tests run on the JVM, and the release ships the command line and the window as GraalVM native images.
A native image reaches what its analysis cannot see (the JDK's imaging, AWT, whose libraries call back into Java through
JNI; reflection; resources) only through reachability metadata. Without it, a command that draws with AWT (`render`,
`render-plate`, `layers --png`, the calibration pages, the pre-print check's pictures) stops in a native image as AWT's
library loads; a test on the JVM cannot see that, only a run of the built executable can.

**Decision.** The command line carries metadata traced by GraalVM's agent over a run of every command
(`plymeld-cli/src/main/resources/META-INF/native-image`, in its jar, so native-image reads it on both platforms;
`tools/native-smoke.sh trace`, with and without a display, leaving out what the terminal library and JNA reach on the
JVM, since in a native image the terminal library picks its own interface; in a home with no font cache, so the
system's fontconfig is asked through JNI). As the window does, the command line takes its own folder as java.home, and
the folder holds a `lib/` (with the JDK's `fontconfig.bfc` where the JDK has one): the JDK's fonts read java.home, and on
Linux ask fontconfig only when its `lib/` is there. `tools/native-smoke.sh check` runs every
command with a built executable, each held to its exit status and to what proves its work ran, a command that needs a
printer, a terminal, or a release feed held to its refusal without one. CI runs it on every pull request with the native
command line it builds; the release runs it on every executable it packages, on Linux (the tar's command line, the
AppImage's command line and window) and on Windows (the package's command line and window), and creates the draft only
after both platforms pass. `NativeSmokeCoverageTest` holds the smoke run to the command tree, with a not-yet ledger
for a command that cannot run there.

**Rejected.** Hand-written metadata for AWT: it covers what someone thought of, and the agent records what a run
reaches. A check of the picture-writing commands alone: the same gap can open on any library a command reaches (a
protocol, a parser, a terminal), and the cost of running every command is minutes. Building the window natively in CI
as well: it takes most of a runner's memory and much longer than the command line; the release runs it on both
platforms before any draft. Creating the draft first and running the checks after: a failed check would leave a draft
holding packages that were never checked.

**Consequences.** A pull request waits for a native build of the command line beside the tests. A release waits for
both platforms' checks before its draft exists, and the draft gets every package at once. A change that reaches
something new natively traces again and commits the metadata's diff. Windows' own imaging library is checked by the
Windows run, not traced: a gap there fails the release, to be traced on Windows.

## 68. A bridged area hanging off one side is laid outward from its supported edge; the check reports a bridge line held at neither end (2026-11-20)

**Context.** Where undersides are laid as bridges (`plan.faces.under.technique = "as_laid"`), a flat layer's area over
air that hangs off one side (joined to printed material along one edge, nothing under it) was bridged across itself.
The bridge direction scores each angle, every 5 degrees, by the share of line length landing on the layer below at both
ends (probed one line width past each end). A bridge's region reaches two line widths into the material around it, to
anchor its lines; over an area hanging off one side, no line over air lands on printed material at both ends at any
angle, so the only lines scoring were those lying on that anchor strip, over printed material, along the supported
edge. The edge's direction won: every such area got it, areas hanging off one edge at different angles alike, and
their lines across them rested on nothing at either end. The pre-print check had no rule for bridge lines and passed
the file.

**Decision.** The bridge direction of an area over air, where the layer's undersides are laid as bridges (as laid, or a
layer outside the wave overhangs' heights, `plan.faces.under.from` and `.to`), is chosen per area as before, by the
share anchored at both ends, unless no line over air (its middle not on the layer below) lands on printed material at
both ends at any angle while some lands on it at one end: then it is the angle with the largest share of its lines over
air anchored at one end at least, ties to the shortest longest line, the existing tie rule. Each area hanging off one
side is laid outward from its own supported edge. It needs no number beyond the score's own (the probe of one line
width, the 5 degree step). A span, where some line over air is anchored at both ends, keeps the score by both ends; an
area with nothing under it at any end keeps it too. The pre-print check finds a bridge line over air (a straight run of
a bridge's moves longer than three line widths, the planner linking lines no further apart than three spacings, so a
link along an edge is never one; over air where the model's cut below the layer is neither under its middle nor within
half its width and the tolerance of it, so a line beside a step, its bead on the step's edge, is not) when nothing holds
either end: an end is held where the model's cut below the layer (within the same reach), or a support line in a layer
below with no surface of the model between them (a ray down the mesh), lies under it or one line width past it. It is
reported, not refused, as decision 48's rule is: a warning line of the slice names the layer, the count and length of
such lines, and where the longest lies, with a picture of the layer. A move read in warped space (a curved layer, a
lifted bridge) is not judged: the cut below a warped layer is not what lies under it.

**Rejected.** The outward rule for every bridge over air, the wave overhangs' leftovers included: the default
technique's output stays as it is; what the waves leave to bridges (a sliver hanging off one side narrower than the
neck the fronts cross, a piece with no anchor) is a question of its own. A fixed fallback angle, or the direction
square to the supported edge: an arm leaving an edge at a slant laid square to the edge starts most lines on its side,
over air; the one-end share finds the arm's own direction. Refusing the file: the planner still lays such lines where
the plan accepts them or leaves them by another rule, each a cause of its own (Consequences), and the test suite slices
several; refused, those plans could not be printed at all, and a user who locked support off over an area has already
been warned it prints over air. Counting any support under an end however far below: support under a lower part of the
model, with that part between, holds that part, not the line.

**Consequences.** An as-laid underside hanging off one side gets lines landing on what is printed at one end; nothing
is held up at the other, and the area still needs support or wave overhangs to print well (the search requires support
under such a cantilever where support is decided per overhang). The check reads support's lines for this (only the
model's were read before). Open, each a planner cause the rule reports:
- with the pose locked and one way of laying the object at one layer height, the decision measures nothing, and
  support decided per overhang is not surveyed: no support is chosen and no cantilever is said;
- a plan file's support spots lock support to those spots alone: a re-plan keeping one of two chosen spots leaves the
  other overhang, a cantilever, without support, and says nothing;
- a region whose support is kept off (`support = "never"`), and support locked off: what only support lays prints over
  air (the plan warns of the second);
- a sliver hanging off one side that the wave overhangs leave to bridges, laid along itself;
- a branching area (arms over air joined to each other away from the supported edge) takes one direction for the whole
  area: an arm joined only to other arms over air has no line landing on printed material at either end at any angle,
  and could be anchored only on lines laid before it in the same layer, which the bridge's lines are not ordered for.
Tests: BridgesTest (three arms at 45, 90, and 135 degrees off a bar laid along themselves, seen at 0 degrees each
before; outward off, 0 degrees as before; spans bridged across, either way), HeldBridgeCheckTest (bridge lines across an
arm found and not among the problems; controls: along it from the bar, a line beside the bar with its bead on the
bar's edge, over support one layer of gap down, and links shorter than three widths, none found; the line beside the
bar 1 mm further out, a line ending beside a ledge of the model in its own layer that is itself over air, and support
under a plate of the model below the arm, found), CantileverBridgeTest (the arms sliced as laid with support off: each
arm's lines along it, nothing reported, seen at 0 degrees each before; a span bridged across; a slab held only from
above reported, with support unset and locked off).

## 69. An overhang region standing on the bed is read for hanging off one side at each level face of it higher up (2026-11-20)

**Context.** Support decided per overhang requires support under a cantilever: an overhang region whose layer reaches
over air past a line width, anchored on one side only (the Cantilever rule), whatever the weights. The faces needing
support are clustered where they share a vertex, and the rule read each region at its lowest layer only, skipping a
region whose lowest layer lies on the bed. An underside too flat to hold itself up that rises from the bed (a ramp) and
leads into an underside level over air higher up (an arm reaching far out from where the ramp ends) is one region: read
on the bed, it was never read at all, and the level underside, however far it reached over air, was left to the weights,
which could leave it unheld. Separately, the plan's count of the overhang area support holds took each face's middle
from a sum of three single-precision coordinates, which rounds; a level face on the region's top (the box's own top,
from the same vertices) read up to a few tenths of a micron above the box, outside the spot under it, and was counted
unheld, in the plan's figure and in the droop the weights read.

**Decision.** A region whose lowest layer lies within the first layer (it stands on the bed, and that layer is not read)
is read at the lowest layer of each level face of it higher up (its faces whose three corners lie within a micron of one
height, the survey's own tolerance for one position), each reading the region's box from that height; it is a
cantilever where any reading is, and its words name the layer read. A region above the first layer is read at its
lowest layer, as before. No new number. A face's middle for the spot and region tests is summed in double precision.

**Rejected.** Reading every region at each of its level faces: a level face in the middle of a curved underside (a hull,
a cabin roof's edge) reads the stair-step of the slope around it, a little past a line width on layers near the thickest
(0.5 to 0.7 mm at 0.3 mm layers), as a cantilever; the search then rejected plans it had chosen for such models, and the
plan it chose instead laid a hole inside the walls the pre-print check refuses. Whether a stair-step a little past a
line width is a cantilever is the rule's own question, not this one's. Reading every layer of every region: a sloped
overhang's every layer steps out by the same amount, and a reading per layer per region multiplies the cuts of a pose
search. Splitting a region at a change of slope: the cluster is support's unit of choice (a spot holds a region whole),
and a region cut where the ramp meets the level underside would let the weights hold one and not the other. Widening
the box test's tolerance: the faces' middles would still be rounded, only hidden.

**Consequences.** A region rising from the bed into an underside level over air is supported whatever the weights, as
any overhang hanging off one side past a line width is; a sloped region with no level face is read as before (on the
bed, not at all), and a region above the first layer as before. Decisions can change for models with such regions, and
the held figures of plans whose level faces sit at heights a float holds only roughly rise to what support holds.
Open: an underside level over air higher up in a region that starts above the first layer, where its lowest layer reads
no cantilever, is still left to the weights. Tests: CantileverBridgeTest (a block, a ramp
whose underside rises from the bed to 5.06 mm, and an arm level at 5.06 mm reaching 30 mm out: with weights that would
rather pay no support, all 366.6 mm² needing support is held; on main none was; with the faces' middles summed as
floats, 126.6 mm²; control: the ramp alone, no level underside, is weighed and left unheld by those weights).

## 70. The window's program runs the command line's commands through the command line beside it and refuses what it does not know; an AppImage's updater runs from a copy outside it (2026-11-20)

**Context.** The AppImage starts one program, the window's (`plymeld-ui`); the command line (`plymeld`) is inside it,
beside the window's program, and nothing outside the AppImage reaches it. The window's program read only the options it
knew and opened the window for anything else, so a command given to the AppImage (`--version`, `slice`, `update`)
opened the window instead, and an argument it did not know was ignored. `plymeld update` has a path for an AppImage
install that only the command line inside the AppImage can take.

**Decision.** The window's program decides what its arguments ask before anything of the window starts. Velopack's
hooks come first. A first argument that is a command of the command tree (the names read off the tree, never a list
kept beside it) or `--version` runs the command line installed beside the window's program (`plymeld` in its folder;
`cli\plymeld.exe` under it on Windows) with the same arguments, standard input, output, and error, and the exit status
is the command line's. Where no command line is beside it (a development run), that is said in one line, exit status
1. `--help` or `-h` prints the command line's help, then the window's own options. The window's own options are a list
the program declares, each read through it, and a test holds the reads to the list; anything else (an option or a
word it does not know, an option missing its value) is refused in one line naming it, exit status 1, as the command
line refuses a usage error. A command run this way runs as the install's own command line, so `update` finds the
install as that command line does (the AppImage's layout and `$APPIMAGE`, which the child inherits); the window's
program that started it, a process running from the install that waits for it, is not counted among the other
processes holding the install, and the updater waits for the outermost such program to exit. An AppImage's updater
(`UpdateNix`) runs from a copy outside the AppImage, `updater/usr/bin/` beside the install's downloaded packages with
the install's `sq.version` (the updater finds its install from a `usr/bin/` folder holding it, and the AppImage from
`$APPIMAGE`): the AppImage's files are readable only while the AppImage runs, the updater outlives it, and run from
inside it the updater stopped as the AppImage exited, before replacing anything. Each install updates itself alone:
the AppImage's `update` leaves the command line's download as it was, and the download's leaves the AppImage.
`tools/native-smoke.sh check --window` holds the window's program to `--version`, a command, `--help`, `update`, and
refusing an unknown argument, on both platforms in the release.

**Rejected.** Running the command in the window's own process: the window's native image carries the window's
reachability metadata, not the command line's (decision 67), and `update` from inside the window's process is the
window's bar's, which stops the window. A second launcher in the AppImage, or packing the command line as Velopack's
main program: Velopack starts one main program, and that one must open the window from a desktop entry. Copying the
updater to a new temporary folder at each update: the copies would pile up; one place, replaced each time, does not.
Ignoring unknown arguments, as before: a mistyped command opened the window and said nothing. Exit status 2 for a
usage error: the command line uses 1.

**Consequences.** `./plymeld.AppImage <command>` is `plymeld <command>`. A positional argument is refused like any
unknown word: the window takes models by `-m`, and its desktop entry passes none. On Windows the window's program is
a windowed program, so a command's output shows where its output is redirected (a script, a pipe), not in an
interactive console; the installed `plymeld` is the command line there.

## 71. A Windows executable reads its arguments as typed; the command line's metadata is traced on both platforms, and every pull request runs every command on Windows (2026-11-27)

This extends decision 67, and replaces its Windows consequence (a gap in Windows' imaging found only by the release)
and its rejection of a native window build in CI, for Windows.

**Context.** native-image links a Windows executable with the C runtime's wildcard expansion (`setargv.obj`; the
option `EnableWildcardExpansion`, on by default): before `main` runs, an unquoted argument holding `*` or `?` is
replaced by the files it matches. plymeld expands its own globs (`-cf`, `-m`), so in cmd or PowerShell
`-cf config\0*.toml` reached it as the first match and the rest as extra words, refused; through the window's program
the same, since it hands its arguments on as it got them. And the JDK's imaging on Windows reaches JNI members its
Linux code does not (`java.awt.Toolkit`'s, as AWT's library starts), absent from metadata traced on Linux only, so
every command that draws stopped there. Both showed only in a run of the built Windows executables, which only the
release made.

**Decision.** The command line and the window are built with `-H:-EnableWildcardExpansion`: every argument reaches
plymeld as typed, and plymeld expands a glob itself, the same way on every platform. Every argument that takes several
files takes a glob as well (`plymeld migrate`'s files, `plymeld investigate slice` and `plan`'s models), so a glob for
them does not depend on the shell. `tools/native-smoke.sh trace` runs on Windows under Git's bash as on Linux, and the
command line's metadata is the merge of both platforms' traces. CI's "Native command line and window on Windows" job
builds the command line and the window as the release does and runs `tools/native-smoke.sh check` with both on every
pull request; the config is named there by an unquoted glob, and once in the folder's own separators as cmd passes it.

**Rejected.** Leaving the expansion on and taking what it gave (`-cf` reading every word after it until the next
option): an option taking a variable count of values is ambiguous beside positional arguments, a quoted glob in cmd is
not expanded while one in PowerShell is, and a glob would then mean something different on Windows than on Linux.
Quoting the glob in the smoke script: it would hide the failure from the check while every user typing a glob in cmd
or PowerShell met it. Hand-written JNI entries for the members the first failure named: a trace records every member
a run reaches, where a stack trace names one at a time. Keeping the Windows run to the release: a gap found there
stops a release already tagged.

**Consequences.** A pull request also waits for the Windows build of the command line and the window and their smoke
run, about 25 minutes on a hosted runner (the command line's build about 6, the window's about 8, the smoke run about
8), beside the Linux jobs. A change that reaches something new natively traces on both platforms. On Windows, a glob
where plymeld reads one file (`render`'s g-code, `-o`) is taken as a name, as a quoted glob is on Linux.

## 72. The command line's java.home holds a `lib/` folder however it was installed: its own folder's, made where missing, else one in plymeld's cache (2026-11-27)

This replaces decision 67's java.home rule for the command line: there, java.home was the executable's folder, and the
install was trusted to hold its `lib/`.

**Context.** The JDK's fonts look for a font configuration in java.home's `lib/` (or `conf/fonts/`), and on Linux ask
the system's fontconfig only when one of those folders is there; with neither they have no configuration, and the first
text drawn stops with "Fontconfig head is null". On Linux the command line's `lib/` holds nothing: the tar ships it
empty, only to be there. An install whose unpacker or updater leaves out empty folders (an updater that unpacks a tar's
files only; a package format that drops them) has none, and every command that draws stops, though nothing in the
install the user can see is wrong. Nothing else the command line reads goes through java.home: the JDK libraries beside
the executable load from its own folder whatever java.home says (a native command line with java.home set to another
folder holding an empty `lib/` draws).

**Decision.** At start, where it has no java.home (a native executable), the command line takes the first of these
that holds a `lib/` folder or where it can make one: its executable's folder; `java-home/` in plymeld's cache folder
(on Linux `$XDG_CACHE_HOME/plymeld`, else `~/.cache/plymeld`; `cache/` under `PLYMELD_HOME` when that is set). Where
neither can be made, java.home is the executable's folder, as before. So an install missing its `lib/` gets it back at
its first run, and one that cannot be written (installed by another user, a system package) draws with the cache's
folder. The rule is `JavaHome` in
plymeld-cli, run on every platform; on Windows the package's `lib\` holds the JDK's `fontconfig.bfc`, so it is there in
every install and the rule finds it. The window keeps its own folder as java.home: its `lib/` holds `libjawt.so`, which
Skiko loads from there, so an install without it cannot open the window whatever java.home says, and the commands it
runs go through the command line beside it (decision 70). `tools/native-smoke.sh check` runs `render` with the Linux
command line from a copy of its folder without `lib/`, writable (the folder made) and read-only (the cache's folder
made); `NativeSmokeCoverageTest` holds both cases.

**Rejected.** Making `lib/` beside the executable only: an install that cannot be written stays unable to draw. The
cache's folder only, never writing to the install: every run of such an install would depend on a folder outside it,
where one folder made puts the install back as it ships. A folder in the system's temporary directory: one made at
each run is left behind when the run is killed, and one with a fixed name there can be another user's, whose font
configuration and fallback fonts (`lib/fonts/fallback/`) the JDK would read. A font configuration file shipped in
`lib/`, or named by `sun.awt.fontconfig`: it names fonts by their files, which differ between systems, and with it the
JDK never asks the system's fontconfig. Asking users to update again or unpack the tar afresh: the error does not say
that, and an install whose packaging drops empty folders would never have it. A file in `lib/` so that no unpacker
drops it: it guards one way of losing the folder, not a read-only install that lost it.

**Consequences.** A command line's folder gains a `lib/` at its first run where it had none. A read-only install
without one keeps an empty `java-home/lib/` in plymeld's cache folder, made again if the cache is cleared. The smoke
run's Linux check runs two more `render` cases.

## 73. Pressure advance is set with the machine model's own command; a machine may keep it as its own (2026-11-20)

**Context.** The writer wrote Klipper's `SET_PRESSURE_ADVANCE ADVANCE=` itself, whatever the machine. Other firmware
sets it with other commands and units (Marlin `M900 K`, RepRapFirmware `M572 D S`), and a calibration plate that
measures pressure advance must set it mid-print, before each element. Some machines measure or keep their own value,
and a value in the g-code would replace it.

**Decision.** The printer model describes how pressure advance is set mid-print, as it describes the commands it
accepts: `hardware.model.<key>.pressure_advance.command`, a template with `{pressure_advance}` standing for the value,
and `.unit`, the unit the command takes it in (`s` or `ms`; unset = `s`), with their evidence beside them. The bundled
models carry Klipper's command in seconds (Klipper's G-Codes and Config Reference). The writer renders that template
when a tool starts with a value set, and wherever a program sets one (`SetPressureAdvance`, a calibration plate's
step); a value set for a model with no command is refused, naming the setting. `hardware.machine.<key>.firmware.own_pressure_advance = true`
says the machine sets its own: plymeld then writes none, whatever the machine, a tool, or a filament sets. The g-code
check reads every such command back through the same template and holds it to the config's value for the tool in hand
(none where the config sets none or the machine sets its own), except on a plate that sets its own values on purpose.

**Rejected.** A command per firmware flavor in the writer: the command is the machine's fact, with evidence, and a
user's own model may need another. The command on the machine rather than its model: every other g-code fact about
what a printer accepts is the model's, and a machine's config may override a bundled model's values as it may any.
Dropping a value silently where no command is known: the print would differ from what the config says. A machine's own
value as a third source under the filament's, tool's, and machine's: plymeld cannot read it, so it can only be left
alone.

**Consequences.** A machine of a bundled model writes the same files as before. A model of the user's own needs
`pressure_advance.command` before a pressure advance can be set for it. Whether a machine's own value survives a
command in the file is not known per machine: `own_pressure_advance` is the user's statement, and the pressure-advance
plate offers such a machine only a check of its value (decision 74).

## 74. Pressure advance is read as the sign of a defect on straight walls whose speed steps, each value twice (2026-11-20)

**Context.** The usual tests read pressure advance as the best-looking of near-identical neighbors, on corners that
also carry ringing and corner-speed limits, with the value changing by height (cooling and first-layer squish change
with it), one sample per value, and one speed, acceleration, and flow.

**Decision.** The value is read as the sign of a defect that reverses through it: a straight single-line wall printed
the same way on every layer, slow, fast, slow, at its own value set just before it. Set short of the true value, the
line just after the speed-up is thin (a groove stacked up the wall) and just after the slow-down fat (a ridge); set
long, the other way round; the answer is where the grooves turn into ridges, bracketed from both sides. Values stand
side by side on one base, never by height, the first layer and the base unread. Every value is printed twice, the back
row in the opposite order, and rows that disagree by more than a step (one wall's place on the plate, whatever its size)
refuse the result; a corner beside each wall is read on its own and reported beside them (decision 75); a wall whose two marks read alike,
readings out of order, and no flip are refused. A first plate's values are 0 and, each a fixed ratio below the next,
from its top (below: at most the tool's ceiling, `hardware.tool.<key>.calibrate.pressure_advance.max`, defaulting to
the top of the typical range in Klipper's guide) down to the tool's lowest (`.min`, a hundredth of the default ceiling unless set), the ratio set by
the two and the plate's count of values: one plate brackets both a short filament path's value (a few hundredths of a
second) and a long tube's. A fine plate runs evenly inside the bracket; a confirm plate prints the value and its
neighbors at three flow steps and reports whether it holds, depends on the flow (the medium step's written, the range
noted; a value that follows the flow is a later decision on this evidence), or gives none. The next plates `values`
names are commands that run as printed: the fine plate inside the bracket, and the confirm plate with the bracket's
ends (the highest groove and the lowest ridge) as the neighbors exactly, never below 0: the value is held to the labels'
0.1 ms, so the steps down and up may differ by that much (`--confirm-step DOWN,UP`), and `values` names the fine
plate's steps as they come out.
A row whose walls read flat at both marks on two or more walls (a flat span) says that any value in the span prints the
same at this plate's speeds and flow step: each row's span is read on its own (a row with one flat wall reads that
value, one with none its bracket), the rows' ranges must overlap (else refused, as rows that disagree are), and the value
is the geometric middle of the overlap, sqrt(first x last) at the labels' 0.1 ms, since the plate spaces its values by a
fixed ratio (a span from 0 takes its lowest value above 0 for the middle); the span is stated and written in the value's
note, and the corners are reported against it. No finer plate follows a span: inside values that already read flat, the
same flow step shows nothing more. Nor does the confirm plate: its three flow steps are a third, two thirds, and the
whole of the find plate's step, so a span that reads flat at the find plate's step reads flat at all of them; only a
larger flow step than the find plate's would separate the span's values, which takes a faster middle on the find plate
(`--speeds`), within the filament's flow.
The speeds are the config's (the fast the machine's print speed, held to the plate's share of the filament's maximum
flow, decision 75; the slow a share of the fast, `hardware.tool.<key>.calibrate.pressure_advance.slow`, decision 80), the
acceleration the machine's. A pressure model in plymeld's test tooling (a first-order lag of the true value, the set
value run ahead as Klipper runs it) proves the flip falls exactly at the true value. The slow-down mark reads opposite
to the speed-up mark only where the pressure settles within the wall's lead-in and middle, so these grow together (from
10 and 30 mm) until, by the same model at the plate's speeds, it settles at the plate's highest value. A first plate's
top is the lowest of the tool's ceiling, the highest value the extruder's push allows (decision 75), and the highest
value whose walls fit the bed at the plate's speeds, found with the same model and layout; the plate and its page say which and the length the ceiling would need, and a plate
that does not fit even from the tool's lowest value is refused with that reason and the highest whole fast speed below
the plate's at which it would fit (by the same model and layout, tried one mm/s at a time: how long the walls must be is
not monotonic in the fast speed), or that none does. Given values whose walls do not fit
are refused. Every value is held to its label's resolution (0.1 ms), so a wall's value and its label agree. The
shortest stretches, the tail, the wall's height, the pitch, the values per row, the arrow's head, and the stretch a
reading looks at are plymeld's choices.

**Rejected.** A tower with the value rising by height: cooling, layer time, and wall stiffness change with it. A row of
corners or chevrons read for the best one: a judgment between near-identical neighbors, and corners carry other
defects. One sample per value: a blob or a draft reads as a result. Calipers: the reading needs none. Averaging rows
that disagree: a trend across the bed would pass as the value.

**Rejected (the values).** Values evenly from 0 to the ceiling on a first plate: at a 1 s ceiling a short filament
path's whole range falls inside the first step, so a fine plate was always needed. A confirm step of the plate's own
spacing: from a bracket at the bottom of the plate its lower neighbor fell below 0. The arithmetic middle of a flat
span: on values a fixed ratio apart it sits toward the span's high end, past most of the walls that read flat. A fine
plate inside a flat span: at the same flow step its walls read flat too.

**Rejected (the stretches).** Fixed stretches with the plate stating the true value they settle up to: a tool with a
long filament path would read alike at both marks on every wall and be refused.

**Rejected (the top).** Refusing a first plate whose ceiling's walls do not fit: with the default ceiling a user with no
setting of their own could not start on most beds.

**Consequences.** A higher value makes longer walls: at 100 and 170 mm/s and 10,000 mm/s2 (an example) a
lead-in and middle of 10 and 30 mm up to 0.1 s, 22 and 64 mm at 0.5 s, 43 and 127 mm at 1 s; two rows of the
last do not fit a 250 mm bed, so there, with the generic 1 s ceiling, the first plate reaches about 0.4 s. A lower fast
speed seldom shortens them: by the model the lead-in's settling at the slow speed sets their length as often as the
middle's, and a step barely above the slow speed settles more slowly still. A filament path whose value lies above the
top reads grooves on every wall, and the refusal names what reaching higher takes: a longer bed axis where the bed set
the top, a higher ceiling where the ceiling did; where the extruder's push set it, the extruder cannot reach it on this
plate.

## 75. A pressure-advance plate keeps within its extruder's limits, and each wall is read on its own strip (2026-11-27)

**Context.** At a high value the pressure-advance push at a speed change can ask more of the extruder than it
delivers: its gear slips and the plastic squirts and strings, and the wall no longer shows pressure advance. A line laid
close to the filament's maximum flow may lay less than asked, leaving gaps in a fill whose lines are exactly a spacing
apart. Labels laid at the walls' fast speed read poorly, and walls standing a hand's width apart on one base are too
close to look along or feel.

**Decision.** The pressure-advance push is modelled as Klipper documents its smoothing: a weighted average of the
pressure-advance position over a window of pressure_advance_smooth_time centred on each moment, the weight falling
linearly to nothing at the window's ends (Klipper, Kinematics, "smoothed pressure advance"). A speed change of dv made
in ta = dv / a, shorter than the window T, then pushes the filament at most K x dv x (2 / T - ta / T²), on top of the
line's own, both times the line's plastic per mm over the filament's cross-section; a change longer than the window
pushes at K x a. The model's smoothing is `hardware.model.<key>.pressure_advance.smooth_time`, Klipper's documented
default of 0.04 s unless set. Every move a plate makes at a wall's value is held to a limit: the corner from rest to the
fast speed, the step from the slow speed to it, the lead-in from rest. A test holds the model to the measured bound in
the bundled Creator 5's evidence: a corner the extruder laid quietly below it, a step it squirted at above it.
The extruder's highest filament speed is a tool's setting (`hardware.tool.<key>.extrude.speed.max`), unset by default:
not known, the plate applies no push limit and says so. A machine model's toolhead may give one (the bundled Creator
5's, 50.7 mm/s, measured, its evidence in the bundled model: a bound for that machine, not a default for others). One
margin serves both of the plate's limits (`hardware.tool.<key>.calibrate.pressure_advance.share`, 75 %): every line the
plate lays, its base, its labels, and its walls' slow and fast stretches, runs at no more than that share of the
filament's measured maximum flow, stricter than the general melt buffer (decision 3), and every move at a wall's value
keeps the extruder within that share of its highest filament speed. The speeds are those the flow share gives; the
first plate's top is capped where the push limit requires it, at the lowest of that, the bed's fit, and the ceiling,
and the plate says which set it. The plate's check reads each move's push back from the g-code (its speed, the speed
before it, its acceleration, its filament per mm, the value set) and refuses one over the limit.
A machine model's toolhead may give the plate's ceiling (`toolhead.<key>.calibrate.pressure_advance.max`): 0.2 s on the
bundled Creator 5's and Q2's, where the extruder drives the filament at the nozzle and values above about 0.2 s belong
to a long filament path; a tool's own ceiling wins, and a tool that states nothing keeps the generic 1 s.
Each wall stands on its own strip of the base, a gap between neighbors (across a row and between the rows) bridged by
break-off tabs on the base's layers but its last, so the plate lifts in one piece and each wall snaps out to be held up
alone: against a light, where a thinner stretch shows brighter and a thicker one darker (a filament that lets light
through a single wall; a dark or opaque one is read in a raking light), and in a raking light from one side, where each
slope facing the light shows bright and each facing away dark, so a groove shows a dark edge then a bright one and a
ridge a bright edge then a dark one, read from the light's side; the page draws both, and a fingernail is a cross-check.
Each strip carries its row's number (1 the front row, 2 the back), raised upright beside its wall's lead-in, since every
value is printed in both rows and `values` compares the rows: a strip snapped out still says where it came from.
Neither the page nor the command tells the reader to level the bed: the reading does not depend on a levelled bed beyond
what the reader already prints with; where the printer can level as a print starts, the page names that as an option.
Every calibration plate says the same of levelling, in its output and on its page, through one helper
(`Levelling`): no instruction to level; what the file does where it runs the machine's levelling or was made with
`--no-level`; else the option to level as the print starts where the printer's connection can. Every plate's page
asks for the printer's speed and flow at 100 % before printing, in one shared sentence: the plate's speeds and its
plastic are the readings' conditions.
The command's output states one thing a line, each within 200 characters with a path counted as its file name (a
line that is nothing but a command to copy and run excepted), whatever the length of the user's own keys; every
calibration plate's output and every `readings` and `values` report is held to the same width, a longer line broken
where its facts part (between sentences, then clauses, then items) with its later lines indented; a next plate's command
is a line of its own below what it makes. It cites each limit's setting once,
its page once, and a value given on the command line as set there, without the whole option again. The note every
calibration's `values` writes above a value in the config is wrapped between words at 120 columns, each line starting
`# `, as the config files' own comments are; a prediction prints as a line for the time and filament, a line for each
place its motion limits come from, and a line for the tool changes. The
corner beside each wall is a reading of its own (a bulge too little, a rounded corner too much): `values` reports where
the corners flip beside the walls' bracket and whether the two agree, and the value stays the walls', since a wall's
marks are read along a straight line at two speed changes and a corner at one turn the firmware takes at its own
corner speed; a disagreement is reported, not averaged in. The labels and arrows are laid at a visible wall's speed, the
base above its first layer at a hidden line's, each held to the flow share; the first layer at the first-layer line
width the slice and the other plates use. The strips' gap, the tabs' width and reach, the row number's place, and the
corner's shorter arm (so it ends inside its strip) are plymeld's choices.

**Rejected (the model).** Spreading the push evenly over the window: it is not the weighting Klipper documents, and
against the measured bound it orders a quietly laid corner above a step the extruder squirted at. The push over the
acceleration time alone: it ignores the smoothing, and at a high acceleration it is several times the smoothed push.

**Rejected (the limit).** A default limit for every extruder from the one measured machine: a bound for that machine
and filament only. Lowering the acceleration to keep the push within the limit: with 0.04 s of smoothing and a 13 ms
speed change, shorter than the window, the push is already spread over the window, so the acceleration barely changes it. Choosing the speeds
for a readable step: no criterion of readability is known; the plate keeps the speeds the flow share gives and caps its
top value.

**Rejected (the reading).** One base read in place: the walls stand too close to look along or feel. Averaging the
corners' bracket into the walls': a corner carries the firmware's corner speed as well as pressure advance.

**Consequences.** A walls' fast speed near the filament's maximum flow comes down to the flow share, the flow step
with it. On a machine whose extruder's limit is known the push limit usually sets the first plate's top, below a
direct-drive toolhead's 0.2 s ceiling. A machine whose extruder's limit is not known gets no push limit; its page says
so, and a plate whose high values squirt is the measurement to set one.

## 76. Support is laid in a filament the job names for the filament it holds up; a pair changes only the support it names; a column takes the filament it holds up most (2026-11-30)

**Context.** Support was made once per object and laid by whichever filament was loaded on the layer, or by one slot
for every object (`plan.support.slot`). A print often wants support in another material than the part: one that bonds
weakly to the part's (PLA under PETG) parts more cleanly, a soluble one washes out, a cheaper one saves the part's. What suits depends on the material held up, so one slot for the whole object does not say it: an
object of PETG and PLA parts wants PLA under the PETG and PETG under the PLA.

**Decision.** The job names, for the plate or an object, the filament that lays the support holding up material of
each filament: `plan.support.filament.<key> = "<key>"`, and `plan.support.interface.filament.<key>` for its interface.
Both keys are filaments' keys in the config (`hardware.filament.<key>`), not a model's filament numbers. A pair changes
only the support it names: support of a filament with no pair is laid exactly where it is laid without the setting (the
slot, else whichever filament is loaded on its layer), also when another filament of the same object has a pair; an
interface pair alone moves that filament's interface and leaves its support body where it was. An interface without a
pair of its own follows its support pair, else stays where it was. So a config without the setting slices byte for byte
as before, and a pair for one filament does not move the support of the others (no tool changes added for them).
Support is still planned once per object; a column of it (support lines that meet on a layer or between neighboring
layers: a tree and its branches) takes the pair of the filament it holds up most, by area: each support line's samples a
line width apart count toward the filament whose area lies over them within the top gap and one layer. A column whose
filament has no pair is laid where it was. For an object alone, what stays is pinned to the filament that lays it
without the setting (the slot's, else the first filament of its layer in the order without the pairs), so the pairs'
filaments joining a layer's order move none of it; on a plate of several objects it is left to the layer's first
filament, as before, which a pair's filament joining that layer's order may change. A named column's lines, support then
interface, are laid first in that filament's pass on each layer, ordered among the layer's filaments as any filament is, with that filament's own temperatures,
flow, speeds, retraction, and cooling (its settings for the object, on its tool), the tool changes, purge tower, and
preheat as for any filament. A support filament not loaded on a tool is refused (unless support is locked off), naming
the line, the filament and that it must be loaded; a pair naming a filament the config lacks is refused, naming both
keys; a pair at a part's scope is refused (the support's filaments are the object's); a pair beside a slot that prints
support is refused (one decides). `slice` and `plan` say which filament lays each object's support, `--explain` too.
The pre-print check reads the pairs from the config and refuses a support or interface line laid by a tool that holds
none of the filaments named for the object's filaments. The setting is applied as given: the search does not weigh it.

**Rejected.** Strictly per held surface (support under each filament's surface in its own pair's filament, one column
in several materials): a column whose top is in one material and its body in another bonds to neither and can part
mid-column, and the column's base is where the materials would meet. The object's own filament decides (one pair per
object): an object of two materials wants different support under each. A "support only" property on filaments or
tools, and plymeld choosing the support filament: what parts from what is the user's knowledge of their materials and
not one plymeld holds; the job names it as given, and weighing it in the search is not built. A filament with no pair
having its support in itself, once some pair applies to the object: a pair for one filament would move the support of
every other filament of the object into the filament it holds up, adding tool changes and print time no pair asked for.

**Consequences.** An object whose support leaves its own filament is laid filament by filament (as an object of several
filaments is), with a tool change and a purge for each support filament on the layers holding support. Gaps
(`plan.support.gap.*`) stay as the job sets them, the brim stays in the object's filament. The support's line widths and
spacing are planned once with the object's settings: where they follow the tool (`= tool.bore`, the bundled values) and
the support filament's tool has another bore, they are the object's tool's, not the support tool's. On a tool holding
two spools, the writer keeps one set of settings per tool. The pre-print check judges by the tools holding the named
filaments, not by column; the support's (or the interface's) tools only where every filament of every object has a pair
for it (else some of it is laid as without the setting, by any filament). Tests: SupportFilamentMappingTest (two shelves
on posts in two filaments and a third filament on a third tool: support under one part laid by the third tool with its
temperature and flow, the other's on the tools that lay it with nothing set; an interface pair alone moving only that
interface, every other support line on its tool of the slice with nothing set, where the rule it replaced would have
moved support bodies; one filament's object; a column holding up two filaments
taking the larger's pair, and the other's with the areas swapped; the refusals; the pre-print check refusing the file
sliced without the pair; two slices byte-identical).

## 77. First-time setup asks only what has no answer, and shows what a formula works out to; the window has a text size of its own (2026-12-09)

**Context.** The setup (`plymeld init` and the window's form) asked every value one after another: the build area, the
speeds, the accelerations, the g-code, the firmware switches, the layer heights, each at its default. A first-time user
faced some twenty fields per printer, most of which the chosen model already answers. A default that is a formula
(`= machine.motion.acceleration.max / 2`) showed only its text, so its value had to be worked out by hand; a g-code
value was one line with `\n` written between commands; the window's text was 11 to 12 px, and a wrapped question took the
theme's 24 sp line height, a tall gap under small text.

**Decision.** Each question of the setup says whether it is asked first (`FirstUse.Ask.first`): a value with no answer of
its own (no default and required), or one only the user knows (the nozzle fitted, the connection). Every other value,
the model's and plymeld's starting values, is one of the model's values (`FirstUse.modelValues`, one list for both
faces): folded in one group per printer in the window, with its count; listed by question and value in `plymeld init`,
taken with one yes, or asked one by one. A model that names no highest acceleration or print speed has them asked first
and required, as the motion formulas read them. A formula is worked out by the config's own evaluator
(`plymeld.config.Formula`), from the answers so far in the setup and from the config in force in the window's setting
pages and `plymeld config` (`Config.worked`, one rendering, `Units.show`). A value of commands is edited as lines in the
window and kept as before. The window scales every text by a size of its own (12, 14, 16, or 18 px of body text at 100 %
display scaling, 14 by default: about common desktop text; a placeholder until use says otherwise), on top of the
system's display scale, and every text's line height follows its own size (1.35 em). What a first-time user reads is
said in words, not keys: a filament "starting from plymeld's values for PLA (pla-generic)", the key last; step 3's
summary names the choice the weights match (Balanced, Quality first, Custom with the goals that differ) and a measure's
weight only where the user's own config sets one, by the measure's plain name (`Metric.words`), never a weight plymeld's
bundled files set.

**Rejected.** Each face deciding what to ask first: the window and `plymeld init` would drift apart, as the parity rule
forbids. Hiding the model's values entirely: a user could not see or change what is written, and the values' sources
would vanish. A wizard of pages: more clicks for the same fields, and the window's other pages are one scrolling form.
Evaluating formulas with a second evaluator in the window: two languages would drift. Building a whole config on every
keystroke to evaluate: a mistyped value elsewhere would make every formula fail to show. Raising each of the window's
two hundred font sizes by hand: one scale keeps their proportions, and the user's size applies everywhere at once.

**Consequences.** A first-time user answers about five questions per printer instead of twenty; the files written are
the same. The generic printer's highest acceleration and print speed can no longer be left empty. Fixed-width parts of
the window hold larger text; a text that no longer fits is a finding to fix where it shows. The setting page's own
edit field stays one line: `plymeld edit` writes a value as one string.

## 78. The native command line can be built with profile-guided optimization, off by default (2026-12-09)

**Context.** The release ships the command line as a GraalVM native image compiled without a profile. A profile of a
slice showed where its time goes: the geometry kernel's boxed points and maps, the pre-print check's raster, and code
compiled ahead of time without knowing which branches are hot. Native-image's profile-guided optimization compiles from
a profile recorded by an instrumented build of the same program. It exists in Oracle GraalVM, under the GraalVM Free
Terms and Conditions, and not in GraalVM Community. Whether those terms cover a plymeld also sold under a commercial
license is an open question, so nothing the release ships may depend on it yet.

**Decision.** `tools/build-native.sh` and `tools/build-native.cmd` take `PLYMELD_PGO=1`: they build an instrumented
executable (`--pgo-instrument`), run `tools/pgo-train.sh` with it, and build the command line from the profiles that
run writes (`--pgo`). The training run uses the repository's files only: slices of the 3DBenchy and the overhang coupon
with support from their regression plans, of the hole block with fuzzy skin from its plan and with ironing deciding its
own plan, a plan of the hole block, and the flow calibration plate; so the kernel, walls and fills, support, the
decisions and the pose search, the g-code writer, and the pre-print check are all profiled. The profiles (about 13 MB
each) are made by every build and are not committed. Without the variable the build is the release's, unchanged, and
the release does not set it. The "Native PGO" workflow, on a pull request labelled `native-pgo` or a manual run, builds
both on Linux and on Windows, holds them to the same g-code on the regression cases (`tools/regress.sh compare`), runs
every command with the profile-guided one (`tools/native-smoke.sh check`), and times both (`tools/bench-native.sh`).

Measured on Linux (18 processors, median of 5 runs, peak resident memory the largest of the runs; the same files from
both on every job):

| job | release build | profile-guided | wall | CPU | peak resident |
|---|---|---|---|---|---|
| slice of the 3DBenchy | 10.7 s, 35.9 s CPU | 5.9 s, 20.7 s CPU | 1.81x | 1.73x | 1285 MB to 751 MB |
| slice of the coupon with support | 10.1 s, 11.3 s CPU | 7.4 s, 9.2 s CPU | 1.37x | 1.23x | 336 MB to 237 MB |
| slice of the test plate (in no training job) | 3.7 s, 17.2 s CPU | 2.5 s, 11.0 s CPU | 1.48x | 1.56x | 551 MB to 432 MB |
| plan of the 3DBenchy | 27.9 s, 136 s CPU | 18.2 s, 70 s CPU | 1.53x | 1.95x | 2972 MB to 1177 MB |
| plan of the test plate (in no training job) | 14.5 s, 70.5 s CPU | 8.4 s, 35.0 s CPU | 1.72x | 2.01x | 1253 MB to 468 MB |

The machine was not idle, so the wall times spread by up to half between runs; the CPU times spread by a few percent.
The models no training job reads gain as much as those it does. The build takes 406 s instead of 86 s: an instrumented
build of 116 s, a training run of 58 s, and an optimized build of 232 s; the builder's peak memory is the same (8.4 GB
here). The executable is 81 MB instead of 90 MB.

On the CI's 4-processor runners (median of 3 runs, the same jobs, the same files from both on every job and on the
regression cases, every command passing with the profile-guided executable):

| job | Linux wall | Linux CPU | Windows wall | Windows CPU |
|---|---|---|---|---|
| slice of the 3DBenchy | 13.9 s to 9.1 s, 1.53x | 31.1 s to 21.2 s | 13.6 s to 8.7 s, 1.57x | 30.6 s to 21.0 s |
| slice of the coupon with support | 9.4 s to 6.9 s, 1.36x | 11.4 s to 8.3 s | 9.5 s to 6.1 s, 1.55x | 11.6 s to 7.6 s |
| slice of the test plate | 6.9 s to 4.7 s, 1.47x | 16.9 s to 11.4 s | 6.9 s to 4.6 s, 1.48x | 17.2 s to 11.8 s |
| plan of the 3DBenchy | 47.4 s to 32.0 s, 1.48x | 112.8 s to 73.0 s | 45.7 s to 30.1 s, 1.52x | 109.8 s to 70.4 s |
| plan of the test plate | 28.1 s to 17.1 s, 1.65x | 63.5 s to 38.5 s | 27.5 s to 17.1 s, 1.61x | 63.1 s to 39.7 s |

A second run on both gave speed-ups within 0.1x of these. Peak resident memory (the peak working set on Windows) on the
runners fell for both plans in both runs (the 3DBenchy's about 1.0-1.1 GB to 0.8 GB, the test plate's about 0.4-0.6 GB
to 0.2-0.3 GB) and moved either way for the slices, from run to run, by up to 160 MB: in a native image the heap grows
as far as its collector allows, so a slice's peak follows the collector more than the job, and a lower peak is not a
gain to count on there. The build takes 575-597 s instead of 248-253 s on Linux (instrumented about 280 s, training
58-59 s, optimized about 245 s) and 613-786 s instead of 257-341 s on Windows (training 60-74 s).

**Rejected.** Rewriting plymeld in another language, or moving the kernel's hot routines to a Rust core behind JNI: at
equal data layout a Rust port of the kernel's triangulation ran 1.25x faster than a flat Kotlin form, and the kernel is
about two fifths of a slice's CPU, so a whole job may gain 1.1-1.3x, at the cost of a second language, toolchain, and
build on every platform, and for a rewrite the whole product; the profile and a flat kernel are in reach without
either. A committed profile: a profile is tens of megabytes, made for one build of the code, and stale after any change
to it; a training run from the repository's own files takes a minute. A profile from one platform used for another:
each platform's build trains on its own instrumented executable, so no question of whether one serves the other
arises. Profile-guided optimization as the release's default now: it rests on Oracle GraalVM's terms, which are not
yet read for a commercially licensed plymeld. The G1 collector for the native image: also Oracle GraalVM only, Linux
only, and several times the resident memory for a smaller gain.

**Consequences.** Nothing a user gets changes. A pull request that wants the measurement takes the `native-pgo` label
and waits for three native builds per platform. Turning it on for the release is one variable in the release's two
build steps, once the license question is answered; GraalVM Community, the alternative if it is answered no, has no
profile-guided optimization, and the release build stays as it is.

## 79. The curved islands' scan keeps each start's measure, not its island, and works out as many starts at once as an eighth of the heap holds (2026-12-09)

**Context.** The curved islands decision finds each cap's best start by working out its island from every start, one
every 0.05 mm from just under the cap's top to the first layer (`CurvedRegions.bestIsland`), on the parallel pool. Each
start's island was kept whole until all were compared: its cells, its surface, and the dilated surface over its window,
several MB each over a wide top, so the scan's memory grew with the cap's depth times the footprint. The catalog's stand
with a spherical cup at full size (`Models.cupStand`: 30 mm tall, 212 mm across, its cup 146 mm across) has about 570
starts, each over most of the footprint: planned with the sample config and a 45 deg, 4 mm nozzle cone, it ran out of a
5 GB heap (a class histogram during the scan: 455 islands alive, 2.9 GB of their surfaces and 0.5 GB of their cells,
beside 4.6 million boxed cell indices) and needed 12 GB.

**Decision.** A start compared is reduced to what the comparison reads (its own layer height and the stair-step it
removes) as soon as it is worked out, and its island's arrays let go; the best start's island is worked out again
whole, as it already was (with its corners held to the nozzle's angle). The cells' indices are kept in primitive arrays.
The starts are worked out in batches of as many as an eighth of the heap holds of one start's working arrays (its island
reaching over the whole grid), as the soup caches are bounded (`SoupCache.heapShare`), so the scan's memory is bounded
by the heap and not by the model's size or the processors' number. The comparison, its order and its ties are
unchanged, so the decisions are the same.

**Rejected.** A larger default heap: the scan's memory grew with the footprint times the cup's depth, past any fixed
heap. A coarser step or fewer starts on a large cap: it changes the decision. Keeping the best island so far instead
of re-working it: the starts are compared after the parallel scan, in order, for the same ties; one more island's work
per cap is small against hundreds.

**Consequences.** The stand at 20, 25 and 30 mm plans in a 5 GB heap with the same plan file and the same report, but
for the times, as the scan holding every island gave in 12 GB; at 30 mm it plans in 2 GB. `CurvedIslandMemoryTest`
plans it at 30 mm, its curved islands decided, in a JVM of its own with a 1 GB heap (17 s on 18 threads; control: with
every start's island kept, out of memory). A start's arrays are allocated as before, so the scan's time is about the
same; on a small heap or a very large grid fewer starts run at once.

## 80. A machine's unset value is its model's, a tool's its toolhead's, resolved where every value is; the visible lines' stand-ins are a quarter of the machine's maximums (2026-11-28)

**Context.** A machine and its printer model share many settings (top speed and acceleration, Z and corner limits, the
print speed, the build area, the start, end and pause g-code, the preview pictures), and a tool and its model's
toolhead share the head's shape, its clearances and its preheat time. Where the machine or tool set none, each reader
filled the gap its own way: the time prediction took the model's limits from the machine description, the nozzle cone
and the preheat fell back to the toolhead in code (the preheat to the longest of every toolhead's, whatever the tool),
the bridge order's head reach likewise, and the first-use setup copied some model values into the machine's config and
wrote others as formulas. A formula reading `machine.…` or `tool.…` saw a value only where a config set it, so
`plymeld config` and the formulas could disagree with what the slice used. Some model values had no machine or tool
counterpart at all (the top speed, a heater's highest temperature, the lid's height above the nozzle, the gantry's
distance), so no formula could read them. The visible lines' stand-ins were one speed for every printer (100 mm/s) and
half the printing acceleration. The pressure-advance plate read its ceiling and the extruder's highest filament speed
from the toolhead in code too, and printed its walls' slow stretches at a visible wall's speed.

**Decision.** One rule, applied where the config is resolved (`Config`), so a formula, `plymeld config`, the source
block, and the pipeline all see the same value with the same source:
- a machine's value that its model also has (both declared, `Schema.fromModel`) is, in order, the machine's own (a
  config file of the user's, or taken over through `like`), else its model's (through the model's `like`), sourced
  "… via the machine's model <key>";
- a tool's value that a toolhead also has (`Schema.fromToolhead`) is its own, else its machine's model's toolhead's, the
  one of the tool's index (index 1, or none, is toolhead 0), sourced "… via the machine's model <key>, toolhead <n>";
- a machine's top speed and highest acceleration with neither given are its own travel speed and travel acceleration,
  as the formula `= machine.motion.travel.…`, sourced "the machine's travel speed: no top speed set, …", so a printer
  plymeld ships no values for needs nothing it did not need before. Where the travel value is itself worked out from
  the maximum (the first-use setup's `travel.acceleration = "= machine.motion.acceleration.max"`), it does not stand in:
  the maximum stays unset, and a formula reading it names the setting to add, what it means, and why the travel value
  cannot stand in, instead of reporting that the formulas loop. The loop is found by working the stand-in out once,
  when the config is resolved.
The lines behind such a value are the model's line and the references that lead there (the machine's `model`, the
tool's `machine` and `index`), so the source block counts them as read; the config fingerprint leaves the value itself
out, being made of lines already in it. The counterparts that were missing are declared:
`hardware.machine.<key>.motion.speed.max`, `hardware.machine.<key>.heater.<key>.temperature.max`,
`hardware.tool.<key>.lid.height`, `hardware.tool.<key>.gantry.distance`; a tool's `head.radius`, `gantry.height` and
`lid.height` now reach one object at a time's clearances, over the description's. Every shared declaration's
description ends on the same words for where an unset value comes from, written once by the schema. The bundled
visible speed and acceleration are `= min(machine.motion.speed.max / 4, machine.motion.print.speed)` and
`= min(machine.motion.acceleration.max / 4, machine.motion.print.acceleration)`: placeholders until the quality weight
decides them, a quarter so the cap follows what each machine can do, and never above the printing speed and acceleration,
so visible lines never print faster or harder than the hidden ones (a quarter of a model's top acceleration can be above
the print acceleration a user set, which the pre-print check refuses); a machine's motion plate reading, and a value in a
config file of the user's, still win. The first-use setup writes a machine's
top speed beside its highest acceleration (each the model's limit, where it gives one) and its print and travel speeds
as formulas of the top speed, as it already wrote the accelerations (the maker's print speed where the model gives
one).
The pressure-advance plate takes its ceiling and the extruder's highest filament speed through the same rule, naming a
toolhead's value by the toolhead its source names, with that toolhead's evidence line. Its walls' slow speed is a share
of their fast speed, `hardware.tool.<key>.calibrate.pressure_advance.slow`, 60 % unless set: a placeholder, the ratio of
the plate's documented example speeds (100 and 170 mm/s), not measured. A visible wall's speed no longer sets it: with
the visible stand-in a quarter of the top speed, it reaches the plate's flow cap on a 600 mm/s machine, where the fast
speed already sits, and the plate had no speed step to read. A share at or above 100 % is refused, naming the setting;
`--speeds SLOW,FAST` still gives both.

**Rejected.** Letting formulas read the model by a context name of its own beside `machine`: a second name for one
value, and a value a machine sets would not be what a formula reads. Per-setting fallbacks in the code that reads each value: each reader
decides alone, the config and the slice can disagree, and every new reader has to remember them. The plate's slow speed
as a speed of its own: the fast speed is worked out from the filament's flow, which no formula can read, so a set speed
could land at or above it; a share keeps the step. Flat constants for
the visible stand-ins (one speed for every printer): too fast for a slow printer and needlessly slow for a fast one.
Copying every model value into the machine's config at first use: the copies go stale when the bundled model is
corrected, and a machine configured by hand would still have none. Breaking the stand-in's loop by reporting the loop:
true, but it names no value to set, where the maximum is what is missing.

**Consequences.** On a machine whose top speed is 600 mm/s (the bundled Creator 5's and QIDI Q2's), the visible lines
print at 150 mm/s where they printed at 100, and what follows them moves with them (short walls and scarf seams at half
of it, the purge tower at it, capped by the hidden lines' and travel speeds); their acceleration stays where the
first-use setup's formulas put it (a quarter of the highest, as half of half the printing one was). A machine that
leaves its build area, start or end g-code, preview pictures, or Z and corner limits unset now takes its model's instead
of being refused or reading the description; a tool its toolhead's, by its index (the preheat, the nozzle cone, the
head's outline, its clearances). Readers that took only the tool's own value now see the toolhead's too: on a Creator 5
whose tools set no outline, travels rise over what the head's body would reach, and a park-style dwell parks clear by
it. An imported profile's tools take the same toolhead values in the importer, where the rule's config is absent. A time
prediction shows such a limit as the config's. The pressure-advance plate's walls step up from 60 % of their fast speed
wherever the visible speed set their slow one, so its stretches, and the values whose walls fit the bed, move with it.

## 81. A curved island stops at a crease of the top; the flat layers take the top beyond, each side walled along the line between (2026-12-09)

**Context.** A curved island's area was every part of the top above its start joined to its cap, whole loops of each
layer held or not by it (`CurvedIsland.holds`). On the catalog's stand with a spherical cup (`Models.cupStand`) the cup
meets a flat rim 3 mm wide, and the rim meets the stand's 45 deg side: the rim joins the cup to the side, so the island
took the side too, and its layers followed it down. The pre-print check refused every start: the side cut flat had no
wall of the island's layers along long stretches, and lines strayed off the layer's surface by more than the slicing
tolerance.

**Decision.** An island grows across the top only over smooth edges. Each cell of the survey's grid has the top's normal
at its center (`TopSurface.normal`); a neighbor joins it when the two normals turn by no more than
`plan.technique.curved.island.crease` (25 deg bundled, a placeholder, not measured), or when the two cells are a cliff
apart (their heights differ by more than 1.25 times what the steeper of their slopes rises between them, and 0.01 mm: a
wall stands between them, a part standing on the top, which an island takes in as before). 25 deg lies under the sharp
edges a rounded top meets (a cup steepening to 33 deg at its rim, against a flat rim; a flat rim against a 45 deg side)
and over the turn between two neighboring cells of a top rounded over a millimeter or more. An island a crease stopped
is bounded: its region (`CurvedIsland.region`) is its cells' outline with each edge toward the top left out moved onto
the crease, where the two cells' tangent planes meet, and grown by half a cell, so the crease and the side rising from it
lie inside it. Each layer from the island's start up is cut by the region: what lies in it prints in the island's layers,
the rest in flat layers, and each part is walled apart (planned together, touching, they would be one area), so a wall
of each runs along the line between them. A crease neighbor taller than the cap ends the island at the cap's top, the
flat layers going on above it (as for a part taller than the cap inside it). The pre-print check reads the flat layers
without the region and the island's layers with it alone; the line between them is an outline of each, so each side's
walls along it are checked by the bare-outline and hole rules, and the island's walls rule (which reads the model's own
side) leaves it out. On an object of parts in several filaments or settings (laid per part) the crease is not read
yet, its islands taking the top beyond a crease as before, and the plan's facts say so (the plan and the pre-print check
read the crease through one rule, `Plan.islandCrease`, and find the same island): such an object's island lays
each part's whole loops by its own tool, and splitting them at the region is not built there yet. The slice refuses a
bounded island on such an object, should one reach it.

Three faults the bounded island brought out are fixed with it. The warped model is split where the warp bends by its
edges' own extent, not their triangles', so two triangles sharing an edge split it at the same points: split by
triangle, a triangle reaching over the island's window split an edge its neighbor left whole, and the warped model's
slices broke open where the window ends inside the model (it did not, while an island took the whole top). An edge is
split where its box, grown by its own length, meets the window: every point of a triangle lies within its longest
edge's length of that edge's ends, so a large face with the window inside it is split too. The slice and
the pre-print check find the island's start on the flat layers with one rule (`CurvedIsland.atOrUnderStart`): the check
allowed 1e-6 mm where the slice allowed a µm, and read an island whose start lay a fraction of a µm under a layer's top
from the layer under it. A curved line is read against its surface also where it crosses the lines the dip bends on, and
split up to 48 times over (a line along the island's edge crosses many bends, each split once; 12 ran out), and the
writer merges a move whose plastic rounds to nothing only where its height too lies within the tolerance of the move
that replaces it: either let a line stray past the tolerance between its ends.

**Rejected.** Holding whole loops, as before: a layer's loop runs partly in the island and partly outside (the stand's
cut above its cup's floor is one ring from the cup's wall to the side), and either side printed it whole. Bounding the
island by its slope alone (the nozzle's angle): the rim is level and joined both sides. The region as the cells grown by
a cell, or its steps averaged along the outline: the grid's steps (a quarter millimeter, every few cells along a shallow
diagonal, a run of many cells near an axis) stayed in the flat layers' walls along it, and the narrow ring of flat
layers between the region and the side left holes where its width wavered. An explicit bound (a radius or box locked
with the island): kept for later; the crease bounds the islands seen so far.

**Consequences.** On the stand at half size and 20 mm tall, the island locked 20 mm off the middle covers the cup alone
(none of its cells past the rim's crease; with the crease angle at 60 deg, the control, it takes the side), slices and
passes the pre-print check, with walls of both sides along the line between them on every layer from 2 to 9 mm; a flat
layer's walls along it taken out, or an island layer's, are refused (`CurvedIslandCreaseTest`). A cap of a sphere on a
block's flat top, meeting it at 30 deg, stops at the cap's edge the same way. An island no crease stops prints as
before, by whole loops; its warped model is split by edges, the same surface with its points in other places.

Amended by 84: where the line runs inside the model, each side lays `plan.technique.curved.island.boundary.walls` walls
along it (one unless set), not the layer's full count. Amended by 85: an island also stops where the top lies deeper
under its top than the nozzle's height, bounded there as at a crease; the cup stand's island is a ring under its rim.

## 82. A parked tool is set only as low as it can heat back from in time, by its measured heater, and is at temperature a hold before its pickup (2026-12-09)

**Context.** On a machine of several nozzles, each tool put down went to its idle temperature (its filament's
`temperature.idle`, 100 C below printing unset), and the next tool was heated a fixed time ahead of its change
(`hardware.tool.<key>.heat.time`, the Creator 5's 15 s a placeholder), the pickup's M109 waiting for the rest. A
multi-color print cycles every tool between the two temperatures at nearly every change; a change after a short park
waited for a reheat it had no time for, and a fixed lead says nothing about how far a nozzle has to rise.

**Decision.** Each tool has a heater, `hardware.tool.<key>.heat.rate` (C/s once heating) and `heat.lag` (s before it
does), each value its own, else its machine model's toolhead's (decision 80); a rise of R degrees takes
`lag + R / rate`. The plate says how long a picked tool is at temperature before its pickup
(`plan.mechanism.tool_change.heat.hold`, unset 30 s, plymeld's choice) and how far the time estimate between two
changes may run short (`plan.mechanism.tool_change.heat.margin`, unset 10 %, a placeholder). At each change the writer
sets the tool put down to the lowest temperature T, never below its idle temperature, whose reheat fits the park:
`(hold + lag + (print - T) / rate) x (1 + margin)` no more than the print time to its next pickup by its own estimate;
a park too short for any drop keeps it at printing temperature (no M104), a long one sets the idle temperature. Its
reheat (`M104 ... ; reheat`) is written where the time left to the pickup first reaches that lead, never before the
park; the pickup's M109 stays as a safety wait. How the nozzle cools is not planned: its heater holds the target it was
set to, so when the reheat starts the nozzle is at the higher of where its cooling got it and the target, and a reheat
planned from the target is never late: a nozzle that cooled slowly is hotter and arrives early, one that cooled fast
waits at the target. A tool's first pickup is heated as from its idle temperature; a tool with no heater known parks at
its idle temperature and its pickup waits, as before. `slice` says how the parks were set and the least hold. The
pre-print check reads every pickup of a tool with a heater from the g-code alone, its own time estimate (each move's
length over its feed rate, dwells added), and refuses one set below its printing temperature at the pickup, or reheated
later than its heater's time plus the hold.

`plymeld printer heat` measures one tool (tool 1, or `--tool N`) and writes its two values to every toolhead of the
machine's model, in the user's config file that defines the model or else the machine: the values a tool takes where it
sets none, so the toolheads of one model, alike, are measured once. `--per-tool` writes each measured tool's own values
instead, for heads that heat differently; a tool that sets its own is named, as its own wins over the toolhead's. The
tool is brought to its floor, heated to its printing temperature, let cool toward halfway, and heated again: on a printer
plymeld can set a nozzle's temperature on (Moonraker) it drives the steps and reads the state; elsewhere it writes a
heat program to print (about seven minutes for one tool, most of it the cooling dwell) and reads the printer while it
runs (`--watch`); or it fits a saved trace. The fit reads the heats to the printing temperature: the slowest straight run
is the rate, and the most any reading lagged that line the lag, so the model's time to a target is never shorter than a
heat it read; each heat is shown beside the model's time for it, the second, from halfway, showing whether one line holds
over the range. The cooling between them is not fitted. The bundled Creator 5's toolheads carry placeholders (2 C/s,
5 s) until measured. `hardware.tool.<key>.heat.time` and the toolhead's `heat.time` are removed, with a migration note.
This replaces the fixed preheat.

**Rejected.** Keeping every park at the idle temperature with a lead from the heater alone: a short park would still
wait, or start its reheat at the park itself. A cooling model (Newton's law since taken by decision 83, to pick the
target only), a fixed rate (`cool.rate`, C/s) or Newton's law (a share
of the difference to an ambient temperature each second, with the ambient a setting): it only says how far below
printing the nozzle actually got, which never makes a reheat planned from the target late, so no setting is needed for
it; and the ambient is the room's or the chamber's, varying by job, not the toolhead's. What it would buy is depth on a
medium park: without it the deepest target's reheat lead fills the park, so its reheat starts about when the tool is put
down and the tool hardly cools, the same as kept hot; with it, the target would be one the nozzle reaches, and the tool
would sit lower for part of the park. Measuring each of a machine's toolheads by default: alike heads would be measured
four times (about half an hour on a Creator 5) to write four equal values. A first-order (exponential) heater: two
numbers measured on a printer's own PID loop read straight within a band of the target, and a lag that covers the
approach keeps the time conservative; an exponential model would need its own fit and says no more about the time to a
target. The slicer's estimate of the whole print time with acceleration for the park's length: the writer's estimate
leaves travel and the slow-down for the minimum layer time out, so it is never longer than the time printed, and the
reheat lands early rather than late. Removing the pickup's M109: where the estimate runs short or a nozzle is slower
than measured, the wait is what keeps the print right.

**Consequences.** Every multi-tool g-code changes: parks the length of a few lines keep their tool hot, long ones drop
as before, and the reheats move; a medium park is set lower and reheated at about the same time, so it stays near
printing temperature. The heater's values are placeholders until measured, so the bundled Creator 5's parks are planned
on guesses; `plymeld printer heat` replaces them. A Klipper machine through Moonraker reads its first extruder only, so
a measurement there covers tool 1; a machine whose state reads every nozzle but takes no commands (the Creator 5's HTTP
API) is measured by printing the heat program. A filament's idle temperature is now a floor, not a target.

Amended by 83: the cooling model rejected above is taken after all, Newton's law with the room as its ambient, used only
to pick a parked tool's temperature (the one leaving the nozzle coolest when its reheat starts), never the reheat's
start, which is still planned from the temperature set; `plymeld printer heat` fits it from the cool it already reads. A
medium park now drops part of the way.

## 83. A parked tool is set to the temperature that leaves it coolest when its reheat starts, by a Newton cooling estimate that never times the reheat (2026-12-10)

**Context.** Decision 82 sets a parked tool to the lowest temperature whose reheat fits the park. On a medium park (a
minute or so, with the placeholder heater) that target's reheat lead fills the park: the reheat starts about when the
tool is put down, so the nozzle hardly cools, and the drop buys nothing. A higher target with a shorter lead lets the
nozzle cool for longer before its reheat; which target is best depends on how fast the nozzle cools, which 82 left out.

**Decision.** A nozzle with its heater off cools by Newton's law, losing the same share of its temperature above its
surroundings each second: `hardware.tool.<key>.heat.loss`, a share per time (`"0.5 %/s"`), beside `heat.rate` and
`heat.lag`, else its machine model's toolhead's (decision 80). Its surroundings are the room the machine stands in:
`hardware.machine.<key>.room.temperature`, 23 C unset (plymeld's default for a room: the 20 to 25 C a heated room is
commonly kept at). A job's chamber temperature is not a setting today (a model's chamber heater is described, nothing
sets it for a print), so there is no chamber to read; when one is, a machine with a chamber the job heats cools toward it
instead. For a park of P seconds of print, each whole target T from the tool's floor up to one below printing whose lead
fits (`lead(T) = (hold + lag + (print - T) / rate) x (1 + margin) <= P`) leaves the nozzle at
`max(T, room + (print - room) e^(-loss (P - lead(T))))` when its reheat starts: cooled for what the lead leaves of the
park, held at T by its heater. The writer sets the T for which that is lowest (the higher of two alike); a park where no
T leaves it a degree or more below printing keeps it hot. The reheat still starts `lead(T)` before the pickup, planned
from T: the heater holds the nozzle at T or above, so whatever the cooling really did, the nozzle is no colder than T
when its reheat starts, and the estimate's error costs heat, never a late pickup (a test runs nozzles cooling from a
hundredth to a thousand times the estimated rate, and one that does not cool, against the plan: each is at temperature
the hold before its pickup; its control, the same nozzle not held at T, is late). The writer takes the nozzle to cool
from the printing temperature of its next pickup. With no loss known a nozzle is taken to
reach any target at once, which sets the lowest T that fits, as in 82. `slice` says where each lowered park's nozzle is
expected when its reheat starts.

`plymeld printer heat` fits the loss from the cool its program already makes (print toward halfway): the slope of the
logarithm of the temperature above the room against time, over the readings after the nozzle starts to fall and before it
comes within the band of the new target (the heater off), one slope for every cool, each its own start. The room is
`--ambient`, else the machine's `room.temperature`, else its default; the most the model is off a reading is stated. It
writes `heat.loss` beside `heat.rate` and `heat.lag`, to the model's toolheads by default or each tool's own with
`--per-tool`. The bundled Creator 5's toolheads carry a placeholder, 0.5 %/s: a plausible stand-in for a hotend's nozzle
and heater block cooling in still air, about 1 C/s at 220 C in a 23 C room (a time constant of 200 s), not measured.
Units gain a share per time (`/s`, `%/s`, `/min`, `%/min`).

With the placeholders (2 C/s after 5 s, 0.5 %/s, a 30 s hold, a 10 % margin, 220 C printing, a 120 C floor), a 45 s park
is set to 216 C (the nozzle at 216.0 C when its reheat starts; 82 set 209 C, with the nozzle near 220 C then), 60 s to
206 C (206.9 C; 82: 181 C), 80 s to 194 C (194.9 C; 82: 145 C), 120 s to 172 C (172.6 C; 82: 120 C, reheated at once);
a park of 40 s or less keeps it hot, and a long one still sets the floor.

**Where the room lives.** On the machine, not the plan or the toolhead: the room is where a machine stands, the same for
every job printed on it, and two machines in different rooms each say their own. `plymeld printer heat`, which measures a
machine in that room, reads the same value, so the measurement and the slice agree without a job to read it from. The
toolhead is wrong (it is not the head's), and a plan value would make it a per-job choice it is not.

**Rejected.** Timing the reheat from the estimated temperature at its start (a shorter lead where the nozzle is hotter
than T): a nozzle that cooled faster than estimated would then be late, and safety would rest on a guess. A fixed
cooling rate (C/s): a nozzle's cooling slows as it nears the room, so one rate is wrong at one end of the range or the
other. The ambient on the toolhead: it is the room's, not the head's.

**Consequences.** Multi-tool g-code on a machine whose toolheads carry a loss changes: a medium park is set higher than
82 set it and its reheat starts later, so the nozzle is cooler for most of the park; a long park is unchanged; a short
one keeps its tool hot as before. A tool with no loss known is planned as in 82. The bundled Creator 5's loss is a
placeholder until `plymeld printer heat` measures it; a wrong one makes the parks less cool than they could be, never late.

## 84. Along the line between a curved island's layers and the flat layers, inside the model, each side lays one wall (2026-12-10)

Amends 81's walls along that line.

**Context.** Decision 81 walls a bounded island's part of each layer and the flat layers' part apart, each with the
layer's full wall count, so the line between them carried the full count on each side: six loops where the line runs
through solid material, which never shows, each loop taking its filament and time.

**Decision.** Where the line runs inside the model, each side lays `plan.technique.curved.island.boundary.walls` walls
along it (a count, at least 1; bundled 1, plymeld's default: the line never shows, and one wall a side bounds each side's
fill); where the line meets the model's surface, the layer's full count (`plan.layer.walls.count`) stays. The count or
more is the full count. The walls are laid by the walls' own construction: a part's polygon all of whose points lie inside
the model, off its surface by the slicing tolerance, is grown across the line by the depth of the loops it is to lose
there (the outer loop's half width, half its spacing, and an inner spacing for each further loop), walled as one area, and
the loops and center lines most of whose points lie in the growth are left out, with the infill area beyond the part. The
loops kept along the line are the deepest, the last of them with its outer edge on the line, as the two sides' outer walls
met before; they are inner walls (inner width and speed, no seam of their own). A polygon that meets the model's surface
anywhere keeps the full count all round: its loops along the surface and along the line are one. So does a polygon whose
loops kept would not follow its whole outline: one the band it is grown by does not lie whole in the other part (a hole
of the model beside the line, within the band: the grown area's outline runs along the polygon's own there, and the loop
laid along it was left out with the rest of its loop), or one with a place narrower than an inner line (its opening by
half a line loses more than the slicing tolerance: no kept loop reaches there). A point is on the
line where it lies on the island's region's outline (within the slicing tolerance) and the model cut flat at its real
height holds it off its surface by the slicing tolerance: on a flat layer, that layer's cut; on an island's layer, the
flat layer's at the point's real height (an island's layer lies lower than its warped height where it dips: a cap's edge
meeting a block's top is inside the block below the top and at the surface above it). One definition
(`BoundaryWalls.onLine`) serves the walls and the pre-print check: the check reads an outline point on the line, on the
flat layers above the island's start and on its own layers, as walled by an inner wall as well as an outer one; elsewhere,
the line's meeting with the model's surface included, only an outer wall walls the outline, as before.

**Rejected.** A wall setting already there: `plan.layer.walls.count` is the visible walls' count, and the line's walls
are hidden ones that only bound the fill. Laying the full count and dropping the outer loops after: the loops kept would
lie two spacings from the line, a gap no fill reaches. Insetting each part from the line by the loops it loses: the
kept loop would be the part's outer loop, at the outer width and speed, with a seam. Growing the island's layers only into
the warped cut beyond the region: past a cap's edge the warped model does not reach as far, the growth was cut short, and
the loop kept lay inside the line, bare ground between. Reading any point of the island's layers, not only the region's
outline, by the flat layer at its real height: the island's own surface, on a slope, falls inside a flat layer's cut, and
the cup's own side lost its loops.

**Consequences.** Along the line inside the model each side lays the setting's count of loops in place of the full
count: with three walls, four loops fewer across the line, their filament and time saved, on every layer the line crosses.
The cup stand of 81 (`CurvedIslandCreaseTest`) lays one wall a side along the line on every layer from 2 to 7 mm, its
sloping side keeping its three, and passes the pre-print check; with the setting at 3 the line carries three a side (the
control); a file whose line's walls are taken out is refused, on the flat layers and on the island's, as before. The cap on
a block of 81 passes the check, and a file whose island layer has its outer wall labeled an inner wall where the region's
outline is the cap's side is refused (the control: read on the outline alone, it passed). The check slices the model flat
at the real heights it reads the line at, once a height. A layer's area walled along the line by inner walls alone has no
outer wall: the travels read it as an island by its closed inner loop (`TravelRouter.islands`), and its walls are laid as
a contour of their own, not among the inner walls of the nearest outer wall, whose travel to that outer wall would cross
the walls laid between and retract on the visible face.

## 85. A curved island keeps only the top within the nozzle's height under its own top; hidden, it starts where it lays the fewest own layers (2026-12-10)

Amends 81's island area and the scan's choice of start.

**Context.** An island's layers bend down toward the surface by its dip, the depth of the top under the island's top, but
by no more than the nozzle's height (`hardware.tool.<key>.head.nozzle.height`): deeper than that, the head would reach
what the flat layers printed beside it. Down a concave top deeper than the nozzle's height (a cup), the island still took
every cell of its cap: over the cup's middle its layers dipped the nozzle's height and no further, level layers shifted
down, which leave the same stair-step as flat layers there and cost a second stack of layers over the whole cup. The scan
of starts weighed each start's stair-step removed and, on a tie, chose the thinnest own layers, the lowest start; and it
took a start whose layers the slicer then could not lay in a whole number within the tool's layer heights, refused at the
slice.

**Decision.** An island keeps the cells of its cap's top within the nozzle's height under the island's top (the cap's
highest point); a cell grown over but not kept makes the island bounded, as a crease does (81): its region's outline
runs along the cells kept, grown by half a cell (moved onto the crease only where a crease is the reason), the layers
cut by it, the top beyond printed in flat layers, and each side walled along the line between (84). A stretch of cells
left out that reaches the model's side (the survey's edge, off the model, or a cliff down to a lower top outside the
island: down a convex flank) is kept: there the line would meet the model's side across a slope, where the two sides'
walls along it are not built; only a stretch the kept cells enclose, whose line runs inside the model, is left out. Where a cap's island
lays no side of the model (each edge of its cells inside the model or under a part standing on its top, none at the
survey's edge or down a cliff to a lower top), its own layers show nowhere but in the top they lay, and of the starts that
remove the most stair-step the scan takes the one with the fewest own layers, the highest; otherwise the thinnest own
layers, as before. The scan takes only a start from which a whole number of own layers fits within the tool's thinnest
and thickest layers everywhere (`CurvedIsland.layersFitFrom`: the span less the deepest dip, in the thinnest layers,
holds at least one layer more than the span in the thickest; the same count the slicer chooses, `CurvedIsland.layerCounts`).
Under the line's top, the flat layers' part between the line and the top rising beside it narrows to nothing over a few
layers; where it is narrower than the walls along the line take across, it goes to the island. On each flat layer under
the island's lowest real top (its top less the dip its layers are held at beside its cells, `CurvedIsland.heldDipMm`),
the pieces of the flat part thinner than that width (`CurvedIsland.sliverUm`: the outer wall's width and the inner
walls' spacings of both sides' walls along the line, never less than the multi-color hand-over width,
`plan.layer.sliver.width` or its default) that touch the island's part go to it by the multi-color rule
(`FilamentAreas.handOverSlivers`), and a piece more than half of which is that thin goes whole; a piece lying mostly under the model just above that lowest real top stays, for the island's layers do
not reach the top there. Each of the island's layers lays the pieces of the flat layers whose middles its real thickness
spans where its dip is held, or of the one holding its own middle (`CurvedIsland.handedOn`), and its layers are judged
against the object as a whole (`Planner.Whole`), in which each holds the pieces the next takes: they stand on what the
flat layers laid, not over air or as a bottom. The pre-print check reads the same pieces as the island's.
Where the crease is not read (an object of parts in several filaments or settings), no cell is left out, as before. The
pose measure's island faces sum each share on its own (the faces along the island's layers, those facing up beside them,
the rest), and give the area along its layers seen or not, which is the surface the island's curved top layer lays: the
rest was the whole less the others, and with no face left in it kept the sums' rounding as a stair-step over no area.

**Rejected.** Keeping the whole cap with the layers dipped no deeper than the nozzle's height: the level part prints the
flat layers' stair-step in more layers. Trimming at a depth of its own (a setting): the nozzle's height is where the
layers stop following the surface, so a shallower trim gives up surface the layers can follow and a deeper one keeps
layers that cannot. The thinnest own layers for a hidden island: the lowest start makes a tall ring walled on both sides
from the start up, every layer of it in the thinnest layers, for the same top. Leaving the fit to the slicer: the plan
weighed and the slice refused an island the scan should never have offered. Leaving the narrowing band to the flat
layers: too thin for their walls, it is laid in crumbs of loops, each after a retraction. Growing the island's cells
across it: the line is upright through a sloped top, so the band only moves with it. Handing over only the band's thin
stretches: as the top rises across it, its width wavers about the threshold round the line, and the rest is left in short
pieces, each a loop of its own. Reading the next layer's pieces into an island layer's own outline: the planner lays its
outline, and laid them a layer early, over air.

**Consequences.** On a concave top deeper than the nozzle's height, the island follows the ring under the rim, its curved
top layer laid there, and the cup's middle prints in flat layers; the layers between the island and the middle are walled
on both sides. Its own layers are fewer and thicker, and its start higher, so the island costs less time over flat layers
than the whole-cap island did. The stand's cup of 81 is bounded at any crease angle now (the control of
`CurvedIslandCreaseTest` is a cap on a block, which no crease or depth bounds), and `CurvedIslandTrimTest` checks the trimmed
island: its cells stop where the cup lies the nozzle's height under the rim (control: with no crease read, the whole cup),
the topmost lines over the ring follow the surface as top surface (control: the flat plan, which lays the ring in level
walls), its own layers lie within its ring (control: every layer read as the island's reaches inside it), and the plan's
area along its layers matches the area the file's lines cover along the surface within 10 %. The plan's decision says an
island is bounded in one phrase for both reasons. On the catalog's stand 30 mm tall, the band left in the flat layers was
laid in crumbs of loops, some four hundred visible restarts over the flat plan's; handed to the island, its layers add
about fifty, its curved top layer's top surface and its own seams, and it prints in less time than with the band left
flat. `CurvedIslandFullSizeTest` holds the trimmed island's restarts within the flat plan's and a stated margin (control:
the band left in the flat layers), and the pre-print check reads its layers clean. Known: on that stand, the strip of the
top between the island's region and the crease under the rim (72 to 73 mm off the axis) is laid level, not along the
surface.

## 86. Every solid fill of lines is laid in one monotonic sweep across its island; a piece goes after every piece holding a line right behind one of its own (2026-11-28)

**Context.** Tops and bottoms were laid as a sweep across their island (`Ordering.sweep`): each line beside the one
before it, the pieces of an area broken by holes in sweep order. Internal solid was ordered nearest-first, in one group
with bridges, internal bridges, and sparse infill. Where holes, or another filament's parts inside the object, break a
layer's internal solid into pieces, nearest-first started in the middle and laid the pieces in two or more runs in
opposite directions, lines laid down beside a neighbor already laid ahead of them. The sweep itself let two pieces that
overlap along the sweep go in either order when neither lay wholly behind the other; where a chain of lines runs on into
one side of a fork round a hole, laying that chain before the fork's other side puts the other side's last line down
beside the chain's line ahead of it.

**Decision.**
- Every solid fill laid as lines (a bottom, internal solid, a top) and ironing is a monotonic fill: its lines end a
  chain where the next line overlaps a line of the chain's scanline other than the chain's own (where the fill merges
  past a hole, and where a chain run along the edge out of a notch's stub would land on a line beside the scanline's
  other piece, passing it by), and its pieces are laid by the sweep, all one way across the island. Internal
  solid is a group of its own, laid before the island's bridges, internal bridges, and sparse infill (still one
  nearest-first group, from where the internal solid ends); its travels are priced as the other interior fills' are (a
  travel that stays inside the part costs nothing more, one that would retract costs the retraction's equivalent
  distance), choosing among the pieces that may go next and between the two senses. Internal solid in one path is laid as
  planned: it is one sweep either way round.
- The sweep lays a piece only once every piece holding a line right behind one of its own is laid: two lines on
  neighboring scanlines (between half and one and a half of the fill's spacing apart across, the spacing the median
  distance from a line to the nearest line overlapping it on another scanline, measured line by line: pieces hatched
  apart can lie on grids a few tens of microns off each other) overlapping along the lines. The first piece is one at
  the start of the sweep, unless every piece there must wait for another; then one that waits for none. Where no piece
  passes this and the far-edge rule (pieces that each hold a line behind the other), the far-edge rule alone decides,
  so the sweep never stalls. Of the two senses, the one that relaxes the rule for fewer pieces is laid, and of two
  alike, the one with less travel.
- No setting. A top's or bottom's `monotonic` and `rectilinear` were already one pattern, laid as a sweep; internal solid
  has no pattern setting, and its lines are laid the same way. The settings' descriptions say so.
- The catalog measures each solid fill type's lines laid against their fill's sweep (`sweep.<type>.reversed_lines`: a
  line laid after its neighbor ahead, per connected fill, in the sense with fewer), and holds every model to none. Its
  new model, plates of a second filament inlaid flush in a slab's bottom, breaks the slab's bottom
  layers' internal solid into pieces round them.

**Rejected.** A pattern setting for internal solid beside the top's and bottom's (monotonic by default, nearest-first as
the other value): internal solid is hidden, and the other value would buy a little travel by laying lines the wrong way
against their neighbors under a surface that is seen; a choice with one good answer is not a setting. Breaking every
chain at a fork as well as at a merge (`Linker`'s `breakAtForks`, used by the calibration plates' bases): it also keeps
a fork's sides apart, but nearly doubles the runs on a top with holes; ordering the pieces by the lines they touch keeps
the chains and fixes the order. Sorting the pieces by where each begins along the sweep: violation-free, but it sends
the nozzle back along the lines after every piece beside a hole.

**Consequences.** Every model of the catalog lays its solid fills monotonically, the speck beside a part's top too (a
piece below the triangle's tip, beside the end of one long chain, went after the chain when the sweep began at the
chain's end, the cheaper sense). A broken area costs
travel and some retractions: on the regression cases travel grows by 2 to 12 % and retractions by 0 to 3 % (2 more of
25 on the smallest), the predicted times by at most 0.2 min; on the catalog the most is the holes' block (travel
+6.5 %, retractions 138 to 153, time +1.2 %), and the bridges, the stepped top and two of the ridges (travel +8 to
+10 %); the webs between a hole and the side lose
retractions (74 to 61, 92 to 68, 98 to 80) and 2 to 4 % of their time. Internal solid breaking at merges lays more
paths (the holes' block 22 to 34) and drops the links that ran on past a merge (6.4 mm there). Tests: MonotonicOrderTest
(the slab's broken internal solid one sweep per layer; control: the same paths nearest-first lay 69 lines against it),
OrderingTest (a fork's other side before the chain running on into one side; a piece above one long chain's line laid
before the chain when the sweep runs down, on the chain's grid and on one 30 microns off it; both fail on the sweep
without these rules), LinkerTest (a chain out of a notch's stub ends there; it runs on without the rule), CatalogTest (every model's
solid fills, the measure's controls: lines from the middle out counted, a hole's two sides in either order not).

## 87. The walls laid before an outer wall end where the step onto its start needs no retraction (2026-11-29)

**Context.** Where pockets with sloping walls are cut through a face thinner than its walls (a face about two and a half
lines thick in front of a part of another filament), each layer of the face is a row of narrow islands laid by their
beads (decision 28): a loop round each, with a line along its middle where three lines fit. The walls are laid inner
first (`inner_outer_inner` by default), so the middle line goes before the loop, in one of two orders: from the head,
or back from the loop's start and run in reverse, the one with less travel taken. The middle line's ends lie at the
island's two ends, one of them beside the loop's start. Where a layer starts at the island the layer below ended on,
the head is at that layer's seam: the two orders differ by a few hundredths of a millimeter of travel, and on a face
leaning back, whose islands lie a little further back on each layer, the order entering the line at its end beside
the seam is the shorter. The line was then laid away from the seam, and the step back along the island to it, the
island's length, retracted: a restart and its un-retraction on the outer wall's start, every layer or two on each such
island. The step that way is the one the wall order keeps free of retractions: the seam step, two outer widths at most,
marked hidden.

**Decision.** Of the two orders of the walls laid before an outer wall, the one whose step onto the outer wall's start
needs no retraction is taken where only one of them does: its last wall a loop (started nearest the outer wall's
start, as before), or an open line ending within `hardware.filament.retract.travel.min` or, above the first layer,
two outer widths of it. Where both or neither do, the one with less travel, as before (Planner.wallsBeforeOuter).

**Rejected.** Pricing every travel of the two orders as the ordering does, a retracted one at its length and the
retraction's equivalent distance: the travel into the island is priced from where the planner holds the head, which on
a layer of several filaments is not where the head is (the purge tower comes between), and the in-island clearance it
counts on is the retraction decision's to undo; on the face's islands it left more of these steps retracted than the
rule above. Starting the loop where the middle line ends: the seam's place is the seam rule's (aligned with the seams
below, at the back, least visible), not the wall order's. Joining the face's islands through the other filament's
part with no retraction (reasoned, not tried): a string laid across another part is set into it by the next layer,
which is why travels go round other islands. Leaving out the shortest of the face's islands (reasoned, not tried): they
lie on the object's surface, which would be left bare.

**Consequences.** On the catalog's new model, a U recessed through a face 1.2 mm thick leaning back at 70 deg, down to
a slab of a second filament, its walls sloping at 27.5 deg (0.44 mm lines, 0.08 mm layers): no retracted travel runs
inside the island between the U's uprights; before, 7 did, each from the middle line's far end back to the loop's
start; retractions in the pocket's window 90 to 81, its paths the same (PocketWallTest; control: the counter counts a
retracted step inside one island and not one to another; and in OrderingTest, the order chosen by travel alone laying
the line away from the start). The catalog records, for a model with a window, the first part's paths there, those
shorter than 3 mm and the retractions made there (`fragments.*`). Elsewhere in the catalog only the travel measures
and the time move, on the narrow islands' and thin areas' models: fewer retractions and visible restarts (the strip 38
to 23 and 21 to 11, the lens beside a second part 61 to 55 and 21 to 9, the plate behind a leaning face 159 to 145 and
36 to 22), more travels unretracted and none more where a string would show, travel up to half a percent longer; no
check, laid-twice, wall-reading, seam, path or line measure moves. The regression cases: the 3DBenchy's (plain and
ironed) and the test plate's inner walls are laid in another order, turned end to end or started elsewhere on a loop on
59, 54 and 33 layers, the same lines (their plastic within the file's rounding); retractions 1207 to 1172, 1376 to 1330
and 1460 to 1366; the other cases byte for byte the same. Still open: the face's islands each need their own start, a
retracted travel over the pocket between them; a line in a sliver at a narrow island's mouth is laid as a path of its
own, entered by a retracted travel from the loop; a line between walls whose ends both lie far from the outer wall's
start (round a ring, from one pocket's edge to the other's) steps to it with a retraction either way.

## 88. A short travel may retract less: the short hop, off until set (2026-11-30)

**Context.** Every travel longer than `hardware.filament.retract.travel.min` retracts `retract.length`, lifts
`retract.z_hop`, and wipes (decision 16), however short it is. Where a face is cut into small islands a few
millimeters apart (decision 87's open item: each island needs its own start, and the travel between them crosses a
pocket or another filament's part, so it cannot go unretracted), each piece lays a few hundredths of a millimeter of
filament between a full retraction and a full restore. Nothing plymeld has measured says how much retraction a short
travel needs: no plate reads the retraction at all yet.

**Decision.**
- A filament may name a short hop: `retract.short.travel.max`, the longest travel, along its route, that counts as one.
  A travel the writer retracts for, no longer than that from the end of the path just laid to the next path's start
  (through the detour's points where it goes round the layer's other islands), pulls back and pushes back
  `retract.short.length` instead of `retract.length`; it lifts `retract.short.z_hop` and wipes as
  `retract.short.wipe.enabled` says, each the filament's own value (`retract.z_hop`, `retract.wipe.enabled`) where
  unset. Plastic in the travel's way is still cleared by `retract.z_hop`.
- `retract.travel.min` applies first: a travel no longer than it does not retract, short hop or not.
- Not a short hop: a layer's first travel (the head is already retracted for the layer change), a travel after a lift,
  a park, or a wait (the same), a tool change's travel, the travel into a path printed exactly as given (a calibration
  plate's own retraction), and, where `plan.technique.bridge.wave.retract` or `wave.wipe` sets it, the retraction and
  wipe after a waved bridge's bead (the technique's own come first).
- `retract.short.length` is above 0 and at most `retract.length`; otherwise the slice is refused, the message naming
  both. A travel that should not retract at all is one no longer than `retract.travel.min`.
- Unset, nothing changes. No bundled filament sets any of the four: they are values a retraction plate would measure,
  and none has.
- What reads retractions reads the short ones: the pre-print check accepts the short length as one of the config's
  retraction lengths (and still requires each restore to match its retraction exactly); StringRisk counts a short hop as
  a retraction and, for visible lines, a restart, and counts the short ones apart; the in-island retraction decision
  times them at their own length and lift. The time prediction reads the written g-code, so it reads them as written.
- The planner's ordering still prices every retraction as a full one: the paths are the same with the setting or
  without it, only how their travels retract changes.

**Rejected.** A route measured straight, as `retract.travel.min` is: a travel round another island takes as long as its
route, and the head is retracted for that long; the straight distance would treat a long detour as a short hop. A
short hop with no retraction at all (a short length of 0): that is a travel under `retract.travel.min`, with a lift; one
rule for one thing. Pricing a short retraction in the planner's ordering: it would change the paths whenever the
setting is set, and its weight against travel is not known either. Placeholder values in the bundled filaments: nothing
measured supports any.

**Consequences.** On the catalog's U pocket in a thin face, with a short hop up to 5 mm at 0.3 mm (example values for the
test, not measured): of the 81 retractions in the pocket's window, 12 are short hops, and the filament pulled back
there falls from 64.80 to 58.80 mm; most of the rest are the travels round the pocket, longer than 5 mm along their
route, and the layers' first travels. The pre-print check passes; checked against the config without short hops, the
same file is refused for its short retractions. Tests: ShortHopTest (on the hole block, travels straight: every
retracted travel up to the limit pulls back and pushes back the short length, every longer one the full length; the
short lift and wipe; with every short value the filament's own the moves are as unset, and a shorter length changes
them; a short length over `retract.length` refused), PocketWallTest, StringRiskTest (a short hop counted, not a layer's
first travel; control: none without the limit), RetractionDecisionTest (many short hops can cost less time than fewer
full ones; control: timed as full ones). Unset, the regression cases are byte for byte the same. The catalog records no
new measure, and its baseline does not move.

## 89. What the walls hand to infill is two inner lines wide between the beads beside it; the check reads an arc to within 5 µm (2026-11-28)

Amends 26's split of what the loops leave by width, and takes in the middle-line rule beside it; decision 30's hole
rule is unchanged.

**Context.** Decision 26 split what the loops leave by an opening at one inner line's width: a piece at least two inner
lines wide between the loops' bands went to infill, the rest to center lines. Inside an island wide enough for its walls
with a channel about two lines wide between its innermost loops, a stretch of the channel that bulges a little is such a
piece where it is just over two lines wide: too short for a sparse line to cross it or a narrow sparse piece's loop to
fit in it, while the center line along the rest of the channel stops a line's width short of it (the corner slivers
beside an infill region are left to its anchors). The beads reach past their bands by half a line less half a spacing, h
(1 - π/4) / 2 a side, so the bare ground between them was narrower than two inner lines, the widest the hole rule takes
for the infill's own: the pre-print check refused it as a hole inside the walls, rightly, the walls having handed the
infill an area narrower than decision 30 says they hand it. As the island's sides lean, the stretch comes and goes from
layer to layer.

The walls already held one such piece back: a piece was infill only where it was somewhere wider than two inner lines
by the slicing tolerance a side, so that a band whose leftover hovers at two inner lines (a ring between two faceted
outlines) gets its middle line all the way round, its spots a few microns over the width, too small for an infill line,
no longer cutting the line. That rule measured between the bands, with a mitred shrink; the channel's bulge passes it.

The check also read a small loop written as arcs (G2 / G3) narrower than laid: each arc as chords up to 0.5 mm long,
which on a loop 0.69 mm round lie up to 0.046 mm inside it. A small disc's middle the walls hand to infill, more than
two lines wide between the beads, read as a hole narrower than two lines.

**Decision.**
- A piece of what the loops leave (their opening at one inner line's width, as before) is the infill region's only where
  a disc as wide as two inner lines, the beads' reach past the bands, and the slicing tolerance a side (the outline is
  known no closer) fits somewhere in it: the ground the infill's gaps may leave is then two inner lines wide between the
  beads beside it. The disc is read round (a mitred shrink keeps ground past a turn of the outline that no disc reaches:
  a channel's short bulge read wide). A piece nowhere that wide is a thin area, laid by the line along it.
- One rule, not two: the middle-line rule's test (a mitred shrink by an inner line and the tolerance) is this one's with
  the beads' reach left out, and a round shrink by more keeps no ground a mitred shrink by less does not, so every
  piece it hands to a line this rule hands to one too. It is taken into this rule (its band, a ring whose leftover hovers
  at two lines, is laid by its middle line under this rule as under that one) rather than kept beside it as a second
  test of the same pieces.
- A piece wide enough somewhere stays whole, its corners and its narrow stretches with it: where it is left bare, the
  bare ground round it is as wide as its widest place, which the hole rule takes for the infill's. Where every piece is
  kept, the region is the same object as before.
- Walls.arachne `infillPastFlanks = false` hands over every piece two inner lines wide between the bands, however little
  wider: both parts of the rule taken away (a test's control).
- The pre-print check reads an arc move as chords no longer than 0.5 mm and lying no further than 0.005 mm inside it
  (ModelCheck.ARC_SAG_MM, a fifth of the hole rule's cell).

**Rejected.** The infill region as the opening at the wider disc, whole: a mitred opening cuts an acute corner by its
size, so it reshaped the corners of ordinary infill regions, and the shells above and below them followed, solid infill
running into a wall's corner and laid twice there. A larger piece's narrow stretches cut off it as well: the parts of
the piece narrower than half a line round each cut stayed the infill's, slivers no line crossed, refused as holes. A
cell of slack in the hole rule's limit, or the limit narrowed by the beads' reach: the stretch would pass and stay bare,
in a channel a line lays elsewhere along it. A finer chord length for every arc: a loop a few millimeters round needs no
more chords than 0.5 mm gives; the sag sets the count where the radius is small.

**Consequences.** The catalog's new model, leaning strips with a bulge in their middle channel (Models.leaningStrips:
four strips, three leaning at 80, 70 and 60 deg and one leaning and turning 50 deg, each with a short bulge in its
channel, a little wider layer by layer): with the rule as before the pre-print check refused 9 layers, holes 0.86 to
0.87 mm wide at the bulges; now none, and nothing laid twice. WallChannelTest: round every piece handed to infill on
every layer of the strips the widest bare ground is at least two inner lines (0.908 mm the narrowest), against 0.864 mm
handed over by the bands (the control). ArcCheckTest: a small disc's middle 0.93 mm across closed in by three loops of
two G3 half circles each passes; written as the 0.5 mm chords the check read (control), refused as a hole 0.83 mm wide;
a quarter circle of 1 mm radius is read as 8 chords, not 4. RingMiddleLineTest, the middle-line rule's, passes as it
was: the ring's middle line closed on every layer, and a band wider by more than the beads' reach and the tolerance
keeps its infill; BeadIslandInfillTest's control takes both parts away (`infillPastFlanks = false`). The regression
cases: no file changes by this rule over the middle-line rule (the 3DBenchy's first-layer pocket on its stern, which
this rule lays by a thin area's line where it had 1.6 mm of bottom surface, that rule lays the same). The catalog, over
the middle-line rule: where pieces too narrow for infill by the new measure lie round the inlay's opening, its sparse
infill falls from 96 paths to 44 (2013 to 1479 mm), its internal solid infill from 12 to 5 and its internal bridges
from 3 to 1, and its inner walls gain 305 mm in 47 more paths: 65 fewer retractions, 16 s less (base row; the support
row alike); the dipped ridges and the flat and wobbly ridges beside a second part lay a few millimeters of internal
solid infill as inner wall (up to 10 mm). The teeth under a second part, the wobbly ridge, and the plate behind a
leaning face lay as under the middle-line rule, which moved them as this rule does (the plate's visible restarts 36 to
46 among them); this rule adds no restart there. The pre-print check's problems and laid-twice measure move on no
model. Two other holes the check refused, from other rules, are decision 90's.

## 90. A dot beside another part is left out only where it is laid shorter than an outer wall; the thin areas take the pockets past the loops' sharp turns as their beads leave them (2026-11-30)

Amends 26 (and 36's reading of it) on a dot beside another part, and 26's leftover of the loops.

**Context.** Two holes the pre-print check refused, neither from decision 89's rule.

A part's acute corner on the object's surface, its other side against another part, holds a short outer line along the
corner. Decision 26 leaves out a speck shorter than its own width beside another part: a dot of one filament there,
stopped and restarted on the visible face every layer, stacks into a column of blobs, and the part behind walls the
outline within a line. The rule reads the speck's own length, without what its ends reach into the walls
(CenterLine.reachUm). In such a corner that length falls a few microns either side of the line's width from layer to
layer, while the line as laid is half again as long: left out, it left the outline bare along half a millimeter, the
other part's walls lying a line and more behind the surface there.

A loop cut back a spacing apart at a pinch (decision 58) turns sharply at its cut end. Where a notch another part cuts
into an island pinches a loop (beside the junction of a T-shaped area's upright and crossbar, the notch in the
crossbar), the third loop's piece in the upright turns so, facing its piece in the crossbar and the second loop turning
round the notch. A loop's band (what it covers, for what the loops leave) is its offset with mitred corners; past a
sharp turn the mitre claims ground the round bead never lays. The pocket the three beads close in there, a quarter of a
millimeter across, was read as covered and given no line.

**Decision.**
- A dot is left out only where its line as laid (its ends' reach included) is also shorter than the outer wall's width
  (`plan.layer.walls.outer.line.width`): what it walls is then no longer than a line, which the pre-print check reads as
  walled. The rule is `Planner.leftOutAsDot` (`laidAtMostALine = false` reads any length, a test's control).
- The thin areas are what the loops leave with each inner loop's outward band round at its turns, as its bead is laid,
  where that leaves ground holding a spot as wide as the narrowest place a line is laid in
  (`plan.layer.walls.feature.min` and the slicing tolerance a side) that the mitred bands did not leave: a pocket.
  Elsewhere, and for the infill region, the slits the loops share and the reach of a line's end into the walls, the
  bands are read as before. `Walls.arachne bandsAsLaid = false` reads the mitred bands throughout (a test's control).

**Rejected.** A dot left out only where the other part lies within a quarter line of its middle (its sliver no thicker
than half a line): it kept dots laid over their own part's lines elsewhere, laying plastic twice. Every band round at
its turns, everywhere: the slip past every turn of every loop opened ground at the corners of the lines between loops,
and the forks those lines run through changed from layer to layer (a web between a hole and the side switched its line
between two corners, its shift between layers 0.04 to 0.35 mm, its plastic laid twice by the walls' reading 0.09 to 0.33
mm²). Rounding the band's inner side too: it is the loop's own inside, read as before.

**Consequences.** DotBesidePartTest (a triangle's 34 deg corner on the surface, another part along its long side; the
corner's line 0.57 mm laid, its own length 0.436 mm against its width 0.444 mm, walling 0.9 mm of the surface): kept,
and left out by the rule as before (control); a true dot there, laid 0.27 mm, still left out. WallBandsLaidTest (a
T-shaped area, its crossbar notched beside the upright): a line laid in the pocket, nothing round it bare wider than
0.042 mm; with the mitred bands (control) no line there and 0.212 mm bare, wider than the floor (0.176 mm). The
regression cases: the 3DBenchy (both its cases) on 13 layers, 0.03 to 0.43 mm more inner wall each, lines laid in
pockets about 0.2 mm across at the junctions of inner walls beside the stern's hole and the cabin's windows; laid twice
unchanged (12 spots, 4.229 mm²). The catalog: the inlay on a leaning face one more inner-wall line of 0.13 mm (both its
rows); the pre-print check's problems and laid twice move on no model. Planning reads the walls' leftover twice where a
layer has more than one loop.

## 91. A travel's lift is made straight up before the head moves sideways (2026-12-14)

**Context.** A retracting travel lifted by `hardware.filament.<key>.retract.z_hop` (a short hop by `retract.short.z_hop`)
on its first move: one move sideways and up together. The nozzle left at the layer's height and rose along the whole
move, so over its first part it had almost none of the lift under it: leaving a top it had just finished, it passed over
the top's other lines a few hundredths of a millimeter above them, and its face dragged across them. The drop at the
travel's end was already straight down.

**Decision.** The lift is a move of its own, straight up where the head is, before any sideways move of the travel
(and before a detour's first leg). The clearance rise over taller plastic in the way (Clearance) is unchanged: it was
already straight up, and the lift is made only where the head is still below it. Every lift the writer makes is now
vertical: a travel's, a short hop's, a speck's hop, a tool change's travel, a park, a cooling dwell's.

**Rejected.** A ramp kept where the path below is clear: the head always starts over the line it has just laid (after a
wipe, over that line's last millimeter), so a ramp from the layer's height passes over plastic at once wherever it goes;
and the writer's record of what is printed (Clearance's 0.5 mm grid) cannot tell that line from one laid 0.4 mm beside it.
A steeper ramp, the lift done within a set distance: a number nothing measures, and the nozzle still passes over the line's
end with less than the lift under it. Keeping the ramp for its speed: a firmware limits a move with Z by the Z axis's own
speed and acceleration (Klipper scales the whole move so its Z part stays within them), so on a short travel the ramp
takes about as long as the lift alone, and on a long one the lift adds the time of a Z move of its height.

**Consequences.** Each lift costs a Z move of its own: with a 0.4 mm lift at 20 mm/s and 300 mm/s² (a machine's Z limits),
about 0.07 s (computed: a move of 0.4 mm that never reaches 20 mm/s takes 2·sqrt(0.4/300) s). On the catalog's models the
predicted print time rises by 0 to 4.2 % (two shelves on posts 391.3 to 407.8 s, the U pocket in a thin face 467.8 to
477.6 s); no other measure of the catalog moves. The calibration plates' lift controls (the first-layer plate's tile and frame lifts, the motion plate's
labels laid after its walls, the ironing plate's zone lifts, the melt plate's strips) relied on the writer's own lift
leaving at the layer's height to be caught; each now takes the writer's lifts out of the control's g-code
(LiftControls), as the melt plate's controls already did. Tests: TravelClearanceTest (leaving a 2 mm top of five lines,
every sideways move of the travel a whole lift above it; control: a lift made on the travel's move, read by the same
reader, is caught at the layer's height); the clearance cases' controls rise by the lift alone.

## 92. A part's own values apply to its own lines: each line carries its part group, and the writer lays it with that group's settings (2026-12-15)

**Context.** A part with settings of its own is laid as a group of its object's parts (its walls, regions, and paths
planned with its settings), but the writer took its settings per object, or per tool where a part prints with another
filament, and then only the first part's on that tool. A part on its object's own filament, or a second part on a tool,
was written with the object's (or the first part's) speeds, speed factor, accelerations, part fan, flow, retraction, and
minimum layer time: its own values were read by nothing and changed nothing, though the setting's description says they
apply to that part. Nothing said so; only the g-code's source block listed them among the values the print never read.

**Decision.**
- Every line of a part group with settings of its own carries the group's key (`Extrude.partSettings`), marked where the
  per-filament steps lay it (MultiFilament), and kept through every later change to the path. The writer lays a marked
  line with that group's settings (`perObjectPart`, by object and group), before the tool's and the object's; a line
  marked for a group it was not given is refused, never laid with another's.
- A part's minimum layer time holds its object's layer to the longest of the object's own and those of the part groups
  with lines in that layer: the layer is the object's, and the part's lines in it get at least the part's time.
- A travel's rules (`plan.mechanism.motion.avoid_crossing`, `detour.*`, `no_retract_in_island`) are decided for an
  object's whole layer: a travel runs between lines, often from one part to another. Set on a part, they are refused by
  the config, the message saying why (`Schema.scopeReason`). (The route, `avoid_crossing` and `detour.*`, is the plate's
  alone: decision 94.)
- After the slice, every value set for a part that no stage read is a warning naming it: a part's value is applied or
  refused, so one left unread changed nothing (the value the part has anyway, or one for something it does not lay),
  and says so.

**Rejected.** Scaling the part's speeds by per-segment values on its paths, as a region's caps are: it would cover the
speed factor alone, and leave the acceleration, fan, and the rest unread the same way. Refusing every part value the
writer reads: they can apply, and the setting's description says they do. Refusing an unread part value outright: a
value equal to what the part has anyway, or one for a feature off, is harmless; a warning says it without stopping the
print. A part's own minimum layer time slowing only its own lines: the layer's time is the time between the object's
layers, and the part's lines lie in the object's layer.

**Consequences.** A part's motion and cooling values reach its lines; a part with only such values is still laid as its
own unit (walled on its own, with what that costs where it touches the rest: the open item of laying it without
splitting the object stands). The regression cases set no part values, so they are byte for byte the same. Tests:
PartMotionTest (two boxes, one part with half speed, its own visible acceleration and fan: its lines at half the other's
speeds, first layer included, at its acceleration and fan, the other part unchanged; control: without them, both alike,
and the test fails on the code before this change; a part's minimum layer time slows the object's layer, control
without it; an unread part value warned about, read ones not), ScopesTest (a part's travel rule refused with the
reason; controls: the object's accepted, a part's speed factor accepted).

## 93. A travel left unretracted lies over plastic the layer lays (2026-12-15)

**Context.** Four rules leave a travel unretracted: a travel inside its island crossing no wall line
(`plan.mechanism.motion.no_retract_in_island`), a travel between interior fills inside the outer wall's inner edge, the
step from an inner wall onto the outer wall (and from the outer wall onto the wall beside it, decision 17), and the hop
into an outer-wall speck, lifted but not retracted. Each assumes the nozzle stays over plastic: what oozes lands on a
line of the layer or is covered by one. With the hidden core in thicker layers (`plan.technique.flat.core.layers` over
1), the layers of a core group before its last lay nothing in the core's region. A travel across it there, between two
of the layer's walls, crosses no wall line and stays in the island, and went unretracted over open air: a string drawn
inside the part, as long as the core is wide, on two layers of every three. The string measure (`string_risk`) took
every travel inside an island as covered, so it could not see these strings either.

**Decision.** Every travel those rules leave unretracted lies over plastic the layer lays: its walls, and fill laid on
this layer. Where any part of the straight travel lies inside the core's region on a layer that does not lay it, it
retracts as any travel (Planner.overPlastic). Plain containment, no margin: a travel that only touches the region's
edge is not over it. The space between sparse lines on a layer that lays its sparse fill counts as plastic (the region,
not the lines), so the rules are unchanged where the core is laid and without the core. This amends decisions 17 and 87
(the seam step they keep unretracted now also lies over plastic) and the in-island, interior and speck rules.

The string measure reads the same region the same way: each planned layer carries it (LayerPlanOut.open, the layer
start's `open` in the program), and the part of an unretracted travel over it counts as over open air, not as inside the
island. One reading serves both (SegmentCover: the travel cut where it crosses the region's edges, a piece inside where
its middle is). A layer's print order is kept across slices by what it reads (LayerCache); the region is now one of its
inputs.

**Rejected.** The lines alone as plastic, the gaps between sparse lines as open: almost every travel across sparse
infill would retract, retiring the interior rule for the travels it was made for, whose strands are covered by the next
layer's fill. Routing the travel round the core over the walls: the travel router (TravelRouter) routes round islands'
outer walls, not round an open region inside an island, and the way round a core along its walls is up to half its
perimeter; a router for it is a change of its own, not made here. Leaving the travels to the
retraction decision (RetractionDecision): it weighs the in-island rule for the whole object, and keeps it where most of
its travels are good, so the ones over the core would stay (reasoned, not tried).

**Consequences.** On a 40 mm block with a 10 mm hole, one wall, in 0.1 mm layers under a core of three: every
layer before a group's last had one travel across the core from the outer contour's wall to the hole's, unretracted;
now none is, and the layers that lay the core keep their travels across it unretracted (CoreLayersTest; control: the
in-island rule alone leaves those travels unretracted). Between short open inner-wall runs of varying width along an
island's sides, the two travels across a skipped core retract and the one beside it stays unretracted (control: the
in-island rule alone clears all three). The string measure reads 2 x 24 mm over open air on that layer as the in-island
rule left it, and 0 read without the region; on the block's layers as the in-island rule left them, more than 5 mm a
layer, and 0 without the region; on the layers as planned now, 0 (CoreLayersTest, StringRiskTest, SegmentCoverTest
against a sampled reference). No measure of the catalog moves, nor any regression case: where the catalog's models
have a core, no travel crosses it unretracted.

## 94. A travel's route is the plate's alone; an object's is refused (2026-12-15)

**Context.** The writer routes a layer's travels in one pass over the whole program (TravelRouter): every island on the
layer is an obstacle grown by one margin, every travel inside an island is kept in by one inset, and the caps on a
detour are one pair. On a plate of several objects the writer's own settings are resolved for the first object
(`SliceSettings.of(setup)`, object 0), so `avoid_crossing` and `detour.*` set on the first object routed every object's
travels, and set on any other object they were read only by that object's retraction decision (its string measure
routes the object's travels with them), which then weighed routes the file never took. On a plate of one object the
object's values were the writer's. The same line in a config so applied to one object, to all, or to none, by what else
was on the plate and in what order. Decision 92's warning about an unread value could not catch this even if it covered
objects: each object's value is read, by the writer or by the retraction decision.

**Decision.** `plan.mechanism.motion.avoid_crossing` and `detour.*` are the plate's alone (`Schema.PLATE_TRAVEL`). Set
on an object or a part, the config refuses them, the message saying why: the travels of a layer are routed together,
around every island on it, from one object or part to another. `no_retract_in_island` stays the plate's or an object's
(`Schema.OBJECT_TRAVEL`): it is decided per object on the object's own planned layers, and the planner marks each
object's paths by it.

**Rejected.** Routing each object's travels by its own values: a travel between two objects belongs to neither, an
island grown by one object's margin is an obstacle to every other object's travels, and the comb regions are made per
layer at one inset; giving each its own would split the router's layer-wide pass for a value with no known use per
object. Refusing an object's value only on a plate of several objects: the same config would be accepted or refused by
what else is on the plate, where the plate's value does the same for one object.

**Consequences.** A config that set a travel's route on an object is refused with the reason, and the value moves to
the plate (`plan.mechanism.motion.*`), where it applies on every plate. The window's per-object settings no longer offer
them (they follow the scopes). The regression cases set none, so they are byte for byte the same. Tests: ScopesTest (an
object's `avoid_crossing` and `detour.margin`, and a part's `detour.inset`, refused with the reason; controls: the
plate's accepted, an object's `no_retract_in_island` accepted), PartMotionTest (an object's `avoid_crossing` refused by
`plymeld slice` on a plate of two objects and on one; control: the plate's changes the plate's travels; and a part's
speed factor, acceleration, and fan applied to its lines alone on a plate of two objects, written together, the other
part and object unchanged; control: without them, all alike).

## 95. A wall loop is mitred into a corner its fit turns sharper than 60 deg at, within its inset (2026-12-15)

Amends 52 on how a loop is grown back from its fit.

**Context.** A loop of the variable-width walls is its fit (the outline shrunk to the loop's middle) grown back by half
its spacing with mitred corners. The offset's usual miter limit (2) bevels a turn sharper than 60 deg: the loop cuts
across the corner short of it. What it leaves in the corner is a tip the thin areas lay as a line of its own, and a line
along the outline prints as outer wall: an open outer wall with its two ends at the corner. A fit's corner is sharper
than the outline's where a side curves away from the corner (the fit's corner lies on the side's tangent deeper in) or
where the corner is blunted: a straight edge meeting a side that curves away at 85 deg can leave a fit corner under 60
deg. On a leaning part whose layers' corners move along a curved side, the ends line up layer after layer along the
edge, a ragged rim; on an acute corner of the outline the loop is beveled the same way.

**Decision.** A loop is grown with a miter limit that mitres a fit corner down to `plan.layer.walls.corner.angle.min`
(30 deg bundled; the limit is 1 / sin(angle / 2), the offset's usual 2 at 60 deg, so 60 or more mitres nothing past the
usual bevel). Only the tips that adds past the usual bevels are kept, each cut to the outline shrunk by the loop's inset
(a mitre past a blunted corner can reach beyond the line's distance from the outline), and only where:
- the shrunk outline's boundary within the tip turns by at least `plan.layer.walls.corner.turn.min` in all (60 deg
  bundled): a corner, not the side of a band narrowing past the fit's end, which a line along the band lays;
- the tip comes within the loop's spacing of no other piece of the loop: two pieces of a fit pointing at each other
  across a pinch keep their bevels, the loops kept apart as decision 58 has them.
Where a tip is added, the loop's band (what it covers) is grown with the same limit, so the corner is not handed to the
thin areas again. Both numbers change what is laid, so both are settings with provenance, read only with
variable-width walls and keyed in the walls stage. Neither follows from another value: the 30 deg is half the usual
bevel's 60, short of the 10 deg that misread narrowing bands as corners; the 60 deg turn sits between a corner of 120 deg
or sharper and a band's side, which turns by a few degrees. Both bundled values are placeholders, not measured. A test's
control sets `corner.angle.min` to 60 deg, which bevels as before.

**Rejected.** Mitring down to a 10 deg fit corner: spikes ran along bands narrowing past a fit's end (a dipped ridge's
layers laid 14 spots short and in 9 more pieces; a 1.6 mm web's layer short of its line). Adding a tip only where the
outline's own corner is 60 deg or wider: an acute corner of the outline kept its bevel and its tip line. The whole
mitred growth intersected with the outline's shrink, with no tip test: spikes from cut pieces of a loop merged them
across a pinch (one loop where decision 58 keeps two). Round joins past the limit: the loop still stops short of the
corner, leaving a smaller tip with the same two ends.

**Consequences.** RimWallTest (the catalog's leaning letters: a slanted bar and an arch, 4 mm strokes, leaning out 55
deg, 2 mm walls at 0.08 mm layers): on each of 66 layers every island one outer loop and no line along the outline; with
the bevel (control) 10 lines along the outline at z 10.64 to 10.96, where the face's back edge meets the arch's outer
side. Sliced, every outer-wall path on those layers is closed, one per island, and no ground in the walls' band is bare
wider than the narrowest line; with the bevel (control, `corner.angle.min` 60 deg) 10 outer-wall paths open, at z 10.68
to 11.00. The catalog: the leaning letters added; the outer wall in fewer pieces on the dipped ridge (108 to 85 paths) and
beside a second part (166 to 130), the speck beside a part (72 to 24), with fewer seams, retractions and restarts; the
1.0 mm web 0.18 mm more inner wall; the pre-print check's problems and laid twice move on no model. The regression
cases: the 3DBenchy (both its cases) on 12 layers (the first two at the hull's corners, and z 24.9 to 27.1 at the
transom's rear corners) 21 outer-wall tips and 24 inner-wall pieces laid as part of their loops, 3.4 mm more outer wall
and 2.5 mm more inner wall; the pre-print check unchanged.

Amended by 102: a corner of the clip past the tip's end, within half the loop's spacing of it, counts too where the
outline itself has that corner.

## 96. A tree support's roof is laid under a face only where something holds the face up (2026-12-15)

**Context.** A tree support's roof (its top interface, `plan.support.interface.top_layers` layers under an overhang)
covered the whole overhang, while its tips stood only at the points of a lattice that fell in the overhang, or at a
point half a line in from a piece's edges. A sloped face is a stack of per-layer slivers, each one layer's advance less
the step wide, and the slivers do not hold each other up: each starts a step beyond the edge of the one below and lies
further out, more than a layer holds, which is why the face is supported at all. Where every sliver of a face is too
narrow for a tip and falls between the lattice's points (a narrow hole's rising ceiling), the face got its roof and no
tip: dabs a fraction of a millimeter across laid in the air, each with travels to it, holding nothing up. Separately, a
lattice point inside the object on the tip's layer counted as the overhang's tip, though no tip can stand there, so a
small overhang beside an undercut wall got no tip at all.

**Decision.** A roof is judged by the face it lies under, not piece by piece. A face is the overhang's pieces stacked as
the speck filter stacks them (`Supports.stackOf`: the downward faces within a column's width of height, together,
opened by half that width; without a column width, a tip's): pieces of the layers within that height that lie in one
piece of a layer's stack are one face, so a sloped face's slivers are one. Bottom up, a roof piece stands where it
reaches within the filament's overhang step (`plymeld.model.Overhang`) of what the layer below lays, as a layer of the
model is held: its branches where their loops are laid (a sliver of a branch narrower than a line lays nothing), the
roof below that stands, its bottom interface, or the model's outline there; on the first layer every piece stands. The
step is taken less the offset's chord tolerance, so a sliver exactly a step beyond the one below does not stand by the
rounding of an arc. A face one of whose pieces stands is laid whole, its slivers between its tips included, as before;
a face none of whose pieces stands gets no roof. The faces are `Supports.Faces`; the only distances are the step and
the column's width, both settings already, so the rule adds none. A lattice point inside the object on the tip's layer
is no hit, and the fallback tip of a piece the lattice misses is placed in the part of it clear of the object there.

**Rejected.** A minimum area or width for a support piece: the free pieces are not all small (a ceiling's sliver runs
the length of the ceiling), and a small piece on a branch holds up what is over it; a size says nothing about whether a
piece stands. Judging each piece alone (a piece kept only where it stands by itself): a sloped face with tips lost the
roof under every sliver between its tips, though the roof was laid there before and the face is held up. Overlap with
what is below, without the step: a roof piece beside a branch's loop, its beads lying on the loop's, was left out. A
line's width as the reach: a bead hanging that far past the one below is not held, by the same rule that has the face
supported. Tips along every sliver of a face the lattice misses: a change to how tips are placed, larger than this fix;
listed as a next step.

**Consequences.** A face too narrow for a tip under every one of its slivers, with no branch or model under any of
them, gets no support at all instead of interface in the air; the surface it would have held is the same. A support
spot of the plan (chosen or locked) whose only support was such a roof now has none printed in it, which the pre-print
check reports as a problem. TreeSupportsTest: a block with a tunnel open to the bed that rises 0.3 mm a layer at 0.2 mm
layers (a step of 0.2 mm), its cap closing a straight shaft: the ceiling's slivers get no roof, the cap keeps its roof
on its tip; without the rule the slivers' roofs stand on nothing on layers 29 to 47; control: a piece put back in the
tunnel's air is found. A face advancing 0.23 mm a layer at 0.08 mm layers (slivers 0.09 mm wide), one of its slivers
on a lattice column: the roof under every sliver is laid; judged piece by piece, the slivers away from the tips lose
theirs; control: the same face 1 mm deep, between the lattice's rows, gets no roof. A ledge over an undercut wall, the
lattice point in its overhang inside the wall on the tip layer: branches under it; without the fix none; controls: on a
straight wall the lattice's tip, without the ledge nothing. SupportSpecksTest's one-layer speck is 0.6 mm wide, wide
enough for a tip, so the speck filter still decides it; a 0.3 mm one gets no support with the filter off too. The
regression cases and the catalog are unchanged: their supported faces all stand on a tip somewhere.

## 97. The writer takes each value from the line it applies to, or from the plate, never from the first object for all (2026-12-15)

**Context.** The writer of a plate of several objects gets the plate's settings resolved for the first object
(`SliceSettings.of(setup)`, object 0), beside each object's own, and each part's on another filament or with settings
of its own. Where it read a value from those plate settings, the first object's value applied to every object, and a
part in another filament had its lines judged by the first object's filament. That covered the part fan turned on at a
layer start and the layers it stays off, the shortest travel that retracts, the short hop and the restart lag in the
string measure (`string_risk`, `restart_starved`), the slow-down's on/off, style and minimum speed in the minimum layer
time pass, and the cooling dwell. It also covered the start template's temperatures, the retraction between objects and
at the end of the file, the bore the travel clearance used, and the prime line, its switches and its width. Decision 94
dealt with the travel's route the same way. A plate's objects share one spool (Job refuses objects on different spools),
so a filament value differs between lines only by a part on another filament, or by an object's own value that sets a
filament's (`plan.mechanism.cooling.fan`, `.temperature.*`).

**Decision.** Each value is taken from what it applies to:
- **Per line** (the settings the line is laid with: its part group's, its tool's in the object, its object's; a line
  outside any object the last object's, as the writer lays it): the part fan and its fan-off layers (on for a line once
  its own filament's `fan_off_layers` are past; the layer start's command by the layer's first line), the shortest
  travel that retracts, in the g-code and in coasting's look-ahead, and, in the string measure, each travel's minimum
  travel and short hop and each restart's lag (`StringRisk.measure` takes them per path; one lag still gives restarts x
  lag exactly).
- **Per object**: the minimum layer time pass reads each object's filament's slow-down switch and minimum speed and its
  own style and dwell. The dwell after a layer start is the style and lift of the object that falls short.
- **The first line's**: the templates' values (the nozzle and bed temperatures the start template heats to, the
  filament's diameter, maximum flow and hop), the line the start template prepares, in the tool it selects. The bed is
  one per file; its temperature is the first line's filament's, and when the filaments of the print's objects and parts
  disagree on it, the slice warns, naming each filament, its values, and the ones used (`TemperatureLimits.bedWarning`).
- **The last line's**: between objects and at the end of the file the head retracts and lifts by the settings of the
  line just laid (the filament in the nozzle), not the plate's.
- **The plate's, all tools together**: the travel clearance takes the widest bore of the plate's tools, as it already
  took the narrowest cone and the furthest reach.
- **The plate's alone, refused elsewhere**: the prime line (`plan.mechanism.adhesion.prime.*`, `Schema.PLATE_PRIME`).
  It is laid once per file, beside whichever object prints first, so whether and how it is laid is the plate's; set on
  an object or a part it is refused with that reason. Its width on the first layer and the brim gap its tab keeps are
  the first-printed object's, whose edge it follows.
- **Unchanged**: the machine's values (its dialect and description, `exclude_object`, the start, end, layer-change and
  pause templates, the bed and build height, the travel speed) are set only for the plate, so object 0's are the
  plate's.

**Rejected.** Resolving the writer's plate settings through `Resolver.resolvePlate` throughout: it gives the plate's own
`plan.*` values, but a filament's value has no plate value, and the plate's lines are laid in several filaments. Refusing
an object's own `plan.mechanism.cooling.dwell.*` or `.slowdown.style`: each object's layers are slowed and waited for on
their own, so an object's own value has a clear meaning. Choosing the bed temperature by a rule when the filaments
disagree (the highest, the lowest): no one value suits every pair of filaments, so the file keeps the first line's and
the warning leaves the choice to the user.

**Consequences.** On a plate whose objects and parts share one filament and set none of these on an object, the g-code
is byte for byte the same (the regression cases are). A part on another filament on a plate of several objects (and an
object of several filaments alone) now gets its own filament's fan-off layers and minimum travel, and the string
measure counts it by its filament. A config that set the prime line on an object is refused with the reason. Still the
first object's: the purge tower's lines (outside any object) in the minimum layer time pass take the plate's slow-down
and style, and a part in another filament is slowed by its object's filament's slow-down switch and minimum speed.
Neither is a value set on an object. Tests: PlateFirstObjectTest, written through Job: two objects of two filaments
each, where tool 2's lines keep their own fan-off layers and fan, retract by their own minimum travel and, laid last, end the file by their own retraction, and are counted
by their own short hop and restart lag; two objects in one filament, where the second object's own dwell and style
apply, and, printed one at a time with the setup's second object printed first, the start template heats to its
temperature and the prime line takes its first-layer width; the travel clearance by the widest bore; and the bed temperature warning, naming each filament and the values used (control: agreeing filaments, no warning). Each control
gives the other filament or object the first one's value. ScopesTest: an object's or a part's prime line refused with
the reason; controls: the plate's accepted, an object's first-layer width accepted.

## 98. The outer loop's band is read as its bead lays it in a tip inside the object; the check reads a scarf seam's two passes as one line (2026-12-15)

Amends 90 and 95.

**Context.** Decision 95 mitres a loop into a corner its fit turns sharper than 60 deg at, and grows its band (what it
covers) the same way, so the corner is not handed to the thin areas again. The bead, round, stops short of the mitre's
point: in a corner of angle a a bead of radius r leaves a pocket 2 r (1 / sin(a / 2) - 1) / (1 / sin(a / 2) + 1) across,
for a 0.44 mm line 0.15 mm at 60 deg (the usual bevel) and 0.26 mm at 30 deg. Decision 90 reads the inner loops' bands as
their beads lay them, so the thin areas take their pockets; the outer loop's it left mitred, its corners being the
outline's, open to the outside. That holds at the object's surface. Where a part's sharp tip is set in another part, the
outer loop's tip lies inside the object, the other part's walls close the pocket in, and it is a hole inside the walls
wider than the narrowest line between walls that no line takes.

Separately, a scarf seam lays its ramp under the layer's top with its plastic rising, and at the loop's end a pass over
the ramp with its plastic falling: each pass as wide as the line and its share of the layer thick. The pre-print check
reads a line's width from its plastic on the layer's whole height, so the ramp's first segments read a fraction of a line
wide, and the ground beside them bare.

**Decision.** Where the outer loop is mitred past the usual bevel, each piece the mitred band adds to the round one
(the outline shrunk and grown back round by the loop's inset) is read as the bead lays it, round, where it keeps more than
the slicing tolerance and a sample (half of `plan.layer.walls.feature.min`, 75 µm at least) from the object's surface:
the pocket is left to the thin areas, which lay a line into it where it is as wide as the narrowest line between walls
(decision 90). A piece reaching the surface keeps the mitred band. The rule adds no number: the inset, the tolerance and
the sample are the walls' own. In the check, a wall segment laid under its layer's top (more than 0.5 µm, under the
file's Z step) and a segment of the same path over the top lying on it (within 5 µm, the arc tolerance's order) are
read as one line: each with the plastic per mm of both. Both distances are the check's reading of the file, not values
of the print.

**Rejected.** Beveling the outer loop again at a tip between parts: the loop opens at the corner, the outline's line
along it with two ends there, which decision 95 removed. Reading every outer tip as laid round, also at the surface: the
thin areas lay a line into the outline's corner past the loop's bead, two ends on the surface where the loop closes
round it. In the check, reading the ramp on its own share of the layer's thickness: its share is not in the file, and
the pass over it lays the rest of the same line.

**Consequences.** TipBetweenPartsTest (a 34 deg tip 8 mm long set in a block, 0.44 mm lines): the widest bare spot at the
tip 0.063 mm; without the rule 0.234 mm, a hole the check refuses; control, the same tip at the surface: 0.234 mm, left
to the outline's corner. ScarfCheckTest (a 10 mm box, its outer loop scarfed): no problem; control, the ramp without the
pass over it: a hole 0.30 mm wide refused on each layer; without the joining, the box with its scarf seam refused. The
catalog: "tip inside a second part" added, no problem; the speck beside a part lays a line into the pockets at the
triangle's two 44 deg corners set in the base, 24 short paths more (48 outer-wall paths), with their seams and
restarts. The regression cases are unchanged: none sets a part's sharp tip in another part.

## 99. Internal solid is laid in no path shorter than two line widths, and a strip of it narrower than a line's spacing is left out (2026-12-15)

**Context.** The shell rule (Regions: every point within an ellipsoid of the surface) gives a steep face a band of
internal solid beside its walls about sqrt(W^2 + (T tan theta)^2) - W wide: a fraction of a line where the face is
nearly vertical. The solid fill laid a band of it as loops along it where a loop of at least half a line fits, and left
a narrower one to the hatch, which crossed it with lines as long as the strip is wide: a zigzag of line ends a fraction
of a millimeter each, and where the strip broke into pieces, a piece of one or two such lines, each a travel of its own,
often a retraction and the restart after it for a dab of plastic. Where a band's pieces met at a corner, a hatch's stub
or a loop round a corner's speck was shorter than a millimeter as well. Sparse infill already left out a stub shorter
than two line widths.

**Decision.** Internal solid (hidden) is held to the sparse infill's rule: no path of it (a hatch's chain, a narrow
piece's loop, a band's piece) shorter than two of its line widths is laid. A narrow piece of it without holes too thin for
a loop of half a line, narrower than a line's spacing, is left out as a hairline is (the hairline rule, narrower than
half a line, already left such pieces out): the walls beside it and the layer over it close it. Both thresholds are the
fill's own line width and spacing; no setting is added. A visible surface (a top, a bottom) and a bridge keep every
line: what they lay is seen, or spans air.

**Rejected.** Laying the strip as one line along its middle, as wide as it: a center line through a region is the walls'
construction, not the fill's, and the band is a shell's rounding, less than one line beyond the walls already laid. Giving
the strip to the sparse infill beside it: the sparse pattern lays nothing in a strip narrower than its cell (its narrow
rule leaves a piece too thin for its loop empty), so it is the same as leaving it out, with more geometry. A setting for
the length: two line widths is the sparse rule's, and the same idea is the same number in both. Merging a short chain
into the next one: the chains are already linked wherever a connector fits; what is left is apart.

**Consequences.** SolidScrapTest: a 20 mm block whose two sides lean in 0.2 mm a 0.2 mm layer has a band of internal solid
narrower than a line's spacing (control) and no internal solid on its layer; leaning 0.16 to 0.28 mm a layer, no internal
solid path shorter than two line widths; a band wider than a line's spacing keeps its loops (control); prisms of five and
six sides narrowing 0.12 to 0.32 mm a layer, each with internal solid laid (control), lay no such path, where each laid
one 0.09 to 0.75 mm long. Regression: the Benchy lays 34 fewer internal solid paths (57 mm less; 20 of them were shorter than
0.84 mm), and no longer lays plastic twice on four of its layers; a few layers over one that now
ends elsewhere start their walls elsewhere, eight more retractions in all (three with ironing); the test plate 11 fewer
paths (59 mm less, one retraction fewer); the coupon with support one strip's zigzag less on each layer from 0.9 to
9.2 mm (625 mm). The catalog: the overhang ladder lays 11 fewer internal solid paths (44 mm less),
65 mm less travel, 11 fewer unretracted travels, 0.7 s less; the stand with a spherical cup one path less.
## 100. The bare-outline rule reads each line by its own width, and judges a point only where a line's disc fits against it inside the model, clear of the lines (2026-12-15)

**Context.** The pre-print check's bare-outline rule probes each outline point half the walls' usual width in, and calls
it bare when no line's middle lies within that half-width and the check's tolerance of the probe, where the model holds
a line there: a disc as wide as the narrowest place a line is laid in fits touching the point, within the check's
tolerance (0.1 mm). Two readings refused outline the planner lays rightly. A line wider than the usual one (a band laid
as one line as wide as it) was read at the usual width, so the outline beside it, inside its bead, read as bare, and two
such places either side of its round end as one stretch with no line between them. And within 0.1 mm of where the disc
fits, a neck narrower than the disc (one the planner lays no line in, narrower than `plan.layer.walls.feature.min` and the
slicing tolerance a side) read as holding a line near its ends, its two faces one bare stretch.

**Decision.** A line covers a probe within half its own width and the tolerance, where it is wider than the usual line;
the test whether a line lies between two bare places reads it the same way. A point holds a line only where the disc,
set against it straight in (on the first layer, against the outline drawn in), lies inside the model, to within the
slicing tolerance, and clear of every line's bead: the ground beside the point holds a line that is not laid. The rule
adds no number: the disc is the planner's own floor, the tolerance the slicing tolerance.

**Rejected.** Narrowing the check's 0.1 mm tolerance in the old fit test: the tolerance also allows for fuzzy skin and
rounding elsewhere in the rule, and a disc fitting somewhere near the point still says nothing of the point itself.
Judging a point by the hole rule's uncovered ground: the hole rule reads closed pieces on its own grid, and a bare
stretch of outline is open to the outside by nature.

**Consequences.** BareOutlineReachTest (a notch's edge with a 0.73 mm line ending on it between two 0.44 mm lines):
nothing refused; read at the usual width, a bare stretch of 0.76 mm refused; control, the middle line left out, refused.
NeckBareTest (a notch reaching to 0.10 mm short of the front, its sides' loops kept a line's width from its corners):
nothing refused; with the old fit test a bare stretch of 0.88 mm; control, a neck 0.30 mm thick with no line in it:
refused. The rule writes no g-code; the catalog's models are refused for nothing new.

## 101. A pocket at a junction between parts is measured with the ground the other filaments' walls leave bare beside it (2026-12-15)

**Context.** Decision 31 keeps a short line where its area is wider than the narrowest place a line is laid in, and
drops the narrower ones as corner voids; decision 98 leaves a mitred tip's pocket inside the object to the thin areas.
Each filament's walls are built alone. Where one part's sharp tip points at a third part's edge with another filament
round both, three pockets meet: the tip's, short of its round bead, and the other filament's two corners either side of
it. At a 53 deg tip with 0.44 mm lines each is under that width alone (about 0.17 mm and 0.13 mm), so none gets a line,
and together they are one hole about 0.25 mm wide, closed in by walls, which the pre-print check refuses. With the tip
tilted 10 deg the hole is 0.30 mm wide, one of the other filament's corners is a tip of its own (53.5 deg), and that
corner's pocket alone is about as wide as a line's floor.

**Decision.** After every filament's walls are built, each outer loop's corner sharper than 60 deg (mitred into a tip)
marks a spot round the tip, as far back as the bead's round end and twice that width more (MultiFilament.tipSpots). Where
another filament's outline comes into such a spot, the ground there that the other filament's walls leave bare, as
their beads lay it (Walls.bare: the loops' and center lines' beads, round, each read the slicing tolerance wider; the
infill region with its lines' reach into its corners), is read with the ground the tip's own walls leave bare. Where the
two together hold a spot wider than decision 31's width that neither holds alone (Walls.joinsWider), the tip's filament
is built again on that layer with the other's ground beside it (MultiFilament.wallsBeside), closed across the boundary
between parts by the slicing tolerance. In its thin areas a pocket is then where a spot that wide fits as the beads lay
it with the ground beside, and does not as the bands read it, judged by where the spot's centers lie (the other
filament's part of the spot may be that wide alone, and what is left of the pocket once the spots fitting without it are
taken off is narrower than the spot); the pocket is handed to the thin areas and its short line kept (Walls.wideBeside).
Where the tips of two filaments meet at one hole, only the filament whose own ground is the larger share of it is built
again for it (on an exact tie, both): two lines there would lie over each other. Every filament reads the others' first
build alone, so none depends on which is planned first; every other layer keeps its first build. Before any Boolean, a
search by distances alone (MultiFilament.spotPatches) finds where round each tip such a spot could still be joined:
centers where a disc that wide lies clear of every bead (the other filament's as Walls.bare takes them off), with each
point read round its rim in the tip's own area or within the tolerance of the other's, reaching into both; every measure
a little easier than exact, for the Booleans' rounding of arcs. Where none could be, nothing is read. Elsewhere the ground
is read first in those patches alone, and in full only where the patches join a spot, so the line is built from the same
ground as before. The layer's polygons are cut to the spots' box before the Booleans, and each bead is taken off the ground as a quad along its segment, with a
disc only where the quads alone fall short of it by more than the discs' own sag: at a line's ends, where its width
steps, and at a corner turning enough to open a notch between the quads. Each layer's reading is kept in the layer cache
by what it reads (the walls and outlines of the group and of those beside it, their widths), so a slice again with the
walls unchanged reads none of it again.

**Rejected.** One pass after every filament's walls that lays a line into ground left bare between parts by the filament
holding most of it: the general rule, also for pockets no thin area offers (two plain corners meeting), a larger change
across every junction, kept for later. Building the filaments one after another, each reading those built before: the
result would depend on the order. Every filament with a tip at the hole laying a line into it: the lines lie over each
other, by less than the laid-twice rule's floor but far past neighboring lines' planned overlap. Beveling a tip another
filament's part closes in: decision 95's open tip line again. Reading such a hole as one per filament in the check: the
void is there either way. A bound that settles every tip before the Booleans: the pockets the thin areas leave at a tip
are those just narrower than the floor, and most lie within about 0.02 mm of it, the same order as the
Booleans' own rounding (arcs within 5 µm, the slicing tolerance); a bound that never wrongly says no cannot decide inside
that band, so those tips are read.

**Consequences.** BarePocketsTest (a 53 deg wedge pointing at a slab of its own filament, 0.02 mm short, a block of a
second filament round them), the wedge upright and tilted 10 deg: nothing refused, and nothing more laid twice than
with each filament's pockets alone; control, each filament's pockets judged alone, a hole 0.25 mm (upright) or 0.30 mm
(tilted) wide refused on two layers. Tilted, both filaments have a tip at the hole: only the block's filament, holding
more of it, lays a line there; control, every filament with a tip there laying one, both do. With the two filaments'
groups in either order, each filament's paths the same; control, each group reading those before it as built again, the
two orders' paths differ. On the two-color Benchy the g-code is the same with the reading and without it. The search
leaves about three of four tips next to another filament to be read, for the reason above, and a few of those join; the
reading then adds about a sixth to a quarter of the walls stage's time there (measured on a loaded machine, from about a
third with the Booleans on every such tip). A slice again with the walls unchanged reads none of it again. The catalog's
measures are unchanged.

## 102. A loop is mitred into a corner its tip stops short of, where the outline has that corner (2026-12-15)

Amends 95 on which tips are corners.

**Context.** Decision 95 adds a loop's mitred tip where the outline shrunk by the loop's inset (its clip) turns by
`plan.layer.walls.corner.turn.min` within the tip, reading the clip's points in the tip or within the grid's rounding
(3 µm) of it. The tip is the fit's corner grown back by half a spacing. Where a side curves near the corner, so that
the corner's angle opens away from it, the fit, shrunk deeper, meets the side where it is steeper: its corner is blunter
than the clip's, and the tip grown from it stops short of the clip's corner (by 25 µm at a 40 deg corner whose side is
an arc of 5 mm radius). The clip's corner then lies outside the tip, the clip turns a few degrees within it, and the loop
keeps its bevel: the tip is laid as a line of its own along the outline, an outer wall's two ends at the corner, on the
layers where the tip falls short by more than the rounding and not on the others.

**Decision.** A corner of the clip past the tip's end, within half the loop's spacing of it (as far as the bead laid
along the tip reaches past it), counts as well where the outline itself has that corner: where the corner's two sides
(each read from the corner to its first point the inset away), moved back out by the inset, meet, the outline turns by
at least `corner.turn.min` within the inset (Walls.outlineCorner). The clip of a band narrowing between two sides that
never meet (a hole beside an edge; a V notch whose tip stops short of the edge across from it) ends in a point as sharp
as a corner's, as near the tip; there the sides moved back out meet on a side of the band or inside it, the outline does
not turn, and the line along the band lays it as before. A tip whose corner lies in it is read as before.

**Rejected.** Counting the clip's points within half a spacing of the tip with no reading of the outline: the clip's end
in the band between a round hole and the edge beside it (the catalog's 1.0 and 1.6 mm webs, 40 to 170 µm past the tip)
counted as a corner, and the inner loop was mitred into the band, cutting short the line along it (the 1.0 mm web's walls
in 43 paths, not 36, its shortest 0.87 mm, not 1.55 mm, with more ground bare and more laid twice). A limit on the
distance past the tip alone: those band ends lie as near the tip as a curving side's corner. Growing the tip from the
clip's corner instead of the fit's: it would reach every band's clip end, whatever the fit's limit.

**Consequences.** CurvedCornerTipTest (a block whose bottom edge meets, at 40 deg, a side curving away from it, an arc
of 5 mm radius; 0.44 mm walls, three loops): one outer loop and no line along the outline, the clip's corner 25 µm from
the outer loop; control (Walls.tipReachesCorner false: the corner read only in the tip), beveled, a line along the
outline and the clip's corner 419 µm from the loop. The catalog: the outer wall in fewer pieces with fewer seams on the
leaning letters (366 to 362 paths, 387 to 379 seams), the dipped ridge (85 to 73, 118 to 94) and the ridge beside a
second part (130 to 118, 167 to 143), with fewer visible restarts and less travel; the speck beside a part and the
tip inside a second part within 0.4 mm of inner wall; the webs and the walls' bare and doubled ground unchanged. The
regression cases: the 3DBenchy (both its cases) on 8 layers, the outer wall in 4 fewer pieces and the inner wall in 4
fewer, each layer's wall length within 0.8 mm; the pre-print check unchanged.

## 103. A plan file records the plate's layout, and a slice that lays it out elsewhere is refused (2026-12-17)

**Context.** `plymeld plan -o` writes each decision as a lock, but the layout is not one decision a value can lock: the
slice lays the plate out again from the poses, the objects' order and placement, and the gap between objects. The plan
file wrote the order (`objects.printing`), the pose switch, and the placement, but not `plan.objects.gap` or
`plan.objects.order`. A gap given to `plan` on its command line was in the plan's layout and not in the slice's, and a
slice given the plan file alone laid the objects out again at the default gap, one outer-wall width apart. Nothing said
so, and the pre-print check passed, as it reads the g-code against the objects where they were placed.

**Decision.** The plan file writes, under `[plan]`, `objects.gap` and `objects.order` where the config sets them, beside
`pose` and `placement`. Each object's table writes `position`, the center of its box's bottom on the bed (x y, z 0),
where the layout put it (`plan.object.<key>.position`). The position is a record, not a lock: the slice lays the plate
out from the plan's values as before, and compares each object's center, written as the plan file writes it (six
decimals of a millimeter), with its recorded position. Where any object lands elsewhere, the slice (and the window's,
which lays the plate out the same way) is refused, naming each object's two positions and what the layout is worked out from, the
gap in force among them. A re-plan decides the layout again: a position line is dropped with the other unkept plan
lines.

The other plate-scope values the plan reads are the order (written), the pose switch and the placement (written), and
now the gap and the order one at a time. Pauses, the bridge order, the purge tower, and tool changes are settings the
slice reads, not decisions of the plan, and a plan file does not carry them.

**Rejected.** The position as a lock, each object placed at its recorded point: it needs a third way of laying out
(beside rows and as-given), with the bed and the head's reach checked for points a user may edit, while the cause here
was a value the plan file left out. Writing the gap always, the default too: unset, the gap is the outer-wall width,
which the slice works out from the same config, and a written number would hide a later change to that width behind a
lock. A warning in place of the refusal: the objects would print where the plan did not say, and on a plate laid out
for removal or one at a time that is the failure the gap was set against.

**Consequences.** PlanLayoutTest: three copies of a block planned with a 5 mm gap on `plan`'s command line; the plan
file holds the gap and three positions, and a slice from the file alone lays the copies where the plan did. Controls:
the file without its gap line, as written before, is refused by the slice naming the positions; without its gap and
position lines it slices at the default gap. Every plan file and every g-code's recorded plan gains the position lines
(the regression cases' source blocks).

## 104. A plan file records the inserts it planned with, and a slice with another insert is refused (2026-12-17)

Amends 103 on what a plan file carries.

**Context.** A planned insert (`plan.insert.<key>`, or an object's `plan.object.<key>.insert.<key>`) is a requirement
the plan is made with: its socket's faces are covered (no support proposed there), and the slice pauses above its top
and lays the layer over it onto the insert. The plan file wrote the decisions made with it (the bands, the support
spots) but not the insert. An insert given to `plan` alone, on its command line, was missing from a slice of the plan
file: the print had no pause, and the socket's roof was bridged over an empty pocket, with nothing said.

**Decision.** `plan -o` writes each insert it planned an object with under the object (`insert.<key>.min`, `.max`, and
`.top`, in the model's own coordinates, `top` written even where it was the box's top), so the slice reads it back as an
insert of the object. A slice given a plan file that records the object's inserts (one recording its position, 103)
compares each insert set outside the plan file (the user's config files, `-cv`) with the plan's: one the plan does not
hold, or one whose box or top differs from the plan's insert of that key, is refused, saying both and the inserts the
plan holds. The bands and the support spots are locks read from the plan file and cannot differ from the plan's; the
insert is what changes the print beside them (a pause, a covered socket), so it is what is compared. A re-plan decides
again with the inserts the config gives; the plan file's insert lines are dropped with its other unkept lines.

**Rejected.** Comparing the slice's posed inserts with a record of the plan's: the recorded insert is the plan's own
value, read back, so a record beside it says nothing more. Letting the plan file's insert win silently over the user's
of the same key (the object's own wins over the plate's): an edited insert would not print as edited and nothing would
say so.

**Consequences.** PlannedInsertCliTest: the pocket block planned with the insert on `plan`'s command line; the plan file
holds the insert, a slice from it alone pauses above z 5 and lays no bridge, and the same insert given again in the
user's file slices. Controls: an insert of another key is refused by name; the plan's insert with a lower top is
refused, both tops said; the plan file without its insert lines (as written before) slices with no pause and the roof
bridged. Plan files of objects with inserts gain the insert lines; the regression cases have none.

## 105. Support has speeds of its own: its interface at the bridge speed unless set, its body at the machine's print speed unless set (2026-12-21)

**Context.** Support and its interface were hidden lines, laid at the machine's print speed (the fastest printing move)
as the inner walls and the infill are. An interface line lies across the body's lines under it, a few millimeters
apart, and spans the air between them as a bridge does, and a branch's tip is a loop under a millimeter across: both
were laid at the machine's fastest speed, where a bridge is laid at the bridge speed so that it holds its line over air.
No setting could slow them.

**Decision.** Two settings, unset by default: `plan.support.interface.speed`, the interface's lines (the layers under
the object and those on the model support stands on, both one feature), unset = the bridge speed
(`plan.mechanism.motion.bridge.speed`), since its lines bridge; and `plan.support.speed`, the body's lines (its branches'
loops and lines), unset = the machine's print speed, as before. Each is no faster than the machine's print speed
(`hardware.machine.<key>.motion.print.speed`), which no printing move passes and which the pre-print check holds every
printing move to; the print-speed factor, the melt cap, the minimum layer time, and the object's speed cap apply to them
as to every line, and support on the first layer keeps the first layer's speed. They are set for the plate or an object,
not a part: a column of support holds up several parts, and the writer lays support with its object's settings (as the
support's filaments, 76). The writer reads them where it gives each feature its speed; the time prediction reads the
g-code's feeds and the pre-print check its print-speed limit, so both agree with the writer without reading the
settings themselves. The planner's quick time estimate (for weighing retraction) does not read them: it lays every
hidden line at the print speed and bridges too, and a speed it read would make a change of support speed plan the
layers again.

The names follow the schema's rule for a thing's speed (`<thing>.speed`, as `wave_overhang.speed`, `ironing.speed`,
`scarf_seam.speed`, `motion.bridge.speed`) under the support's own keys (`plan.support.spacing`,
`plan.support.interface.spacing`); `print.speed` is used only where a thing also has a travel speed (the machine's
motion, an arched bridge's), which support does not.

**Rejected.** The interface at the print speed unless set (the old behavior kept, a setting added): an interface line
spans air between the body's lines, and the bridge speed is the one value the job already gives for a line over air.
Only the interface's lowest layer at the bridge speed (the one over the body's lines; the layers above lie on interface
lines): the interface's layers are one feature in the program, the bottom interface on the model included, and a split
is a change to the program's features, larger than this; left for later. A body speed derived from the bridge speed or
the visible speed: no reason holds for any machine; unset, the body stays at the print speed until a print measures
otherwise. Keys ending in `print.speed` under the support's (support's print speed, the interface's print speed):
`print` distinguishes a printing speed from a travel speed, and support has no travel of its own. Refusing a value over the machine's print speed: the description says it is capped, and a cap keeps
the plate's and an object's value usable on a slower machine.

**Consequences.** Every print with support lays its interface slower (at the bundled bridge speed, 30 mm/s, where it
was at the machine's print speed, capped by the melt rate), and takes longer by that; the body is unchanged.
SupportSpeedTest slices a T (a 10 mm post under a 30 x 10 x 4 mm bar) with support locked on, the machine at 100 mm/s
and bridges at 20 mm/s: above the first layer every interface line at 20 mm/s and every body line at 100 mm/s; the
body's speed set moves only the body, the interface's only the interface; set at 150 mm/s both are laid at 100 mm/s and
the file is accepted; set for the object, its body moves. Control: the writer's interface rule at the print speed fails
every case but the one set over the print speed. ScopesTest: a part's support speeds are refused, an object's accepted.

## 106. Support is read for whether it stands: each layer's lines on what the layer below holds up, from the bed up (2026-12-21)

**Context.** Support is plastic like any other: a line of it laid over nothing sags and holds nothing up. Nothing read
whether it stands. The pre-print check asked only that a planned support spot has some support line in it, and the
tests of the generator held level undersides and specks, never a sloped face. A sloped face reaches the generator as
one strip per layer, each further out than the one below by more than a layer holds; tree support's roof copies those
strips, so its interface is a sheet following the slope, held only where a tip stands under it, and its lines between
tips span air at a fixed angle.

**Decision.** Two readings of one rule. Support stands where each layer of it rests on something laid on the layer
below within the filament's overhang step (`plymeld.model.Overhang`, the rule a layer of the model is held by): held
support, the model, or the bed, read from the bed up, so a line resting on support that stands on nothing stands on
nothing. A stretch unheld between two held places, no longer than the support's spacing (`plan.support.spacing`), is
a bridge and counts as held, as an interface line spans the body's lines. Beside the model, support within the side gap
(`plan.support.gap.side`) and the step of the model's layer below is held by it; over the model's top, support no
further above it than the bottom gap (`plan.support.gap.bottom`) and a layer.

- `SupportStanding` (plymeld-core) reads generated support (`LayerSupport`) on its areas: each layer's laid area (loops
  grown by half a line, the body, the interfaces), its held part, and the rest. The bridge is a piece of unheld area
  touching held area in two places, as far apart along the line between them as the piece is long that way, and no
  longer than the spacing. It also reads holding: for each face chosen for support (`Supports.Faces`, moved from tree
  support to be shared), the share of its footprint with held top interface under it at the top gap. A test reading
  for the generator; nothing in the planner reads it yet.
- The pre-print check reads the g-code's support and interface lines (`SupportStandingCheck`), each layer by its height
  (a support column laid before the model beside it is read in place), in pieces along each line: a piece is held where
  both edges of its bead, across the line, lie within the step past a held bead of the layer below (not necessarily the
  same one: a line in the groove between two lines rests on both); a run's unheld stretch between two held ones, no
  longer than the spacing, is held. It reports one line per object: the length on nothing, the layer with the most, and its longest
  stretch, with a picture of that layer. A warning, not a refusal: tree support lays interface across air between its
  tips, and refusing would refuse every print with support until the generator stands by construction.
- The catalog records `support_unheld_mm` for every case that lays support.

The distances are the step, the spacing, and the gaps, all settings already; the rule adds none for the print. The
readings' own tolerances are geometric: the check cuts lines into 0.05 mm pieces and allows 0.005 mm for the file's
rounding; the area reading takes two places within 10 µm of a piece as touching it.

**Rejected.** A minimum size for support pieces (decision 96 already rejected it: a size says nothing about what a piece
stands on). Reading the check on areas, as the generator's reading does: the g-code holds lines, and an interface line
crossing a body line is held where it crosses and bridges between, which only a reading of lines sees. A line's center
alone over a held bead or within the step of it: a dense interface layer over another, half of it on nothing, read
almost all held, each line within a line's spacing of a held neighbor; its edges are what hang. Counting the
model beside support as holding it at any distance: support kept a side gap off a wall is not on the wall. A refusal
now: every print with tree support would be refused.

**Consequences.** `slice` warns, per object with support that rests on nothing, beside the held-bridge rule's warnings.
SupportStandingTest: hand-built stacks: a column from the bed is held; one layer shifted 1 mm reads unheld there and on
the layer above it; shifted by the step it is held, 20 µm past the step a sliver is not; a roof with no body under it
holds its face 0 %, on a body 100 %; a strip spanning two body strips 1.6 mm apart is held, 3.6 mm apart or held along
one side only it is not. On tree support as generated, a block whose underside rises 0.3, 0.5, and 0.75 mm a layer at
0.08 mm layers and 0.3 mm a layer at 0.2 mm, and a level underside on a post, are measured, the reading held to cover
exactly what was laid; the limits a support that stands meets (under 2 % of the top interface unheld, each face over
95 % held) wait for a generator that lays a body under every roof. SupportStandingCheckTest: two columns of lines from
the bed say nothing, one layer of them shifted 1 mm is found with the lines over it (12 mm on two layers, the worst
layer and stretch said), shifted 0.1 mm nothing; an interface line across columns 2 mm apart is held, 4 mm apart found;
lines on the model's top across a one-layer gap are held, two layers above it found; without the rule asked for, no
reading. The catalog gains `support_unheld_mm` on its three cases with support; nothing else moves.

## 107. Support is a roof over a sparse body that goes straight down; a face is laid whole or not at all (2026-12-21)

Amended by 134: a face is held as far as its roof stands, no longer whole or not at all.

**Context.** Tree support stood its roof on tips at the points of a lattice, needles a line or two across, and laid the
roof as the face's per-layer strips beyond the step. On a sloped face the roof was a sheet leaning with the slope, held
only where a tip stood under it, and its lines between tips spanned air (decision 106's reading found it). Between tips
on a level face, too, nothing carried the interface. A tip's place was chance: the lattice's points that fell in the
overhang. Decision 96 left a face out where no piece stood, but kept the tips.

**Decision.** One style of support (`Supports.generate`), each layer's area on the area of the one below:

- The roof: under the overhang of layer k, after the top gap, on the `plan.support.interface.top_layers` layers below,
  the layer's downward area (its outline beyond the layer below, no step allowed) where its overhang is kept, less the
  model grown by the side gap. A sloped face's strips then join into one ribbon a layer, with no step-wide slits.
- The body: all support on layer j is the roof there and everything support covers on layer j + 1, less the model on j
  grown by the side gap; the body is that less the roof. It goes straight down until it meets the model or the bed. It
  is laid as a loop half a line in and lines inside it at `plan.support.spacing` and `plan.support.angle`, on one phase
  for every layer (the first's too), so each line lies on the same line of the layer below. A piece of body too narrow
  for its loop beside the roof is laid as interface with the roof.
- The body's edge beside the roof lies on a line of the body's grid (`Supports.Grid`: `plan.support.angle`, and the
  body's pitch, `plan.support.spacing` plus the support line's width, from `Supports.Laying` (decision 108), on Hatch's
  global phase; the planner lays the body's lines by the same grid, so the two cannot part). Where the roof takes the body's edge a layer at a time (an underside sloping
  along the lines, the body narrowing upward faster than the step), the loop left between two lines would lie over the
  gap between two lines of the layer below, held along one edge only. So, in each band between two neighboring lines, the
  part of the loop's line (the body half a line in) that does not span the band from line to line is left off where it
  meets the roof's edge and the roof lies across the lines from it: the loop is centered on the line at or inside where it would have been, over that line of the
  layer below or the loop on it, and what lies between it and the roof is laid with the roof as interface, its lines
  crossing the lines below a spacing apart. An edge running across the lines is not moved (the loop crosses them a
  spacing apart, as an interface line does), nor an edge along them whose band meets the roof only at its end (the
  roof beyond the body along the lines); an edge away from the roof (the body going straight down) has its loop on the
  loop below. A body that spans no band from line to line beside the roof is laid as interface whole.
- Bottom interface and `plan.support.from_bed_only` as before; the latter now keeps on each layer only what lies over
  what is kept on the layer below, exactly, with no step allowed, so support standing on the model goes with everything
  over it.
- Decision 96's intent stands and its mechanism changes: a face (`Supports.Faces`) is laid whole or not at all. Bottom
  up, a roof piece stands where it reaches within the step of what the layer below lays (the body where its loop is
  laid, interface that stands, the model's outline), not counting body laid as interface beside the roof (a body
  narrower than a line all the way down, in a narrow hole, would otherwise hold its roof as interface layer after
  layer). A face none of whose pieces stands loses its roof and the body under it, and the rest is worked out again
  until nothing changes.
- `plan.support.column.width` unset is two support lines (a tip's diameter was the stand-in); the narrowest place the
  search will put support (`decide.Support.minRegionWidthMm`) is that width with the side gap on both sides.

The tree's five settings (`plan.support.tree.tip_spacing`, `.tip_diameter`, `.branch_diameter`, `.widening`, and
`.branch_angle`) are removed, each with a migration note naming the body's own settings; an imported profile's
`tree_support_*` keys are reported as not read. The construction adds no number: the spacing, angle, widths, gaps, the
step, and the interface layers are settings already. Its tolerances are geometric: 10 µm for a sliver touching the
roof, 5 µm off the step for the offset's chord.

**Rejected.** Tips along every sliver of a face: many more tips, each still a needle; the interface between them still
spans air at a fixed angle, and merging collapses neighbors into one circle, not a rib. A crown of ribs on tree trunks:
on a slope the crown's bottom slopes too and needs the same support one level down. A minimum size for support pieces
(decision 96 rejected it already: a size says nothing about what a piece stands on). Narrowing the body downward by the
step a layer, toward a column's width: it would recover a tree's saving with every layer standing, but needs a rule for
how slender a tall column may stand, a number nobody has measured; listed as next. A body's own lines on alternate
phases (as infill alternates): a line over the gap between two lines below is held by neither within the step.
For the edge beside the roof: leaving out the loop there, the body's lines ending at the edge with no loop: the loop is
one closed path, and cut open it adds starts and stops at every narrowing layer, while a loop centered on a line rests
on the line below as a body line does. The loop's outer edge on the line (the body's edge at the line, the loop half a
line inside it): its bead lies half a line off the line below, beyond the step wherever the step is under half a line. A line
added under the loop on the layer below: that layer's edge then needs the same, down to the bed. Every edge of the body
on a line, not only the one beside the roof: a body going straight down beside the model's side gap already stands on
its own loop, and pulled back to a line it leaves the roof above overhanging it by up to a spacing.

**Consequences.** Support takes more plastic and time than the trees did (the body is about a line in every spacing of
the air under a face) and lands on the model where a tree might have leaned to the bed. The pre-print check's standing
reading stays a warning. SupportStandingTest holds the generator, on a block whose underside rises 0.3, 0.5, and 0.75 mm
a layer at 0.08 mm layers and 0.3 mm at 0.2 mm, and on a level underside on a post, to under 2 % of the top interface
unheld and each face over 95 % held (each 0 % and 100 %); a face's footprint is read there less the model grown by the
side gap on the roof's top layer, where support is kept off by rule (the first strip of an underside rising from a wall
lies in the wall's side gap: 6 % of the slowest ramp's footprint). SupportBodyTest (in place of TreeSupportsTest): under
a T the body goes straight down, the same area on every layer; from the bed only, nothing over the block; a tunnel
rising through a block keeps its ceiling's roof on the body in the shaft and a piece put in the tunnel's air is found;
a tunnel 0.9 mm wide gets no support at all, a 2.5 mm one does; a sloped face's roof covers its downward area; each body
line lies on a line of the layer below, half a pitch off is found; the same input gives the same output. A sample of
support under a ramp, cut and from above, in `docs/renders/`.

The area reading (decision 106's `SupportStanding`) counts the body's inside as laid; the g-code's lines show where the
body's edge beside the roof would lie between two lines below. With that edge kept on a line, the catalog's overhang
ladder (fins at 55 and 65 deg, their fronts along the body's lines) reads no support unheld (33 mm with the edge left
where the roof meets it, 7 mm with tree support), as its two other cases with support do; its support takes 2.7 mm more
filament (546 mm of interface line where it laid 327 mm, 275 mm of body line where it laid 403 mm). SupportBodyTest
holds a fin whose front runs along the lines and moves out 0.23 mm a layer against a 0.14 mm step: the loop beside the
roof on every layer lies within the step of a line, the loop, or interface of the layer below; control: the loop at the
body's edge, over a body laid to its edge below, is found on most of the layers. The check stays a warning.

## 108. The search weighs support's plastic as the generator lays it, from the settings it lays support by (2026-12-21)

**Context.** The search's support plastic (support.mass or support.volume, the support time in the quick time
estimate, and `support ~N mm³` beside a decided technique) was the column of air under the faces needing support, each
face's area times its height. Support is a body of lines a spacing apart under a few layers of interface (decision 107),
so the plastic is a fraction of the air: on a level underside 10 mm up, laid with the bundled values, the column read
3.7 times what the slice laid. Every weighed choice counted support as that much dearer, and the number shown was as
far off.

**Decision.** `SupportPlastic` estimates what the generator lays under a set of faces, from the values it lays support
by, held in one place (`Supports.Laying`, which the planner reads for the body's and the interface's pitch and the top
gap too): the line width, `plan.support.spacing`, `plan.support.interface.spacing` (unset: bead contact),
`plan.support.interface.top_layers` and `.bottom_layers`, and the top gap (`plan.support.gap.top`), at the layer height
the plan lays at each face's height.

- Each face's column, from its center down to the bed, under its area seen from above: no plastic in the top gap; the
  interface layers below it, one bead (the writer's bead model) per interface pitch; the bottom interface the same; the
  body between them, one bead per body pitch.
- The body's loop, one bead around it on every layer, less the lines a line in from its edge that it takes the place
  of, along the body's side: the set's outline seen from below (each edge no other face of the set shares, its length
  seen from above times the body's height under it), and, where a sloped face meets the layer, the face's contour, whose
  length summed over the heights is the face's area times the sine of its tilt.

A set is the faces one estimate is of: every face needing support (the switch on, less the regions support is kept off,
plus the locked spots' faces), the faces a plan's spots hold, one overhang region, one locked spot. The loop runs around
the set, not each face, so the estimate is of the set as one, not a sum of its faces'. Without the settings (a decision
made from no job), the estimate is the air column, an upper bound. The switch off still adds the plastic under every
face needing support to the quick time estimate, as the air column was, so a locked switch does not change which
candidate is faster.

Support's plastic is scored against a unit of the same plastic. Support's measures are scored as ln(1 + value / unit)
(`Scoring.UNIT_LOG`), the unit for the plastic one pad's column `PoseDecision.PAD_COLUMN_MM` (10 mm) tall,
the pad the body's spacing squared. That unit was the column's air while the values were air; with the values the
plastic laid, a unit of air made every value read a fraction of the units it is: with the bundled values, the body of
one pad's column cost ln 1.15 where the scoring means one unit to cost ln 2. The unit is now the plastic the body lays
in that column (`SupportPlastic.bodyColumnMm3`, through `Supports.Laying.bodyMm3`: one bead per body pitch, at the
line width and the settings' layer height, the same definition the estimate lays the body by), and the air column only
where the estimate is the air column too (no settings), or where no layer height is known to lay it at. With the bundled values for a
0.4 mm nozzle (0.4 mm lines, `plan.support.spacing` 2 mm, 0.2 mm layers) the pad is 4 mm² and the unit 5.95 mm³, where
the air column was 40 mm³ (computed: a bead of 0.0714 mm² per 2.4 mm pitch, per 0.2 mm layer, over 4 mm² and 10 mm). The
column's height stays a stand-in.

**Rejected.** The body's line share of the air column alone (the plan's first form): the loop around a 10 mm wide
region is about as much plastic as the lines inside it. The loop from each region's box: a region's box is not its
outline (a diagonal sliver's box is wide), and with the switch on no regions are surveyed. Generating the support for
each candidate and measuring it: exact, but a support generation per candidate plan in every pose searched; the
finalists' full prediction already measures their g-code. Each column from what it stands on rather than the bed: a ray
down from every face, where the survey casts one per region; left for later, so the estimate is an upper bound under a
face over the model. For the unit: the air column kept (the units would not match, the values a fraction of a unit of
air); the whole column as the estimate lays it (`Supports.Laying.columnMm3` with the top gap and the interface, and
the loop around the pad): a column of one pad is not a region, its loop would be most of its plastic, and the gap and
the interface are laid once under a face whatever its height, where the unit scales the plastic that grows with it. A
new height for the column, to keep the unit near the air unit's size: the unit names what one unit of support is, and
the 10 mm stays a stand-in until the scoring is calibrated.

**Consequences.** The number shown beside a decided technique is a fraction of what it was, the plastic laid. Scored
against a unit of the same plastic, support counts the units its plastic is: a set of faces whose interface and loop
are a large share of it (a short column, a narrow region) counts more units than its air column did, one whose body is
most of it about as many. Under the 10 x 10 mm wing 10 mm up below, laid at those values, 49 units (ln(1 + x) 3.91)
where the air column against its air unit read 25 (3.26), and the plastic against the air unit 7.3 (2.12). A decision
weighing support is weighed with that support term, which can change whether support is taken, the pose, or the layer
height chosen. What the estimate leaves out: the gap kept beside the model (the body less the model grown by the side
gap), the first layer's wider lines, the lines' links along the body's edge, the speck filter, a face no body can stand under, and a column standing on the model (counted to the bed; amended by 134).
SupportPlasticTest (plymeld-commands) slices a T (two 10 x 10 mm undersides 10 mm up), a ramp (an underside rising 15
degrees from the bed to 4.6 mm), and a shelf (a 10 x 10 mm underside 16 mm up) with support on, and holds the estimate
within 15 % of the support and interface plastic the g-code lays (the filament's E, its diameter and flow set by the
test); it reads 576 against 540 mm³, 155 against 158, and 440 against 409. Control: the air column under each (2000, 391,
1600 mm³) is 2.5 to 3.9 times what is laid, outside the bound, and the test run with the old estimate fails all three.
SupportTechniqueTest works one region's plastic by hand (291.685 mm³ under a 10 x 10 mm wing 10 mm up at 0.2 mm layers)
and holds the switch on to the sum of the two wings; control: without the settings, the air column (1000 mm³). It
works the unit by hand too (5.95 mm³ for a 4 mm² pad at those values) and holds it to the estimate's own column 10 mm
taller less the column (`Supports.Laying.columnMm3`: 10 mm more body and nothing else); control: the air column's
40 mm³ fails both.


## 109. Wave overhangs are weighed against support per overhang region; the switch on means support only where nothing else lays the face (2026-12-22)

**Context.** Wave overhangs (`plan.faces.under.technique = "wave_overhang"`, bundled) grow an underside's area over air
from the material beside it. They were laid only where support was not: with `plan.support.enabled = true` every face
too steep to hold itself up got support (decision 12), so nothing was left to the waves; unset, the search weighed each
overhang region's support against its droop as laid, and an overhang hanging off one side further than a line width was
a cantilever whose support was required (decision 69), even where the waves would have laid it. The waves were never
counted as a way of laying a region.

**Decision.** Each overhang region of support's survey (the faces too steep to hold themselves up, clustered) is laid one
of three ways: as laid, with support, or with wave overhangs.

- The waves reach a region whole (`WaveReach`) when: it lies within `plan.faces.under.from` and `.to`; its box is at
  least `plan.technique.wave_overhang.neck.min` across both ways; each sloped face's area over air on a layer (the layer's
  height over the face's slope) is at least `neck.min` across and within `plan.technique.wave_overhang.reach`; each
  reading of its layer over air (its lowest layer, and each level face higher up, as the cantilever check reads them,
  decision 69) is anchored on one side only (a span between two supports stays a bridge), and reaches at least `neck.min`
  and at most `reach` from the section below. A region whose box overlaps one they do not reach is not theirs (support's
  boxes cannot tell the two apart). Flat layers only.
- A region they reach and the plan leaves without support droops by `plan.technique.wave_overhang.droop_share` of as
  laid's droop (unsupported_area), is not scarred, and adds its beads' time (its area over `spacing`, at `speed`) to the
  quick time estimate.
- `plan.support.enabled = true` means support only where nothing else lays the face: every face too steep to hold itself
  up gets support but those of a region the waves reach, which get the waves (the slice keeps support out of the region's
  box: `TechniquePlan.waves`). This supersedes decision 12's "`true` = every face that needs support".
- Unset, support's proposal for a region the waves reach is weighed against the waves (it removes only the droop they
  leave, and saves their beads' time), and is never required; a region past their reach is weighed against as laid, and
  a cantilever there is still required.
- `false` lays no support; a region the waves reach is weighed with their droop, and the warning that a region has
  nothing under it is said only past their reach.
- `reach` (bundled 12 mm) and `droop_share` (bundled 0) are settings, placeholders until the filament plate's wave shelves measure
  them, per filament (decision 110). Without them, or with `plan.faces.under.technique = "as_laid"`, nothing changes from before: no region is the
  waves'.

The under technique stays a lock, so the choice between as laid and waves within reach is the lock's (a region within
reach and unsupported is waved); past reach, the planner still grows what fronts it can, weighed as laid.

**Rejected.** Waves everywhere they could grow, with the switch on, and support only where the planner grew none: the
switch would turn on the planner's result, not a rule the search can weigh, and a region the waves cover in part (past
their reach) would get neither. Partial credit for a region the waves reach in part: the reach is read as one number per
region; left for later, with the plate that measures the reach. A new switch value ("support only where needed") beside
`true`: the user-facing meaning of `true` is "support where it is needed", and a region the waves lay does not need it.
The waves' reach as the cantilever check's line width (one line out): it is the waves' whole point to reach further.

**Consequences.** A shelf, a T's bar, or a ramp stepping out wide enough per layer, within 12 mm of its anchor, is laid
with waves and no support, with the switch on or unset; a print that wants support there sets
`plan.faces.under.technique = "as_laid"`, a smaller `reach`, or a region's `support = "always"`. A ramp whose layers step
out less than `neck.min` (a 20 degree slope at 0.2 mm layers steps 0.55 mm, under 0.7 mm for a 0.4 mm bore) is still
supported: the planner grows no wave in it. With the switch on and the bundled under technique, support's survey now runs
(lazily, as unset: when a pose is detailed), so the search reads the regions there too. The decision's facts name each
region given to the waves and why, and each region they do not reach and why. WaveOverhangReachTest (plymeld-commands)
slices a 6 mm shelf off a post with the switch on, unset, and off, and a 20 degree ramp with the switch on: waves and no
support under the shelf (the switch on or unset), no warning (off), support under the ramp; controls: the reach set to
3 mm, under the shelf's depth, gives support and no waves (on, unset) and the warning (off), and the cases on, unset and
off fail before this change (on and unset: support under the shelf, no waves; off: the warning). Its sample toolpath, the
shelf past the reach beside within it, is `docs/renders/technique_wave_overhang_over_support.png`. The tests of support
itself (its speeds, plastic, locks, the cantilever rule and the kept decisions) lay their undersides as laid, since their
small overhangs are now within the waves' reach. A wave overhang's layer reads the support of the layers below it, so the
layer cache's key for a layer's paths holds that support too. The regression cases write the same g-code (their source
blocks gain the two bundled values) and no measure of the catalog moves.


## 110. The filament plate's wave shelves measure the wave overhangs' reach and droop share, per filament, in one band (2026-12-23)

**Context.** Decision 109 weighs wave overhangs against support per overhang region by two settings,
`plan.technique.wave_overhang.reach` (bundled 12 mm) and `.droop_share` (bundled 0), both placeholders: no plate measured
them. A wave overhang holds out as far as its beads cool and stiffen before the next front leans on them, which is the
filament's (its melt, its cooling, its temperature) as much as the machine's, as the overhang share and the ironing values
are.

**Decision.** A family of the filament plate, the wave shelves (`Part.WAVES`, `--tests waves`, on the plate by default),
read back by `calibrate filament readings` and `values`.

- Geometry. A spine along the plate's back (as deep as a bridge pier, 3 mm) and, off its front, one-sided shelves at
  stepped depths, each depth twice side by side: a waved shelf, a gauge, and the shelf's control, the pairs left to right
  shallow to deep. Depths: a third to five thirds of the waves' reach in thirds, to 0.1 mm (4, 8, 12, 16, 20 mm for 12),
  so the reach sits in the middle with two depths on either side; `--wave-depths` gives others; a depth under one bead
  (the bore) or out of order is refused, and a row too wide for the bed is split by the plate's own packing. The shelves
  are as wide as an overhang ledge (8 mm) and as far apart as the ledges (3 mm), and as thick as the bases (3 layers: the
  plate's own solid slab).
- The waved shelf's first layer is laid by the slicer's own wave generator (`WaveFronts.overhangBeads`, the function the
  planner's plain wave overhang lays through): the waved shelves' area over air grown from the spine with the job's
  `plan.technique.wave_overhang` values (spacing, overlap, neck.min, area.min, line.area, speed), each bead at its section's
  flow per mm. A test slices the spine with the waved shelves on it and requires the plate's beads to be the slice's.
- The control is laid as a slice lays a one-sided area as laid (decision 68): bridge lines from the spine out, a bore
  wide, at the bridge speed and flow, evenly spaced across the shelf. Above the first layer every shelf is solid.
- The gauge. A post in front of and between each pair's free edges, its back face in the plane of the edges, its top at
  the shelves' underside, stepped down its front: a step is the ruler's notch height (1 mm, rounded to whole layers), every
  other step cut back by the notch depth, the first under the shelves cut, to the base. A free edge is read as how many
  steps it hangs below the gauge's top (0 level, 1 within the first step, ..., or past). At least two steps (one for the
  held rule and one past it) are needed.
- One band. The shelves stand on the top read layers of the band nearest the filament's print temperature (`--print-temp`,
  as the fit test's pedestal) among those with room under them for two gauge steps; the plate's other bands carry no wave
  shelves (the page and the values' comment say so).
- The values. Reach: the deepest waved shelf that held with its free edge within one gauge step of its underside
  (`Waves.HELD_STEPS`, the gauge's resolution), every shallower one too; every shelf holding gives the deepest, said as a
  lower bound. Refused: the shallowest shelf not holding (the reach is under the plate's shallowest depth: a plate with
  shallower shelves measures it), and a shelf holding past one that did not (out of order). Droop share at the reach's
  depth: the waved shelf's steps down over its control's, at most 1; a control past the gauge counted as the gauge's whole
  range (the share then an upper bound, said); neither hanging gives none (nothing to share), the waved shelf hanging where
  the control did not gives 1. Both are written as the filament's (`hardware.filament.<key>.technique.wave_overhang.reach`
  and `.droop_share`, the technique's filament scope, as the ironing values are), into the file that defines the filament,
  with the plate, its conditions, the readings, and the rule in the comment, source "Measured"; one journal entry, undone
  with `plymeld journal --undo`.
- The readings sheet (`FilamentRecord`) is built per test, so the filament plate's other families can read back later
  through the same `readings` and `values`; so far it carries only the wave shelves.
- The conditions. A reach and droop share hold for the conditions they were measured at, so the sheet carries them,
  read-only, from the plate's g-code: its `wave_shelves` and layers conditions verbatim (`conditions`,
  `plate_conditions`), and read off them the layer height, the bore, the band, its nozzle temperature and fan, the
  waves' spacing, bead width, and speed, and the gauge's steps and step; the filament and tool beside the plate line. The
  `wave_shelves` condition names the bore; where it names none, the bore is the beads' width (the plate lays its waves
  the bore wide), and the sheet and the comment say so. `values` refuses a sheet whose conditions are missing (one
  written without them is written again from the plate's g-code, its readings copied over, as a sheet whose depths are
  not the plate's is) or disagree with themselves (a field not what its conditions give, a shelf's depth not the
  conditions', the filament or tool not the plate line's), and a `--tool` other than the plate's. The comment's
  "Conditions:" line says the layer height and the bore, then the `wave_shelves` condition, as the pressure-advance
  values' comment says its plate's conditions. Nothing reads them back yet: the planner uses reach and droop share
  whatever the layer height or bore it slices at; the record lets a later change match them without guessing.
- The plate's exact paths honor a bead's own flow per mm (`Extrude.ePerMmOverride`), times the cell's flow ratio, as the
  sliced paths do; nothing set it on a calibration plate before.

**Rejected.** A set of shelves per band, stacked: a band is 3.2 mm tall at 0.2 mm layers, less than a failed shelf
droops, so a shelf would hang onto the band below's shelf or gauge; terracing them apart needs a row per band, too wide
for the bed. Its own plate: the shelves need the filament plate's bands, base, ruler, and packing, and are one family
among the filament's others. A dial or printed scale read with calipers: the gauge is read by eye, as the ledges and
ruler are, and its step is the plate's notch height. The reach as the deepest shelf that did not fall at all: a shelf
that stands but hangs several millimeters is not what the planner should lay a face with. The droop share from the
deepest shelf: past the reach the waves are not used, so the share that matters is at it. Writing them as the machine's
or the tool's: the cooling and the melt are the filament's. The conditions as keys beside the values (as the first-layer
window keeps its bore, `first_layer.window.<plate>.bore`, which a slice matches against the tool's): nothing would read them yet,
and the key and its matching rule belong to the change that uses them; until then they are the comment's, as the other
measured technique values' are.

**Consequences.** `calibrate filament` gains `--wave-depths`, and `--print-temp` places the wave shelves as well as the
fit test; on the sample config the shelves add about 31 minutes and 4.2 m of filament with their base (the plate's whole
prediction: 3 h, 30 m). `calibrate filament readings` and `values` are new subcommands (in the window too), and the
calibration order puts the filament plate after the motion plate. The measured values reach the search through the
filament's technique scope (decision 109's `WaveWay`), so a shelf within the measured reach gets waves and one past it
support. The plate's check reads the shelves back (the spine's depth, each gauge's steps, each shelf's depth, width, and
reach onto the spine, the waved shelves' beads by width and flow, the controls' lines along the shelf); its controls are
the waved shelves laid as laid and the gauges left uncut. WaveShelvesTest (plymeld-check) holds the plate to its check and
its beads to a slice's (control: a plate grown at another spacing is not); FilamentReadingsTest (plymeld-commands) the
sheet, its conditions (control: a plate made at another layer height and bore carries those), each rule and refusal (a
condition edited or removed among them), the values and their conditions read back through the config, and their undo.

## 111. The wave shelves stand in labeled pairs and print at a slice's wave-overhang conditions; alone, they are one band (2026-12-25)

**Context.** Decision 110 laid the wave shelves as one row on one spine, every shelf and gauge 3 mm from the next, with
nothing on the plate to say which shelf is waved, which is the control, or how deep a pair is: the row reads as evenly
spaced pieces, not as pairs, and only the page tells them apart. It printed the shelves at their band's nozzle
temperature and part fan. The bands' fans alternate between half the filament's fan and one and a half times it (`--fans`),
so no band has the filament's own fan, and the band's temperature is the print temperature only when a band lands on it.
A slice lays a wave overhang at the filament's print temperature and its part fan (the writer sets the layer's nozzle to
`temperature.print` above the first layer, and the part fan to `cooling.fan` for every path that is not an overhang wall;
a wave bead has no overhang share), so the reach and droop share were measured at conditions no slice lays waves at. A
plate of the wave shelves alone (`--tests waves`) still carried the filament plate's bands and ruler post, which no
reading of the shelves uses. And the page said how to read a shelf without saying where to look from: from above a
sagging shelf looks like a level one. This replaces decision 110's geometry point (each depth twice side by side, every
piece as far apart as the ledges), its "One band" point (the shelves at their band's temperature and fan), the band's
temperature and fan among its conditions, and, for the wave shelves alone, its rejection of a plate of their own.

**Decision.**

- Pairs. Each depth is a pair on a piece of the spine of its own, the piece running past its two shelves as the overhang
  spine runs past its ledges (`PlateGeometry.waveSpineEnd`), so each pair stands as an object of its own. Within a pair
  the shelves and the gauge are as far apart as the overhang ledges (`PlateGeometry.shelfGap`, 3 mm); between pairs, the
  plate's gap between families (`PlateGeometry.wavePairGap` = `familyGap`, 10 mm), the gap the plate already uses to set
  one group apart from the next, more than three times the gap within. The gauge stays between its pair's shelves, its back
  face in the plane of their free edges.
- Labels. In front of each pair, raised on the base (the plate's own convention for a value: two layers of the stroke
  font, `Waves.LABEL_LAYERS`, as the calibration plates' other values are), two rows: in the front row the depth in mm, lined up with the
  pair's gauge; behind it **W** in front of the waved shelf and **C** in front of the control (`Waves.WAVED`,
  `Waves.CONTROL`; the stroke font gains the two letters). The plate reads without its page.
- Conditions. The shelves print at the conditions a slice lays wave overhangs at: the filament's print temperature
  (`--print-temp` gives another, as it gives the fit test's) and its part fan (`cooling.fan`), recorded on `Waves`
  (`tempC`, `fanPct`). They still stand on the top read layers of the band nearest that temperature with room for the
  gauge. On those layers the band's other tests print first, at the band's temperature and fan; where the shelves' differ,
  the head parks and waits for the shelves' temperature, the fan goes to the shelves', and the shelves print; the next
  layer goes back to the band's (or, after the shelves' last layer, the next band's settling layers wait for the next
  band's). A plate whose band lands on the print temperature waits for nothing; one that does not waits up to twice a shelf
  layer, three layers. The check holds every shelf cell (spine, shelves, waves, controls) on those layers to the shelves'
  conditions, and the conditions line, the page, and the sheet say the temperature and fan the shelves printed at
  (`band <n>, the shelves at <t> C, fan <f> %`).
- The wave shelves alone. A plate of the wave shelves only is one band at the shelves' conditions, from the bases to the
  shelves' top, with no temperature steps, no settling layers, and no ruler post (one band, nothing to tell apart); its
  top is that of the filament plate's lowest band with room for the gauge (`Waves.aloneTopUm`), so the gauge reads as far
  down as on the full plate and a reading means the same on either. `--temps`, `--step`, and `--fans` are refused with the
  wave shelves alone.
- Reading. The page opens its reading section with where to look from (the front, the gauges' side, with the eye at the
  shelves' height), then which is which (the waved shelf left of each gauge, W; the control right of it, C; the shallowest
  pair at the left), the gauge's steps (0 level with its top, which is the shelves' underside as laid; each step the
  plate's step; every other step cut back), and past (below the last step, or a shelf that fell apart). Its picture adds a
  pair from the front, the gauge's steps to scale beside the two shelves, the readings marked. The readings sheet says
  the same in its header.
- Plates from before. A plate made under decision 110 still gives a sheet that reads back: its conditions'
  `band <n> (<t> C, fan <f> %)` are read as the band's, and the values' report says the shelves printed at their band's.

**Rejected.** Choosing the band by fan as well as temperature: no band has the filament's own fan, so none would match.
Giving the bands the filament's own fan: it would change the fan every other family of the plate is read at. A band of
its own for the shelves inside the full plate: another 3.2 mm band and its settling layers for every family, where a
switch on three layers does. Even gaps with the pairs told apart by the labels alone: a row of evenly spaced pieces still
reads as one row; the eye groups by space first. Notches (a count) in place of text: a notch count says which pair, not
its depth, and not which shelf is waved; the calibration plates' values are raised text. The depth on its own between the
shelves (on the gauge's line, with no W and C): the W and C are what tell the two shelves apart without the page. A
shorter plate for the wave shelves alone, just tall enough for the fewest gauge steps: its gauge would read fewer steps
than the full plate's, so the same shelf would read differently on the two.

**Consequences.** On the sample config the wave shelves alone go from 181 x 46 mm, 41.1 min, and 4.89 m of filament to
191 x 61 mm (the pairs' gaps and the labels), about 30 min, and 3.9 m (plymeld's prediction). `--print-temp` and
`--wave-depths`' help, the `--tests` help (the ruler post only on a plate of more than one band), the conditions line,
the page, the readings sheet, and render-plate (the labels, a plate of one band, a plate with no post) follow.
WaveShelvesTest (plymeld-check) holds the pairs apart (control: as close as a pair's own, one spine), the labels in front of
their pairs (controls: a pair's labels left out, its W and C swapped, its depth another pair's), and the shelves at their
own conditions on their band's layers (control: the shelves at the band's); WaveShelvesConditionsTest (plymeld-commands)
reads a slice's wave overhangs' temperature and fan from its g-code and holds the plate's shelves to them (control: the
post beside them at the band's), and the wave shelves alone to one temperature, no post, and the shelves' top as the
plate's; FilamentReadingsTest reads the sheet of the wave shelves alone, the refusals of `--temps`, `--step`, and `--fans`
with them alone, and a plate from before (control: a band in neither form refused).

## 112. Every calibration plate's first layer prints at the filament's first-layer temperature (2026-12-26)

**Context.** The ironing, seam, motion, and pressure-advance plates print their first layer at the filament's
first-layer temperature and then wait, with the head parked, for the temperature they are read at; the melt and flow
plates print their bases at the filament's own temperatures. The filament plate printed its first layer, its bases, and
its post at band 1's temperature, the hottest band's, from the start; decision 111 kept that for the wave shelves alone
(one band at the shelves' conditions, from the bases to the shelves' top). A slice prints its first layer at the
first-layer temperature, and a first-layer window (decision 5) is measured at it, so on
the filament plate the window was looked up at band 1's temperature and, outside its readings, not used. The warning
then named `temperature.first_layer` as the temperature's source, though the plate had set that value from the band.
Each plate wrote its own steps for the first layer's temperature.

**Decision.**

- The rule. Every calibration plate's first layer prints at the filament's first-layer temperature as a print with that
  filament works it out (`plan.mechanism.temperature.first_layer` where a plan sets one, else
  `hardware.filament.<key>.temperature.first_layer`, else its print temperature), waited for (M109) before the first
  layer, with the part fan off. What the plate is read at follows, waited for with the head parked before the first layer
  that is read. Where the two are equal, nothing changes and nothing more is waited for.
- One definition. `FirstLayerTemperature` (plymeld-core) holds the steps every plate uses: the wait for the first
  layer's temperature at the start, the heating toward the read temperature on the layer after it (an M104, only where
  the two differ), and the wait for it with the head lifted and parked. The ironing, seam, motion, pressure-advance, melt,
  flow, and filament plates take their steps from it; none writes its own.
- The filament plate. `CalibrationSpec.firstTempC` is the first layer's temperature (band 1's by default, for specs
  that do not set it). The first layer (bases and post) prints at it; the bases' upper layers heat toward band 1's as
  they print (an M104 at the second layer), so the heating is mostly done before it is needed; at band 1's first layer the
  wait the plate already makes there (the head parked) waits for band 1's. The plate's check holds the first layer to
  `firstTempC`, reached; the bases above it to the first layer's or band 1's; band 1's first layer to band 1's, reached.
  Its controls: the first layer at band 1's (`firsttemp`) and band 1's not waited for (`band1wait`), each caught by the
  check, on a plate where the two differ.
- The wave shelves alone. The same: the first layer at the first-layer temperature, the bases above it going to the
  shelves', which are waited for before the shelves' band. This replaces decision 111's "one band at the shelves'
  conditions, from the bases" for the bases' first layer; the band itself is unchanged.
- The window. It is read at the temperature the first layer prints at, the plan's included. `ConfigSetup.firstLayerTemperature`
  is the one definition of that temperature; the window's lookup and the filament plate both use it.
- The warning. A window not used at that temperature says the temperature and, in its parentheses, the value's key and
  where it was set (`ConfigSetup.valueFrom`): a file and line, the command line, a calibration plate's own value in the
  plate's words ("plymeld calibrate (the first band)", "(--print-temp)", "(the filament's first-layer temperature: ...)"),
  or the plan's key; a formula with its text and each value it reads with theirs. A plate sets the filament's print and
  first-layer temperatures with a source of their own each, never one for both.
- The record. The g-code's conditions block says `first_layer_temperature = <t> C, fan off (<where from>)` and where the
  plate changes to band 1's (the layers above it heating, the wait, and band 1's first layer's z as printed); the page's
  conditions table and its band text say the same; the summary's band line too.

**Rejected.** The first layer at band 1's temperature, with the window looked up there: a slice never prints a first
layer at band 1's, so the plate's first layer would not be the one the readings are used with, and a window measured at
the first-layer temperature would not apply. Waiting for band 1's at the second layer: two base layers of heating time
lost to a parked wait where the plate can heat while it prints; nothing read prints on the bases. A layer of its own at
band 1's before band 1: the bases' upper layers already are that layer. Keeping each plate's own copy of the steps: seven
copies of one rule drift.

**Consequences.** On the sample config the filament plate's first layer goes from 230 C to 210 C (pla-white's 205 C print
temperature + 5 C), then heats to 230 C over the two base layers above it, minutes each, where the sample
tool heats at 2 C/s; the wave shelves alone go from 205 C to 210 C on the first layer, then back to 205 C. The predicted
time does not change (189.2 and 30.1 min: plymeld counts a wait as nothing, heating comes on top); a heater slower than
the base layers adds the rest as a wait at band 1's first layer. The melt and flow plates already printed their bases at
the filament's own first-layer temperature, and the ironing, seam, motion, pressure-advance, and first-layer plates are
byte for byte as before. CalibrationPlateTest holds the first layer at its own temperature, reached, the bases heating
and band 1's waited for at its first layer, with both controls caught; WaveShelvesConditionsTest the banded plate's and
the wave shelves alone's first layer at the filament's first-layer temperature from their g-code, band 1's wait before
its first layer, and a first-layer window used at the first layer's temperature (control: read only at band 1's, not
used, the warning naming the first layer's temperature and its formula); FirstLayerWindowTest the warning's source for a
setting, a plate's band, an option read through a formula, and the plan (controls: the window used where the temperature
is inside it; the old wording and another source's not taken).

## 113. No comment line plymeld writes is longer than the machine's cap; a longer one is continued on `;+` lines (2026-12-28)

**Context.** plymeld's comments can grow long: the source block's values (a bundled machine model's notes run to 500
characters, a toolhead's evidence to 1,700), the plan's explanations (to 560), a calibration plate's conditions (the
filament plate's `; wave_shelves = ...` near 600, the first-layer plate's tiles 435, the ironing plate's pieces 443),
and every line that names a model whose file name is long. Some printers' firmware reads a file's lines into a buffer of
fixed size, and a line longer than it may stop the print or be misread. A comment is the one thing plymeld writes that
nothing needs on one line: it is for people and plymeld's own readers, and its length depends on the user's names and
values, not on the print.

**Decision.**

- The cap. A machine setting, `hardware.machine.<key>.gcode.comment.max` (a count of characters), bundled 160 for
  every machine: a conservative size for such a buffer that keeps most comments on one line; a machine whose firmware
  reads longer lines sets its own. At least 4 (a continuation's `;+` and two characters), else refused.
- The form. A comment line longer than the cap is broken into its first stretch and continuation lines, each starting
  `;+` and holding the characters that follow exactly: joining them back (every line break followed by `;+` taken out,
  with the `;+`) gives the comment byte for byte. The break falls before the last space that leaves the line within the
  cap, never in the leading `;` and the spaces after it (a `; key = value` line's key stays whole); a word longer than
  the cap is cut where the cap falls. `;+` is a comment to any firmware. docs/gcode-format.md, "Long comments".
- One definition. `CommentLines` (plymeld-gcode) wraps, joins, and finds lines over the cap; every file plymeld
  writes goes through it as it is written (a slice and every calibration plate in `writeGcode`, the investigate
  programs and the heat-measuring program through its writer), and the written text is held to the cap before it is
  kept.
- Every reader joins. The calibration readings and values (filament, first layer, motion, ironing, seams, pressure
  advance, and the plate named in a values' comment), the source block (`slice --from`, `render`'s colors, `report`),
  `render`'s index, `render-plate` and the technique renders, the pre-print check (its start and end templates, its
  numbers, its header, the plates' object names), the check's g-code reader, the window's toolpaths, and
  `tools/regress.sh` (which compares files joined back). A file with no `;+` lines (every file written before the cap)
  reads as it is. The source block's fingerprint is of its lines joined back.
- The check. The pre-print check refuses a file with a comment line longer than the cap, naming the line, its length,
  the cap, and the setting.
- Commands. Never broken, and not judged by this cap: a command has no continuation a firmware would read, and some are
  long by nature (an exclude-object outline, `EXCLUDE_OBJECT_DEFINE ... POLYGON=[...]`, is 8,550 characters on the
  3DBenchy), so a cap on them is a decision of its own about those commands.

**Rejected.** A marker at the end of the line to be continued (a trailing `\`): a reader must look at every comment's
end, and a comment that ends in the marker by chance is misread; a marker at the continuation's start is read where it
stands. Dropping the space at the break (a word wrap for reading): the join could not give the comment back exactly.
Cutting long comments short: the readers need them whole (the plates' conditions are read back). Shortening the
comments themselves: their length comes from the user's names and values, so no wording keeps them within any cap.
Wrapping or refusing commands by the same cap: it would refuse every slice with exclude-object on (its outline line),
and a command cannot be continued.

**Consequences.** On the sample slices and every calibration plate, files differ from before only in their comment
lines over 160 characters: joined back, each is the file from before byte for byte, every command identical and in
order (a 3DBenchy slice gains 21 continuation lines, the two-filament 3DBenchy 87; the melt and flow plates none). A
file from before reads back the same through every reader. A command line may still be longer than 160 characters
(exclude-object's outline, and the object markers of a model with a long file name); a cap for commands is left for a
decision of its own.

## 114. The wave gauges read a curl as well as a sag; the shelves are named by their reach, and their controls are laid only where asked (2026-12-28)

**Context.** Decision 110's gauge reads only down: its top is the shelves' underside, and a free edge is counted in
steps below it. A longer waved shelf may curl up at its free edge as its beads cool and pull, and against a gauge that
reads only down a curl reads 0, so a shelf that left the plane it was laid in counted as level and held. The rule's word
for a shelf below the last step, "past", reads aloud as "passed", the opposite of what it says. The shelves were named
by their "depth", a word that reads as a height, for what is an extent across the plate: how far each shelf reaches out
from the spine, the same quantity as the filament's `plan.technique.wave_overhang.reach`. And every pair carried an
as-laid control: a control is expected to fail at any reach waves are needed for, its loose strands may lie over or
disturb the readings beside it, and it measures only the droop share, which the reach does not need. This replaces
decision 110's gauge (a top level with the shelves' underside, read down), its reading ("a whole number, or past"), its
reach and droop share rules where they read down only, its `--wave-depths`, and its pairs' control on every shelf; and
decision 111's pairs' layout (the gauge between the shelves), their labels (a C in every pair), the wave shelves alone's
top (the shelves' top), and the reading's "past".

**Decision.**

- Reach, not depth. A shelf's reach is how far it stands out from the spine; the filament's reach is the setting. The
  option is `--wave-reaches`, the conditions line says `reaches ...`, the sheet's per-shelf field is `reach`, and the
  page, labels, help, and messages say reach. A plate or sheet from before is still read: a conditions line saying
  `depths` and a sheet's `depth` field read as the reaches.
- The gauge reads both ways. Below the shelves' underside it steps down as before (5 steps of 1 mm on the sample
  config); above it, the post is narrower (`PlateGeometry.gaugeUpW`, the gauge's width less the notch depth, centered)
  and steps up `Waves.UP_STEPS` (2, `MIN_STEPS`: one for the held rule and one past it) with the same step and cut-back
  convention, the first each way cut. Its 0 is the shoulder where the post narrows. The up-steps stand above the
  shelves' top (on the wave shelves alone, the plate's top is the gauges'; on the full plate, where the shelves are on
  the last band, above the bands' top, where nothing else stands). The downward range and the shelves' height are
  unchanged.
- The readings. Per shelf, where its free edge stands: `0`, `n down`, `n up`, `failed` (fell apart, or below the last
  step down), or `above` (curled above the last step up). A bare count with no way is refused, never read either way. A
  sheet of a plate whose gauge reads down only (its conditions say no steps up) is read as before, its counts as steps
  down and its "past" as failed, and the values' comment says a curl was not read.
- The reach. The longest waved shelf that held with its free edge within one step of its underside either way
  (`Waves.HELD_STEPS`), every shorter one too; the out-of-order refusal names the reading that broke the order, a curl
  among them. The comment records the largest curl within the reach, and at which shelves.
- The controls. `--wave-controls none|all|<reaches>`, `none` by default; each listed reach must be one of the plate's,
  or it is refused, naming them. A pair without a control is its waved shelf and its gauge, the gauge the pair's shelf
  gap (3 mm) right of the shelf, its spine piece ending past the gauge; no C shelf and no C label. The conditions line
  says which reaches have a control (`no as-laid controls`, `its as-laid control marked C`, or `... at 4, 8 mm only`); a
  line from before that says none of these had a control at every reach. The sheet's `controls` field says the same, and
  it has a control reading only for a shelf with a control (one on a shelf without is refused).
- The droop share. Down only: a curl counts as no droop. It is read against the control at the reach where that shelf
  has one; else against the longest control at a shorter reach, said as an upper bound (a shorter control sags less);
  with no control at or below the reach, none is written, and `values` says so, naming `--wave-controls`. The reach is
  written either way.
- Longer reaches. The default reaches stay a third to five thirds of the filament's reach. Where every waved shelf held,
  `values` (and `--dry-run`) prints the next plate's command: the wave shelves alone with `--wave-reaches` from the
  longest that held times 1, 1.5, 2, 2.5, and 3, or, where those do not fit the bed, the longest set of them that does,
  said. `--wave-reaches` stays free-form.
- The check. It reads the up-steps (narrower, to their own top) and a control's presence against the spec: a control
  laid where the spec gives none is reported, and a pair without one is checked for its gauge's place and its W alone.
  Above the bands' top it accepts only the gauges. New controls on the plate: the up-steps as wide as the steps down
  (`gaugewide`), the gauges ending at the underside (`gaugedown`), and, where some pair has no control, every control
  laid (`wavecontrol`); `wavedepth` is renamed `wavereach`.

**Rejected.** A signed count (`-2`, `+1`): a minus sign is easy to miss on a sheet and in speech; the words say which
way. Two fields per shelf (steps and way): a pair that can disagree with itself, where one value does not. A longer
downward range or taller shelves, to read more: the range already reads past the held rule, and the shelves' height is
the plate's slab. Longer default reaches (once to three times the filament's reach): a first plate is for finding the
reach near the setting; past it, values gives the next plate from what held. `all` as the default for the controls: the
reach needs none, and the controls cost more than a quarter of the plate's width and may spoil the readings beside them. Reading a curl as held at any height: a shelf that left the plane it was laid in is not what the planner should
lay a face with. "Depth" with "reach" beside it: two words for one quantity.

**Consequences.** On the sample config the wave shelves alone (now no controls by default) go from 191 x 61 mm, 31
layers, about 30.1 min, and 3.92 m of filament to 136.1 x 61 mm, 38 layers (the up-steps' 7 layers), 26.0 min, and 2.76
m; with `--wave-controls all`, 191 x 61 mm, 31.1 min, and 3.94 m; with the filament's reach at 20 mm (reaches 6.7 to
33.3 mm, no controls), 139.4 x 74.3 mm, 36.1 min, and 3.39 m (plymeld's predictions). WaveShelvesTest (plymeld-check)
holds the up-steps (narrower above the underside, to their own top; controls: as wide, or left out, caught), the none,
some, and all layouts (geometry, cells, labels; controls: every control laid where the spec gives some none, a plate
with controls read as one without, a W swapped for a C on a pair with no control), and the shelves on the last band
(only the gauges above the bands' top). FilamentReadingsTest (plymeld-commands) holds the sheet per layout, the
readings' words and refusals (a count with no way, more steps than the gauge has either way, "past" on a sheet of this
form), the reach rule either way (a curl two steps up fails the reach as a sag two steps down does, where a down-only
reading passed it; a step up is within and recorded), each droop-share case (at the reach, from a shorter control as an
upper bound, none written and said), the `--wave-controls` refusal, the next plate's command (control: a shallower bed
gives the longest that fit; a shelf that failed gives none), and a plate and sheet from before (`depths`, `depth`,
"past"). WaveShelvesConditionsTest holds the wave shelves alone's top to the gauges' (only the gauges above the shelves'
top).

## 115. The wave shelves' layers above the waves are the ones a slice lays there (2026-12-28)

**Context.** The wave shelves measure how far a slice may reach with wave overhangs, so what lies on the waves should be
what a slice puts there: the layers above press on, heat, and hold the waves. Decision 110 made every layer above a
shelf's first solid in concentric rectangles to the middle, at one speed. Each such layer is like the one below it: the
rings all start at the same corner, one row in from the next, so their starts lie on a diagonal and stack from layer to
layer; and at the free end the rings' short sides run along the wave fronts under them, with no line across them. A
slice lays neither. This replaces decision 110's "Above the first layer every shelf is solid".

**Decision.**

- The plate plans these layers with the slicer's own planner, not a pattern of its own (`CalibrationPlate.slicedShelves`):
  the spine and shelves as a model, `Planner.walls`, `regions`, and `paths` with the job's settings, each path as
  `Scarf.extrudes` gives it, at the speed, acceleration, and flow ratio the writer lays such a path at
  (`KlipperWriter.laidAt`, the writer's own rules in one function both use). Order, direction, seams, and which travels
  retract are the planner's.
- What a slice lays there. On the wave layer the walls over air give way to the beads, which run to the shelf's edges, and
  the spine's walls are open where the shelf joins. On every layer above, the shelf and its piece of the spine are one
  outline: the job's walls run round it as closed loops, starting where the seam rule puts them (on the spine's back for
  "back", the value where a config leaves the seam undecided, as a slice's provisional one is), and straight lines fill
  the room inside, each layer's at 90 degrees to the last's. The first layer over the waves is internal solid infill, with no
  treatment of its own for lying on beads; the top one is top surface.
- An as-laid control has the same upper layers, so a pair differs in its first layer alone.
- Each path's cell is named by its feature (`wave shelf outer wall`, `wave shelf top surface`), and the check holds each to
  the job's speed, acceleration, and width for that feature.
- The spine is solid: as many rings as fit it (3 of 0.44 mm in its 3 mm, 2 before), so the walls and the line between them
  that run along it on the joined layers stand on its rings. The gauges are unchanged.
- Not taken from a slice, and why. The minimum layer time's slow-down: the plate waits the time out parked, so each line
  prints at its feature's own speed. Arcs, wipes, coasting, and routed travels: a plate's paths are written point by point as
  given. Brim and support: they belong to a whole job, and support under a shelf would hold up what is being measured.

**Rejected.** The walls and fill written again for the plate: a second description of what a slice lays, that would drift
from it. Crossing straight fill alone, the rings left out: closer, but without the walls a slice has at a shelf's
edges, where a sag or a curl is read. Keeping the shelf apart from the spine: a slice runs its walls round both, and a wall
between them would be a seam line across the shelf's root. Slowing the layers to fill the minimum layer time: the
speed would then depend on how many shelves the plate has.

**Consequences.** On the sample config the wave shelves alone go from 26.0 min and 2.76 m of filament to 26.1 min and 2.93 m
(plymeld's predictions), the spine's third ring most of it. An exact program's path may carry a width per vertex. The
check reads each shelf's upper layers for walls that reach its edges and the spine's back, no more loops starting on a
shelf than the job has walls, fill inside the walls, and fill that crosses the layer below's. WaveShelvesTest holds those layers to a slice's
g-code path by path (order, direction, points, speed, acceleration, filament, retractions, and lifts), with the control that the
concentric rings are not; the crossing fill and the starts, with the rings and one layer's fill laid over the same as
controls; a changed speed, filament, or width caught; and the plate under twelve other jobs (seams, wall counts and
orders, patterns, ironing, fuzzy skin, scarf seams). Decision 117 gives the first layer over the waves a treatment of its
own and the layers after it a slice's slow speeds over the waves, which this decision left out; and slows the layers of the
gauges alone.

## 116. A wave overhang's fronts lay the plastic of their strips, and are joined back and forth into one path (2026-12-28)

**Context.** A wave overhang grows from its anchor by fronts one spacing apart, each new edge laid as a bead of one
section (`plan.technique.wave_overhang.line.area`). Two rules were missing. The overhang's edge cuts the last front
short, anywhere from a spacing to nothing past the one before, and its bead still carried the whole section: on a shelf
6 mm out at a 0.35 mm spacing the last strip is 0.1 mm wide, so the free edge got about three and a half times the
plastic per area of the rest. And each front was a path of its own, so every front stops and starts at the overhang's sides; where a
retraction and a lift come between them, every one of them lands there too: the calibration plate's waved shelves laid
every front the same way, a retraction, a lift, and a travel back across the shelf after each, where a slice already
turned every other front and stepped to the next with none of them.

**Decision.**

- One generator, `WavePaths`, for what the planner lays and what the filament plate's waved shelves are laid with. A
  waved bridge's first layer (`plan.technique.bridge.first_layer`) keeps its own beads, order, and spacing: its fronts
  meet in the span, where an even spacing along the surface already exists.
- Plastic by the strip. A bead's section is the plastic of a strip one spacing wide. The strip each stretch of a bead
  adds is measured from the front before it (the first front's from where its bead reaches back over the anchor), and the
  stretch carries that share of the section, at most all of it. A stretch that adds nothing at an open bead's end is not
  laid.
- Even spacing where it applies. Where every front but the last is a whole spacing from the one before all along it, and
  the last the same short strip all along, the free edge is equally far from the anchor: the piece is grown again with
  the step that spreads the distance over the same count of fronts, the fewest that keep it within the spacing. The last
  front then lands on the edge and all carry the same share. Any other piece keeps the spacing, its beads thinner where
  the edge cuts them short.
- Joined fronts. `plan.technique.wave_overhang.fronts` = `"joined"` (bundled) lays a front, a straight link to the near
  end of the next, and that front the other way. The link runs half a bead inside the overhang's edge, starts on the
  bead just laid, and carries the plastic of the half bead between the beads' ends and the edge; a bead's own run along
  that edge is left out where a link lies in its place. Two fronts are joined when each leans on, or is leaned on by,
  only the other, neither closes on itself, their ends are at most the square root of two spacings apart (an edge
  leaning 45 degrees to the fronts), and the link stays inside the overhang. Otherwise the path ends.
- Order. A piece's first front is laid as its outline runs, the overhang on its left, and starts at that end; every later path after the
  paths it leans on, the nearest first, from its nearer end. A piece's paths do not depend on the overhang's other
  pieces, so a plate's shelf is the one a slice lays.
- `"separate"` keeps each front a path of its own, ordered for the least travel as any fill, with the strip rule above.
- What reads a joined path. It is one path with a share of its plastic per segment (`flowShares`, on the planner's and
  the program's path), so one start, one restart, one retraction at most, and no travel over air inside it: the
  prediction, the retraction and restart counts, and the string measure see that with no rule of their own. Arcs are
  fitted run by run of equal plastic, so a joined path keeps the arcs its fronts have; a calibration plate's paths have
  none, as before. The pre-print check reads where beads lie, not how they are ordered; the filament plate's own check
  now holds each waved front to its strip.
- The filament plate's waved shelves are laid as the planner lays them, not only where: joined paths as generated,
  separate ones ordered as the planner orders them (the least travel, from the spine), at the writer's acceleration for
  a wave overhang (the machine's print acceleration; the plate had a visible surface's), as the as-laid controls are at a bridge's.
  Its conditions say the mode and, per reach whose fronts lie closer than the spacing, how far apart they lie
  (`fronts joined (laid 0.336 mm apart at 4 mm, ...)`); the readings sheet carries both read-only (`fronts`,
  `front_spacing`) and the values' comment has them. A plate whose conditions do not say reads as separate fronts all
  laid one way, and the sheet and comment say so. The check refuses a front laid the same way as the one before, or
  before the one it leans on.

**Rejected.** Dropping a last front that adds little: the free edge would end short of the model by up to a spacing.
Spreading the last two fronts only: two strips of another width where one step for all does it. Scaling the last bead
alone on an even shelf: a thin bead at the free edge, the one that shows. A link along the outline's own curve: over
one spacing it differs from a straight one by less than the check's tolerance. Joining past 45 degrees: the link would
be a bead of its own over air. `"separate"` as the default: the stops along the edge are what joining takes away.

**Consequences.** On that shelf the last strip's plastic per area goes from about 3.5 times the others' to the same as
theirs, and its 18 paths become 1. A slice's separate fronts already alternated where that travels least, so there a
joined path saves the restarts and hops at the ends. Ordering for the least travel can lay a separate front before the one it leans on where fronts split; joined
paths never are. `"joined"` against `"separate"` is not yet measured in print. WavePathsTest holds the strips, the
joints, the fall-backs, and the order on small regions, with the fixed spacing and a whole bead on each front as its
failing control; WaveOverhangFrontsTest the same through `plymeld slice`, with `"separate"` as the control and the
sample toolpath (docs/renders/technique_wave_overhang_fronts.png); WaveShelvesTest the plate's shelves against a
slice's g-code path by path, joined and separate (order, direction, joins, filament, speed, acceleration, retractions, and
lifts; the control, fronts all laid the same way, fails it), and its check against another spacing's; FilamentReadingsTest
the fronts on the sheet, and a plate from before.

## 117. The fill right over a wave overhang is its cover: laid across the fronts from what is supported, slowly, and before the walls (2026-12-28)

**Context.** A wave overhang's beads are a sheet one layer thick, held along the edge it was grown from. The layer over it
is the first that is laid on something rather than grown, and was planned as if that were an ordinary layer: internal
solid infill (or top surface) at the job's infill angle, 45 degrees to the fronts by default, so a line starts and ends
anywhere on the sheet, and most cross only some of the fronts; after the walls; at the acceleration of hidden lines, the
machine's highest. A slice was meant to lay each segment over the beads slowly, back to the usual speeds over the next
layers by a lifted bridge's sequence. Two things missed that. Where the machine reads arcs, the writer fitted a path of
three segments or more to arcs as a whole, at its feature's speed, unless it had overhang shares (outer walls): the inner
walls and the zigzag fill over the beads ran at full speed (a Benchy's solid fill at 111 mm/s where 4 was planned). And
the filament plate's wave shelves, which take these layers from the planner (decision 115), took the paths and not those
speeds: 170 mm/s there on the sample config. Whether speed, acceleration, direction, or order is what a sheet does not bear is not measured.

**Decision.**

- A feature of its own, `Wave overhang, cover`. Of the layer right over a wave overhang's beads, what its walls leave,
  solid infill, sparse infill, or top surface, is the cover where it lies over what the waves covered, and two nozzle
  widths on over the fills beside it, for its lines to start on. It is one line width of solid infill, at solid infill's
  flow. The rest of the layer is planned as before, so a job without waves gets the same commands,
  byte for byte. A lifted bridge's layers
  have their own rules and no cover. Slivers narrower than the nozzle are left to the fills. A band of solid infill round the whole
  layer that runs over the waves on one side is still judged as the band it is, its loops stopping at the cover: judged
  as the strip that is left, it would be left out on every side.
- Direction: straight lines at right angles to the fronts under each piece of it, the fronts' directions averaged by
  length. Each line is laid from its supported end toward the free edge, side by side in one sweep, a path of its own:
  laid back and forth, every other line would start on the sheet at its free edge.
- Fronts that bend or come from several sides: a line of that direction with neither end on what is supported is not
  laid so. What such lines would have filled becomes pieces of their own, each at right angles to its own fronts, held also by
  the cover already laid beside it, again and again up to six times. Fronts with no main direction (all round a post)
  take the direction a bridge hanging off one side is laid in.
- Order: an island's cover is laid before any of its walls. A wall loop is never cut for it: one that runs partly over
  the waves is laid whole, after the cover, and slowed only on its stretches over the beads.
- Speed and acceleration are settings, `plan.technique.wave_overhang.cover.speed` and `.cover.acceleration`, for the
  cover's lines and for the walls of its layer where they run over the beads. Bundled, the speed follows a lifted
  bridge's print speed (`plan.technique.bridge.print.speed`), what was planned there before; an ordinary bridge's speed
  (`plan.mechanism.motion.bridge.speed`) is several times that, and would have made the planned speed over the waves faster.
  Bridges have no acceleration of their own, so the acceleration follows the visible lines', the lower of the two a job
  has. Neither is measured.
- The layers after the cover are as before: their usual fills, order, and accelerations, over the waves at a lifted bridge's
  speeds (`plan.technique.bridge.ramp_speeds`, `ramp_growth`) from the cover's up.
- Where the cover's layer is also the top (a shelf two layers thick), the cover is the top there, laid once; ironing, where
  the job irons, still runs over it.
- The writer fits a path with speeds or accelerations of its own along it to arcs run by run, a run the segments that share
  speed, fan, flow, and acceleration, so arcs and slow stretches no longer exclude each other. This holds for every such
  path: a lifted bridge's too, and a region's acceleration cap, whose paths had lost their arcs.
- A wave bead that lies over an earlier layer's beads keeps the waves' own speed (it was given the layers', twice it), and
  ironing its own where that is the lower: the slow layers over the waves slow, never speed up.
- One class, `WaveRamp`, gives the speeds over the beads to a slice's layers and to the filament plate's wave shelves. The
  plate's check holds the shelves to them: the cover instead of any other fill, its lines straight out from the spine, before
  the walls, and every line over the waves at its layer's speed.
- A plate's layers that hold only the wave gauges (and the ruler post), above everything read, are slowed for the filament's
  minimum layer time as a slice's short layers are, down to its slowest speed, before the head waits out the rest parked. The
  wait alone let each of them be laid in a fraction of a second. On every other layer the plate still only waits: a line that is
  read keeps the speed the page says. The plate's check holds such a layer to the rule and not to a speed of its own: its lines at one speed,
  no faster than the frame's and no slower than the filament's slowest, the layer at least the minimum layer time, a wait only
  with the lines at the slowest speed, and lines slower than the frame's only as far as the time asks. It times the layer from the g-code,
  accelerations left out as the plate and a slice leave them out, and the last layer without the end g-code's moves.

**Rejected.** Joining the cover's lines back and forth: fewer stops, but half the lines start at the free edge; worth measuring.
Cutting the wall loops where they leave the waves: two more ends per loop on the surface. Two crossing layers of cover:
the layer after it already crosses it. Bridge flow for the cover: it lies on beads, not over air. The cover's area taken
from the ones the walls leave alone, with no reach past the beads: its lines would start at the sheet's edge, on nothing
that holds them. A fixed low acceleration: a number with no source.

**Consequences.** A cover's travels keep their retraction and lift, so the nozzle is not dragged over the lines just laid: a
retraction per line, where a zigzag had few. On the sample config the wave shelves alone at 15, 20, 25, and 30 mm go from
31.1 to 43.5 min (plymeld's predictions). A job laid per filament (several filaments in one object) gets the cover, but, as before, not
the slow walls over the beads or the slow layers after it. WaveCoverTest holds the cover's direction, order, starts, speed,
and acceleration, on straight, bent, and closed fronts, with the ordinary fill, and the same lines turned round, as the
controls that fail, the slow speeds kept where arcs are fitted, and a job without waves unchanged; WaveOverhangSliceTest the same through `plymeld slice`; WaveShelvesTest
the plate against a sliced mesh, and the layers of gauges alone against minimum layer times from 0 to 60 s, for one to five shelves. The sample toolpath is
docs/renders/technique_wave_overhang_cover.png.

## 118. An "always" region supports every downward face in it wherever a column is clear of the model; where none is, the plan refuses (2026-12-29)

**Context.** A region's `support = "always"` means every downward face in it, whether or not it needs support (decision
12). Two things left a steep underside without any. A plan file wrote the region's spot as a box like any chosen spot, and
the slice that read it back took the box alone: the faces too steep to hold themselves up. And the roof goes right under
the top gap, less the model grown by the side gap (decision 107): where a layer steps out by s, the roof's upper layer
lies (g + 1) s out from the model beside it, g the top gap in layers. At 0.08 mm layers (g = 3) and a side gap of 0.4 mm, a face
stepping out less than about 0.08 mm a layer lies within the side gap on both interface layers, and nothing was laid. The
pre-print check found the empty spot, after the whole slice.

**Decision.**

- The region's rule holds as long as the job has the region, plan file or not. A plan file's spot with the region's box is
  the region's own (`PoseFacts.planSpotFor`): the file gives its column's order, the region its rule. It is written under
  the region's name. An `"always"` region the plan file does not hold is supported beside the file's spots.
- In an `"always"` region, a face still within the side gap under the top gap keeps its column: it goes straight down
  until it is clear of the model's side, and its roof starts there (`Supports.lateRoofs`). It is followed down to under the
  region's lowest face: below that the model goes on straight, and what has not come clear never would. The side gap is
  kept everywhere, so the support meets a steep face's side no closer than any other wall's.
- So nothing is laid in the region only where, between its highest downward face and its lowest, no column is clear of the
  side gap (a ledge narrower than the gap over a straight wall), or what is clear is too narrow for a line of support or
  stands on nothing that holds it. The plan then refuses, naming the region, the gap, and the line width: the spot's
  support is generated and its lines laid out on the plan's own layers, by the code the slice lays them by
  (`IncrementalSlicer.supportReading`). It depends on the pose and the layer heights, so it is read once those are chosen,
  before the object order is weighed and before anything is written.
- An `"always"` and a `"never"` region hold the same faces where their boxes share volume, or where they share only a
  height and a level face looking down over air lies on it. A side shared in x or y, or a height with no such face on it, is no
  conflict: a sloped face crossing the height has a part in each. It is read before the search: in the pose, where it is
  locked; else what holds in every pose (two boxes, or two height ranges, alone), and the rest once the pose is chosen.

**Rejected.** Support only under the faces that need it: that is what leaving the region out means. A smaller side gap in
an `"always"` region, so the roof fits right under the top gap: support laid closer to a wall than the setting asks fuses to
it. A mark in the plan file for a region's spot: the region is in the job the plan is read with, and two places to say
one rule can disagree. Starting lower for every overhang, not only an `"always"` region's: a face steep enough to need it
holds itself up at the bundled values, and the change would move support in jobs that ask for none of this. At a shared
height, one rule winning over the other: neither is the stronger word.

**Consequences.** Support under a steep face starts further below it than `plan.support.gap.top` asks (the steeper, the
lower), so it holds that face less closely than a level one's. A plan with an `"always"` region slices the object once more
at the plan's end. LockedSteepUndersideTest: undersides stepping out 0.03, 0.065, and 0.1 mm a layer are supported under
their whole width, clear of the model by the side gap, under 2 % of the interface unheld; with no locked spot they get
none, and a 0.3 mm ledge none in a locked spot either. SupportAlwaysSteepTest holds the whole path: the plan file and the
slice that reads it, the refusals and when they come, and touching regions.

## 119. A region's "where_needed" locks support on under the faces that need it, by the limit support has everywhere (2026-12-29)

**Context.** A region's `support = "always"` supports every downward face in it (decision 118). Over a large region most
of those faces may hold themselves up, and the support under them costs plastic, time, and scars for nothing. Leaving the
rule out hands the region to the search, which may leave a face it was wanted under. Nothing said "where it is needed, and
surely".

**Decision.** A third rule, `support = "where_needed"`, a requirement as `"always"` is: not weighed, refused with the
switch off, kept through a plan file, named in the plan's facts. It holds the faces that need support, by the reading the
generator and the search's survey have of a face everywhere:

- A layer that steps out past the one below by more than the filament's `overhang.share` of the outer wall's line width
  (`plymeld.model.Overhang`), in an overhang that, stacked, is somewhere as wide as `plan.support.column.width`. No number is
  added: the plan's facts state the limit with each setting's value and source. A region reads its object's limit; neither
  setting is one a region can hold.
- Where the side gap takes a needed face's roof right under the top gap, the roof starts lower, as in an `"always"` region.
- A region no face of which needs support lays nothing, which is what it asks for: the plan says so, and the pre-print
  check does not look for support there. It is read on the plan's own layers, by the generator's own first step
  (`Supports.anyNeeded`). Where a face does need support and no line can be laid, the plan refuses as for `"always"`.
- With the switch on, a face in the region is supported even where wave overhangs reach it: the region's rule wins over the
  switch, as `"always"` does.
- Over the same faces as a `"never"` region it is refused, as `"always"` is, by the same rule. Where an `"always"` and a
  `"where_needed"` region overlap, `"always"` holds: every face it supports includes the ones the other does, so both are
  met.

**Rejected.** A number of the region's own for how steep is too steep: the limit is the filament's, measured, and one more
number beside it could disagree. (To let a region hold its own, the limit needs a `plan.support` setting that defaults to
the filament's, which the survey and the generator then read by region.) Leaving out `plan.support.column.width`, as
`"always"` does: specks no column can stand under are not faces that need support, and a region over fine engraving would
fill with dabs; `"always"` still holds them. Refusing a region that needs no support, as `"always"` refuses one with no
downward face: whether a face needs it moves with the layer height and the filament, and a rule that asks for support
where it is needed is met where it is not.

**Consequences.** SupportWhereNeededTest: one underside, gentle then flatter, looking to a region of each rule:
`"where_needed"` supports the flatter part, `"always"` both, `"never"` none, in the slice and in the one that reads the plan
file; the filament's share moved to 10 % brings in the gentle part, to 98 % leaves nothing to support, which the plan says.
LockedSteepUndersideTest holds the generator's part.
## 120. Inner walls have a speed and an acceleration of their own, in place of a switch between two others' (2026-12-29)

**Context.** Every printing line took one of two speeds: a visible line the visible lines', any other the machine's print
speed. `plan.mechanism.motion.inner_walls.as_visible` moved inner walls from the second to the first. An inner wall lies
between the two in what it does to the surface: hidden, but right behind the outer wall, so its ripple may show through
where the infill's does not. A print that wants outer walls at one speed, inner walls at a second, and infill at a third
could not be written down.

**Decision.**

- `plan.mechanism.motion.inner_walls.speed` and `.inner_walls.acceleration`, beside `visible.speed` and
  `visible.acceleration` and like them set for the plate, an object, or a part. The switch is gone.
- Bundled, both are formulas of the machine's print speed and acceleration, what the switch's bundled "off" gave: how
  slowly an inner wall must go for its ripple not to show is not measured, and a slower default would cost every print
  time for a gain nobody has read. A config that sets neither prints as before.
- A config that sets the switch reads as what it stood for: on, formulas of the visible lines' speed and acceleration;
  off, of the machine's print ones; a formula, a formula that picks between them. The table of changes has a kind for it,
  one setting that became several. Where one file sets the old name and a new one, the new one stands: a TOML file's keys
  have no order.
- An inner wall may be faster than the machine's print speed, which bounds every other printing line, up to the machine's
  top speed (`hardware.machine.<key>.motion.speed.max`), and its acceleration up to `motion.acceleration.max`. The pre-print
  check judges inner walls by those only where one is set above the print values, and by the print values, as every
  line, otherwise. Where the machine gives no top speed, the faster of its print and travel speeds stands in.
- In an inner wall's formula, `plan.mechanism.motion.visible.speed` (or `.acceleration`) is what the visible lines print
  at: the machine's measured value where its motion plate gave one and the job sets none. Read as the plan's own line, it
  would be plymeld's stand-in, and inner walls set to follow the outer ones would not.

**Rejected.** Keeping the switch beside the speeds: two settings for one value, and a rule for which wins. An unset value
meaning "as the infill" with no line in the defaults: a value that cannot be seen or read from a formula. Refusing an inner wall
above the print speed: the print speed is the machine's usual fastest printing move, not what it can do. A speed for
infill as well: it has one, the machine's print speed.

**Consequences.** Everything that asked the switch asks the two values: the g-code's feeds and accelerations, the slow
layers over wave overhangs, the quick times the retraction and pose decisions weigh, the time prediction's limits, the
checks of the g-code and of the filament plate's shelves, and the seam plate's inner walls. Other formulas of the visible
lines' motion (a scarf's ramp, short walls, the purge tower, a wave overhang's cover) still read the plan's own line, not
the machine's measured value.
## 121. The plan's search is capped by the work it does, not by the clock; finalists are sliced best first, until none left is expected to win (2026-12-29)

**Context.** The search stopped measuring at `method.search.time.max`, 120 s of wall-clock time by default. What it had
reached by then depended on the machine and on what else ran on it, and so did the plan: where only one finalist was
predicted in time the quick estimates chose, and where two were their full predictions did. The same model and settings
must give the same output. The number of finalists, 3, was a constant in the code, though it changes what is chosen.

**Decision.**

- `method.search.time.max` has no default: unset, no decision reads a clock. The caps that are left count work:
  `method.search.finalists.max`, `method.search.layer.heights`, `method.search.settle_rounds`, the shortlist, and the bound that proves
  the winner safe. Where a user sets the limit and it cuts the search, the plan's first warning, the window's summary, and the top of
  the plan file say so, with what was not reached, and that another machine or run may choose a different plan.
- `method.search.finalists.max` (3) is the most candidates sliced and predicted in full. It is also the number of sets the
  dynamic program keeps per layer height and the rank a pose's best possible score is held to (decision 8), which exist
  to keep every possible finalist in view. Under 2 nothing is sliced and the quick estimates decide.
- The finalists are sliced best first, and with two predicted the next is sliced only where it can be expected to win. Its
  quick score and the others' full scores are on one scale: both are the sum over the goals' measures of weight times
  ln(value / the baseline's) (the measure's own scale where it can be 0), 0 the baseline, lower better; the full score has
  the predicted time in place of the estimate, the filament, and the measures read off the written program, against the
  baseline's own prediction. With C the largest |full - quick| among those predicted and L the lowest full score, a
  candidate of quick score q is sliced where q - C <= L. No new number: the run's own errors set the allowance.
  `method.search.finalists.early_stop = false` slices them all.
- A finalist in the as-given pose, while another pose leads, is held to L plus `method.search.pose.keep_margin` (per unit
  of weight in effect), since within that margin it is the one kept.
- A candidate counts once among the finalists. Each round of the search measures the plan that follows the surfaces again, and
  its copies took places of the three, sliced again for the same numbers.
- With one candidate nothing is sliced, not the baseline either, and the decision says "not predicted: nothing to choose".
  The seam decision scores a scarf's extra pass against the baseline's predicted time; where the search measured the
  baseline but sliced nothing it takes the baseline's quick estimate, and says so. With the pose and the layers both
  locked no baseline is measured, and the pass is not scored, as the decision says.

**Rejected.** A longer default limit: it moves the size of job at which plans differ. Counting processor time: it differs
between machines too. A fixed margin for the early stop: a number with no source, and how far the quick scores are off
differs by job. Judging a candidate by the mean correction: with two to go by, one good guess would hide a bad one. A sound bound
on a full score: none is known, the measures read off the written program having no estimate before it.

**Consequences.** A large job may take longer to plan than the old limit allowed, and may choose otherwise. The early stop
is a rule of thumb: a candidate whose quick score is off by more than any before it, in its favor, is missed. It saves
little where the quick scores are far off: a finalist that surprises raises C, and the rest are then sliced. FinalistsTest
counts the slices asked for, with a trailing candidate, a large correction, the rule off, and one candidate;
SearchRepeatsTest plans a job twice, and on a clock that jumps an hour at each reading, to the same plan file, and under
a time limit on that clock to another, which says it was cut short.

## 122. The hole rule judges the ground beside solid fills; only a sparse infill's gaps are by design (2026-12-29)

**Context.** Decision 30 counts a bare spot as a hole only where walls alone close it in, and leaves out any spot an
infill or surface line borders: "an infill's gaps and its corners against the walls are by design". That holds for a
sparse infill. A top or bottom surface, internal solid, and a bridge are laid side by side to leave nothing, so ground
bare beside their lines is plastic missing, on a surface in sight. The rule also read only the band the walls lie in. So
a pocket where a fill's lines do not reach a corner was never judged, and the check's own figure for the layer (its
widest hole, which `plymeld render --mark-bare` shows) was that of the widest spot among walls: on a wedge with its top
in round rings, 0.10 mm where a circle 0.38 mm across fits in what is bare, over the limit of 0.23 mm.

**Decision.** The ground read takes in the solid fills' ground besides the walls' band. A spot is where a circle a grid
cell over the narrowest place a line is laid in fits clear of every line, with every place that circle can be moved to:
ground joined to it only by a crack is another spot. It is a hole only where it is wider than the limit, a cell more: a
circle as wide as the limit was held up in a passage 0.25 mm wide, and the gap past it, open to a sparse line, read as a
hole. A spot whose circles touch what lies outside the cross-section is the outline's, no hole. Under the open air (the
ground the layer above leaves uncovered, on a plate whose top is laid solid) any other spot is a hole, however wide and
whatever line is beside it: a top is laid solid. The top of a section left open is not under the open air, for the model
goes on over it. Wherever it lies, it is a hole too when the lines of walls and solid fills close it in: its circles
touch no sparse infill line and not the edge of the ground read, and it is narrower than two inner lines. So a closed
spot partly under the open air is judged both ways, by its part in the open and by its whole width: judged by the part
alone, one the layer above covers all but a sliver of passed. The limit and that bound are decision 30's. Each island of a layer is judged on its own; only an island with wave beads is left to the
wave's own rules. The message names the kinds of line beside the spot. A tile of the grid lying whole under the lines is
one shared tile once its row is read, so a wide solid layer costs a reference a tile, not a byte a cell (decision 42).

**Rejected.** A wider limit beside a fill: a spot a line could have been laid in is bare whatever borders it. Judging
surfaces in sight alone: internal solid carries the surface over it. Judging a spot by its widest place or by one
touching cell: a narrow hole joined to a wide area by a crack, and a pocket in a top that one sparse line touches, both
pass.

**Consequences.** Fills in plain lines left such ground too, where their lines run along a hole's or a curve's edge and
in corners: decisions 126 and 129 fill it. Still not seen: a bare spot two inner lines wide or wider under more of the
model. The file does not say whether that is internal solid left out or the ground of a hollow part or a wide-spaced
sparse infill. Tests: HoleCheckTest (a stretch of one line of a top, internal solid, or a bridge left out, in the middle
of a box and beside its walls, refused where it is; controls: the fill whole, and the same lines as sparse infill, pass;
three neighboring top lines left out, a hole joined to a wide area by a crack, a hole beside an island with wave beads,
a pocket touching one sparse line, each refused, each with its control; a closed hole with the edge of the layer above
moved across it, refused at every place; a gap 0.03 mm over the limit refused and one 0.03 mm under it passed, and a hole
kept apart from a wide area by a passage two cells narrower than the circle and not by one as wide, wherever they lie on
the grid); SurfacePocketTest (two tops' corners read from
the file's lines and the mesh by the test's own geometry, the check's width the same to two cells). Both were seen to
fail with the rule as it was.

## 125. A round-ring surface's arcs are laid back and forth, one stretch of the surface finished before the next (2026-12-29)

**Context.** A surface in round rings (`concentric-inside-out`) is whole circles in the middle and arcs where a circle does
not fit. The arcs were laid ring by ring, each counter-clockwise. On an elongated surface most of it is arcs, in a group at
each end: every arc of an end stopped in the same corner, leaving its blob and string there, and consecutive arcs lay at
opposite ends, so before each one the head retracted, lifted, and crossed the surface.

**Decision.**

- Two arcs on successive circles are neighbors where a ray from the middle meets both. An arc goes on its inner
  neighbor's group where each is the other's only neighbor there and its start and its end each lie within three line
  spacings of that one's: cut by the same edges, a step along each. A group so ends where a hole or a notch splits a
  stretch, where two stretches merge past one, where an end jumps to another edge, and where the edge runs so nearly
  along the circles that the next arc ends further along it.
- A group is laid from the middle out, each arc from the end beside where the last one stopped, and finished before
  another is started. The next group is the nearest from there, by either end of its first arc, of those whose first
  arc's inner neighbors are all laid: no arc goes down before the one right inside it. Of two as near, the one made
  first. Where nothing of the surface is laid yet, the innermost arc, counter-clockwise.
- Whole rings keep their place, their one direction, and their joining into one path. A surface that is all whole rings
  is laid exactly as before. Separate pieces of a surface are laid one after another, as before.
- "Inside out" holds for whole rings and within each group, not for the whole surface by radius; the setting's
  description says so. The pattern keeps its name.
- The step from arc to arc is the hop a surface in lines links from line to line with a bead along the edge, three
  spacings long at most (`Planner.ANCHOR_SPACINGS`), with no stop between. An arc's step takes that limit and makes no
  retraction, but lays nothing: a travel, checked to stay inside its island and to cross no wall, and retracted where it
  does. Longer steps are travels like any other: they retract over the filament's `retract.travel.min`.
- The lines in the ground the rings leave bare (decision 129) are laid after them, so they part no arc from the next, and no
  step crosses a spot left bare. An arc laid wider over such a spot keeps its ring's three spacings, not its widest move's.
- One rule for every surface the pattern lays: tops and bottoms, the first layer's too.

**Rejected.** A bead for the step, as lines have: the arcs run on past their ends along the wall, narrowed to the ground left
there (decision 64), so the ground a link would take is laid already (on a 60 by 40 mm oval all 24 steps ended at a
narrowed end), and a link would lay plastic twice along the edge and tie the rings into a zigzag there. Ordering the arcs
for travel alone, as other fills are: an arc may go down before the one inside it. Keeping every arc one way round and only
grouping them: the stops stay in one corner, and each arc needs a travel back along its length. Retracting every step longer than
`retract.travel.min`: a stop and a restart for a hop of little over a millimeter, where lines have none. A limit of its own for
the step: a second number for the same hop.

**Consequences.** Neighboring arcs run opposite ways, as a surface in lines does; under a raking light the two directions
may read as faint bands. The stops are halved between the two corners of an end, not gone. The
steps lay some millimeters of unretracted travel beside the edge, which the string measure counts as across a top. On an
oval of 3 to 2 the edge never leans more than 23 degrees to the circles, so near its sides and its tips the steps are
longer than three spacings and still retract. The loops of `concentric-outside-in` cut at holes are cut by other code and
keep their order; ironing is laid in lines. Tests: RingOrderTest (an oval, a rectangle with rounded ends, an oval with a
hole, a circle: every arc laid once, stops by corner, travel, retractions, no arc before the one inside it; control, the
same pieces in the order made; the g-code of a whole oval; the pre-print check on each; plates with a hole near their
edges, whose steps cross no bare ground, with the lines in it laid after the rings). Sample toolpath:
docs/renders/technique_round_rings.png.

## 126. The line down a sharp corner runs on to the infill region, and a short ring arc is kept, where the ground is wider than the narrowest place a line is laid in (2026-12-29)

**Context.** The hole rule reads the ground beside solid fills (decision 122), and in sharp corners it found two pockets.
The walls cut the infill region out of what their loops leave by an opening of a line's width, so in a corner sharper than
the region's own the region ends flat, and the slivers within a line of it were left empty, taken to be in reach of the
infill's line ends. No line of a solid fill reaches past the region's flat end: between it and the walls' line down the
tip a pocket 0.35 to 0.54 mm wide stayed bare on every solid layer of a wedge of 20 to 60 degrees. And a round-ring
surface dropped every arc shorter than two line widths, which in a corner's tip leaves the ground past the last ring bare.

**Decision.** Both keep what decision 31 keeps between walls: a sliver beside the infill region is a thin area, given the
line down its middle, where it is somewhere wider than the narrowest place a line is laid in
(`plan.layer.walls.feature.min` and the slicing tolerance a side); an arc of `concentric-inside-out` shorter than two line
widths is laid where the ground it lies on past the ring inside it is somewhere that wide. Narrower, both are left out as
before. No setting is added.

**Rejected.** Keeping every sliver and every arc: dots a few hundredths of a millimeter long where nothing is left bare
without them. Rounding or reshaping the infill region into the corner: every fill's edge moves, on every layer.

**Consequences.** On nine shapes (wedges of 20 to 60 degrees, lenses, a drop, a square, a disc) with their top in each of
the four kinds of pattern, 277 layers with a hole to 107; on the catalog, 175 to 120, and 389 fewer travels, a tip's scraps
now one line. What is left is what fills leave elsewhere (decision 129). Tests: SurfacePocketTest (a wedge in rings, its
corner read by the check and by the tests' own geometry; control: the lines in the corner left out, refused);
SurfaceFillTest (a wedge's tip: the arcs kept are those whose ground is that wide; control: without the rule they are
dropped).

## 127. A print is refused where its filament's first-layer settings are for other build plates than the one named (2026-12-29)

**Context.** plymeld cannot see which build plate is on the printer. The machine's loadout names one
(`hardware.machine.<key>.loadout.plate`), written whenever the file was, and the plate decides the first layer's bed
temperature, and through the filament's window (decision 5) its height and speed. A filament with first-layer settings for
one plate and none for the plate named printed on the plate's general values, with one warning among a slice's many lines.
The two together say that the loadout may be out of date, and the wrong bed temperature may leave the print loose or bond it
hard enough to damage the plate.

**Decision.** Where a filament that prints on the bed has first-layer settings for some plates and none for the one named,
the print is refused before anything is decided (FirstLayerPlates).

- First-layer settings are what the filament holds per plate: `first_layer.window.<plate>` and `bed.<plate>.*`, its own or
  through `like`. Any of them for the plate named is enough. A filament with none for any plate says nothing about plates
  and is not refused.
- The plate given for the run is a statement, and turns the refusal into the warning: a value on the command line (`-cv`),
  the window's Try, which is one, and a calibration plate's `--plate`. A value's source tells it from a config file's: a file, whichever
  it is, says what the loadout was when it was written. A g-code's recorded settings keep their sources, so `slice --from` a job
  that stated its plate states it too.
- Every part's filament is judged. With the object's pose locked, a part that starts above the first layer is known to miss
  the bed and its filament is passed; with the pose to decide, any part may come to stand on the bed. The filament the config names
  for support is judged where support is locked on, or, after the plan, where the search chose support that stands on the bed.
- The calibration plates read the same values and refuse alike, but for the first-layer plate: it is how a filament gets
  settings for a new build plate. `plymeld render`, which works a job out again to read a file already made, does not refuse.

**Rejected.** A louder warning: a slice that goes ahead is printed. A switch that allows any plate: left on in a file, it is
the warning again. Counting a plate named in a config file given with `-cf` as stated: nothing tells it from the loadout's own
file. Judging windows alone: a bed temperature set for one plate is as much a setting for that plate.

**Consequences.** A filament measured on one plate needs one more word, or a first-layer plate, to print on another. A filament
that will turn out not to touch the bed may be refused while the pose is undecided. OtherPlateTest holds the refusal, its words, the
statement and its control in a file, and the filaments judged; WindowRunsTest the window's.

## 128. Objects are arranged at least 5 mm apart by default (2026-12-29)

Amends 103 on when a plan file carries the gap.

**Context.** With `plan.objects.gap` unset, objects were laid out one outer-wall width apart, about half a millimeter. That
keeps their walls from fusing and leaves no room to get a finger or a scraper between two pieces, so taking one off pushes on
the next.

**Decision.** `plan.objects.gap` has a bundled value, 5 mm: room to take one piece off without touching the next. The number is
plymeld's choice, not a measurement. The gap laid is the larger of it and one outer-wall width, as for any gap set; 0 gives that
width alone. It is a gap between objects: neighbors' brims may still merge.

- One at a time, the head's reach still applies. The purge tower keeps its own gap (`plan.mechanism.purge.tower.gap`), and
  calibration plates their own spacing.
- Where the objects do not fit at the setting's gap but do one wall line apart, the refusal says so and names the setting; it
  does not offer lowering it where that would not help.
- A plan file always writes the gap: it is a value like any other now.
- A plan of several objects that records no gap, in a plan file or in a g-code, was made with none set and laid its objects one
  wall line apart. It is read as a gap of 0 (Migrations.unrecordedGap), unless something other than plymeld's bundled files
  sets one, so it slices as it did. Neither file needs a new format number, and the migration table is for settings renamed
  or removed: what is missing here is a value, so it is read by a rule of its own beside the table. A re-plan decides the
  layout again, at the gap in force.

**Rejected.** A new setting beside `plan.objects.gap`: two names for one length. Closing the gap by itself when the
objects do not fit: the pieces would come out hard to take apart with nothing asked. Widening the gap by the brims: a gap a
user sets would no longer be the one laid, and merged brims hold small pieces together on the bed. Refusing older plans of
several objects as laid out elsewhere (103): nothing about the plan or the job changed.

**Consequences.** Fewer pieces fit on a bed by default, and a plate that just fitted is refused until the gap is lowered. Travels
between objects are longer. One object prints as before. ObjectsGapTest holds the default, 0, brims, the refusal and its
control, and what a change of the gap re-runs; PlanLayoutTest a plan and a g-code that record no gap.

## 129. The ground a layer's walls and solid fills leave bare gets a line where it is wider than the narrowest place a line is laid in (2026-12-29)

**Context.** A solid fill's lines keep their own width and spacing, so they leave the ground that does not come out
even. The hole rule (decision 122) finds it on layers of every kind of model: the triangle in a corner the lines cross
(0.21 to 0.25 mm), a crescent where they run nearly along a curved edge (what decision 64 left as it was for line
patterns; to 0.40 mm), the strip between two fills lying at different angles or between a fill and a piece laid in loops
(to 0.67 mm), the round middle of a piece laid in loops (0.42 mm), a strip beside a bridge narrower than its line
spacing. Measured without a grid, every such spot is wider than the narrowest place a line is laid in (0.18 mm there),
those the check reads one cell over its limit too: the check reads a width to within two cells, which its limit allows,
so it refuses none on its own rounding.

**Decision.** Once a layer's walls and fills are laid, their beads are taken off all of its ground, out to the outline
as the check reads it. Each spot left that is somewhere wider than the narrowest place a line is laid in
(`plan.layer.walls.feature.min` and the slicing tolerance a side: decision 31's rule for a short line between walls)
gets a line down its middle as wide as it, by the walls' construction for a thin area; what those leave is read again,
until no such spot is left. A spot's line is of the fill it lies on (the cover over a wave overhang, a top, a bottom, a
bridge, internal solid, in that order) or within a line's width of, else an inner wall's, lies inside its spot, and runs
on into another spot only through bare ground, never over a laid line.

The shortest piece laid with a start of its own is two of its widths long, the length under which a piece of infill is
already left out (one named rule for both). A spot too short for that is filled without a start. Where a path of its
fill ends beside it, no further into the fill's sweep than that end, the path runs on into it; a compact spot, whose
middle line is a point or shorter than it is wide, takes a dab of the spot's own plastic that way. Else, on a hidden
layer, the line beside it swells over it: wider by the spot's width, no wider than the widest line, its far edge in
place, tapering back to its own width no further than the spot lies beside it, in moves short enough that its far edge
stays within the slicing tolerance of where it was, but no shorter than the walls sample a line's width at. The line is
one that runs past the spot. One that ends or turns there is passed over: to clear its far side it moves toward the spot
by half of what it widens, and where it does not run across that way the rest lies over its own plastic, more of it at a
hatch's sharp turn than the spot takes. On a top, whose lines are in sight, the spot gets a short line of its own; so does
a hidden one where no line runs past it, or each that does is the widest line already or a bridge's, whose lines keep
their width over air.

A spot beside a sparse infill is left where a sparse line bounds it: its gaps are by design. A corner of it that the
infill's lines do not reach is a hole, judged as the check judges it, and judged again after each round of lines, for a
line laid may close in what lies beside it. A stretch of sparse ground nowhere two inner lines wide in which no sparse
line lies is ground like the rest. Nothing is laid in ground another plan lays (a curved island's). This reopens
decision 64 for line patterns. Decision 99 stands: a scrap of internal solid is left out, and the hole it would leave is
filled as above. No setting is added.

Ground joined to a sparse line's only through a pinch is judged apart from it, as the check judges it, moving a circle
through the ground: a spot is a hole to every circle wider than the pinch and no wider than the spot. Where the two
differ little, few circles tell them apart. They are tried about as close to each other as the offsets round (0.006 mm),
on lines whose round ends are drawn as true. A cell of the check's grid (0.025 mm) apart, a spot 0.016 mm wider than its
pinch falls between two of them, is taken for the sparse infill's gap, and is refused by the check. Such spots lie past
the end of the short loop laid in a narrow strip of sparse ground, as the infill several layers share
(`plan.technique.flat.core.layers`) leaves along a sloping side. What is left is a spot within 0.006 mm of its pinch,
which the check may still read apart by its grid's rounding: 1 of 60 000 random corners. On the regression cases these
spots take 0.2 mm more filament and one more retraction on the Benchy, whose two inner loops of one layer are laid in
the other order, and hardly any on the test plate; planning takes no longer that could be measured.

In or beside the cover over a wave overhang a gap's line is the cover's: laid after the cover's own lines, held by them
beside it, before any wall, and run the way the nearest of them runs, out from what is supported. A bridge's gap line
over air is held by the lines beside it alone, so it too is laid after them: a path of the bridge that runs on into one
is laid toward it, and one of its own comes after the island's other bridge lines and sparse infill.

The ground is read whole because a spot lies where it lies. Read only to some distance from a fill, or in from the
outline, a spot that lies across that edge is a sliver no line fits in, and the hole it is passes unseen: between a
fill's corner and the end of a wall's line, which reaches further from the fill than a line's width; or where two lobes
of a part meet at a notch over another filament's inlay, every point of the pocket nearer the outline than the outer
wall's own width. What is left out is a spot open to the outside of the object, the outline's corner, of which only the
part inside the outer wall is filled. The outside is where a circle as wide as the narrowest place a line is laid in can
go, so a pocket behind a narrower notch is closed in. A wall with fuzzy skin takes the ground as far as its points are
moved: what lies bare in its texture is the texture, and the check reads it so. On an island with a wave overhang only a
line's width round its fills is read, the rest being the waves' ground.

**Rejected.** The ground read further out from the fills by a fixed distance: a longer spot lies across that edge as one
did across the first. A loop round each fill's edge, its lines laid against it: the same wedges one line in, as decision
64 found, and a second outline on every top. Moving a fill's lines so they come out even in a corner: the next corner's
do not, and the lines no longer lie on the same grid from layer to layer. Narrowing a fill's own lines along an edge as
rings are: a line pattern's lines meet the edge at every angle, and where they cross it steeply there is nothing to
narrow. A wider limit in the check: the spots are bare.

A line of its own for every spot, however short: 470 more travels on the catalog where the rule above makes 156, each a
stop and a restart for a dab of plastic in the middle of a solid layer.

**Consequences.** On the catalog, with decision 126, 175 layers with a hole to none, for 156 more travels of 14 677 (1.0
%), 39 of them retracted, and 0.07 % more filament; on nine shapes in four top patterns, 277 to none. A top gains
visible restarts where its pattern meets curved walls: a stand with a spherical cup goes from 20 to 36, its top from 13
paths to 40; no other catalog model gains one. The regression cases: the Benchy's 25 refused layers and the test plate's
10 to none; the Benchy with 10 fewer retractions, 4.6 mm more filament, and 0.2 min more print time, five of its hidden
spots and one on its first layer with a short line of their own; the test plate with 49 fewer retractions and 7.2 mm
more filament; the coupon with support 0.2 mm more filament; the other two unchanged. Slicing and checking the Benchy
takes no more processor time than without these lines and the hole rule's reading of the ground under the solid fills
(decision 122), the test plate about 17 % more, and a stand 30 mm tall and 190 mm across, a sparse infill along the
solid on most of its layers, about twice as long: every bead of a layer is cut off its ground to find what it leaves.
Ground that cannot hold a spot is ruled out first, by readings that may name a place that holds none and pass over none
that does. A fill's path with a narrowed or widened stretch is written as straight moves, not fitted to arcs (decision
64).

The checks read what this lays. A bridge's strip beside the wall is filled by a line with both its ends over air: the
rule for a bridge line held at neither end (decision 68) takes a line as held that lies all along between two lines laid
before it, each a wall or a bridge line itself found held (never one too short to be judged), and reports any other as
before. A filament's coasted path end (`hardware.filament.retract.coast.distance`) lays its line with the pressure left
in the nozzle: the check reads it as laid, up to that distance and before a retraction only, where it read a hole beside
a solid fill. A restore spread over a path's start (`hardware.filament.retract.return.distance`) no longer sets the
scale the rest of the path's width is read by, which read the line narrower than it is, where a retraction before the
path left some to return; a path starting with nothing to return is read whole. A path is declared as wide as its widest
move is laid: declared at the peak of a swell, wider than any move, the check read the whole path wider than it is and
passed holes beside it. The wave plate's check of its shelves takes a line of another width only in a gap the job's own
lines leave, no wider than that gap, and as narrow as the narrowest line only where the gap is as wide as the narrowest
place a line is laid in. A path's own line stepping into such a gap beside a wall may reach into the wall as far as that
path's lines do where they end (`plan.layer.infill.wall_overlap`), and over a fill's line no further than two lines side
by side overlap. The check refuses a cover, a solid layer, or a top laid at another width than the job's.

Tests: FillGapsTest (each kind of spot on a catalog model: the check passes the file; control: the lines over the spot
left out, refused there, the bare circle measured by the tests' own geometry; the lines lay the plastic the spot takes;
no hidden line of a gap has a start of its own under two widths; none is laid past the edge of ground another plan lays;
a part with no infill stays hollow; over plates with a round hole near slanting edges and lobes meeting at a notch over
an inlay, planned from their outlines, the check's own reading of the planned lines finds no hole, where the ground read
to an edge leaves some, and two of the lobed parts written pass the whole check, refused with the ground so read),
GapLinesTest (a crescent, a ring, and a round spot each hold their lines; no line runs over a laid one; a spot at a
hatch's turn is taken by the line running past it with less laid twice than the spot takes, where the turn widened over
it lays many times that), SolidScrapTest (no path of internal solid shorter than two widths; each swell fills a spot
over the floor without it and leaves none over the limit; a swelled path declared at its widest move), WaveShelvesTest
(a cover, a solid layer, and a top at another width refused; narrow moves across a line beside them refused, one,
several, or long; a gap's line runs outward), HeldBridgeCheckTest, HoleCheckTest.

## 130. The gap under support standing on the model follows the rule of the gap on top of it: one layer, but at least a least (2026-12-30)

Amends 106 on how far above the model's top a support line may stand.

**Context.** Support meets the model in two places: under the object it holds up, and on the object's top where it stands on
it. In both a line of plastic is laid over plastic it must come off, and one laid too close fuses to it. The gap on top is
one layer but never less than `plan.support.gap.top.min` (0.2 mm bundled), for that reason; the gap under support was one
layer whatever its thickness, so at 0.08 mm layers support's foot was laid 0.08 mm over the model's surface.

**Decision.** One rule for both (`Supports.Gap`): unset, one layer but never less than a least; set, exactly that, in the
nearest whole layers, 0 laying support onto the model. The gap's layers are left out; no line is squeezed into the gap.

- The settings mirror each other: `plan.support.gap.top.value` and `.min`, `plan.support.gap.bottom.value` and `.min`.
  `plan.support.gap.bottom`, a plain length, is read as `gap.bottom.value` (Migrations).
- `gap.bottom.min` is bundled as `= plan.support.gap.top.min`: one number, with one reason, that moves both unless the
  bottom's is set.
- Unset, the gap under support is read on the layers as they lie, whatever their heights: a layer of support is laid over the
  model where its bottom is at least the least above the model's top under it, and one layer at least.
- The support-standing rule reads a line across the gap as held down to the layer the gap puts it over, by the file's own
  layers, and half that layer more: a layer is the model's cut at its middle, so a sloped top lies up to half a layer under
  the layer it is laid as. Decision 106's reach, the gap and one layer, would let a line hang a layer too far at 0.2 mm
  layers with a least of 0.2 mm, and at 0.08 mm layers would report lines standing on a slope.
- A locked spot the gaps leave no room in is refused by the plan as before; the refusal names the gap under support too.

The search's estimate of support's plastic does not read this gap: it counts every column down to the bed (decision 108),
where support has none. Amended by 134: it counts down to the model's surface, less this gap.

**Rejected.** One least for both gaps, in a single setting: the two surfaces are not always wanted alike (the surface
support stands on faces up and is often in sight; the face it holds up is where its roof must hold), every other value of
the gaps is set per side, and `gap.top.min` would be renamed for nothing. A number of its own for the bottom's least: the
same number for the same reason in two places, which part when one is changed. The gap set kept as a least, rounded up to
whole layers, as `gap.bottom` was: the same words, "the gap", would mean two things on the two sides of one column.
Squeezing the lowest layer to land on the exact gap: a thinner bead at another height than its layer, for a gap whose layers
can be left out.

**Consequences.** At layers of 0.2 mm and thicker nothing moves; at thinner ones support standing on the model starts up to
two layers higher at 0.08 mm, and a hollow no taller than the two gaps gets none. A set gap that is no whole number of
layers may be a layer less than it was. SupportGapUnderTest reads the gap from the written g-code (0.24 mm at 0.08 mm
layers, 0.2 mm at 0.2 mm, a set gap as set, the least following the top's; control: the least at 0 lays one layer, 0.08 mm,
and fails the same bound), and that nothing is said to rest on nothing, on a level top and a sloped one. SupportStandingCheckTest:
lines three layers of 0.08 mm over a top held, four and ten found, three found with a gap of one layer, a slope, and layers
of unlike thickness. IncrementalTest: both settings run the paths again.

## 131. A ring is laid once, and a path that goes round again over itself counts as laid twice (2026-12-30)

**Context.** On a top in round rings (concentric-inside-out) some whole rings were written as one path of two full turns
at full flow: twice the plastic, a raised ring. A circle's first point and its last were worked out apart, a whole turn
from each other, and where the area's middle lies half way between two microns the two may round to points a micron apart.
The ring then read as an arc, not as whole; and the step that runs an arc on beside a wall (decision 64) read how far
round it goes off its two ends, which all but meet: almost nothing. So it ran the arc on round the whole circle, over
itself. The pre-print check passed it: decision 47's rule compared the beads of two paths, never a path's own.

**Decision.** A circle ends at its first point itself. How far round an arc goes is walked along it, point by point.

The check reads a path over itself where it has turned a whole turn since (within an eighth) and runs the same way again
(nearer along the earlier stretch than across it): from where it comes to lie on that stretch it is read as a path of its
own, by decision 47's allowances and floor. Short of a whole turn a path lies over itself by design: its round ends, the
inside of its turns, a tip's run-in out and back, a center line folding back. A closed ring's end meets its start past the
end of the stretch it meets, not beside it, and is not found; rings joined into one path and a spiral's turns lie beside
each other. A scarf seam's ramp and the pass laid over it are one line, as every other rule reads them (`ModelCheck`).

**Rejected.** Reading every overlap of a path with itself: on the regression cases eight times as many spots on the
Benchy and twenty times on the test plate, the ones added being folds and turns. Counting a path's turns round its
middle in the check: rings joined into one path turn dozens of times, each beside the last. Reading a quarter less than
a whole turn as going round again: the step from one ring or loop to the next, and the last corner of a small loop, lie
across the path's start.

**Consequences.** A ring of two turns took a middle half way between two microns; ovals, stadiums, and rounded rectangles
of every size read had some. A loop with its first stretch laid again at its end, at full flow, is found, which passed
before. The catalog reads nothing laid twice, before and after, and CatalogTest holds that itself, a refreshed baseline or
not; the regression cases read the same spots. Tests: RingTurnsTest (no ring of more than a turn over three shapes, five
sizes, three spacings, and both kinds of middle; in written files at two layer heights, no path crosses a ray from the
middle twice at one place, and the check finds nothing; controls: a ring gone round twice, by geometry and by the check;
both seen to fail on the code before), DoubledCheckTest (a ring of two turns and a loop's start laid again are found; one
turn, joined rings, a spiral, a line out and back, and a scarf seam are not).

## 132. Support keeps its gaps by the whole line, from every part of the model near it (2026-12-30)

Amends 107 on where the roof lies, 118 on where a locked spot's roof starts, and 130 on how the gaps are counted.

**Context.** A roof was laid under the area of the face it holds up, a top gap below it, less the model beside it grown by the
side gap. The interface's lines run to the edge of that area, so their middles lay on it and half of each bead past it. Two
things followed.

- Under a face that steps out a layer at a time, the area ends right where the layers of the gap end: past the edge lies the
  lower part of the same underside, a layer or more nearer. On small shapes at 0.08 mm layers (a slope, a round bowl,
  and stairs 0.16 mm high; the gap 0.24 mm), 18, 24, and 14 % of the roof seen from above had 0.16, 0.16, and 0.08 mm of empty layers over
  it.
- Beside a wall, the interface passed it at the side gap less half a line: 0.2 mm where the gap is 0.4 mm. The body kept the
  whole gap: its loop runs half a line inside its area.

And the top gap was a number of layers worked out at the settings' layer height, so on layers of other heights it was as many
layers of whatever thickness lay there: one of 0.16 mm for a least of 0.2 mm.

**Decision.** One rule says how near support may lie to the model (`Supports.Clearance`), and the roof, the body, and the foot
of support on the model all keep it, every line by its whole bead: beside it on its own layer the model is at least the side
gap from its edge; over it, whichever part of the model that is, at least the top gap's empty layers; under it, at least the
bottom gap's.

- An area whose lines lie half a line inside it (the body, by its loop) is kept off the model by the gap; one whose lines run
  to its edge (the interface) by half a line more. The interface's beads then reach the edge the body's do.
- The gaps over and under are heights, read on the layers as they lie (`Gap.keptUm`): a roof starts on the highest layer whose
  top is the gap under the face. Layers following a surface are fitted to its height and rounded, and come out a micrometer or
  two under the thickness a gap was meant for; up to 5 µm short counts as the gap (`Gap.FIT_UM`, plymeld's choice, not a
  measurement), or such a stack would leave a second layer out for it.
- The first layer's lines are wider than support's others, and are kept off by their own width.
- What is left too narrow for a line's middle is laid as body where a loop fits, or not at all; a face none of whose roof can
  be laid, or stands, gets none, as before. In a locked spot the roof starts where a line of it is clear, not where its edge
  touches the gap.
- The search's estimate of support's plastic leaves out the half line along a sloped face's contours.

The pre-print check reads the same from the file's lines alone (`SupportClearanceCheck`): the length of support with less than a
gap over it, beside it, or under it, and the nearest place. It warns, one line per object, as the support-standing rule does:
the file prints, and its support is only harder to take off.

**Rejected.** The roof kept off the layers over it by the whole area of its beads, and the side gap left as it was: two
measures of one gap, the wall beside a roof as fused as the face over it. A side gap half a line wider for everything: the
body, which keeps the gap already, would move off the model for the interface's sake. Interface laid with a loop round it, as
the body is: a loop along every strip of a slope, one or two lines wide, in place of short lines across it that come off
easily. The side gap kept to the layers over support too, so no face lies diagonally near it: a slope's roof would lose the
side gap's width on every layer, and most slopes their roof. Fewer empty layers where one layer nearly reaches the least (0.19
of 0.2 mm): the least is a setting, to be lowered there.

**Consequences.** On those shapes no roof is nearer than the gap and no line nearer than 0.4 mm to a wall. The roof seen from above
is 2, 6, and 6 % smaller (344.7 of 351.1 mm², 75.4 of 80.0, 166.9 of 178.2), and where a layer steps out by less than a line, more of the face
is held a layer or more lower than right at the gap: on the slope 54 % of the roof under the model has just the gap over it, where
61 % had, and 30 % one layer more, where 9 % had. A face stepping out so little a layer that within the gap and the interface's
layers it does not get past the side gap and half a line gets no support (outside a locked spot), where before the side gap alone
decided it. SupportClearanceTest reads the distances from the written g-code on a slope, a bowl, stairs, and support standing on a slope, at
0.08 mm layers and at heights following the surface, and as controls with smaller gaps set; SupportClearanceCheckTest holds
the generator's areas to the rule on stacks of outlines, with the roof as it was as the control, and the check to lines written by hand.

## 133. Support keeps its gaps from the model as laid, and none is laid without a body under its roof (2026-12-30)

Amends 132 on what the gaps are kept from, and 107, 118, and 130 on when a face gets no support.

**Context.** Decision 132 keeps the gaps from the model's outlines. Two kinds of the model's lines lie outside them. A place
thinner than the narrowest line is laid as one line of that width, its bead past the outline on both sides. A wave
overhang's beads are laid in the air with nothing to squash them, so they are round, about as thick as they are wide
(0.45 mm for the bundled section of 0.16 mm²): at 0.08 mm layers they hang more than four layers under their own. And
waves were laid over faces support holds up, and beside them, wherever the part of the object laid was not the one the
support is laid with.

A second case: support standing on the model needs room for the gap under it, a layer of body, its interface, and the gap over
it: 0.72 mm at 0.08 mm layers. A roof was held to stand where the model lay within the overhang step under it, and the
bottom gap was cut out afterward, so a face lying lower than that got its interface alone, two layers of lines laid in the
air.

**Decision.**

- What the model lays outside its outlines counts as the model (`Beyond`, `Supports.Params.beyond`): lines wider than their
  place, of every part, and the wave beads, on their own layer and each one they hang into. Support is made from the outlines, and
  where the edge of one of its beads comes too near one of these it is made again clear of them, until it comes near none. (The
  beads' edges, not the area the lines' middles run in: a line reaching over the outer half of a roof's edge line alone counts.)
- A face support holds up is support's: the generator says which faces it holds (`Supports.Generated`), and no wave
  overhang is laid over them, in any part of the object. Before, the layers' areas were compared.
- The bottom gap is cut before a roof is judged to stand, and across a gap a roof does not stand on the model: only on
  body, on the bed, or, with a bottom gap of 0, on the model it touches. A face none of whose roof stands gets none, as before.
  Amended by 134: on body that itself stands, and only what of the roof stands is laid.
- The plan reads this on its own layers before the slice (`IncrementalSlicer.supportReading`), for every spot and not the locked
  ones alone. A locked region in which nothing can be laid is refused, as one too narrow for a column is, with the room the
  face has, the room support needs, and what lays the face without the rule; so is a spot a plan file locks. A spot the search chose is dropped, and with
  `plan.support.enabled = true` the face is left out; the plan says so, why, and what lays the face instead: wave overhangs
  where they reach it, else its own walls and lines over the air.
- The pre-print check reads a wave bead as thick as it is, and takes a line's widest place from stretches of consecutive
  moves 0.05 mm long together, not from single moves that long: a line widest over shorter moves alone was read too wide
  everywhere else. Each move is as wide as its own plastic over its own length and no further; a line is round where it
  begins and ends, and on the outside of a turn by the narrower of the two moves that meet there. A round end on every move
  put a wide move's width over the narrower one that follows it. The same widest place feeds two other rules, the one on lines laid
  twice and the one on another tool's line showing at the surface; both are tested on lines of 0.02 mm moves (DoubledCheckTest,
  ExposedSliverTest), beside the same lines in long moves and beside a wide place too short to count.
- What the support-clearance rule cannot judge it says (`SupportClearanceCheck.unjudged`), as a note with the slice: an object read in
  warped space (curved layers, a lifted bridge), and the gap beside the model where its lines may lie as far off the outline as that gap (a
  fuzzy skin as thick). Before, both were passed over in silence.

**Rejected.** The interface laid on the model across the gap, with no body: its lines have nothing under them. The gaps made
smaller where the room is short: the support fuses to the face, the surface under it, or both; the gaps are settings, to be lowered by who
wants that. A locked region with no room laid as nothing, with a note: a requirement that is not met is refused, as decision
118 does for one no column fits in. Reading every wide line and wave bead before the first support is made: most
objects have none near support, and finding out costs a look at the lines beside it.

**Consequences.** The plan's reading takes the outlines and the waves, not the walls, which are not made yet: a line wider than its place
can still take support from a spot the plan counted, and the check after the slice then refuses the file, naming the spot.
Reading chosen spots too costs the plan one slice of the object's outlines and one pass of the support generator.
Still open: a face held anywhere is laid whole, so a strip of it too narrow for a body, off to the side of the rest and lower (the underside of a
fin 0.2 mm thin under a supported slab), keeps its interface with nothing under it; the pre-print check reports it as resting
on nothing. Amended by 134: it is taken away.
SupportAsLaidTest slices a fin thinner than a line, a waved face beside a supported one, an object in two parts, and a face
a few layers over a surface; SupportClearanceCheckTest holds the generator and the check to each by hand.

## 134. Interface stands on a body that stands; support that cannot is not laid, and its plastic is counted from what it stands on (2026-12-31)

Amends 133 on when a face gets no support, 107 on what holds a roof up, and 108 and 130 on where the estimate of a column ends.

**Context.** A face's roof was laid whole where any piece of it reached any body laid below, or interface that did, a step out at
a time. Nothing asked whether that body stood itself, or how much of the roof it held. Beside and over a slope the side gap
cuts the column to a wedge: a line of body fits here and there, a fraction of a millimeter long, starting in the air. From
one such scrap each layer's strip of interface was held by the strip beside it, and the whole face got its interface: a leaning
sheet two layers thick with nothing under it. The rule is as old as the roof (107); keeping support clear by the whole line
(132), which cuts the column and not what the cut leaves without a foot, made it befall faces whose support had stood,
nearer to the model than the gaps. A cantilever's support is a requirement of the search's own, so such a face was
"required" and got the sheet.

The estimate of support's plastic counted every column down to the bed. Under a face high above the bed and close
over the model it read several times the column there is.

And a written plan named a spot, in an object of several parts, for the smallest part whose box held the middle of the spot's top.
A part that reaches round another has such a box and no surface there.

**Decision.**

- A body holds a roof up only where it stands, read bottom up (`Supports.Feet`): on the bed, within the overhang step of a body that
  stands on the layer below, or with its foot on the model: the middle of its lowest line within the side gap and the step of
  the model across the bottom gap. By a slope that is as near as the side gap lets a foot come; by a wall steeper than
  that a body beginning in the air, where the room first takes a line, stands on nothing.
- Only the roof that stands is laid. A strip of it stands within the overhang step of such a body, as a line of the model over the
  one below, or straight over the model across the bottom gap (nothing is bonded across a gap, so nothing hangs past it). The
  interface over it stands within that same footing's reach (`Supports.Footing`), never by leaning on the strip beside it. What does
  not stand is not laid, nor the body under it. Interface over the model across the gap counts for a face a body stands under
  somewhere: the near side of a face leaning out from a wall, too low for a body there, one further out. A face with no body
  under any of it still gets none (133).
- What of the support still rests on nothing is taken away, with what lies on it, read from the bed up
  (`Supports.floating`): each layer's part further than the step from what is held below and from the model across the gap, but
  for a line of body with its foot there and a bridge no longer than the body's spacing. The roof is then read again on what is
  left, until nothing is taken away.
- So no share decides whether a face is laid: each part of it is held or not by what stands under it (`Supports.told`), by the
  planner's own rule for a layer over what is below. It is held within the overhang step of the beads of the roof's lines, or of the
  model or the bed no further under it than the gap a roof keeps. The lines are the ones laid (`Supports.interfaceLines`, which the
  planner lays the roof by), not the area they are laid in: roof with no line in it holds nothing, is not reported as roof, and the
  face over it is unheld. Where `plan.support.interface.spacing` is set, what lies between two lines side by side is held by both, as
  a bridge. The rest is told, scored, and laid as any face over air is: its droop
  counts, the plan says how much of the face is held and what lays the rest, and wave overhangs may take a layer's piece no support holds any of.
- A strip of roof the interface's lines miss gets one line through its middle. The lines lie at the pitch's places on the plate, so
  whether a strip narrower than the pitch had one depended on where the object stands. The area is where a line's middle may run, so
  one fits along any strip of it. No number is added: it is laid only where it is at least as long as a line is wide, and not within the
  pitch of another line. A sliver too short for that keeps none. It is drawn in the roof as it is left once all that does not stand is
  taken away, so it stands by the rule every line of the roof does: its middle within the step of what holds it.
- The strip of a face along a wall, which the side gap keeps support from, is not support's to hold: it spans from the wall to
  the nearest line of the roof beside it, no further than twice the gap, and is not counted against the face. With no roof beside it, it is.
- A spot the search chose and nothing is laid in always says why (`IncrementalSlicer.supportReading`): no room, too low, held up in
  part, narrower than a column of support, or stepping out by no more than holds itself; and what lays its faces instead.
- A requirement of the search's own yields where no support can stand: the plan drops the spot and says that nothing but support
  can lay the face, why none stands, and what lays it instead. A region's or a plan file's is the user's, and is refused.
  Before, such a spot stayed in the plan and the pre-print check (`SupportCheck`) refused the file for having no support printed in it. The
  spot is the search's own finding, made before anything was known of what stands there, so nobody can meet it by changing the job;
  and with the spot gone, the plan, its score, and the slice say the same. The check still refuses a file missing support in a spot the plan keeps.
- The search scores support as it is laid (`PoseDecision.decideWithTechnique`). It asks the generator, on the candidate's own
  layers in its pose, for the candidates that could decide: the leader of every round, each finalist, the as-given pose's
  best, and every candidate that would be among them were one of its spots, or all of them, laid nowhere: ranked behind with the cost
  of support that would not be laid, it is found out. A spot in which nothing stands is taken out of every candidate at those layers, a face, or the part of one, left bare in another is not held,
  their droop counts as it does without support (or as wave overhangs leave it, where they reach the region whole), and the candidates are ranked
  again, until those that could decide hold up only what stands. So the summary, the written plan, and the score say the same. The
  support of any other candidate is named as proposed, not checked to stand, wherever it is listed.
- A locked spot's faces, a region's or a plan file's, are read the same way, not counted whole: with the pose and the plan locked too,
  where nothing is searched, and where the search weighs layers or poses round them. The spot stays the user's: one nothing stands in is refused.
- The search and the plan's last reading read an object's support in the same place: where the object lies when it is alone on the plate, its own
  place where that is kept, else the middle of the bed. The interface's lines lie at the pitch's places on the plate, so the same face read
  in two places was said to be held by two areas. Among several objects one lies elsewhere, and what its lines reach there may differ
  a little from what the plan says.
- Each of the chosen plan's spots none stands in is said once, with why and what lays its faces instead. Another candidate's is
  named in the search's one line on what it read, as a candidate's not chosen.
- One area: what is said of a spot none stands in, in the plan, its sentence, and the warning for support switched off, is the area
  the survey counts as needing support.
- The mark support leaves on the model under it is no larger than the faces it holds seen from below, and of a region held in part
  that part's share of it. It was all of the model under the region's box, also where no column comes down.
- What lays such a face is read from the planner (`Planner.waveArea`), by the plan's words and by the warning for support locked
  off alike. Wave overhangs may be on and lay part of a face or none of it: one that steps out by less on each layer than the narrowest
  area they are grown over is laid as the object's own walls and lines.
- The estimate counts a face's column down to the model's surface under it, by rays from the face (its center, and for a face over 1 mm²
  three places more), less the gap under support; to the bed where there is none (`SupportPlastic.Columns`). A face no
  body can stand under is still counted as if one could: counted as nothing, support there would look free to the search.
- A spot is named for the part with the largest area facing down in its box, seen from below, less what another part covers.
  The box stays the spot's identity: a plan file with an older name lays the same support, and planning again writes the
  new one. No migration: nothing reads the name.

**Rejected.** The interface's lines counted from the object, not the plate, so that they fall alike wherever it stands: it moves every
line of support in every file, and with a line in each strip the valleys measured hold the same without it.
A share of the roof that must stand for the face to be laid, any piece, half, or all of it, as a constant or a
setting: a face just under it loses support that stands, one just over it keeps strips that hang, and no share is right for
both. Half of the roof on body alone: a fin leaning out 55 degrees over a plate, its foot 3 mm under
its top, then lost its support at 0.2 mm layers, though all of it lay on a body or on the plate across the gap. The model across the gap
holding a roof within the step, as a body does: beside a slope each layer's strip then stood on the model a step out from under it, and the
hanging sheet stayed whole. Taking away what floats and never reading the roof again: the scraps would stay. The area reading's
reach from the model's side (`SupportStanding`, each bead's whole width within the side gap and the step) in taking away: it holds
lines up beside an upright wall, and takes away the feet of columns on a slope past 69 degrees. The check's own reading (each line's two edges near the
model or held support) in the generator: it reads every column that stands on a slope steeper than about 25 degrees as standing on nothing. The search asking
the generator for every spot it weighs: a support generation per candidate plan in every pose. The pre-print check taking the generator's
rule for a line past the edge of a body (its middle within the step, where the check wants both edges): the two would agree, on a
check that no longer sees what the generator gets wrong. Leaving the score as if
the support stood and mending only the words: a pose could win by a face it does not hold up.

**Consequences.** Faces close over a slope lose support that hung in the air, and so does the part of a face's support that
hangs beside the rest (133's open point: a strip too narrow for a body, off to the side and lower). A candidate with three spots or
more, better off with just two of them laid nowhere, can still be passed over; and with `plan.support.enabled = true` every face counts as held, a bare
one among them. A requirement binds a plan on whose layers a part of the face can be held and yields on layers where none can, so
the two are weighed with different costs. The search generates support a few times more, once for each such candidate's layers. The estimate
is lower for support over the model, which can change a choice of pose or support; it is an upper bound where the room beside
the model is short of a line. A mesh whose faces needing support are many casts a ray for each, once a pose.
A face held in part has an edge where its support ends, which may scar it, and the rest of it may droop beside that edge. A face
rising from a plate tells of its lowest strip, a few layers over the plate: too high to lie on it as on a roof, too low for a body.
A piece of a layer support holds in part is not waved over its rest: the walls and lines lay it.
Still open: the pre-print check reports support standing on a slope steeper than about 25 degrees as resting on nothing, all of it, since the side
gap keeps its foot further from the slope than the check's reach; and an interface line whose middle is within the step of a body's edge, its outer
edge up to half a line further. The outer edge of a face can lie past the reach of the roof's last line, by up to half a support line less
the overhang step: 0.04 mm with lines of 0.4 mm and a step of 0.14 mm, nothing at the bundled share of 50 %. It is told as not held, and since the lines lie at the plate's
places, its area can differ a little between the search and the slice. The same holds of the strip along a wall where the side gap is
set to less than a line. The foot of a body's first line on
a slope of 69 degrees has the outer 0.15 mm of its bead past the side gap from the model. And under a strip of a face no wider than
the side gap and half a line, the roof is a layer lower than the top gap where the layers are 0.2 mm: no line's middle runs nearer.

The reference that reads whether support stands (`SupportStanding`) and the generator share no rule. Each has its own of what a bridge between
two held ends is, and of the ground beside the model where no support is due: the reference's is the outline grown by the side gap,
the generator's where no line's middle may run. With one rule for both, a mistake in it would read as right. On whole
models a mistake in a bridge rule still hardly shows, the feet's reach covering what a bridge would, so SupportBridgeRuleTest holds each of the
two to the same pieces by hand. A face whose
whole footprint lies in the side gap has no share held, and the reference says that (null), not a number.
Tests: SupportClearanceCheckTest (a valley beside a rising face at four widths, held in part, the more the wider, no strip leaning on
its neighbor, and no roof without a line; control: strips that do, laid by hand, are found; wider, or its hill flatter, held whole; the strip in a wall's side gap not counted;
a wall leaning back 9 degrees, bare, and 21, laid; the same walls beside an open column, whose support runs on over nothing beside
the first and not beside the second; a fin leaning out 55 degrees over a plate, held but for its lowest strip; a strip between two of the interface's lines, by hand, given one; controls: too
short, beside a line, and two nearer than the pitch; the same strip under a shelf, given its line over a body from the floor and none where the body would begin in the air; a shelf's edge past the last line's reach), SupportBodyTest (an
undercut under a part of a ledge's roof), SupportTechniqueTest (each reason a spot gets nothing; a candidate that never led,
found out and chosen; control: where its support stands it stays behind; the mark under a face half its box and a face half held), SupportAsLaidTest (a side stepping out 0.6 mm and leaning out
close over a slope, too close for a body, and held in part: chosen, with the switch on, and locked;
control: further from it), SupportScoredAsLaidTest (the same side: the summary, the plan file, the score, and the slice agree on what is held
and what is not, and what lays it, and the g-code's own beads hold the share said, to 0.015 of the face: 0.258 said and 0.255 laid, 0.770 and 0.765; the same said of the spot locked, by the plan's file, alone, and by a region, whose area in the decision is the one the plan's sentence says; controls: further from it, and with waves off),
SupportClearanceTest (a file sliced with smaller gaps, checked by the config's: the warning as the slice prints it), SupportPlasticTest (a T on a block within 15 % of its g-code;
control: the same T as high over the bed is not), SupportSpotNameTest.

## 135. The narrow island's time is read once the virtual machine has stopped compiling, as the least of many readings in turn (2026-12-31)

Amends 55, which left NarrowIslandTimeTest's way of reading as it was. The limit stands: the beads and their self-check
take at most 2.5 times the ordinary walls again.

**Context.** The test read every island laid by its beads, then every island answered by the cache, after a set number of
islands to warm up, and compared the medians. The virtual machine compiles in the background: with four processors, some
of them busy, it is still compiling after several hundred islands. Until it is done the ratio reads 3.1 to 3.5, and the
islands read first carried that alone; compiled, the same code reads 2.6 to 2.9 whatever the number of processors.

**Decision.** Islands are laid until the virtual machine reports next to no compiling for two stretches of thirty islands.
Then the two calls take turns, and the least time of each is compared: a disturbance only adds to a time. The control, two
islands laid where one is, is read in the same rounds and must break the limit.

**Rejected.** Counting the work in place of timing it: a method too large for the virtual machine to compile does the same
work interpreted, which a count does not see and the test is there to find. More islands to warm up, a set number: enough
for a busy machine with two processors is over a thousand, for one with eighteen two hundred. Taking turns and the least
of a hundred without waiting for the compiler: 3.0 to 3.4 with two processors. A higher limit.

**Consequences.** The test takes longer, on a busy machine 11 to 15 s with eighteen processors and 23 to 30 s with four.
With the beads' code kept from being compiled the ratio reads 15, and the test fails.

## 136. Every line of the purge tower is held: ribs on ribs, a floor of bridges under a purge that resumes over them (2027-01-01)

Amended by 137: the ribs run at 45 degrees, and the tower is solid on every layer unless set sparse.

**Context.** Where no change purges, the purge tower is a wall and a few lines, and nothing said what those had to hold.
All its lines ran along X, purge lines and sparse ones alike. The sparse ones lay where the last purge had ended, from the
band's front or its back as the purge's starting corner turned, and in the compact layout each band was laid at heights of
its own: a sparse line often had no line under it. When changes resumed, the purge was laid straight on top, along the
sparse lines and never across them. On small models with a long stretch without a change, 20 to 40 % of the first purge
layers' line area had plastic under it, at 0.08 and 0.2 mm layers, in both layouts. The pre-print check did not read
what the tower's lines lie on.

**Decision.** A line of the tower lies over the tower's plastic under it, read as the model's lines are (within the
filament's overhang step), or it is laid as a bridge between places that do, by the settings bridges have:

- The ribs run along Y, across the purge lines, at the same places on every layer. They are as far apart as the
  infill's spacing, and no further than the filaments bridge (`hardware.filament.<key>.bridge.span.max`).
- A purge starts at its band's front edge on every layer. The layer of the band before it is solid at least as far as
  the purge reaches. Where that solid comes over ribs its lines there are "Prime tower, bridge": the bridge flow, and the
  slower of the bridge speed and the tower's. The purge itself is never a bridge: what a change lays as bridges comes after
  its whole purge, the floor of a later purge that reaches further (the same plastic on a thinner layer takes more lines).
  In the compact layout a layer's first change lays the wall, which counts as purge: its lines on plastic come first (the
  uneven start of them inside the tower), then the wall, then the bridges, which so end on a wall already there.
- In the compact layout, the layers a band is laid on between two changes are counted back from the upper change.
- The pre-print check reads the tower from the file (TowerCheck): each line's thickness from its plastic, by the flow of
  the filament that lays it, so what it
  should lie on is known where a layer was skipped. Any line over nothing is refused, however small a share of its layer.
  The one allowance is the reading's own: a line is read in pieces of at most 0.1 mm, so a stretch no longer than one
  cannot be told from none. A line's end the filament coasts over (`hardware.filament.<key>.retract.coast.distance`) is
  read as laid, as the model's lines are. A tower that passes is said to, with the layer that has the least right over plastic, so a
  pass is told from a check that did not run.

**Rejected.**
- The purge laid as the bridges, with no floor under it: no extra plastic, but the first plastic of a nozzle back from
  the dock is uneven, and it would have to span the gaps.
- Filling in over several layers, each with more ribs than the last: the same floor in the end, after more lines over air.
- Ribs along X in fixed places: they hold each other, but a purge line between two of them has nothing under it.
- The wall after the bridges, not counted as purge: the wall's volume more plastic at each such change, for a wall laid from
  no better plastic than the one on every layer without bridges, where it ends the purge.
- A slower tower everywhere: a line over nothing is over nothing at any speed.
- Counting the compact layers up from the lower change: as many of them, but the purge is then what the gap leaves over, as
  thin as one layer and wide, over a floor as wide and a whole gap thick. With changes every few layers the tower took
  4,839 mm3 so, 3,602 counted back.
- Refusing only a layer mostly over nothing: how much is "mostly" is a number with no reason behind it, and the tower as
  laid needs no such room.
- Solid between two changes close together, where that would take less than ribs and a floor: it never does. A layer's
  solid reaches as far as the next purge, and ribs take the rest of the band; solid all over is that same floor, with
  solid in the ribs' place.

**Consequences.** The tower takes more plastic: on four small models 9 to 14 % (4 % in the banded layout); on bare towers
of 120 layers 2 to 14 % where changes come on every layer, every other, or in long runs, 57 % where they come at every
fifth and seventh, and in the banded layout 74 % where they come on every other. On a whole print of 120 layers of 0.08 mm,
a 20 mm square with a second filament on every fifth and seventh, the tower goes from 616 to 956 mm of filament, of 1,374
and 1,714 mm in all (banded: 705 to 884, of 1,463 and 1,642); with it on every other layer, from 1,035 to 1,060 (banded: no
more). Where filaments take turns in one band,
a purge the infill shortened is followed by a longer one, which needs its floor: `plan.mechanism.purge.into` then saves
little of the tower. A filament with no span set may bridge any distance the infill's spacing asks for. Whether the floor
holds on a printer is not measured. Tests: TowerHeldTest (every line held, on two to four tools, and every change's whole purge laid before its first bridge, which
the check cannot read: the file does not say how much a change purges; towers written by hand,
one with its ribs taking turns, one with a single line of 3 mm over nothing, and one with a floor a line short of the
purge on it, are refused), PurgeTowerTest, PurgeTowerShapeTest, PurgeIntoInfillTest, ToolAssignmentTest (the
slice's own check refuses a tower with layers left out).

## 137. The purge tower is solid on every layer unless set sparse, its wall braced on all four sides, and laid right after its brim (2027-01-01)

Amends 136, whose ribs ran along Y.

**Context.** Every line of a sparse tower lay on plastic, and its structure was still weak in three ways:

- Its ribs ran from the front wall to the back one. The two side walls had no line nearer than 2.7 mm on a tower 31 mm
  square, all along them, on every layer without a change. The ribs' ends at the other two lay a line's width (0.4 mm) from the
  wall's middle, where two beads that thick fuse at 0.35. So each wall was a loop one line wide, standing on the loop
  under it alone.
- On the first layer the wall counted as the first change's purge, so another tool laid it after the change, against a
  brim that had cooled meanwhile. An object's first wall follows its brim at once.
- The pre-print check read what a line lies on, not what stands beside it.
- Every purge line ran along X, on every layer. Plastic shrinks along its lines, so the whole tower pulled one way, where an object's
  solid layers cross one another.

A brim was laid from the model's outline, its first loop's middle half a line outside it, while the first wall lies half a line inside an
outline drawn in by `hardware.plate.first_layer.squish`. At a 0.1 mm squish, 0.5 mm lines, and a 0.28 mm first layer the two middles
were 0.60 mm apart, where two walls are 0.44: bare plate between them, with no gap asked for.

**Decision.**

- `plan.mechanism.purge.tower.fill`: what the tower lays where no change purges. `"solid"`, the default, lays lines
  over the whole tower on every layer up to the last change, at the layer's own height: no ribs, no bridges, no layer
  skipped. `"sparse"` is the wall and ribs. Solid by default because a tower that falls ruins the whole print, whatever it
  saved, and a sparse one is not shown to hold. `plan.mechanism.purge.tower.layout` says how often a sparse tower is laid; a solid
  one is laid on every layer.
- A sparse tower's ribs run at 45 degrees to the walls, as far apart along either direction as 136 allows, in the same
  places on every layer, through all its bands. Each wall is met by one that often. Each rib is joined to the next by a
  line a bead spacing from the wall, where two lines fuse. Its last layer is laid in every band.
- The tower's lines follow the rule of the object's solid infill, with its settings: at `plan.layer.infill.angle` (as decided for
  the print's first object) on one layer and 90 degrees from it on the next, a bead spacing apart, their ends as far into the wall
  as `plan.layer.infill.wall_overlap` says; no setting of the tower's own. A band of a compact tower is not laid on every layer,
  so it turns on each layer it is laid on. An area no more than five spacings deep has its lines along it, as a narrow piece of an
  object has. A line turns into the next at the edge; where the lines do not come out even they are laid that little wider or
  narrower. A sparse tower's lines over ribs run along X on every layer, from wall to wall: what holds a bridge sets
  its direction, and a slanted line would end in the air where the solid does.
- After a tool change the purge starts on the longest line it has in its band and is laid outward from there: on to one corner, then
  from that line's start to the other. A parked nozzle may come back short of its first plastic, by an amount nothing here
  knows. Missing along a long line it leaves that line thin; missing where slanted lines start, in a corner, it leaves the
  corner bare, on the first layer without its hold on the bed. It costs one more travel a change, inside the tower. Which of the
  longest lines, and which end, takes turns. The whole purge is still laid before any line that bridges.
- A brim, an object's or the tower's, is laid by one rule (Brim): against the first layer as laid, its loops a bead spacing apart, as
  walls and solid lines are. With no gap (`plan.mechanism.adhesion.brim.gap`, 0 bundled) the first loop lies a bead spacing from the first
  wall; a gap set is laid between the lines' edges.
  It is laid no faster than the first layer of what it goes round: an object's at the object's first-layer speed, the tower's
  no faster than the tower's lines there, `plan.mechanism.purge.tower.speed` among their caps.
- On the first layer the tower's wall is laid right after its brim, by the tool that laid the brim, as an object's is. The
  brim still reaches into the tower's outline (`plan.mechanism.purge.tower.brim.overlap`), further than an object's, which has to come off.
- A sparse tower's lines may be thicker than the layer, where the tower was left out of the layers between: no thicker than
  the nozzle prints (`hardware.tool.<key>.layer.height.max`), and no faster than the filament melts.
- The pre-print check refuses a tower whose wall, on any layer above the first, has no line fused to it for longer than the
  ribs' spacing; and a file any line of which, the object's or the tower's, asks for more plastic a second than the
  filament melts, less the buffer (FlowCheck). Nothing read that before. What the check says of a tower that passes names its fill.
- The writer's cap by the melt rate counts what a line is laid with: the flow ratio, a bridge's flow, a scarf
  seam's. It had read the bead alone, so a flow over 100 % could ask for that much more than the limit. A flow under 100 % does not
  raise a speed.

**Rejected.**
- Ribs along X and along Y on every layer: each crossing is laid twice.
- Ribs along X and along Y in turn, layer by layer: a rib then lies over air between the ribs under it.
- The fill as a third value of `plan.mechanism.purge.tower.layout`: compact and banded say how often the tower is laid, not with what.
- The object's brim rule for the tower's overlap too: its first loop at a bead spacing from the wall, a weaker hold.
- A direction setting of the tower's own: nothing asks for a tower laid in other directions than the object beside it.
- A solid tower sized down by what goes into the infill (`plan.mechanism.purge.into`): the tower is sized by its largest purge,
  before which layers have infill to take one is known.

**Consequences.** A solid tower costs filament and time where many layers change nothing. A 30 mm square 10 mm tall (0.08 mm
layers) or 20 mm tall (0.2 mm), a small block in each other filament on its lowest and highest fifth, no change between; time by
the print's estimate:

| Tools, layer | Solid | Sparse | Sparse before |
|---|---|---|---|
| 2, 0.08 mm | 1,167 mm (42 %), 32.0 min | 608 mm (27 %), 29.7 min | 572 mm (26 %), 29.7 min |
| 3, 0.08 mm | 2,258 mm (57 %), 49.5 min | 1,191 mm (41 %), 43.5 min | 1,125 mm (40 %), 43.3 min |
| 4, 0.08 mm | 3,377 mm (66 %), 67.1 min | 1,762 mm (50 %), 57.5 min | 1,680 mm (49 %), 57.0 min |
| 2, 0.2 mm | 1,001 mm (27 %), 24.6 min | 540 mm (17 %), 24.1 min | 505 mm (16 %), 24.0 min |
| 3, 0.2 mm | 1,995 mm (42 %), 36.3 min | 1,069 mm (28 %), 34.3 min | 995 mm (27 %), 34.1 min |
| 4, 0.2 mm | 2,901 mm (50 %), 47.3 min | 1,553 mm (35 %), 44.2 min | 1,439 mm (33 %), 44.0 min |

(The tower's filament, its share of the print's, and the whole print's time.) `plan.mechanism.purge.into` saves nothing of a solid
tower. Whether either holds on a printer is not measured. Tests: TowerHeldTest (both fills on two to four
tools at 0.08 and 0.2 mm; the wall after the brim; a wall with nothing beside it refused, one with a line a bead spacing from it
passed and one a line's width from it refused; the lines turning by layer, in the directions of the object's own solid, every
second layer alone refused; a sped-up line of the tower and of the object refused), PurgeTowerShapeTest, BrimTest.
