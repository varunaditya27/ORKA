#!/usr/bin/env bash
# Checks an APK before it is published: no language model inside, no internet permission, a sensible
# size, and a valid signature.
#
#   scripts/verify_apk.sh orka.apk [true|false]     the second argument: must it be signed? (default true)
set -euo pipefail

APK="${1:?usage: verify_apk.sh <apk> [signed: true|false]}"
MUST_BE_SIGNED="${2:-true}"
MAX_MB=120

fail() { echo "error: $*" >&2; exit 1; }

[[ -f "$APK" ]] || fail "no file at $APK"
SDK="${ANDROID_HOME:?ANDROID_HOME is not set}"
TOOLS="$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"

CONTENTS="$(unzip -Z1 "$APK")"
if MODELS="$(grep -iE '\.(litertlm|task|tflite|gguf|safetensors)$' <<< "$CONTENTS")"; then
    fail "a model is packed into the APK. It belongs on the phone (docs/RUNNING.md): $MODELS"
fi

SIZE_MB=$(( $(wc -c < "$APK") / 1024 / 1024 ))
(( SIZE_MB <= MAX_MB )) || fail "the APK is $SIZE_MB MB, more than $MAX_MB. Something large was packed into it."

PERMISSIONS="$("$TOOLS/aapt2" dump permissions "$APK")"
if grep -q 'android.permission.INTERNET' <<< "$PERMISSIONS"; then
    fail "the APK asks for the internet permission. ORKA promises not to."
fi

if [[ "$MUST_BE_SIGNED" == "true" ]]; then
    "$TOOLS/apksigner" verify "$APK" || fail "the APK is not signed properly"
fi

echo "ok: $(basename "$APK"), $SIZE_MB MB, no model inside, no internet permission, signed: $MUST_BE_SIGNED"
