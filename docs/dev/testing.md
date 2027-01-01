# Testing notes

Notes for working on plymeld's tests. Every test reads only what is in the repository: models built in code, the
models in `test-models/`, and test resources.

## The catalog of small models

The catalog ([Catalog.kt](../../plymeld-check/src/test/kotlin/plymeld/check/catalog/Catalog.kt)) is one list of small
models built in code, each with a stable name and a line saying what it is for: one technique, or one known weakness
(a lens growing from one line to two, a bent strip about as wide as two lines become three, leaning strips with a channel about two lines wide between their innermost wall loops, a web between a hole and the side, a thin ridge, a sliver of one filament on
another's face, an inlay on a leaning face, letters leaning out at 55 degrees whose layers' corners move along their curved sides, a plate of a second filament buried just behind a leaning face, a U recessed through a thin face down to a second filament, small teeth hanging off a second part's edge, a part's sharp tip set in a second part, slivers of one filament ending inside another's area, plates of one filament inlaid in a slab's bottom breaking its solid layers into pieces, seams on a cylinder and a post, an overhang ladder, bridges, sloped and
domed tops, a wide stand with a spherical cup in its top, an oval's top laid in round rings, a stepped top whose fills of several kinds share edges, a small pillar, holes and round posts). Each is sliced with a rig (the machine and plan values over the slicing
tests' setup) under a few rows of settings that matter to it, the first always the rig as it is.

It is for catching side effects during development, not for judging a printer. `CatalogTest` slices every model
under every row, one after another, and measures each file: the pre-print check as `slice` runs it, and its laid-twice
measure as `slice` reports it (the spots, their area, the layers holding one, the widest); for the walls cases,
the uncovered area, plastic outside, plastic laid twice, paths and the shift between layers (inside the read window); for a
model with a fragments window, the first part's paths there, those shorter than 3 mm, and the retractions made there; the seam scar, seams,
scarf seams and jogs; unretracted travel over open air and across tops, visible restarts, retractions; filament and
predicted time; the paths and length of every feature type; and the jagged lines: extruding moves shorter than the
slicing tolerance (all, and the outer wall's), the outer wall's kinks (a turn of more than 150 degrees beside a move
shorter than the outer line's width), and of those its zigzags (the line's direction over a line width before the kink
and after it within 120 degrees: it goes on the way it came, where a tip's run-in goes back where it came from; nor a
square end's corner, where the loop turns a right angle into the corner and goes back within two widths); and each solid
fill type's lines laid against their fill's sweep (a line laid after its neighbor ahead of it); and for a model that
lays support, the length of support line resting on nothing (the check's support-standing rule)
and of it closer to the model than its gaps (its support-clearance rule). Planning
time is not among them (it varies from run
to run). The measures are compared with the recorded baseline,
[baseline.tsv](../../plymeld-check/src/test/resources/plymeld/check/catalog/baseline.tsv): one line per model, row
and measure, sorted, so a change to it reads as a plain diff.

The models' own limits stay with their techniques' tests (`WallsByWidthTest`, `ThinRidgeTest`, `WallChannelTest`, `ExposedSliverTest`, `PocketWallTest`,
`SpeckNearPartTest`, `RimWallTest`), which build their models from the catalog. `CatalogTest` holds the pre-print check: every
model passes it under every row, or is refused only as its entry names. A named refusal is a finding not yet fixed;
the test turns red when it goes, and the entry is updated with the fix. It also holds the outer wall of the models made
of straight sides and true arcs (the block, square post, cylinder, holes, round posts, fins, decks, slopes, dome, oval, pillar and
the two-color piece) to no move shorter than the slicing tolerance and no kink, and the outer wall of the models of narrow
islands laid by their beads (the lenses, wedge, strip, ring, blob, E-shaped area, pointed blob, bent strip and teeth) to no
zigzag (a tip's line runs in and turns back, and a square end's corners are run into, by design, so their kinks are
held by the baseline, as are the other features). Every model's solid fills are held to no line laid against their
sweep.

**Adding a model.** Build it in
[Models.kt](../../plymeld-check/src/test/kotlin/plymeld/check/catalog/Models.kt) (synthetic, in code, never a user's
model; [Shapes.kt](../../plymeld-check/src/test/kotlin/plymeld/check/catalog/Shapes.kt) has prisms, lofts, tubes,
blocks with holes, and slabs for a solid described by its section at each height). Add an entry to `Catalog.entries`
with its name, what it is for, its rig, and only the rows that matter to it: each row is one more slice in the fast
suite. Then accept the baseline (below) and read the new lines.

**Reading a failure.** The message lists every measure that moved, old -> new, by model and row; a measure not in the
baseline; and a baseline line no model measures any more. Every measure is exact: the slice is deterministic, so any
move is a change of the slice. Explain each move as a side effect of the change or as intended before accepting it.
The test also slices every unit side by side on the parallel pool first, as the JVM's first work, and fails for any
unit that reads otherwise than one after another: a slice that reads another's working state. Such a fault may show
only while the code still runs interpreted (the JIT compiler can keep a shared buffer's values in registers), so it
comes and goes from run to run; the code at fault gets a test of its own that does not depend on luck
(`SlicerThreadsTest` runs the mesh slicer's threads in a JVM of their own with its code kept interpreted).

**Accepting a change.** Run

```
./gradlew :plymeld-check:test --tests 'plymeld.check.catalog.CatalogTest' -Pplymeld.refreshCatalogBaseline
```

which writes the run as the new baseline, then read the file's diff and commit it with the change that moved it.

## The pressure model

[PressureModel.kt](../../plymeld-check/src/main/kotlin/plymeld/check/PressureModel.kt) reads a g-code file as a printer
under pressure lays it: each run of printing moves planned with the acceleration in force, the plastic leaving the
nozzle lagging the extruder by a first-order lag whose time constant is a true pressure advance, the extruder run ahead
by the value the file sets with the machine's own command. A run's laid volume is kept along its length, so a test reads
a line as a person reads a pressure-advance plate: thin, as asked, or fat just after a speed change. With the lag off
every line is laid as asked: the control a reading must fail on.
[PressureModelTest](../../plymeld-check/src/test/kotlin/plymeld/check/PressureModelTest.kt) holds it to the flip at the
true value, for several true values and flow steps.

## The native executables

The tests run on the JVM; the release ships the command line and the window as GraalVM native images, which reach what
native-image cannot see (the JDK's imaging, AWT, whose libraries call back into Java through JNI; reflection; resources)
only through their reachability metadata, the command line's in
`plymeld-cli/src/main/resources/META-INF/native-image/com.plymeld/plymeld-cli`. `tools/native-smoke.sh` runs every
command on small jobs from `test-models/` and holds each to its exit status and to what proves its work ran: a file
written, a picture that decodes, a line of text (`render` in each of its views, color modes, marks, sheet, comparison,
PNG and SVG; every calibration plate, its readings and values; the printer commands against a saved answer, or refused
at a host that does not exist; `init`, `updates --check` and `update` at their refusals without a terminal or a feed).

- `tools/native-smoke.sh check <executable> [--window <window executable>]` fails when a case fails. CI runs it on
  every pull request: the "Native command line" job with the native command line it builds on Linux, and the "Native
  command line and window on Windows" job with the command line and the window built as the release builds them; the
  release runs it on every executable it packages, on Linux and on Windows, before the draft release is created. The
  config is named by an unquoted glob, and on Windows also by one in the folder's own separators, as cmd and
  PowerShell pass it: an executable whose runtime expanded wildcards (native-image links the C runtime's expansion
  into a Windows executable unless built with `-H:-EnableWildcardExpansion`) fails every case that reads it. With `--window`, the window's
  executable is held to what an install that starts only the window (the AppImage) runs: `--version`, a command,
  `--help`, and `update` through the command line beside it, an unknown argument refused, and its own `--icons`; each
  stopped after two minutes, so a window that opens fails the case. Run it on the package folder (the window's
  executable with the command line beside it), as the release does. On Linux it also runs `render` with the command
  line from copies of its folder without `lib/`, one writable (the command line makes `lib/` there) and one read-only
  (it takes a folder in plymeld's cache as java.home instead): the JDK's fonts find no configuration without that
  folder, and an install can lack it (DECISIONS 72).
- `tools/native-smoke.sh trace` runs the same cases on the JVM under GraalVM's tracing agent (`GRAALVM_HOME`, after
  `./gradlew :plymeld-cli:installDist`), merging what they reach into the command line's metadata. It runs on Linux and
  on Windows (under Git's bash, from a Windows checkout): each platform's imaging reaches JNI members the other's does
  not, and the metadata holds both. A change that reaches something new (a library, a drawing path, a protocol) traces
  again on both and commits the metadata's diff with it; the Windows CI job fails where only Windows reaches it.
- `NativeSmokeCoverageTest` holds the script to the command tree: a command or subcommand added without a case fails the
  build, unless the script's not-yet ledger (`not_yet "<command>" "<reason>"`) says why it cannot run there; and it
  holds the window's cases to `--version`, a command, `--help`, and a refused argument, and the cases of an install
  without `lib/` to both of theirs.

### The profile-guided build (an experiment)

`PLYMELD_PGO=1 tools/build-native.sh` (and `tools/build-native.cmd` on Windows) builds the command line with GraalVM's
profile-guided optimization, which Oracle GraalVM has and GraalVM Community does not. The release does not use it
(DECISIONS 78); without the variable the build is the release's, unchanged. It builds an instrumented executable
(`native-image --pgo-instrument`, in `plymeld-cli/build/native-pgo/instrumented`, or `%OUT%-pgo` on Windows), runs
`tools/pgo-train.sh` with it (slices of the 3DBenchy, the overhang coupon with support, and the hole block with fuzzy
skin and with ironing, a plan of the hole block, the flow calibration plate; each job writes its own profile), and
builds the executable from those profiles (`--pgo=<the files>`). The profiles are made by every build and are not
committed. On Windows the training run needs Git for Windows' bash (`PLYMELD_BASH` names another).

- `tools/regress.sh compare <a> <b> [dir]` slices the regression cases with two given executables and holds them to the
  same g-code, as `check` does; it runs under Git's bash on Windows too.
- `tools/bench-native.sh <name>=<executable> <name>=<executable> [runs] [dir]` times two builds on the same jobs (slices
  of the 3DBenchy, the coupon, and the test plate, which no training job reads; plans of the 3DBenchy and the test plate,
  with no time limit on the search, so both search as far), each run a process of its own, the two taking turns. It
  prints the median wall and CPU time and the largest peak resident memory of each as a Markdown table, and fails when
  the two wrote different files. On Linux it needs GNU time; on Windows PowerShell 7, through `tools/measure-run.ps1`.
- The "Native PGO" workflow (`.github/workflows/native-pgo.yml`) runs on a pull request labelled `native-pgo` and on a
  manual run, not on every pull request: on Linux and on Windows it builds the command line as the release does and
  with profile-guided optimization, runs `regress.sh compare` on the two and `native-smoke.sh check` on the second,
  and `bench-native.sh` with three runs each; the build times and the table go to the run's summary.
