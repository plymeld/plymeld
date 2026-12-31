<!-- Written by `plymeld commands --markdown docs/cli/reference` from the commands themselves: do not edit; change a command's help and write it again. -->

# `plymeld calibrate`

[Command reference](README.md)

Make a calibration plate for one filament (--filament, --tool), printed exactly as specified: one subcommand per plate, in the order to run them (each plate's results lean on the ones before it): 'melt' (the melt rate: a column per temperature, a row per flow, each row's flow printed beside it. Run it first: an accurate melt rate drives so much of the rest, and the other plates are not reliable until it is measured); 'flow' (the flow ratio: a column per temperature, a patch per ratio, each patch solid at its own ratio and its top laid at its column's temperature; after the melt plate); 'pressure-advance' (the pressure advance: straight walls printed slow, fast, slow, each at its own value, read for a groove or a ridge just after each speed change; the value is where the grooves turn into ridges, each value twice; then a confirm plate at three flow steps (--confirm); beside the flow plate, after the melt plate); 'first-layer' (the first layer: nozzle height x first-layer speed by temperature, one layer of tiles in one piece, a column per temperature and a row per speed and height (a frame over their walls and a border round the base to peel it by); after the flow plate); 'motion' (the machine: the speed and acceleration a visible wall holds without ringing, per direction: one cross-shaped tower, twelve faces at six speeds (one along X and one along Y each), a band per acceleration, the top band's fastest faces at the machine's limits; graded per cell, the readings become the machine's visible speed and acceleration; after the first-layer plate (the tower, shaken at the machine's limits, needs a first layer that holds)); 'filament' (the filament's other tests by temperature band, once its melt rate and flow ratio are measured: overhangs, bridges, wave shelves, stringing, line widths, fit (--tests picks a subset); the wave shelves read back as the filament's wave-overhang reach and droop share; after the motion plate); 'support' (how close support may come: a row of flat pads held up by support, each at its own gap over the support and its own space between the roof's lines, for a filament and the one its support's roof is laid in; graded pad by pad for how the support came off and how the underside looks, the readings become the pair's least gap and roof spacing); 'ironing' (the ironing values: one flat slab whose top is divided into zones, each ironed with its own combination of flow, line spacing, speed, angle, and inset, a control zone per speed left as laid; graded zone by zone, the readings become the ironing values); 'seams' (the seam measure's shares: eight hollow pieces on one slab, each with its outer wall's seam laid one way (a point seam or plymeld's scarf, on a round wall, mid-face, in a corner, on a face leaning 30 and 45 degrees); graded piece by piece for how far away the seam shows, the ratios become method.quality.seam.scarf\_share, .corner\_share and method.quality.visibility.under). Every plate but the melt and flow plates also checks its g-code against its specification and writes an instructions page. Readings and write-backs sit under their plate: `melt values`, `flow values`, `pressure-advance readings`, `pressure-advance values`, `first-layer values`, `motion readings`, `motion values`, `filament readings`, `filament values`, `support readings`, `support values`, `ironing readings`, `ironing values`, `seams readings`, `seams values`.

Usage: `plymeld calibrate [<options>] <command> [<args>]...`

Subcommands:

- [`melt`](#plymeld-calibrate-melt): The melt plate, run first: the filament's maximum flow at each temperature, as a table printed in plastic: a column per temperature (--temps, --step), a row per flow (--flow-step), each row the same line at its own speed, its flow printed beside it and each column's temperature in front of it.
- [`flow`](#plymeld-calibrate-flow): The flow plate, after the melt plate: the filament's flow ratio at each temperature: a column per temperature (--temps, --step), a square patch per flow ratio (--flow-ratios), each patch solid at its own ratio with its lines exactly the bead spacing apart, its top laid at its column's temperature; each patch's ratio printed beside its row and each column's temperature in front of it.
- [`pressure-advance`](#plymeld-calibrate-pressure-advance): The pressure-advance plate, after the melt plate (every line it lays at no more than a share of the measured melt rate, hardware.tool.&lt;key&gt;.calibrate.pressure\_advance.share) and beside the flow plate: straight single-line walls, each on its own strip of the base (joined by break-off tabs, so each snaps out to be read against a light and in a raking light), each printed the same way on every layer, slow, then fast, then slow (the fast the machine's print speed, the slow a share of it, hardware.tool.&lt;key&gt;.calibrate.pressure\_advance.slow), at its own pressure advance, set just before it.
- [`first-layer`](#plymeld-calibrate-first-layer): The first-layer plate: one layer of first-layer tiles laid out as a table, one piece: a column per temperature (--temps, --step; coolest first, heating and priming between columns), and in each column a group of rows per speed (--first-speeds), a row per nozzle height in each (--first-heights), every tile a strip of the same size; each column's temperature, each speed, and each row's height raised on a base along the plate's front and left.
- [`motion`](#plymeld-calibrate-motion): The motion plate, once per printer: one hollow cross-shaped tower whose twelve faces print at six speeds (--motion-speeds; one face along X and one along Y for each) and whose bands print at one acceleration each (--motion-accels), the fastest face of the top band at the machine's limits (the control), each face's speed printed on the slab in front of it; the tower at one temperature (the filament's temperature.print, or --print-temp), the slab's first layer at the filament's first-layer temperature.
- [`filament`](#plymeld-calibrate-filament): The filament plate, once its melt rate and flow ratio are measured: the filament's other families of tests (--tests: overhangs, bridges, wave shelves, stringing, line widths, fit) with the temperature varied by band of height (the wave shelves alone: one band, at the temperature and fan a slice lays wave overhangs at), each family on a base of its own, packed to fit the bed, with each family's predicted time and filament; the first layer at the filament's first-layer temperature, band 1's waited for before its first layer.
- [`support`](#plymeld-calibrate-support): The support plate, for a filament and the filament its support's roof is laid in: a row of flat pads on one base, each held up by support laid as a slice lays it, at its own gap over the support (--gaps, whole layers of --layer-height) and its own space between the roof's lines (--spacings), both raised on the base in front of it; the pads at the filament's print temperature (temperature.print), the base's first layer at its first-layer temperature.
- [`ironing`](#plymeld-calibrate-ironing): The ironing plate: zones of flat tops, each ironed with its own combination of the ironing flow, line spacing, speed, angle, and inset (--ironing-flows, --ironing-spacings, --ironing-speeds, --ironing-angles, --ironing-insets; every value in several zones, a control zone per speed left as laid): two slabs per speed (a row of zones each) on one base with a brim, a strip as laid between neighboring zones, each zone notched with its flow and spacing (front edge) and its inset and angle (back edge), each slab with its speed, and a legend of the marks; the top and its ironing at the filament's print temperature (temperature.print), the first layer at its first-layer temperature.
- [`seams`](#plymeld-calibrate-seams): The seam plate: eight hollow pieces on one slab, each with its outer wall's seam laid one way on every layer (a point seam or plymeld's scarf seam; on a round wall, in the middle of a flat face, in a corner, on a face leaning 30 and 45 degrees), the pieces marked by ticks in the slab's edges and a chamfered corner; the pieces at the filament's print temperature (temperature.print), the slab's first layer at its first-layer temperature.

Options:

- `-h, --help`: Show this message and exit

## `plymeld calibrate melt`

The melt plate, run first: the filament's maximum flow at each temperature, as a table printed in plastic: a column per temperature (--temps, --step), a row per flow (--flow-step), each row the same line at its own speed, its flow printed beside it and each column's temperature in front of it. Read each column for the first row with gaps; `melt values` writes the readings into the filament's config. An accurate melt rate drives so much of the rest.

Usage: `plymeld calibrate melt [<options>] [<command>] [<args>]...`

Subcommands:

- [`values`](#plymeld-calibrate-melt-values): Write a read melt plate's results into the config file that defines the filament (among the files -cf names, e.g. -cf 'DIR/\*.toml'; else plymeld's config folder's): its maximum flow on this machine as a formula through every reading (straight between neighboring temperatures, flat past the ends), the readings in the comment above it.

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `-o, --output=<file>`: g-code file to write (required for a plate)
- `--filament=<name>`: the filament to calibrate: any the config or plymeld's bundled set defines (e.g. pla-generic), loaded or not; a new one with --like; default: the one the machine's loadout puts on --tool
- `--like=<name>`: for a --filament the config does not define: start it from this one's values (placeholders until measured)
- `--tool=<n>`: the machine's tool (its index, from 1) to print with (default: 1)
- `--plate=<key>`: the build plate (hardware.plate.&lt;key&gt;): its bed temperature for the filament; plymeld's own are pei and cool; default: the one loaded on the machine (hardware.machine.&lt;key&gt;.loadout.plate), else the only one the config defines itself; without --plate, a filament with first-layer settings for other build plates only is refused (but on the first-layer plate, which measures them)
- `--no-level`: do not run the machine's bed levelling (hardware.machine.&lt;key&gt;.gcode.level) before the plate
- `--temps=<low-high>`: the temperature range, whole degrees C, e.g. 190-230: a column each, from LOW up by --step; default: the filament's (temperature.min to temperature.max, the spool's label)
- `--step=<c>`: whole degrees between columns; default: 10
- `--melt-fan=on|off`: the part fan in every column at the filament's own (cooling.fan; 'on', the default) or off ('off')
- `--flow-step=<mm3s>`: mm3/s between rows (each row that much more flow than the one in front of it); the rows run from half the filament's expected maximum flow to twice it; default: the finest of 0.25, 0.5, 1, 2, 5 that keeps them to about 24
- `-h, --help`: Show this message and exit

### `plymeld calibrate melt values`

Write a read melt plate's results into the config file that defines the filament (among the files -cf names, e.g. -cf 'DIR/\*.toml'; else plymeld's config folder's): its maximum flow on this machine as a formula through every reading (straight between neighboring temperatures, flat past the ends), the readings in the comment above it. Prints the change, checks it, writes it, and records it for `plymeld journal --undo`.

Usage: `plymeld calibrate melt values [<options>] <temp=flow>...`

Arguments:

- `<temp=flow>`: a column's reading: its temperature (C) = the highest row's flow (mm3/s) printed without gaps, e.g. 210=26; FLOW+ when the column was clean up to the plate's last row (at least that), e.g. 230=30+ (or &gt;=FLOW, quoted for the shell)

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `--tool=<n>`: the machine's tool (its index, from 1) the plate printed with; default: the tool the plate's g-code or readings sheet names, else 1
- `--filament=<name>`: the filament the plate printed; default: the one the machine's loadout puts on --tool
- `--plate-gcode=<plate>`: the melt plate's g-code, as plymeld wrote it: named, with the plymeld that made it, in the comment
- `--dry-run`: print the change and check it; write nothing
- `--journal=<journal>`: record the change in this journal file; default: the config journal in plymeld's state folder (config.journal.json)
- `-h, --help`: Show this message and exit

## `plymeld calibrate flow`

The flow plate, after the melt plate: the filament's flow ratio at each temperature: a column per temperature (--temps, --step), a square patch per flow ratio (--flow-ratios), each patch solid at its own ratio with its lines exactly the bead spacing apart, its top laid at its column's temperature; each patch's ratio printed beside its row and each column's temperature in front of it. Read each column for its best patch (closed, no gaps, no ridges); `flow values` writes the readings into the filament's config.

Usage: `plymeld calibrate flow [<options>] [<command>] [<args>]...`

Subcommands:

- [`values`](#plymeld-calibrate-flow-values): Write a read flow plate's results into the config file that defines the filament (among the files -cf names, e.g. -cf 'DIR/\*.toml'; else plymeld's config folder's): its flow ratio, the best patch's in each column, as one value when they agree, else a formula through every reading (straight between neighboring temperatures, flat past the ends); the readings, the machine and the tool in the comment above it.

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `-o, --output=<file>`: g-code file to write (required for a plate)
- `--filament=<name>`: the filament to calibrate: any the config or plymeld's bundled set defines (e.g. pla-generic), loaded or not; a new one with --like; default: the one the machine's loadout puts on --tool
- `--like=<name>`: for a --filament the config does not define: start it from this one's values (placeholders until measured)
- `--tool=<n>`: the machine's tool (its index, from 1) to print with (default: 1)
- `--plate=<key>`: the build plate (hardware.plate.&lt;key&gt;): its bed temperature for the filament; plymeld's own are pei and cool; default: the one loaded on the machine (hardware.machine.&lt;key&gt;.loadout.plate), else the only one the config defines itself; without --plate, a filament with first-layer settings for other build plates only is refused (but on the first-layer plate, which measures them)
- `--no-level`: do not run the machine's bed levelling (hardware.machine.&lt;key&gt;.gcode.level) before the plate
- `--temps=<low-high>`: the temperature range, whole degrees C, e.g. 190-230: a column each, from LOW up by --step; default: the filament's (temperature.min to temperature.max, the spool's label)
- `--step=<c>`: whole degrees between columns; default: 10
- `--flow-ratios=<r,r,...>`: the patches' flow ratios, low to high (e.g. 0.94,0.97,1,1.03), a patch each in every column; default: the filament's flow ratio x 0.94 to 1.06 in 0.02 steps
- `-h, --help`: Show this message and exit

### `plymeld calibrate flow values`

Write a read flow plate's results into the config file that defines the filament (among the files -cf names, e.g. -cf 'DIR/\*.toml'; else plymeld's config folder's): its flow ratio, the best patch's in each column, as one value when they agree, else a formula through every reading (straight between neighboring temperatures, flat past the ends); the readings, the machine and the tool in the comment above it. Prints the change, checks it, writes it, and records it for `plymeld journal --undo`.

Usage: `plymeld calibrate flow values [<options>] <temp=ratio>...`

Arguments:

- `<temp=ratio>`: a column's reading: its temperature (C) = the ratio of its best patch (closed, no gaps, and no ridges), as printed beside the row, e.g. 210=0.98 (or 98%)

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `--tool=<n>`: the machine's tool (its index, from 1) the plate printed with; default: the tool the plate's g-code or readings sheet names, else 1
- `--filament=<name>`: the filament the plate printed; default: the one the machine's loadout puts on --tool
- `--plate-gcode=<plate>`: the flow plate's g-code, as plymeld wrote it: named, with the plymeld that made it, in the comment
- `--dry-run`: print the change and check it; write nothing
- `--journal=<journal>`: record the change in this journal file; default: the config journal in plymeld's state folder (config.journal.json)
- `-h, --help`: Show this message and exit

## `plymeld calibrate pressure-advance`

The pressure-advance plate, after the melt plate (every line it lays at no more than a share of the measured melt rate, hardware.tool.&lt;key&gt;.calibrate.pressure\_advance.share) and beside the flow plate: straight single-line walls, each on its own strip of the base (joined by break-off tabs, so each snaps out to be read against a light and in a raking light), each printed the same way on every layer, slow, then fast, then slow (the fast the machine's print speed, the slow a share of it, hardware.tool.&lt;key&gt;.calibrate.pressure\_advance.slow), at its own pressure advance, set just before it. Too little leaves the line thin just after the speed-up (a groove up the wall) and fat just after the slow-down (a ridge); too much the other way round. The find plate prints two rows, the front one's values rising, the back one's falling (each value twice), a corner beside each wall read on its own, the values 0 and, each a fixed ratio below the next, from the plate's top (the lowest of the tool's ceiling, hardware.tool.&lt;key&gt;.calibrate.pressure\_advance.max or its model's toolhead's; the highest value the extruder's push allows, where hardware.tool.&lt;key&gt;.extrude.speed.max is known; and the highest value whose walls fit the bed) down to the tool's lowest (.min), or --values, or evenly inside --bracket for a fine plate; the confirm plate (--confirm VALUE --confirm-step S) prints the value and its neighbors at three flow steps; on a machine that sets its own (firmware.own\_pressure\_advance), --confirm machine checks its value with no command written. Each wall's value is printed in front of it in milliseconds, a hole marks each speed change. `pressure-advance readings` writes the sheet to fill in; `pressure-advance values` turns it into the filament's pressure advance (hardware.filament.&lt;key&gt;.pressure\_advance), or the tool's with --into tool.

Usage: `plymeld calibrate pressure-advance [<options>] [<command>] [<args>]...`

Subcommands:

- [`readings`](#plymeld-calibrate-pressure-advance-readings): Write the readings sheet for a printed pressure-advance plate: an entry per wall with its value, each reading '?'.
- [`values`](#plymeld-calibrate-pressure-advance-values): Turn a filled-in pressure-advance readings sheet into a pressure advance: on the find plate the middle of the bracket between the highest groove and the lowest ridge at the speed-up marks (flat walls inside it), or, where two or more walls in a row read flat at both marks, the geometric middle of that flat span (any value in it prints the same at the plate's flow step; the rows' spans must overlap; no finer plate follows), refused when nothing flips, the two rows disagree by more than one step (one wall's place on the plate), the readings are out of order, or a wall's two marks read alike; the corners read beside the walls, where they flip from bulge to round, and whether that agrees with the walls (a disagreement reported, the value the walls'); on the confirm plate whether the value holds at the three flow steps, depends on the flow, or gives none.

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `-o, --output=<file>`: g-code file to write (required for a plate)
- `--filament=<name>`: the filament to calibrate: any the config or plymeld's bundled set defines (e.g. pla-generic), loaded or not; a new one with --like; default: the one the machine's loadout puts on --tool
- `--like=<name>`: for a --filament the config does not define: start it from this one's values (placeholders until measured)
- `--tool=<n>`: the machine's tool (its index, from 1) to print with (default: 1)
- `--plate=<key>`: the build plate (hardware.plate.&lt;key&gt;): its bed temperature for the filament; plymeld's own are pei and cool; default: the one loaded on the machine (hardware.machine.&lt;key&gt;.loadout.plate), else the only one the config defines itself; without --plate, a filament with first-layer settings for other build plates only is refused (but on the first-layer plate, which measures them)
- `--no-level`: do not run the machine's bed levelling (hardware.machine.&lt;key&gt;.gcode.level) before the plate
- `--values=<s,s,...>`: the find plate's values (s, or 40ms), rising, each printed twice; default: 0 and 10 values from the tool's lowest (hardware.tool.&lt;key&gt;.calibrate.pressure\_advance.min) to the plate's top, each a fixed ratio below the next: the lowest of the tool's ceiling (.max), the highest value the extruder's push allows, and the highest value whose walls fit the bed
- `--bracket=<low-high>`: a fine find plate: 11 values evenly from LOW to HIGH (s), the bracket a first plate gave (`pressure-advance values` prints it)
- `--confirm=S|machine`: the confirm plate: the value (s) and its neighbors, each at three flow steps; 'machine' on a machine that sets its own (hardware.machine.&lt;key&gt;.firmware.own\_pressure\_advance): its own value, no command written
- `--confirm-step=S|DOWN,UP`: with --confirm VALUE: the step (s) from the value to each neighbor, or two, down to the lower neighbor and up to the higher, so the neighbors are a bracket's ends exactly (`pressure-advance values` prints them)
- `--speeds=<slow,fast>`: the walls' slow and fast speeds (mm/s); default: the fast the machine's print speed (hardware.machine.&lt;key&gt;.motion.print.speed), held to the plate's share of the filament's measured maximum flow (hardware.tool.&lt;key&gt;.calibrate.pressure\_advance.share), and the slow the tool's share of it (hardware.tool.&lt;key&gt;.calibrate.pressure\_advance.slow, 60 % unless set)
- `-h, --help`: Show this message and exit

### `plymeld calibrate pressure-advance readings`

Write the readings sheet for a printed pressure-advance plate: an entry per wall with its value, each reading '?'. Replace each '?' with groove, flat, or ridge (just after the speed-up and the slow-down marks; a corner: bulge, sharp, or round), then turn the sheet into a pressure advance with `calibrate pressure-advance values`.

Usage: `plymeld calibrate pressure-advance readings [<options>] <plate>`

Arguments:

- `<plate>`: the pressure-advance plate's g-code, as `plymeld calibrate pressure-advance` wrote it

Options:

- `-o, --output=<file>`: write the sheet to this TOML file (default: print it)
- `-h, --help`: Show this message and exit

### `plymeld calibrate pressure-advance values`

Turn a filled-in pressure-advance readings sheet into a pressure advance: on the find plate the middle of the bracket between the highest groove and the lowest ridge at the speed-up marks (flat walls inside it), or, where two or more walls in a row read flat at both marks, the geometric middle of that flat span (any value in it prints the same at the plate's flow step; the rows' spans must overlap; no finer plate follows), refused when nothing flips, the two rows disagree by more than one step (one wall's place on the plate), the readings are out of order, or a wall's two marks read alike; the corners read beside the walls, where they flip from bulge to round, and whether that agrees with the walls (a disagreement reported, the value the walls'); on the confirm plate whether the value holds at the three flow steps, depends on the flow, or gives none. Writes it into the config file that defines the filament (among the files -cf names; else plymeld's config folder's), or the tool's with --into tool, the plate, its conditions, and the bracket in the comment above it; prints the change, checks it, writes it, and records it for `plymeld journal --undo`.

Usage: `plymeld calibrate pressure-advance values [<options>] <readings>`

Arguments:

- `<readings>`: the filled-in readings sheet, as `plymeld calibrate pressure-advance readings` wrote it

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `--tool=<n>`: the machine's tool (its index, from 1) the plate printed with; default: the tool the plate's g-code or readings sheet names, else 1
- `--filament=<name>`: the filament the plate printed; default: the one the machine's loadout puts on --tool
- `--plate-gcode=<plate>`: the pressure-advance plate's g-code, as plymeld wrote it: named, with the plymeld that made it, in the comment
- `--dry-run`: print the change and check it; write nothing
- `--journal=<journal>`: record the change in this journal file; default: the config journal in plymeld's state folder (config.journal.json)
- `--into=filament|tool`: write the value as the filament's (hardware.filament.&lt;key&gt;.pressure\_advance, the default) or the tool's (hardware.tool.&lt;key&gt;.pressure\_advance)
- `-h, --help`: Show this message and exit

## `plymeld calibrate first-layer`

The first-layer plate: one layer of first-layer tiles laid out as a table, one piece: a column per temperature (--temps, --step; coolest first, heating and priming between columns), and in each column a group of rows per speed (--first-speeds), a row per nozzle height in each (--first-heights), every tile a strip of the same size; each column's temperature, each speed, and each row's height raised on a base along the plate's front and left. A tile whose flow would pass the filament's maximum flow at its column's temperature is left out; every tile touches its neighbors, and a frame of three layers over their walls, with as tall a border round the base (neither read), is the raised edge to peel the plate by. `first-layer values` writes the read plate into the filament's first-layer window: per column, the lowest good nozzle height and the fastest good speed.

Usage: `plymeld calibrate first-layer [<options>] [<command>] [<args>]...`

Subcommands:

- [`values`](#plymeld-calibrate-first-layer-values): Write a read first-layer plate's results into the config file that defines the filament (among the files -cf names, e.g. -cf 'DIR/\*.toml'; else plymeld's config folder's): its first-layer window on the build plate the plate printed on, per column the lowest good nozzle height and the fastest good speed, for the tool's bore; the plate (--plate-gcode) in the comment above it.

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `-o, --output=<file>`: g-code file to write (required for a plate)
- `--filament=<name>`: the filament to calibrate: any the config or plymeld's bundled set defines (e.g. pla-generic), loaded or not; a new one with --like; default: the one the machine's loadout puts on --tool
- `--like=<name>`: for a --filament the config does not define: start it from this one's values (placeholders until measured)
- `--tool=<n>`: the machine's tool (its index, from 1) to print with (default: 1)
- `--plate=<key>`: the build plate (hardware.plate.&lt;key&gt;): its bed temperature for the filament; plymeld's own are pei and cool; default: the one loaded on the machine (hardware.machine.&lt;key&gt;.loadout.plate), else the only one the config defines itself; without --plate, a filament with first-layer settings for other build plates only is refused (but on the first-layer plate, which measures them)
- `--no-level`: do not run the machine's bed levelling (hardware.machine.&lt;key&gt;.gcode.level) before the plate
- `--temps=<low-high>`: the temperature range, whole degrees C, e.g. 200-230, or a single temperature, e.g. 215: a column each, coolest first; default: the filament's print temperature up to its maximum by --step, as far as the maximum goes (temperature.print to temperature.max: a first layer runs at or above the print temperature), or its whole range (temperature.min to temperature.max) where it has no print temperature
- `--step=<c>`: whole degrees between columns; default: 10
- `--first-speeds=<s,s,...>`: first-layer plate: the tiles' speeds (mm/s), a group of rows each, slow to fast; default: the first layer's speed (plan.mechanism.motion.first\_layer.speed) halved, as it is, and half as fast again
- `--first-heights=<mm,mm,...>`: first-layer plate: the tiles' nozzle heights (mm), a row each in every speed's group, low to high; default: the first layer's height (plan.mechanism.adhesion.first\_layer.height) and three steps above it, a step a tenth of the nozzle's bore (hardware.tool.&lt;key&gt;.bore: 0.2 to 0.32 mm for a 0.2 mm first layer on a 0.4 mm nozzle)
- `-h, --help`: Show this message and exit

### `plymeld calibrate first-layer values`

Write a read first-layer plate's results into the config file that defines the filament (among the files -cf names, e.g. -cf 'DIR/\*.toml'; else plymeld's config folder's): its first-layer window on the build plate the plate printed on, per column the lowest good nozzle height and the fastest good speed, for the tool's bore; the plate (--plate-gcode) in the comment above it. A window already there for that plate is replaced. Prints the change, checks it, writes it, and records it for `plymeld journal --undo`.

Usage: `plymeld calibrate first-layer values [<options>] <temp=height,speed>...`

Arguments:

- `<temp=height,speed>`: a column's reading: its temperature (C) = the lowest nozzle height (mm) graded good there, every lower one bad, and the fastest speed (mm/s) graded good, each one of the plate's own, e.g. 210=0.28,120; TEMP=none for a column with no good tile (the window leaves that temperature out)

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `--tool=<n>`: the machine's tool (its index, from 1) the plate printed with; default: the tool the plate's g-code or readings sheet names, else 1
- `--filament=<name>`: the filament the plate printed; default: the one the machine's loadout puts on --tool
- `--plate-gcode=<plate>`: the first-layer plate's g-code, as plymeld wrote it: named, with the plymeld that made it, in the comment
- `--dry-run`: print the change and check it; write nothing
- `--journal=<journal>`: record the change in this journal file; default: the config journal in plymeld's state folder (config.journal.json)
- `-h, --help`: Show this message and exit

## `plymeld calibrate motion`

The motion plate, once per printer: one hollow cross-shaped tower whose twelve faces print at six speeds (--motion-speeds; one face along X and one along Y for each) and whose bands print at one acceleration each (--motion-accels), the fastest face of the top band at the machine's limits (the control), each face's speed printed on the slab in front of it; the tower at one temperature (the filament's temperature.print, or --print-temp), the slab's first layer at the filament's first-layer temperature. Graded per band, speed, and direction for ringing; `motion readings` writes the sheet to grade, `motion values` turns the graded sheet into the machine's visible speed and acceleration (hardware.machine.&lt;key&gt;.motion.visible.speed, .visible.acceleration).

Usage: `plymeld calibrate motion [<options>] [<command>] [<args>]...`

Subcommands:

- [`readings`](#plymeld-calibrate-motion-readings): Write the readings sheet to grade for a printed motion plate: two grids (faces along X, faces along Y), a row per band (acceleration) and a column per speed, every cell '?'.
- [`values`](#plymeld-calibrate-motion-values): Turn a graded motion readings sheet into the machine's visible speed and acceleration (hardware.machine.&lt;key&gt;.motion.visible.speed, .visible.acceleration): per band the fastest speed clean in both directions (and every slower speed), and of those the pair that lays a face of the plate's length quickest, with where it came from.

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `-o, --output=<file>`: g-code file to write (required for a plate)
- `--filament=<name>`: the filament to calibrate: any the config or plymeld's bundled set defines (e.g. pla-generic), loaded or not; a new one with --like; default: the one the machine's loadout puts on --tool
- `--like=<name>`: for a --filament the config does not define: start it from this one's values (placeholders until measured)
- `--tool=<n>`: the machine's tool (its index, from 1) to print with (default: 1)
- `--plate=<key>`: the build plate (hardware.plate.&lt;key&gt;): its bed temperature for the filament; plymeld's own are pei and cool; default: the one loaded on the machine (hardware.machine.&lt;key&gt;.loadout.plate), else the only one the config defines itself; without --plate, a filament with first-layer settings for other build plates only is refused (but on the first-layer plate, which measures them)
- `--no-level`: do not run the machine's bed levelling (hardware.machine.&lt;key&gt;.gcode.level) before the plate
- `--motion-speeds=<s,s,s,s,s,s>`: motion plate: the six speeds (mm/s), slow to fast, each on one face along X and one along Y; default: the machine's print speed held to the filament's maximum flow on the outer wall (the control), and a sixth of it, two sixths ... rounded down to 5 mm/s (plymeld's choice)
- `--motion-accels=<a,a,...>`: motion plate: one acceleration (mm/s2) per band, bottom to top, rising; default: 6 bands, the machine's print acceleration at the top (the control) and each band below half the one above (plymeld's choice)
- `--print-temp=<c>`: motion plate: the tower's temperature (the slab's first layer follows the filament's first-layer temperature, worked out from it); filament plate: the fit test stands on a pedestal up to the band nearest this temperature, and the wave shelves print at it (the temperature a slice lays wave overhangs at), in the band nearest it with room for their gauge, or alone at it as the plate's one temperature (the first layer at the filament's first-layer temperature, worked out from it); default: the filament's temperature.print
- `-h, --help`: Show this message and exit

### `plymeld calibrate motion readings`

Write the readings sheet to grade for a printed motion plate: two grids (faces along X, faces along Y), a row per band (acceleration) and a column per speed, every cell '?'. Replace each '?' with hidden, faint, or plain (how far away the face's ripples show), then turn the sheet into the machine's visible speed and acceleration with `calibrate motion values`.

Usage: `plymeld calibrate motion readings [<options>] <plate>`

Arguments:

- `<plate>`: the motion plate's g-code, as `plymeld calibrate motion` wrote it

Options:

- `-o, --output=<file>`: write the sheet to this TOML file (default: print it)
- `-h, --help`: Show this message and exit

### `plymeld calibrate motion values`

Turn a graded motion readings sheet into the machine's visible speed and acceleration (hardware.machine.&lt;key&gt;.motion.visible.speed, .visible.acceleration): per band the fastest speed clean in both directions (and every slower speed), and of those the pair that lays a face of the plate's length quickest, with where it came from. Add the written file with -cf.

Usage: `plymeld calibrate motion values [<options>] <readings>`

Arguments:

- `<readings>`: the graded readings sheet, as `plymeld calibrate motion readings` wrote it and you graded it

Options:

- `--clean=<grade>`: the worst grade that still counts as clean: hidden or faint (default: hidden, no ripples even close up)
- `-o, --output=<file>`: write the values to this TOML config file (default: print it)
- `-h, --help`: Show this message and exit

## `plymeld calibrate filament`

The filament plate, once its melt rate and flow ratio are measured: the filament's other families of tests (--tests: overhangs, bridges, wave shelves, stringing, line widths, fit) with the temperature varied by band of height (the wave shelves alone: one band, at the temperature and fan a slice lays wave overhangs at), each family on a base of its own, packed to fit the bed, with each family's predicted time and filament; the first layer at the filament's first-layer temperature, band 1's waited for before its first layer. `filament readings` writes the sheet to fill in and `filament values` turns the filled-in sheet into values; so far the wave shelves read back (the wave overhangs' reach and droop share, written as the filament's), the other families from the plate's page.

Usage: `plymeld calibrate filament [<options>] [<command>] [<args>]...`

Subcommands:

- [`readings`](#plymeld-calibrate-filament-readings): Write the readings sheet for a printed filament plate: so far the wave shelves, an entry per shelf's reach with its readings '?' (whether the waved shelf held; where the waved shelf's free edge stands on its gauge, and, where the shelf has an as-laid control, where the control's does: 0, steps down or up from the gauge's 0 such as '2 down' or '1 up', 'failed' for a shelf that fell apart or hangs below the last step down, or 'above' for one curled above the last step up), under the conditions they were printed at, from the plate's g-code (the layer height, the bore, the band and the nozzle temperature and fan the shelves printed at, the waves' spacing, fronts, bead width, and speed, the gauge, which shelves have a control, the filament and tool: leave them as they are).
- [`values`](#plymeld-calibrate-filament-values): Turn a filled-in filament plate sheet into values: so far the wave overhangs' reach (the longest-reaching waved shelf that held with its free edge within 1 gauge step of its underside either way, a sag or a curl, every shorter one holding too; refused when none held or the readings are out of order) and droop share (the waved shelf's steps down at the reach over the as-laid control's, at most 1, a curl no droop: the control at the reach, else the longest at a shorter reach, an upper bound; not written where no shelf at or below the reach has a control, as on a plate made without --wave-controls; a control that failed counted as the gauge's full range down, an upper bound).

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `-o, --output=<file>`: g-code file to write (required for a plate)
- `--filament=<name>`: the filament to calibrate: any the config or plymeld's bundled set defines (e.g. pla-generic), loaded or not; a new one with --like; default: the one the machine's loadout puts on --tool
- `--like=<name>`: for a --filament the config does not define: start it from this one's values (placeholders until measured)
- `--tool=<n>`: the machine's tool (its index, from 1) to print with (default: 1)
- `--plate=<key>`: the build plate (hardware.plate.&lt;key&gt;): its bed temperature for the filament; plymeld's own are pei and cool; default: the one loaded on the machine (hardware.machine.&lt;key&gt;.loadout.plate), else the only one the config defines itself; without --plate, a filament with first-layer settings for other build plates only is refused (but on the first-layer plate, which measures them)
- `--no-level`: do not run the machine's bed levelling (hardware.machine.&lt;key&gt;.gcode.level) before the plate
- `--temps=<low-high>`: the temperature range, whole degrees C, e.g. 195-225: a band each, hottest at the bottom; default: the filament's (temperature.min to temperature.max, the spool's label)
- `--step=<c>`: whole degrees between bands; default: 5
- `--fans=<low,high>`: filament plate: the two part-fan levels (%) the bands alternate between; default: half the filament's fan, and 1.5x it (at most 100)
- `--tests=<t,t,...>`: filament plate: the families of tests on it, any of overhangs,bridges,waves,stringing,line-width,fit (default: all of them); this is the way to leave a family out. The melt test and the motion test are plates of their own (`calibrate melt`, `calibrate motion`). The ruler post is on every filament plate of more than one band (the bands' ruler); the wave shelves alone are one band at their own temperature and fan, with no ruler post and no --temps, --step or --fans; every family stands on a base of its own; the families are packed to fit the bed, and a plate that does not fit is refused with a split to make instead
- `--overhangs=<s,s,...>`: filament plate: the overhang ledges' shares of a line, low to high (e.g. 0.3,0.5,0.7); default: the filament's overhang.share (hardware.filament.&lt;key&gt;.overhang.share) x 0.7, 1, 1.3, 1.6, 1.9 (below 1)
- `--print-temp=<c>`: motion plate: the tower's temperature (the slab's first layer follows the filament's first-layer temperature, worked out from it); filament plate: the fit test stands on a pedestal up to the band nearest this temperature, and the wave shelves print at it (the temperature a slice lays wave overhangs at), in the band nearest it with room for their gauge, or alone at it as the plate's one temperature (the first layer at the filament's first-layer temperature, worked out from it); default: the filament's temperature.print
- `--wave-reaches=<mm,mm,...>`: filament plate: the wave shelves' reaches (mm: how far each stands out from the spine), short to long, a pair each: a waved shelf (marked W) and its gauge, the reach raised in front of the gauge, and an as-laid control (marked C) where --wave-controls gives one; default: a third to five thirds of the filament's reach (the setting plan.technique.wave\_overhang.reach) in thirds, to 0.1 mm (4 to 20 mm for a 12 mm reach); where every waved shelf holds, `calibrate filament values` gives the next plate's longer reaches
- `--wave-controls=none|all|MM,MM,...`: filament plate: which wave shelves get an as-laid control (marked C) right of their gauge, to measure the droop share against: none, all, or reaches in mm, each one of --wave-reaches'; default: none (a control is expected to fail at any reach waves are needed for, and its loose strands may disturb the readings beside it; without one, `calibrate filament values` writes the reach and no droop share)
- `--peg=<mm>`: filament plate: the fit test's peg diameter (mm); default: 5
- `--holes=<mm,mm,...>`: filament plate: the fit test's hole diameters (mm), small to large; default: the peg and 0.1 to 0.4 mm larger
- `--widths=<mm,mm,...>`: filament plate: the line-width tubes' widths (mm), narrow to wide; default: the nozzle bore x 0.625 to 1.875 in steps of 0.125 (0.25 to 0.75 mm on a 0.4 mm nozzle)
- `--retractions=<mm,mm,...>`: filament plate: the stringing ring's hops' retraction lengths (mm), short to long, a hop each; default: 0.4 to 1.6 in 0.2 steps
- `--spans=<mm,mm,...>`: filament plate: the bridges' spans (mm), short to long; default: 8,14,20,26,32
- `--bridge-flows=<front,back>`: filament plate: the two bridge decks' flow ratios; default: the bridge flow (plan.layer.bridge.flow) and 0.85x it
- `-h, --help`: Show this message and exit

### `plymeld calibrate filament readings`

Write the readings sheet for a printed filament plate: so far the wave shelves, an entry per shelf's reach with its readings '?' (whether the waved shelf held; where the waved shelf's free edge stands on its gauge, and, where the shelf has an as-laid control, where the control's does: 0, steps down or up from the gauge's 0 such as '2 down' or '1 up', 'failed' for a shelf that fell apart or hangs below the last step down, or 'above' for one curled above the last step up), under the conditions they were printed at, from the plate's g-code (the layer height, the bore, the band and the nozzle temperature and fan the shelves printed at, the waves' spacing, fronts, bead width, and speed, the gauge, which shelves have a control, the filament and tool: leave them as they are). Fill it in, then turn it into the filament's wave overhang reach (and, with a control, droop share) with `calibrate filament values`.

Usage: `plymeld calibrate filament readings [<options>] <plate>`

Arguments:

- `<plate>`: the filament plate's g-code, as `plymeld calibrate filament` wrote it

Options:

- `-o, --output=<file>`: write the sheet to this TOML file (default: print it)
- `-h, --help`: Show this message and exit

### `plymeld calibrate filament values`

Turn a filled-in filament plate sheet into values: so far the wave overhangs' reach (the longest-reaching waved shelf that held with its free edge within 1 gauge step of its underside either way, a sag or a curl, every shorter one holding too; refused when none held or the readings are out of order) and droop share (the waved shelf's steps down at the reach over the as-laid control's, at most 1, a curl no droop: the control at the reach, else the longest at a shorter reach, an upper bound; not written where no shelf at or below the reach has a control, as on a plate made without --wave-controls; a control that failed counted as the gauge's full range down, an upper bound). Where every waved shelf held, it prints the next plate's command: the wave shelves alone from the longest that held to three times it (--wave-reaches), or the longest of those that fit the bed. Writes them as the filament's (hardware.filament.&lt;key&gt;.technique.wave\_overhang.reach, .droop\_share) into the config file that defines it, the plate, its conditions (the layer height, the bore, the band and the nozzle temperature and fan the shelves printed at, the waves' spacing, fronts, bead width, and speed, as the sheet carries them), the readings, and the largest curl within the reach in the comment above them (a sheet of a plate whose gauge reads down only is read as steps down, the comment saying a curl was not read); refused when the sheet's conditions are missing or disagree with themselves (write the sheet again from the plate's g-code), or --tool is not the plate's; prints the change, checks it, writes it, and records it for `plymeld journal --undo`.

Usage: `plymeld calibrate filament values [<options>] <readings>`

Arguments:

- `<readings>`: the filled-in readings sheet, as `plymeld calibrate filament readings` wrote it

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `--tool=<n>`: the machine's tool (its index, from 1) the plate printed with; default: the tool the plate's g-code or readings sheet names, else 1
- `--filament=<name>`: the filament the plate printed; default: the one the machine's loadout puts on --tool
- `--plate-gcode=<plate>`: the filament plate's g-code, as plymeld wrote it: named, with the plymeld that made it, in the comment
- `--dry-run`: print the change and check it; write nothing
- `--journal=<journal>`: record the change in this journal file; default: the config journal in plymeld's state folder (config.journal.json)
- `-h, --help`: Show this message and exit

## `plymeld calibrate support`

The support plate, for a filament and the filament its support's roof is laid in: a row of flat pads on one base, each held up by support laid as a slice lays it, at its own gap over the support (--gaps, whole layers of --layer-height) and its own space between the roof's lines (--spacings), both raised on the base in front of it; the pads at the filament's print temperature (temperature.print), the base's first layer at its first-layer temperature. A second filament for the support or its roof (--support-filament, --interface-filament, or as plan.support.filament and plan.support.interface.filament name them) is laid by the tool it is loaded on. Take each pad's support off and grade how it came off and how the underside looks; `support readings` writes the sheet to grade, `support values` turns the graded sheet into the least gap and the roof spacing for the pair (hardware.filament.&lt;key&gt;.support.&lt;key&gt;.gap.top.min, .interface.spacing), which every slice then takes.

Usage: `plymeld calibrate support [<options>] [<command>] [<args>]...`

Subcommands:

- [`readings`](#plymeld-calibrate-support-readings): Write the readings sheet to grade for a printed support plate: an entry per pad with its gap and its roof, its release and its underside '?'.
- [`values`](#plymeld-calibrate-support-values): Turn a graded support plate sheet into the least gap and the roof spacing for the plate's two filaments: of the pads whose release is good, those with the best underside; of those the smallest gap; at that gap the closest roof.

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `-o, --output=<file>`: g-code file to write (required for a plate)
- `--filament=<name>`: the filament to calibrate: any the config or plymeld's bundled set defines (e.g. pla-generic), loaded or not; a new one with --like; default: the one the machine's loadout puts on --tool
- `--like=<name>`: for a --filament the config does not define: start it from this one's values (placeholders until measured)
- `--tool=<n>`: the machine's tool (its index, from 1) to print with (default: 1)
- `--plate=<key>`: the build plate (hardware.plate.&lt;key&gt;): its bed temperature for the filament; plymeld's own are pei and cool; default: the one loaded on the machine (hardware.machine.&lt;key&gt;.loadout.plate), else the only one the config defines itself; without --plate, a filament with first-layer settings for other build plates only is refused (but on the first-layer plate, which measures them)
- `--no-level`: do not run the machine's bed levelling (hardware.machine.&lt;key&gt;.gcode.level) before the plate
- `--gaps=<mm,mm,...>`: the gaps between the pads and their support (mm), small to large, each a whole number of the plate's layers; default: three in a row around the one a slice lays now (plan.support.gap.top: one layer, at least gap.top.min, or the filament's own for the pair), never under one layer
- `--spacings=<touching,mm,...>`: the spaces between the roof's lines (mm), closest first, every gap printed at each; touching = lines at bead contact, as a slice lays them with plan.support.interface.spacing unset; default: touching, then one and two of the support line's width (plan.support.line.width)
- `--layer-height=<mm>`: the plate's layer height (mm), so the steps its gaps can take; default: the config's (plan.technique.flat.layer.height)
- `--support-filament=<name>`: the filament that lays the support, loaded on a tool of its own; default: the one plan.support.filament names for --filament, else --filament itself
- `--interface-filament=<name>`: the filament that lays the support's roof, loaded on a tool of its own; default: the one plan.support.interface.filament names for --filament, else the support's
- `-h, --help`: Show this message and exit

### `plymeld calibrate support readings`

Write the readings sheet to grade for a printed support plate: an entry per pad with its gap and its roof, its release and its underside '?'. Replace each '?' with good, marginal, or bad (release: how the support came off the pad; underside: how the face that lay over it looks), then turn the sheet into the least gap and the roof spacing for the two filaments with `calibrate support values`.

Usage: `plymeld calibrate support readings [<options>] <plate>`

Arguments:

- `<plate>`: the support plate's g-code, as `plymeld calibrate support` wrote it

Options:

- `-o, --output=<file>`: write the sheet to this TOML file (default: print it)
- `-h, --help`: Show this message and exit

### `plymeld calibrate support values`

Turn a graded support plate sheet into the least gap and the roof spacing for the plate's two filaments: of the pads whose release is good, those with the best underside; of those the smallest gap; at that gap the closest roof. Refused, nothing written, where no release is good. Writes them with the part's filament, for the filament the roof was laid in (hardware.filament.&lt;key&gt;.support.&lt;key&gt;.gap.top.min, .interface.spacing; the lines touching: no spacing, and one the file had for the pair taken out) into the config file that defines the filament, the plate, its conditions, and the readings in the comment above them; every slice of the filament with a roof in that one then takes them in place of the bundled plan.support.gap.top.min and an unset plan.support.interface.spacing, and a value your config sets under plan.support stays in force over them (said). Prints the change, checks it, writes it, and records it for `plymeld journal --undo`.

Usage: `plymeld calibrate support values [<options>] <readings>`

Arguments:

- `<readings>`: the graded readings sheet, as `plymeld calibrate support readings` wrote it and you graded it

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `--tool=<n>`: the machine's tool (its index, from 1) the plate printed with; default: the tool the plate's g-code or readings sheet names, else 1
- `--filament=<name>`: the filament the plate printed; default: the one the machine's loadout puts on --tool
- `--plate-gcode=<plate>`: the support plate's g-code, as plymeld wrote it: named, with the plymeld that made it, in the comment
- `--dry-run`: print the change and check it; write nothing
- `--journal=<journal>`: record the change in this journal file; default: the config journal in plymeld's state folder (config.journal.json)
- `-h, --help`: Show this message and exit

## `plymeld calibrate ironing`

The ironing plate: zones of flat tops, each ironed with its own combination of the ironing flow, line spacing, speed, angle, and inset (--ironing-flows, --ironing-spacings, --ironing-speeds, --ironing-angles, --ironing-insets; every value in several zones, a control zone per speed left as laid): two slabs per speed (a row of zones each) on one base with a brim, a strip as laid between neighboring zones, each zone notched with its flow and spacing (front edge) and its inset and angle (back edge), each slab with its speed, and a legend of the marks; the top and its ironing at the filament's print temperature (temperature.print), the first layer at its first-layer temperature. `ironing readings` writes its sheet to grade; `ironing values` turns the graded sheet into the ironing values.

Usage: `plymeld calibrate ironing [<options>] [<command>] [<args>]...`

Subcommands:

- [`readings`](#plymeld-calibrate-ironing-readings): Write the readings sheet to grade for a printed ironing plate: an entry per zone with its values, its grade '?'.
- [`values`](#plymeld-calibrate-ironing-values): Turn a graded ironing readings sheet into the ironing values (plan.technique.ironing.\*): per setting the value whose zones graded best, with where it came from, and the best single zone beside them.

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `-o, --output=<file>`: g-code file to write (required for a plate)
- `--filament=<name>`: the filament to calibrate: any the config or plymeld's bundled set defines (e.g. pla-generic), loaded or not; a new one with --like; default: the one the machine's loadout puts on --tool
- `--like=<name>`: for a --filament the config does not define: start it from this one's values (placeholders until measured)
- `--tool=<n>`: the machine's tool (its index, from 1) to print with (default: 1)
- `--plate=<key>`: the build plate (hardware.plate.&lt;key&gt;): its bed temperature for the filament; plymeld's own are pei and cool; default: the one loaded on the machine (hardware.machine.&lt;key&gt;.loadout.plate), else the only one the config defines itself; without --plate, a filament with first-layer settings for other build plates only is refused (but on the first-layer plate, which measures them)
- `--no-level`: do not run the machine's bed levelling (hardware.machine.&lt;key&gt;.gcode.level) before the plate
- `--ironing-flows=<f,f,...>`: ironing plate: the ironing flows (shares of a full line, e.g. 0.05,0.1,0.15 or 5%,10%,15%), low to high, a row of the plan each; default: the current ironing flow (plan.technique.ironing.flow) x 0.5, 1, 1.5 (a placeholder spread, not measured)
- `--ironing-spacings=<mm,mm,...>`: ironing plate: the ironing line spacings (mm), fine to wide, a column of the plan each; default: the current spacing (plan.technique.ironing.spacing) x 1, 1.5, 2 (a placeholder spread, not measured)
- `--ironing-speeds=<s,s,...>`: ironing plate: the ironing speeds (mm/s), slow to fast, a block of zones each; default: the current speed (plan.technique.ironing.speed) x 0.5, 1, 1.5 (a placeholder spread, not measured)
- `--ironing-angles=<deg,deg,...>`: ironing plate: the ironing directions (degrees; 0 = along the slab and its top fill's lines, 90 = across them), spread over the plan as a Latin square; default: the current angle (plan.technique.ironing.angle), +45, and +90 (plymeld's choice, not measured)
- `--ironing-insets=<mm,mm,...>`: ironing plate: how far inside the slab's edge each zone's ironing stays (mm, on top of half the bore), small to large, spread over the plan as a Latin square; default: the current inset (plan.technique.ironing.inset) x 0.5, 1, 2 (a placeholder spread, not measured)
- `-h, --help`: Show this message and exit

### `plymeld calibrate ironing readings`

Write the readings sheet to grade for a printed ironing plate: an entry per zone with its values, its grade '?'. Replace each '?' with good, marginal, or bad, then turn the sheet into the ironing values with `calibrate ironing values`.

Usage: `plymeld calibrate ironing readings [<options>] <plate>`

Arguments:

- `<plate>`: the ironing plate's g-code, as `plymeld calibrate ironing` wrote it

Options:

- `-o, --output=<file>`: write the sheet to this TOML file (default: print it)
- `-h, --help`: Show this message and exit

### `plymeld calibrate ironing values`

Turn a graded ironing readings sheet into the ironing values (plan.technique.ironing.\*): per setting the value whose zones graded best, with where it came from, and the best single zone beside them. Add the written file with -cf.

Usage: `plymeld calibrate ironing values [<options>] <readings>`

Arguments:

- `<readings>`: the graded readings sheet, as `plymeld calibrate ironing readings` wrote it and you graded it

Options:

- `-o, --output=<file>`: write the values to this TOML config file (default: print it)
- `-h, --help`: Show this message and exit

## `plymeld calibrate seams`

The seam plate: eight hollow pieces on one slab, each with its outer wall's seam laid one way on every layer (a point seam or plymeld's scarf seam; on a round wall, in the middle of a flat face, in a corner, on a face leaning 30 and 45 degrees), the pieces marked by ticks in the slab's edges and a chamfered corner; the pieces at the filament's print temperature (temperature.print), the slab's first layer at its first-layer temperature. Graded piece by piece for how far away the seam shows; `seams readings` writes the sheet to grade, `seams values` turns the graded sheet into the seam measure's shares (method.quality.seam.scarf\_share, .corner\_share, method.quality.visibility.under), which decide where plymeld puts every seam.

Usage: `plymeld calibrate seams [<options>] [<command>] [<args>]...`

Subcommands:

- [`readings`](#plymeld-calibrate-seams-readings): Write the readings sheet to grade for a printed seam plate: an entry per piece with its kind, its grade '?'.
- [`values`](#plymeld-calibrate-seams-values): Turn a graded seam readings sheet into the seam measure's shares (method.quality.seam.scarf\_share, .corner\_share, method.quality.visibility.under): each one piece's score over its reference's, with where it came from; a share the readings cannot give is left out and said so.

Options:

- `-cf, --config-file=FILE|GLOB`: a config file (.toml or .json) or a glob of them; repeatable, read in order (a glob's matches in natural order); later files win; none given: every .toml file in plymeld's config folder (secrets.toml aside)
- `-cv, --config-value=<path=value>`: one config value, e.g. job.priorities.speed=5 or plan.technique.flat.layer.height=0.2mm; repeatable; wins over every file
- `--machine=<key>`: the machine that prints (hardware.machine.&lt;key&gt;; its loadout gives the plate, tools, and filaments); default: job.machine, else the only machine the config defines
- `-o, --output=<file>`: g-code file to write (required for a plate)
- `--filament=<name>`: the filament to calibrate: any the config or plymeld's bundled set defines (e.g. pla-generic), loaded or not; a new one with --like; default: the one the machine's loadout puts on --tool
- `--like=<name>`: for a --filament the config does not define: start it from this one's values (placeholders until measured)
- `--tool=<n>`: the machine's tool (its index, from 1) to print with (default: 1)
- `--plate=<key>`: the build plate (hardware.plate.&lt;key&gt;): its bed temperature for the filament; plymeld's own are pei and cool; default: the one loaded on the machine (hardware.machine.&lt;key&gt;.loadout.plate), else the only one the config defines itself; without --plate, a filament with first-layer settings for other build plates only is refused (but on the first-layer plate, which measures them)
- `--no-level`: do not run the machine's bed levelling (hardware.machine.&lt;key&gt;.gcode.level) before the plate
- `-h, --help`: Show this message and exit

### `plymeld calibrate seams readings`

Write the readings sheet to grade for a printed seam plate: an entry per piece with its kind, its grade '?'. Replace each '?' with hidden, faint, plain, or glaring (how far away its seam shows), then turn the sheet into the seam measure's shares with `calibrate seams values`.

Usage: `plymeld calibrate seams readings [<options>] <plate>`

Arguments:

- `<plate>`: the seam plate's g-code, as `plymeld calibrate seams` wrote it

Options:

- `-o, --output=<file>`: write the sheet to this TOML file (default: print it)
- `-h, --help`: Show this message and exit

### `plymeld calibrate seams values`

Turn a graded seam readings sheet into the seam measure's shares (method.quality.seam.scarf\_share, .corner\_share, method.quality.visibility.under): each one piece's score over its reference's, with where it came from; a share the readings cannot give is left out and said so. Add the written file with -cf.

Usage: `plymeld calibrate seams values [<options>] <readings>`

Arguments:

- `<readings>`: the graded readings sheet, as `plymeld calibrate seams readings` wrote it and you graded it

Options:

- `-o, --output=<file>`: write the shares to this TOML config file (default: print it)
- `-h, --help`: Show this message and exit
