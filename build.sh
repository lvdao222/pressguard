#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=scripts/env.sh
. "$ROOT/scripts/env.sh"

rm -rf "$OUT/classes" "$OUT/dex"
mkdir -p "$OUT/classes" "$OUT/dex" "$ROOT/bin"

mapfile -t SOURCES < <(find "$ROOT/app/src" -name '*.java' | sort)
echo "sources: ${#SOURCES[@]}"

javac -source 8 -target 8 -encoding UTF-8 \
  -bootclasspath "$BOOTCLASSPATH" \
  -d "$OUT/classes" \
  "${SOURCES[@]}"

find "$OUT/classes" -name '*.class' -print0 \
  | xargs -0 "$D8" --lib "$ANDROID_JAR" --min-api 29 --output "$OUT/dex"

ls -l "$OUT/dex/classes.dex"
cp -f "$OUT/dex/classes.dex" "$ROOT/bin/classes.dex"
echo "BUILD_OK"
