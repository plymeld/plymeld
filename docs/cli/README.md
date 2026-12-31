# Using plymeld from the command line

plymeld is one program, `plymeld`, with a command for each job: set up, slice, see why, calibrate, and talk to the
printer. This page shows how the commands fit together. The [command reference](reference/README.md) lists every
command and option, and `plymeld <command> --help` prints the same for one command. The Linux AppImage runs every
command too: `./plymeld.AppImage <command>` is `plymeld <command>`.

## Set up

```
plymeld init
```

`plymeld init` asks, in the terminal, which printers you have (each a model plymeld ships), their tools and build
plates, your filaments, and what is loaded where. For each printer it asks first what has no answer of its own (the
nozzle fitted, and the build area and speeds of a model that names none), then lists the model's values and asks once
whether to use them all; no asks each in turn. It writes the answers to plymeld's config folder and ends by slicing a
test cube with them. Arrow keys choose, Enter confirms, and Ctrl+C stops without writing anything. A command run in a
terminal with no `-cf` and an empty config folder starts it by itself. The window's **Set up a printer** asks the same,
the model's values folded in one group.

## The config

Every value plymeld uses is a setting with a path, such as `job.machine` or `plan.mechanism.motion.melt.buffer`, and
every setting has a source: plymeld's bundled files, your config files, or the command line.

- With no `-cf`, plymeld reads every `.toml` file in its config folder (`secrets.toml` aside), after its bundled files.
- `-cf FILE|GLOB` names config files instead, read in order; later files win. Giving `-cf` replaces the config folder,
  so name your own files too when you add one: `-cf 'DIR/*.toml' -cf extra.toml`. plymeld expands a glob itself, its
  matches in natural order: quote it in a Linux or macOS shell, which would otherwise expand it first; in cmd and
  PowerShell type it as it is (`-cf DIR\*.toml`).
- `-cv PATH=VALUE` sets one value and wins over every file, for example `-cv plan.technique.flat.layer.height=0.12mm`.
- `--machine KEY` picks the machine when the config has several and `job.machine` names none.

To see what the config adds up to:

```
plymeld config
plymeld config hardware.machine
```

`plymeld config` prints each value, where it was set, the values it overrode, and what each formula works out to;
a prefix narrows it. `plymeld schema` prints every path the config may hold as JSON Schema, for an editor that checks
config files (`plymeld schema -o plymeld.schema.json`).

`plymeld edit FILE PATH=VALUE...` writes values into a config file and keeps the rest of it as it was: comments,
order, and the other values. With `--journal`, the edit is recorded, and `plymeld journal --undo` takes it back.

When a release renames a setting, or makes several of one, plymeld still reads the old name, as the new ones, and says so; a g-code's
recorded settings (`slice --from`) are read the same way. `plymeld migrate FILE...` rewrites your config and plan
files to the current names, comments and the rest as they were, and records each file it changes for
`plymeld journal --undo`.

## Slice

```
plymeld slice -m bracket.stl -o bracket.gcode
plymeld slice -m 'parts/*.stl' -o plate.gcode
```

`-m` adds a model file (STL or 3MF) or a glob of them to the plate; repeat it for more. For a 3MF project with several
plates, `--plate N` picks one. A 3MF puts each part on a filament number; `model.slots` in a config file maps those
numbers to your loadout's slots (`model.slots = { 4 = 1, 5 = 2 }`), and `--slot N` prints every part from slot N, a
multi-color model in one filament. `-o` names the g-code file to write. Before writing it, plymeld checks the g-code against
the machine (its limits, retraction, travels, tools, start, and end) and against the model. A file that fails is refused
with every problem counted (`check: 41 problem(s) in bracket.gcode (...); 30 of them listed`): the check against the
model lists the first 30 of each object's, in layer order, and counts the rest.

plymeld cannot see which build plate is on the printer: it takes the one your config names, `hardware.machine.<key>.loadout.plate`.
A filament can hold first-layer settings for a plate: the window `calibrate first-layer values` writes, or its own bed
temperatures and first-layer speed there (`hardware.filament.<key>.bed.<plate>`). Where a filament that prints on the bed has
them for other plates and none for the one named, `plan` and `slice` (and the window) refuse before deciding anything, since
the plate meant may be another. Either name the plate that is on the printer, or give the filament first-layer settings for
this one (`calibrate first-layer`). To print on it as it is, give the plate for the run,
`-cv hardware.machine.<key>.loadout.plate=<plate>`: the plate's own values are used, with a warning. A value in a config file
does not count as given for the run: it says what was on the printer when the file was written. A filament with no first-layer
settings for any plate is not refused. With several filaments, each part's is judged, and one whose part is
known to start above the first layer (the object's pose locked) is not; a support's filament is judged where support stands
on the bed.

To see how plymeld would print the models, and why:

```
plymeld plan -m bracket.stl
plymeld plan -m bracket.stl -o bracket.plan.toml
```

`plymeld plan` prints each decision and the reason for it. With `-o`, it writes the decisions as a config file. Change
a decision there with `plymeld edit` (`--keep` keeps it when plymeld plans the rest again), then slice with the file
among your config files. `plymeld slice --explain` prints how each object's techniques were chosen.

Several objects are laid out in rows with at least `plan.objects.gap` between them, 5 mm unless you set it: room to take
one piece off the bed without touching the next. The gap is between the objects, not their brims, which merge where they
meet. When the objects do not fit on the bed at that gap but would closer, the refusal says so: lower it, for example
`-cv "plan.objects.gap=0 mm"`, which lays them one outer wall line apart. A placement kept as the model gives it (`plan.placement = "as-given"`)
is left as it is.

The plan file also records the plate's layout: where each object was laid out (`plan.object.<key>.position`), the gap
between objects, and their order one at a time where your config sets it. The slice lays the plate out again from the
file and refuses a layout that puts an object anywhere else, saying where it lands and what the layout is worked out from.
A plan file or a g-code of several objects that records no gap, from a plymeld that laid them one outer wall line apart by
default, is laid out so again, unless your config sets a gap.
The file records the planned inserts too (`plan.object.<key>.insert.<key>`): a slice given an insert the plan was not made
with, or one changed since, is refused.

A g-code file that `plymeld slice` wrote records the config and plan it was made from: `plymeld slice --from
OLD.gcode -m bracket.stl -o NEW.gcode` slices again from them, with any `-cf` and `-cv` added.

## Print a section of a model

To try a detail of a large model without printing all of it, give the object a section: a box in the model file's own
coordinates. Only what is inside the box prints.

```toml
[model.object."part.3mf".section]
min = "0 0 -1 mm"                       # the box's corners; a side beyond the model cuts nothing
max = "30 20 10 mm"
faces = "open"                          # the default; "closed" for a section printed as an object of its own
```

`faces` says what the section's cut faces are:

- `open` (the default): the section prints as that part of the whole print would. plymeld plans and poses the whole
  model as it would without the section, then lays only the lines inside the box, up to the box's top: the same walls,
  seams, infill, speeds, and filament changes. On the bed the object is laid out by its box, what prints of it, so
  several copies fit where the whole models would not. Nothing is added where the model is
  cut: no walls up the cut sides and no top surface on the last layer, so the infill shows there. A line the box cuts
  ends on the box's side. The box must reach down to the model's bottom, and the object must print on flat layers
  (no curved layers or lifted bridges).
- `closed`: plymeld cuts the model itself to the box as it reads it and closes the cut faces, so the section is planned,
  sliced, and checked as an object of its own, standing on the bed, with walls on its cut sides and a top surface where
  it is cut off. A part of a 3MF with nothing in the box is left out. The model must be a closed surface where the box
  cuts it. Use it for a section from higher up the model, or one that should print as a solid piece.

`plymeld slice` says what the model spans when it reads a section, and a closed section names the model's extent when
the box misses it. Like any object, a section that stands on a small footprint with no brim gets a note (its first
layer under `plan.mechanism.adhesion.small_footprint.area`, or taller than `small_footprint.height_ratio` times its first
layer's narrower side): a strip of a model can come loose from the bed where the whole model would not. An open section still takes each layer's share of the print's fixed costs (a purge tower's layer,
a filament change), and its layers are shorter than the whole model's, so they cool less between layers.

## Settings for one object, part, or region

A setting under `plan` applies to every object unless a narrower scope sets it: `plan.object.<key>.…` for one object
(`"bracket.stl"`; one copy as `"bracket.stl#2"`), and `plan.object.<key>.part.<part>.…` for one part of a 3MF by its
name. A part with settings of its own that change how it is laid is laid as its own unit, walled on its own. Its motion
and cooling values (its speeds and `mechanism.motion.speed.factor`, its accelerations, its part fan, its minimum layer
time) apply to its own lines, the rest of the object keeping the object's; a part's minimum layer time holds the
object's whole layer to it where the part has lines in it. A travel's route (`mechanism.motion.avoid_crossing`,
`.detour.*`) is the plate's alone, since a layer's travels are routed together from one object or part to another, so
plymeld refuses it on an object or a part; whether a travel retracts inside an island (`.no_retract_in_island`) is
decided per object, so plymeld refuses it on a part. The prime line (`mechanism.adhesion.prime.*`) is laid once per file,
beside whichever object prints first, so it is the plate's alone too. On a plate of several objects each line takes its own
filament's values (the part fan and the layers it stays off, the shortest travel that retracts), and each object its
own slow-down for cooling and cooling dwell. The bed is one per file, heated to the temperature of the first printed
line's filament; `plymeld slice` warns when the plate's filaments disagree on it. `plymeld slice` warns about any value set for a part that nothing in the slice read.

A region is part of an object chosen by its geometry: a box in the model's own coordinates, a height range as printed,
the faces its lines lay, or several of these together. Its values apply to the lines in it, and the object stays one:

```toml
[plan.object."bracket.stl".region.slot]
min = "10 0 0 mm"                       # the box's corners, in the model file's own coordinates
max = "25 12 30 mm"
from = "5 mm"                           # only lines printed at least 5 mm above the object's bottom
facing = ["side"]                       # only wall lines (also flat_top, sloped_top, under, as plan.faces names them)
mechanism.motion.speed.max = "40 mm/s"
mechanism.motion.acceleration.max = "2000 mm/s2"
```

The values a region takes today are the motion caps, `mechanism.motion.speed.max` and `.acceleration.max`, and a support
rule: `support = "always"` supports every downward face in the region whatever `plan.support.enabled` or the weights
decide, `support = "where_needed"` supports, just as surely, only the faces in it too steep to hold themselves up, and
`support = "never"` keeps support off it, even with support switched on (give a support rule a region of its
own: `facing` is not read with it). A face is too steep where a layer steps out past the one below by more than the
filament's `overhang.share` of the outer wall's line width; an overhang nowhere as wide as `plan.support.column.width` gets
no support. `plymeld plan` states that limit, with where each value comes from, and says so when no face in the region
needs support: none is laid there then. Under a steep face, support starts lower than `plan.support.gap.top`, where it is clear
of the model's side by `plan.support.gap.side`. plymeld refuses any other value under a region, a region that lies outside
the object, an `"always"` or `"where_needed"` region with faces to support in which no line of support can be laid (the plan
says so, before a slice), and either of them over the same faces as a `"never"` region. Where an `"always"` and a
`"where_needed"` region overlap, `"always"` holds. Regions that only touch are both kept, unless a level face looking
down lies on the height they share: it is in both. `plymeld plan` lists each region and what it sets.

## Talk to the printer

The machine's connection is in the config (`hardware.machine.<key>.connection`); its credentials come from the
environment variables or secrets files named there. `plymeld printer credential` sets one in its secrets file. Every
`printer` command says what it sends.

```
plymeld printer status
plymeld printer send bracket.gcode
plymeld printer send bracket.gcode --print
```

`printer send` uploads the file and confirms it by the printer's own file list. With `--print` it also starts the
print, so the bed must be clear, the right filament loaded, and someone with the printer. `printer loadout` compares
what the printer reports loaded with the machine's loadout in the config. `status`, `watch`, `camera`, `files`,
`pause`, `resume`, and `cancel` do what their names say.

Some printers (a Flashforge Creator 5) keep showing a finished print until told its bed is clear, and take no upload
until then. `printer send` says so, and `plymeld printer clear` tells the printer, once the print is off the bed: the
printer takes your word for it.

On a printer with several nozzles, a tool put down is set to the temperature that leaves it coolest when its reheat
starts, by how its toolhead heats and cools, and is back at printing temperature in time for its next pickup.
`plymeld printer heat` measures one tool (tool 1, or `--tool N`) and writes its `heat.rate`, `heat.lag`, and
`heat.loss` to every toolhead of the machine's model, so every tool that sets none of its own takes them; `--per-tool`
writes each measured tool's own instead, for heads that differ. Each tool is brought to the floor, heated to its
printing temperature, let cool toward halfway, and heated again; both heats are shown beside the fitted model's time for
them, and the cooling is read against the room the printer stands in (`hardware.machine.<key>.room.temperature`, 23 C
unless set, or `--ambient C`). Where plymeld can set a nozzle's temperature (Moonraker) it drives the steps itself;
elsewhere `--gcode heat.gcode` writes a heat program to print, and `--watch` reads the printer while it runs.

```
plymeld printer heat
plymeld printer heat --gcode heat.gcode
plymeld printer heat --watch --trace heat.csv
```

## Report a problem

```
plymeld report -m bracket.stl --gcode bracket.gcode --open
```

`plymeld report` writes a zip about what you are working on and opens a GitHub issue filled in, for you to read, attach
the zip to, and submit. The zip holds plymeld's version and your system, the config as plymeld reads it, with `-m` the
plan, with `--gcode` that file's header and source block (the config and plan it was made from), and with `--printer`
the printer's status. Your models and the whole g-code go in only with `--include-model`. Credentials are never in it
(they are in the environment or the secrets files, which it does not read); network addresses and your home folder's
path are hidden. Nothing is sent: without `--open`, it prints the issue's address.

## Hear about new releases

```
plymeld updates --set notify
plymeld updates --check
```

plymeld checks for nothing until you turn it on. With `--set notify`, every command you run in a terminal asks the
release feed in the background, at most once a day, and after the command says in one line on stderr when a newer
release is out, again at most once a day; a script's output and a pipe never get it. `--set install` does the same,
and the window also installs the update at its next start; `--set off` turns it off. It is one setting for the
command line and the window (whose settings offer the same three). `plymeld updates` shows the setting and what the
last check found; `--check` asks the feed now. None of this installs anything.

```
plymeld update
plymeld update --stop-others
```

`plymeld update` installs the newest release over this one, whatever the setting above, and each install updates
itself alone. An install from the Windows installer, the portable zip or the AppImage (`./plymeld.AppImage update`)
is updated by its own updater as the command exits, the window included. The Linux command line's download (`plymeld-linux-x64.tar.gz`) has its files replaced where you unpacked it, once the
download matches the checksum published with it and the new `plymeld --version` says the expected version; otherwise
nothing is changed. On Windows a running program's files cannot be replaced, so when other plymeld processes are
running from the install (a window, a command in another terminal) the update names them and stops;
`--stop-others` stops them first. A build from source is updated from source.

## Calibrate

`plymeld calibrate` makes a calibration plate for one filament, printed exactly as specified. There is one subcommand
per plate, run in this order, because each plate prints within values the plates before it measured:

| Order | Plate | Measures | Read back with |
|---|---|---|---|
| 1 | `calibrate melt` | the filament's maximum flow at each temperature | `calibrate melt values` |
| 2 | `calibrate flow` | the filament's flow ratio at each temperature | `calibrate flow values` |
| 2 | `calibrate pressure-advance` | the pressure advance: where a groove just after a speed-up turns into a ridge, on straight walls each at its own value; then whether it holds at three flow steps (`--confirm`) | `calibrate pressure-advance readings`, then `calibrate pressure-advance values` |
| 3 | `calibrate first-layer` | the first layer's nozzle height and speed at each temperature | `calibrate first-layer values` |
| 4 | `calibrate motion` | the speed and acceleration a visible wall holds without ringing | `calibrate motion readings`, then `calibrate motion values` |
| 5 | `calibrate filament` | overhangs, bridges, wave shelves, stringing, line widths, and fit, by temperature band | the wave shelves: `calibrate filament readings`, then `calibrate filament values`; the other tests not read back yet |
| 5 | `calibrate support` | how close support may come to the filament, and how closed its roof may be, and still come off clean, for the filament the roof is laid in | `calibrate support readings`, then `calibrate support values` |
| 6 | `calibrate ironing` | the ironing flow, spacing, speed, angle, and inset | `calibrate ironing readings`, then `calibrate ironing values` |
| 6 | `calibrate seams` | where seams show least | `calibrate seams readings`, then `calibrate seams values` |

Each plate is made the same way:

```
plymeld calibrate melt --filament pla-generic --tool 1 -o melt.gcode
```

`--filament` names any filament the config or plymeld's bundled set defines, loaded or not; a new one takes
`--like` another to start from. `--tool` is the machine's tool to print with, counted from 1. `--plate` names the build plate
on the printer; without it the loadout's is taken, and a filament with first-layer settings for other build plates only is refused, as
for a slice (not by the first-layer plate, which is how a filament gets settings for a new build plate). The plate's values are
printed on the plate itself (a column's temperature, a row's flow), and every plate's base is marked the same way,
its front-left corner cut off as the place every count starts from. Every plate but the melt and flow plates also
checks its g-code against its specification and writes an instructions page beside it: what to look for, how to grade
it, and what each result means. `plymeld render-plate PLATE.gcode` draws a plate from its g-code, to review before
printing.

The melt, flow, and first-layer plates take their readings as arguments, one per column, and write them into the config
file that defines the filament (the first-layer plate's: the lowest good nozzle height and the fastest good speed, as
the filament's window on the build plate it printed on):

```
plymeld calibrate melt values 200=24 210=26 220=28 --tool 1
plymeld calibrate flow values 200=0.98 210=1 220=1 --tool 1
plymeld calibrate first-layer values 210=0.28,120 220=0.28,120 230=0.28,120 --plate-gcode first-layer.gcode
```

Each prints the change and checks it before writing; `--dry-run` writes nothing, and `plymeld journal --undo` takes
the change back. The other plates write a sheet to grade (`readings`), then turn the graded sheet into a config file
(`values`) to add with `-cf`; the pressure-advance plate's `values` writes the filament's pressure advance (or the
tool's, `--into tool`) into the file that defines it, as the melt and flow plates' do:

```
plymeld calibrate pressure-advance --tool 1 -o pa.gcode
plymeld calibrate pressure-advance readings pa.gcode -o pa-readings.toml
plymeld calibrate pressure-advance values pa-readings.toml
```

The filament plate's `values` does the same with its wave shelves: where each waved shelf's free edge stands on the
gauge beside it becomes the filament's wave-overhang reach and, against a control laid as laid (`--wave-controls`), its
droop share (`hardware.filament.<key>.technique.wave_overhang`), with the conditions they were measured at (the layer
height, the bore, the band and the nozzle temperature and fan the shelves printed at, the waves' spacing, fronts, bead
width, and speed) in the comment beside them. Read the shelves from the front, with your eye at their height: in each pair the waved shelf
is left of the gauge (marked W on the base), a control, where the pair has one, right of it (marked C):

```
plymeld calibrate filament --tool 1 -o filament.gcode
plymeld calibrate filament readings filament.gcode -o filament-readings.toml
plymeld calibrate filament values filament-readings.toml
```

The support plate is a row of flat pads on one base, each held up by support as a slice lays it, at its own gap over the
support and its own space between the lines of the support's roof, both raised on the base in front of it (`0.4` over
`=0.8`; `=0`: the lines touch). By default it tries three gaps in whole layers around the one a slice lays now, at three
roofs: lines touching, then one and two support lines apart (`--gaps`, `--spacings`, `--layer-height` choose others).
Where the roof, or all of the support, is to be laid in another filament, name it (`--interface-filament`,
`--support-filament`; without them, the filaments `plan.support.interface.filament` and `plan.support.filament` name): it
prints from the tool it is loaded on. Take the support off and give each pad two grades, `good`, `marginal`, or `bad`:
how the support came off, and how the underside looks:

```
plymeld calibrate support --filament petg-generic --interface-filament pla-generic -o support.gcode
plymeld calibrate support readings support.gcode -o support-readings.toml
plymeld calibrate support values support-readings.toml
```

`values` chooses, of the pads whose support came off clean, those with the best underside, of those the smallest gap, and
at that gap the closest roof; where none came off clean, it writes nothing and says what to try. It saves the choice with
the filament, for the filament the roof was laid in (`hardware.filament.<key>.support.<key>.gap.top.min` and, for an open
roof, `.interface.spacing`), in the file that defines the filament. From then on a slice takes them wherever support under
the one is roofed in the other, rounding the gap up to whole layers of its own; a gap or spacing your config sets under
`plan.support` stays in force over them, and `values` says so.

The pressure-advance plate's first plate tries 0 and values from the tool's lowest
(`hardware.tool.<key>.calibrate.pressure_advance.min`) up to its top, each a fixed ratio below the next, so one plate brackets a short filament path and a long tube. Each wall's
fast middle runs at the machine's print speed and its slow lead-in and tail at a share of it
(`hardware.tool.<key>.calibrate.pressure_advance.slow`, 60 % unless set, a placeholder; `--speeds SLOW,FAST` gives
both). The lead-in and the middle are long enough for the pressure to settle within them at the plate's highest value, so a
higher value makes longer walls; the first plate's top is the lowest of the tool's ceiling (`.max`, its machine model's
toolhead's where it gives one), the highest value the extruder's push allows, and the highest value whose walls fit the
bed, and the plate says which. Every line the plate lays runs at no more than a share of the filament's measured
maximum flow (`hardware.tool.<key>.calibrate.pressure_advance.share`, 75 % unless set); where the extruder's highest
filament speed is known (`hardware.tool.<key>.extrude.speed.max`), every move at a wall's value keeps the extruder within
the same share of it, by the push the firmware's pressure-advance smoothing gives. Every value is held to its label's
tenth of a millisecond. The base is a strip per wall, joined by break-off tabs, each strip numbered with its row: once
printed, snap each wall out and read it held against a light and in a raking light, as its page shows. The `values` it prints names the next plate as a command to run as printed, with its
own `-o`: a finer one evenly inside the bracket (`--bracket LOW-HIGH`, each value held to the tenth of a millisecond,
so neighbors may stand that much nearer or further apart), or the confirm plate (`--confirm VALUE --confirm-step S`, or `DOWN,UP` where the value is not
the bracket's middle on that tenth, its neighbors exactly the bracket's ends). A machine that sets its own pressure advance
(`hardware.machine.<key>.firmware.own_pressure_advance`) gets only the confirm plate at its own value
(`--confirm machine`), with no command written. The machine's model must say how pressure advance is set
(`hardware.model.<key>.pressure_advance.command`; the bundled models carry Klipper's).

![The default first pressure-advance plate on a 250 x 250 mm bed, from above: two rows of walls on their strips with their values, arrows, speed-change holes, and corners; below, the three readings](../renders/pressure_advance_plate.png)

![Reading a wall snapped out on its strip: held against a light, a groove shows brighter and a ridge darker just after the mark; in a raking light from the left, a groove a dark edge then a bright one and a ridge a bright edge then a dark one](../renders/pressure_advance_reading.png)

![The same plate's g-code from above: the base's second layer, its strips and break-off tabs, with a hole at each speed change, and the first wall layer with each wall's value, arrow, and corner](../renders/pressure_advance_toolpath.png)

## Look at a g-code

```
plymeld render part.gcode --layer 60
```

`plymeld render` draws what a g-code file lays down, read from the file alone: a file plymeld wrote, an older one, or
one from elsewhere. Nothing is sliced and nothing reaches a printer. Each line is drawn as wide as the plastic it lays,
at a scale that sets the closest lines at least 3 pixels apart, and every picture's caption says exactly what it shows:
the layer and its height, the side it is seen from, the scale, and how the lines are drawn and colored. The pictures
go in `part.render/` beside the file (`-o` puts them elsewhere), one a view, named from it (`layer-0060.png`); with no
view option, the middle layer is drawn.

```
plymeld render part.gcode --layer-at-z 12.4 --around 131.2,104.5 --span 8 --show seams
```

A check message gives a height and a point on the bed: `--layer-at-z` takes the layer that height falls in, and
`--around` with `--span` draws the square of that side round the point, here with the seams marked.

```
plymeld render part.gcode --cut-y 110 --z-range 0..6 --cut-depth 0.3
```

A cut through the print, seen from the side: each line crossing the plane is drawn as its bead's cross-section, so the
walls, the layers, and how they meet show as they will be printed. `--cut-y` is seen from the front, `--cut-x` from the
right, `--cut-line` along any line on the bed, and `--cut-plane` through any plane; `--cut-z` is a level plane seen from
above, which meets a curved layer or a lowered line wherever its bead is. Heights are stretched so a layer is at least
3 pixels tall (the caption gives the factor; `--height-stretch 1` keeps true proportions), `--z-range` draws only
some heights, and `--cut-depth` adds the lines running beside the plane, lighter.

```
plymeld render part.gcode --layer-range 1..40 --layer-step 5 --same-frame --sheet layers.png
```

Several pictures in one run, each in its own file and all of them in one sheet; `--same-frame` draws them at one scale
in one frame, for flipping through.

```
plymeld render part.gcode --layer 30 --color-by tool --only-tool 1 --others faint
```

Lines colored by the tool that lays them, in the filaments' own colors where the file states them; the `--only-...`
options choose lines by object, tool, or feature, and `--others faint` keeps the rest in gray. `--list-objects` and
`--list-features` print the names a file uses.

```
plymeld render part.gcode --outside front --3d --3d-from 30,20
```

The whole print: `--outside` from the front, back, left, right, or top shows its outermost lines (the nearest bead at
each point, not a cut), and `--3d` shows it in 3D from the front-left above, or from where `--3d-from` says (a turn
round to the right of the front, and a tilt up, in degrees).

```
plymeld render part.gcode --layer-at-z 12.4 --outline-of part.stl --mark-bare --mark-laid-twice
```

The model and the check: `--outline-of` draws the model's outline over the lines (a layer at its middle height, a cut
on its plane), placed where plymeld placed it for the file. `--mark-bare` marks the ground no line covers inside the
walls and the outline left bare, and `--mark-laid-twice` the plastic laid twice, each by the pre-print check's own
rules with the settings in the file's source block, their sizes in the caption. They read a file of one object, sliced
by plymeld, with the model it was sliced from.

```
plymeld render new.gcode --layer 12 --compare-with old.gcode
```

Two files compared: each picture becomes three panels, this file, the other drawn with the same options in the same
frame and at the same scale, and where they differ (only in this file, only in the other, or in both but not alike).
It shows what a change of settings or of plymeld's version changed in what is laid down.

`plymeld render-plate` is for calibration plates: a fixed set of pictures for reviewing a plate before printing it (a
top view by flow, the front by temperature, an isometric diagram labeled from the plate's page). `plymeld render` draws
any file, in the views its options ask for.

## Every command

The [command reference](reference/README.md) is written from the commands themselves, so it says what `--help` says.
