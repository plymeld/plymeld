#!/usr/bin/env bash
# Times two builds of the plymeld command line against each other on the same jobs from the repository's models (a
# native build as the release makes it, and one with profile-guided optimization: DECISIONS 78), and holds them to the
# same output. Every run is a process of its own; the two executables take turns, run by run. For each job it prints
# the median wall time, the median CPU time (user and system), and the largest peak resident memory of the runs, as a
# Markdown table, and fails when the two executables' files differ.
#
#   slice-benchy      the 3DBenchy from its regression plan (tools/regress/)
#   slice-coupon      the overhang and bridge coupon with support, from its plan
#   slice-testplate   the test plate from its plan
#   plan-benchy       the 3DBenchy's plan: the pose and technique search
#   plan-testplate    the test plate's plan
# (tools/pgo-train.sh's training run slices the first two and plans another model; the test plate is in none of its jobs)
#
# usage: tools/bench-native.sh <name>=<executable> <name>=<executable> [runs] [dir]
#   runs: how many times each executable runs each job (default 5); dir: the runs' files (default: a new temporary
#   directory). On Linux it needs GNU time (/usr/bin/time); under Git's bash on Windows, PowerShell 7 (pwsh), which
#   runs tools/measure-run.ps1.
set -uo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
usage() { echo "usage: $0 <name>=<executable> <name>=<executable> [runs] [dir]" >&2; exit 2; }
[ $# -ge 2 ] && [ $# -le 4 ] || usage
win=""
if command -v cygpath > /dev/null 2>&1; then win=1; p() { cygpath -m "$1"; }; export MSYS2_ARG_CONV_EXCL='*'; else p() { printf '%s' "$1"; }; fi
names=("${1%%=*}" "${2%%=*}"); exes=("${1#*=}" "${2#*=}")
for e in "${exes[@]}"; do [ -x "$e" ] || { echo "bench-native: $e is not an executable" >&2; exit 2; }; done
runs="${3:-5}"
if [ $# -ge 4 ]; then work="$4"; mkdir -p "$work"; else work="$(mktemp -d)"; fi
work="$(cd "$work" && pwd)"
if [ -z "$win" ] && ! /usr/bin/time --version > /dev/null 2>&1; then echo "bench-native: needs GNU time (/usr/bin/time)" >&2; exit 2; fi

models="$(p "$here/test-models")"
plans="$(p "$here/tools/regress")"
cf=(-cf "$(p "$here/test-models/config")/0*.toml")
# plymeld's own folders for these runs alone, never the user's
export PLYMELD_HOME="$(p "$work")/home"

jobs=(slice-benchy slice-coupon slice-testplate plan-benchy plan-testplate)
# job JOB: sets file (the job's output file) and argv (its arguments, the output file's path appended as -o)
job() {
  case "$1" in
    slice-benchy) file=benchy.gcode; argv=(slice "${cf[@]}" -cf "$plans/benchy.plan.toml" -m "$models/3DBenchy.stl") ;;
    slice-coupon) file=coupon.gcode
      argv=(slice "${cf[@]}" -cf "$plans/coupon_supp.plan.toml" -cv plan.support.enabled=true -m "$models/overhang_bridge_coupon.stl") ;;
    slice-testplate) file=testplate.gcode; argv=(slice "${cf[@]}" -cf "$plans/testplate.plan.toml" -m "$models/testplate.stl") ;;
    # the search's time limit out of reach, so both executables search as far and their plans can be compared
    plan-benchy) file=benchy.plan.toml; argv=(plan "${cf[@]}" -cv "method.search.time.max=3600 s" -m "$models/3DBenchy.stl") ;;
    plan-testplate) file=testplate.plan.toml; argv=(plan "${cf[@]}" -cv "method.search.time.max=3600 s" -m "$models/testplate.stl") ;;
  esac
}

# measure RESULT EXE ARGS...: one run; RESULT gets "<wall s> <cpu s> <peak resident KB> <exit status>"
measure() {
  local result="$1" exe="$2"; shift 2
  if [ -n "$win" ]; then
    printf '%s\n' "$(p "$exe")" "$@" > "$result.cmd"
    pwsh -NoProfile -ExecutionPolicy Bypass -File "$(p "$here/tools/measure-run.ps1")" "$(p "$result")" "$(p "$result.cmd")" > "$result.log" 2>&1
  else
    local t0 t1 code=0
    t0=$(date +%s%N)
    /usr/bin/time -f '%U %S %M %x' -o "$result.time" "$exe" "$@" > "$result.log" 2>&1 || code=$?
    t1=$(date +%s%N)
    local u s m x
    read -r u s m x < <(tail -n 1 "$result.time")
    awk -v w="$(( (t1 - t0) / 1000000 ))" -v u="$u" -v s="$s" -v m="$m" -v x="$code" 'BEGIN { printf "%.3f %.2f %d %d\n", w / 1000, u + s, m, x }' > "$result"
  fi
}
# median of the numbers on standard input
median() { sort -g | awk '{ v[NR] = $1 } END { if (NR % 2) print v[(NR + 1) / 2]; else printf "%.3f\n", (v[NR / 2] + v[NR / 2 + 1]) / 2 }'; }

failed=0
table=()
for job in "${jobs[@]}"; do
  job "$job"
  for i in 0 1; do mkdir -p "$work/${names[$i]}/$job"; done
  for ((r = 1; r <= runs; r++)); do
    for i in 0 1; do
      d="$work/${names[$i]}/$job"
      measure "$d/run$r" "${exes[$i]}" "${argv[@]}" -o "$(p "$d/$file")"
      read -r w c m x < "$d/run$r" || { w=0; c=0; m=0; x=255; }
      x="${x%$'\r'}"
      echo "${names[$i]} $job run $r: exit $x, wall $w s, cpu $c s, peak resident $((m / 1024)) MB" >&2
      [ "$x" = 0 ] || { echo "bench-native: ${names[$i]} $job failed; the end of its output:" >&2; tail -n 20 "$d/run$r.log" >&2; failed=1; }
    done
  done
  cells=()
  for i in 0 1; do
    d="$work/${names[$i]}/$job"
    wm[$i]="$(for ((r = 1; r <= runs; r++)); do cut -d' ' -f1 "$d/run$r"; done | median)"
    cm[$i]="$(for ((r = 1; r <= runs; r++)); do cut -d' ' -f2 "$d/run$r"; done | median)"
    mm[$i]="$(for ((r = 1; r <= runs; r++)); do cut -d' ' -f3 "$d/run$r"; done | sort -g | tail -n 1)"
  done
  if cmp -s "$work/${names[0]}/$job/$file" "$work/${names[1]}/$job/$file"; then same=yes; else same=NO; failed=1; fi
  table+=("$(awk -v j="$job" -v w0="${wm[0]}" -v w1="${wm[1]}" -v c0="${cm[0]}" -v c1="${cm[1]}" -v m0="${mm[0]}" -v m1="${mm[1]}" -v s="$same" \
    'BEGIN { printf "| %s | %.2f s | %.2f s | %.2fx | %.1f s | %.1f s | %.0f MB | %.0f MB | %s |\n", j, w0, w1, (w1 > 0 ? w0 / w1 : 0), c0, c1, m0 / 1024, m1 / 1024, s }')")
done

echo
echo "${names[0]} against ${names[1]}: median of $runs runs each (wall and CPU), largest peak resident memory; $(uname -s), $(nproc) processors"
echo
echo "| job | ${names[0]} wall | ${names[1]} wall | speed-up | ${names[0]} CPU | ${names[1]} CPU | ${names[0]} peak | ${names[1]} peak | same output |"
echo "|---|---|---|---|---|---|---|---|---|"
printf '%s\n' "${table[@]}"
[ $failed = 0 ] || { echo "bench-native: a run failed or the outputs differ; the runs' files are in $work" >&2; exit 1; }
