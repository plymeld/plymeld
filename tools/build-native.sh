#!/usr/bin/env bash
# Builds the fast-starting plymeld binary with GraalVM native-image.
# Input: the CLI's installDist jars (run `./gradlew :plymeld-cli:installDist` first).
# Output: plymeld-cli/build/native/plymeld, and on Linux the release's command-line download beside that folder,
# plymeld-cli/build/plymeld-linux-<arch>.tar.gz (a plymeld/ folder: the executable, any library native-image put beside
# it, and its lib/ folder; made here so the executable keeps its mode, which a Windows tar would not; tools/package-velopack.cmd copies it).
# Needs GRAALVM_HOME: a GraalVM for JDK 21 with native-image.
# The reachability metadata the image needs (the JDK's imaging reaches back into Java through JNI, among others) is in
# the CLI's jar (plymeld-cli/src/main/resources/META-INF/native-image), where native-image finds it; tools/native-smoke.sh
# traces it, and checks the built executable with every command.
#
# PLYMELD_PGO=1 makes a profile-guided build instead, an experiment the release does not use (DECISIONS 78; it needs
# Oracle GraalVM, which has profile-guided optimization, not GraalVM Community): an instrumented executable is built
# first (plymeld-cli/build/native-pgo/instrumented, native-image --pgo-instrument), runs the training workload of
# tools/pgo-train.sh into plymeld-cli/build/native-pgo/profiles, and the executable above is built from those profiles
# (--pgo). Two builds and a training run where there is one build; the time of each is printed. Without PLYMELD_PGO the
# build is the release's, unchanged.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
graal="${GRAALVM_HOME:?set GRAALVM_HOME to a GraalVM for JDK 21 with native-image}"
lib="$here/plymeld-cli/build/install/plymeld/lib"
[ -d "$lib" ] || { echo "no $lib - run ./gradlew :plymeld-cli:installDist first" >&2; exit 1; }
cp="$(ls "$lib"/*.jar | tr '\n' ':')"; cp="${cp%:}"
out="$here/plymeld-cli/build/native"

# build DIR [OPTIONS...]: the command line as DIR/plymeld, with the release's options and any further OPTIONS
build() {
  local dir="$1"; shift
  mkdir -p "$dir"
  "$graal/bin/native-image" --no-fallback -O2 -H:+ReportExceptionStackTraces -H:IncludeResources="config/.*\\.toml|plymeld-version\\.txt|plymeld-update-feed\\.txt" \
    --initialize-at-build-time=org.slf4j,org.apache.sshd.common.file.root.RootedFileSystemProvider \
    -cp "$cp" plymeld.cli.MainKt -o "$dir/plymeld" "$@"
  # the executable's own folder is its java.home (JavaHome.kt): the JDK's fonts look in its lib/ for a font configuration
  # (fontconfig.bfc, which a JDK ships where it has one, as on Windows), and ask the system's fontconfig only when lib/ is
  # there; so lib/ goes beside the executable, with the JDK's file where there is one (on Linux it is empty, and the
  # command line makes it, or uses one in plymeld's cache, where an install lacks it)
  mkdir -p "$dir/lib"
  if [ -f "$graal/lib/fontconfig.bfc" ]; then cp "$graal/lib/fontconfig.bfc" "$dir/lib/"; fi
}

if [ "${PLYMELD_PGO:-}" = 1 ]; then
  pgo="$here/plymeld-cli/build/native-pgo"
  rm -rf "$pgo"
  t0=$SECONDS
  build "$pgo/instrumented" --pgo-instrument "$@"
  t1=$SECONDS
  "$here/tools/pgo-train.sh" "$pgo/instrumented/plymeld" "$pgo/profiles"
  t2=$SECONDS
  profiles="$(ls "$pgo/profiles"/*.iprof | tr '\n' ',')"; profiles="${profiles%,}"
  build "$out" "--pgo=$profiles" "$@"
  echo "PGO build: instrumented build $((t1 - t0)) s, training $((t2 - t1)) s, optimized build $((SECONDS - t2)) s, in all $((SECONDS - t0)) s"
else
  build "$out" "$@"
fi
if [ "$(uname -s)" = Linux ]; then
  case "$(uname -m)" in x86_64) arch=x64 ;; aarch64) arch=arm64 ;; *) arch="$(uname -m)" ;; esac
  tarball="$here/plymeld-cli/build/plymeld-linux-$arch.tar.gz"
  tar -czf "$tarball" -C "$here/plymeld-cli/build" --exclude='*.txt' --transform 's,^native,plymeld,' native
  echo "command-line download: $tarball"
fi
