#!/usr/bin/env sh
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
KOTLINC_BIN="${KOTLINC:-kotlinc}"
OUT="${TMPDIR:-/tmp}/epg-completer-core-test.jar"
"$KOTLINC_BIN" \
  "$ROOT/app/src/main/java/com/epgcompleter/core/EpgEngine.kt" \
  "$ROOT/tools/CoreSmokeTest.kt" \
  -include-runtime -d "$OUT"
java -jar "$OUT"
