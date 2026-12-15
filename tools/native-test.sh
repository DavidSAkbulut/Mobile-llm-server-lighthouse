#!/usr/bin/env bash
# Builds the native unit tests for arm64 with the NDK and runs them on a connected phone.
# Usage: tools/native-test.sh   (environment: ADB, LH_SERIAL, ANDROID_NDK_HOME)
set -eu
export MSYS_NO_PATHCONV=1
ROOT=$(cd "$(dirname "$0")/.." && pwd)
command -v cygpath >/dev/null && ROOT=$(cygpath -m "$ROOT")
NDK=${ANDROID_NDK_HOME:-$(ls -d "${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"/ndk/* | sort | tail -1)}
CXX=$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/clang++* | grep -E 'clang\+\+(\.exe)?$' | head -1)
A=("${ADB:-adb}")
[ -n "${LH_SERIAL:-}" ] && A+=(-s "$LH_SERIAL")
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
BIN=$OUT/draft_gate_test; command -v cygpath >/dev/null && BIN=$(cygpath -m "$BIN")
CPP=$ROOT/android-app/app/src/main/cpp
"$CXX" --target=aarch64-linux-android28 -std=c++17 -O1 -Wall -Wextra -Werror -static-libstdc++ \
    -I"$CPP" "$CPP/draft_gate.cpp" "$ROOT/android-app/app/src/test/cpp/draft_gate_test.cpp" -o "$BIN"
"${A[@]}" push "$BIN" /data/local/tmp/draft_gate_test >/dev/null
"${A[@]}" shell 'chmod 755 /data/local/tmp/draft_gate_test && /data/local/tmp/draft_gate_test; s=$?; rm /data/local/tmp/draft_gate_test; exit $s'
