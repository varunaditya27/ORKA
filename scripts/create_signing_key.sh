#!/usr/bin/env bash
# Makes the key that signs ORKA's releases and gives it to GitHub Actions. Run it once.
#
# Android only installs an update signed with the same key as the app it replaces. If the key is lost,
# the app has to be removed first, and its tasks go with it. So keep the two files this makes safe.
set -euo pipefail

KEY_DIR="${ORKA_KEY_DIR:-$HOME/.orka-signing}"
KEY="$KEY_DIR/orka.p12"
PASSWORD_FILE="$KEY_DIR/password.txt"
REPO="${ORKA_REPO:-varunaditya27/ORKA}"

fail() { echo "error: $*" >&2; exit 1; }

for tool in keytool openssl gh; do
    command -v "$tool" > /dev/null || fail "$tool is not installed. keytool comes with the JDK, gh from https://cli.github.com"
done
gh auth status > /dev/null 2>&1 || fail "sign in to GitHub first: gh auth login"

umask 077
mkdir -p "$KEY_DIR"
if [[ -f "$KEY" && -f "$PASSWORD_FILE" ]]; then
    echo "Using the key that is already in $KEY_DIR."
elif [[ -e "$KEY" || -e "$PASSWORD_FILE" ]]; then
    fail "only one of orka.p12 and password.txt is in $KEY_DIR. Restore the other from your copy."
else
    openssl rand -hex 24 > "$PASSWORD_FILE"
    keytool -genkeypair -storetype PKCS12 -keystore "$KEY" -alias orka -keyalg RSA -keysize 4096 \
        -validity 10000 -dname "CN=ORKA" -storepass:file "$PASSWORD_FILE" 2> /dev/null
    echo "Made a new key in $KEY_DIR."
fi

base64 < "$KEY" | tr -d '\n' | gh secret set ORKA_KEYSTORE_BASE64 --repo "$REPO"
tr -d '\n' < "$PASSWORD_FILE" | gh secret set ORKA_KEYSTORE_PASSWORD --repo "$REPO"

echo
echo "GitHub can now sign releases. Copy $KEY_DIR somewhere safe, and never commit it."
echo "To publish now: open the repository's Actions tab, choose the last Android run, and re-run all jobs."
