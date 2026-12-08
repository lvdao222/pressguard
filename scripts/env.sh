#!/usr/bin/env bash
# Shared build environment resolution. Source this file from build scripts.

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT="$ROOT/build"

SDK="${POWERGUARD_SDK:-${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}}"

if [ -z "$SDK" ]; then
  for candidate in \
    "$HOME/Android/Sdk" \
    "$HOME/Library/Android/sdk" \
    "/usr/local/lib/android/sdk" \
    "/opt/android-sdk"; do
    if [ -f "$candidate/android.jar" ] \
        || [ -d "$candidate/platforms/android-33" ]; then
      SDK="$candidate"
      break
    fi
  done
fi

if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
  echo "Android SDK not found." >&2
  echo "Set POWERGUARD_SDK, ANDROID_HOME, or ANDROID_SDK_ROOT." >&2
  exit 1
fi

# Two layouts are supported:
#   1. Standard SDK: $SDK/platforms/android-33 + $SDK/build-tools/<ver>
#   2. Flat platform dir: $SDK/{android.jar,aapt2,d8,...} (legacy CI image)
PLATFORM="$SDK/platforms/android-33"
if [ -f "$PLATFORM/android.jar" ]; then
  ANDROID_JAR="$PLATFORM/android.jar"
else
  PLATFORM="$SDK"
  ANDROID_JAR="$SDK/android.jar"
fi

if [ ! -f "$ANDROID_JAR" ]; then
  echo "android.jar for API 33 not found under $SDK" >&2
  exit 1
fi

find_tool() {
  name="$1"
  if [ -x "$PLATFORM/$name" ]; then
    echo "$PLATFORM/$name"
    return 0
  fi
  if [ -d "$SDK/build-tools" ]; then
    for d in $(ls -1d "$SDK"/build-tools/* 2>/dev/null | sort -V -r); do
      if [ -x "$d/$name" ]; then
        echo "$d/$name"
        return 0
      fi
    done
  fi
  command -v "$name" 2>/dev/null || true
}

AAPT2="$(find_tool aapt2)"
D8="$(find_tool d8)"
ZIPALIGN="$(find_tool zipalign)"
APKSIGNER="$(find_tool apksigner)"

for tool in AAPT2 D8 ZIPALIGN APKSIGNER; do
  eval "value=\$$tool"
  if [ -z "$value" ]; then
    echo "$tool not found. Install Android build-tools 33.x." >&2
    exit 1
  fi
done

LAMBDA_STUBS=""
for candidate in \
  "$(dirname "$ANDROID_JAR")/core-lambda-stubs.jar" \
  "$SDK/core-lambda-stubs.jar"; do
  if [ -f "$candidate" ]; then
    LAMBDA_STUBS="$candidate"
    break
  fi
done
if [ -z "$LAMBDA_STUBS" ] && [ -d "$SDK/build-tools" ]; then
  LAMBDA_STUBS="$(find "$SDK/build-tools" -name core-lambda-stubs.jar 2>/dev/null | head -1)"
fi
if [ -z "$LAMBDA_STUBS" ]; then
  echo "core-lambda-stubs.jar not found under $SDK" >&2
  exit 1
fi

BOOTCLASSPATH="$ANDROID_JAR:$LAMBDA_STUBS"
