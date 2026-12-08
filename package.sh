#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
STAGE="$ROOT/build/module"
ZIP="$ROOT/build/powerguard.zip"

rm -rf "$STAGE"
mkdir -p "$STAGE/bin" "$STAGE/app"

cp "$ROOT/module.prop" "$STAGE/"
cp "$ROOT/service.sh" "$STAGE/"
cp "$ROOT/post-fs-data.sh" "$STAGE/"
cp "$ROOT/uninstall.sh" "$STAGE/"
cp "$ROOT/action.sh" "$STAGE/"
cp "$ROOT/config.conf" "$STAGE/"
cp "$ROOT/README.md" "$STAGE/"
for f in LICENSE CHANGELOG.md; do
  [ -f "$ROOT/$f" ] && cp "$ROOT/$f" "$STAGE/"
done
cp "$ROOT/bin/classes.dex" "$STAGE/bin/classes.dex"
cp "$ROOT/build/apk/powerguard.apk" "$STAGE/app/PowerGuard.apk"

chmod 0755 "$STAGE/service.sh" "$STAGE/post-fs-data.sh" \
  "$STAGE/uninstall.sh" "$STAGE/action.sh"

rm -f "$ZIP"
(cd "$STAGE" && zip -q -r "$ZIP" . -x '.*')
echo "PACKED $ZIP"
unzip -l "$ZIP"
