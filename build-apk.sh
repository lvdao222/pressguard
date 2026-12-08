#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=scripts/env.sh
. "$ROOT/scripts/env.sh"

OUT="$ROOT/build/apk"
RES="$ROOT/notifier/res"

KS="${POWERGUARD_KEYSTORE:-$ROOT/build/powerguard.keystore}"
KS_PASS="${POWERGUARD_KEYSTORE_PASS:-powerguard}"
KEY_ALIAS="${POWERGUARD_KEY_ALIAS:-powerguard}"
KEY_PASS="${POWERGUARD_KEY_PASS:-$KS_PASS}"

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/classes" "$OUT/gen"

echo "== aapt2 compile =="
if [ -d "$RES" ] && [ -n "$(find "$RES" -type f -print -quit)" ]; then
  "$AAPT2" compile --dir "$RES" -o "$OUT/res.zip"
else
  echo "no resources; skipping"
fi

echo "== aapt2 link =="
LINK_ARGS=(-I "$ANDROID_JAR" --manifest "$ROOT/notifier/AndroidManifest.xml"
  --java "$OUT/gen" -o "$OUT/unsigned.apk" --auto-add-overlay)
if [ -f "$OUT/res.zip" ]; then
  LINK_ARGS+=(-R "$OUT/res.zip")
fi
"$AAPT2" link "${LINK_ARGS[@]}"

echo "== javac =="
mapfile -t SOURCES < <(find "$ROOT/notifier/src" "$OUT/gen" -name '*.java' | sort)
javac -source 8 -target 8 -encoding UTF-8 \
  -bootclasspath "$BOOTCLASSPATH" \
  -d "$OUT/classes" "${SOURCES[@]}"

echo "== d8 =="
find "$OUT/classes" -name '*.class' -print0 \
  | xargs -0 "$D8" --lib "$ANDROID_JAR" --min-api 29 \
      --output "$OUT/classes"

echo "== package =="
(cd "$OUT/classes" && zip -q "$OUT/unsigned.apk" classes.dex)
"$ZIPALIGN" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

if [ ! -f "$KS" ]; then
  echo "== generating local debug keystore (do not use for public releases) =="
  keytool -genkeypair -keystore "$KS" -alias "$KEY_ALIAS" \
    -storepass "$KS_PASS" -keypass "$KEY_PASS" -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=PowerGuard Local Build" >/dev/null 2>&1
fi

"$APKSIGNER" sign --ks "$KS" --ks-pass "pass:$KS_PASS" \
  --ks-key-alias "$KEY_ALIAS" --key-pass "pass:$KEY_PASS" \
  --out "$OUT/powerguard.apk" "$OUT/aligned.apk"

"$APKSIGNER" verify "$OUT/powerguard.apk"
ls -l "$OUT/powerguard.apk"
echo "APK_OK"
