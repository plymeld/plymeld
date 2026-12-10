#!/usr/bin/env bash
# The training run of a profile-guided native build (PLYMELD_PGO=1 in tools/build-native.sh and tools/build-native.cmd,
# DECISIONS 78): an instrumented plymeld executable (native-image --pgo-instrument) runs each job below, each writing
# what it ran into a profile of its own, and the optimized build reads them all (native-image --pgo=<the files>).
# Repository files only: the models in test-models/, the sample config, the regression cases' plans (tools/regress/).
#
# What the jobs cover:
#   slice-benchy      the 3DBenchy from its plan: the mesh cut, the geometry kernel (snap rounding, booleans, offsets, the
#                     thin areas' triangulation), walls, beads, fills, travel, the g-code writer, and the pre-print check
#                     with its pictures of plastic laid twice
#   slice-coupon      the overhang and bridge coupon with support, from its plan: support, bridges, overhangs
#   slice-fuzzy       the hole block with fuzzy skin, from its plan: a side technique, holes
#   slice-ironing     the hole block with ironing and no plan: the decisions a slice makes itself (pose, layers, seams,
#                     cooling), ironing
#   plan-holeblock    the hole block's plan: the pose and technique search
#   calibrate-flow    the flow calibration plate: a plate built from its own geometry
# The test plate is in none of them: tools/bench-native.sh times it, to show what a model the profile never saw gains.
#
# usage: tools/pgo-train.sh <instrumented plymeld executable> <profile dir>
#   writes <profile dir>/<job>.iprof for each job, the jobs' files in <profile dir>/work; exits 1 when a job fails, with
#   the end of its output
set -uo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
[ $# -eq 2 ] || { echo "usage: $0 <instrumented plymeld executable> <profile dir>" >&2; exit 2; }
# paths handed to the executable in the platform's own form (under Git's bash on Windows, /d/... as D:/...)
if command -v cygpath > /dev/null 2>&1; then
  p() { cygpath -m "$1"; }; export MSYS2_ARG_CONV_EXCL='*'
  exe="$(cygpath -u "$1")"; dir="$(cygpath -u "$2")"
else
  p() { printf '%s' "$1"; }
  exe="$1"; dir="$2"
fi
[ -x "$exe" ] || { echo "pgo-train: $exe is not an executable" >&2; exit 2; }
work="$dir/work"
mkdir -p "$work"
models="$(p "$here/test-models")"
plans="$(p "$here/tools/regress")"
# the sample config, named by one glob the executable expands itself
cf=(-cf "$(p "$here/test-models/config")/0*.toml")
W="$(p "$work")"
# plymeld's own folders (config, state, cache) for these runs alone, never the user's
export PLYMELD_HOME="$W/home"
failed=0

# job NAME ARGS...: the instrumented executable run with ARGS, its profile written to <profile dir>/NAME.iprof
job() {
  local name="$1"; shift
  local t0=$SECONDS
  if "$exe" "-XX:ProfilesDumpFile=$(p "$dir/$name.iprof")" "$@" > "$work/$name.log" 2>&1 && [ -s "$dir/$name.iprof" ]; then
    echo "trained  $name ($((SECONDS - t0)) s)"
  else
    echo "pgo-train: $name failed, or wrote no profile; the end of its output:" >&2
    tail -n 20 "$work/$name.log" >&2
    failed=1
  fi
}

t0=$SECONDS
job slice-benchy slice "${cf[@]}" -cf "$plans/benchy.plan.toml" -m "$models/3DBenchy.stl" -o "$W/benchy.gcode"
job slice-coupon slice "${cf[@]}" -cf "$plans/coupon_supp.plan.toml" -cv plan.support.enabled=true \
  -m "$models/overhang_bridge_coupon.stl" -o "$W/coupon.gcode"
job slice-fuzzy slice "${cf[@]}" -cf "$plans/hole_fuzzy.plan.toml" -cv plan.faces.side.technique=fuzzy_skin \
  -m "$models/holeblock.stl" -o "$W/fuzzy.gcode"
job slice-ironing slice "${cf[@]}" -cv plan.faces.flat_top.technique=ironing -m "$models/holeblock.stl" -o "$W/ironing.gcode"
# (the search's time limit out of reach: an instrumented executable is slower, and the search should run to its end)
job plan-holeblock plan "${cf[@]}" -cv "method.search.time.max=3600 s" -m "$models/holeblock.stl" -o "$W/holeblock.plan.toml"
job calibrate-flow calibrate flow "${cf[@]}" -o "$W/flow.gcode"
[ $failed = 0 ] || exit 1
echo "training: $((SECONDS - t0)) s"
