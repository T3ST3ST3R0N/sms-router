#!/usr/bin/env bash
# Only Android SDK and system tools run here. Never trace commands with secrets.
set -euo pipefail
umask 077
apk=$1 tag=$2 previous=$3 fingerprint=$4 out=$5
fail() { echo "Signing refused: $1" >&2; exit 1; }
export PATH="$ANDROID_HOME/build-tools/36.0.0:$PATH"
badging=$(aapt2 dump badging "$apk")
name=$(sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" <<< "$badging")
code=$(sed -n "s/^package: .*versionCode='\([0-9]*\)'.*/\1/p" <<< "$badging")
[[ $name =~ ^(0|[1-9][0-9]{0,8})(\.(0|[1-9][0-9]{0,8})){2}$ && $tag == "v$name" ]] ||
    fail "tag must match APK versionName v$name"
[[ $previous =~ ^(0|[1-9][0-9]{0,9})$ && $code =~ ^[1-9][0-9]{0,9}$ && $code -gt $previous ]] ||
    fail "APK versionCode $code must exceed previous versionCode $previous"
[[ -f $fingerprint ]] || fail "missing public certificate fingerprint"
expected=$(<"$fingerprint")
[[ $expected =~ ^[a-f0-9]{64}$ ]] || fail "invalid public certificate fingerprint"
[[ -n ${KEYSTORE_BASE64:-} && -n ${STORE_PASSWORD:-} ]] || fail "missing environment secrets"
dir=$(mktemp -d "$RUNNER_TEMP/sign.XXXXXXXX")
trap 'rm -rf "$dir"' EXIT
printf '%s' "$KEYSTORE_BASE64" | base64 --decode > "$dir/key.p12"
unset KEYSTORE_BASE64
actual=$(keytool -exportcert -alias router -keystore "$dir/key.p12" -storepass:env STORE_PASSWORD |
    sha256sum | cut -d' ' -f1)
[[ $actual == "$expected" ]] || fail "unexpected signing certificate"
apksigner sign --ks "$dir/key.p12" --ks-key-alias router --ks-pass env:STORE_PASSWORD \
    --v4-signing-enabled false --out "$dir/sms-router.apk" "$apk"
unlink "$dir/key.p12"
unset STORE_PASSWORD
verified=$(apksigner verify --print-certs "$dir/sms-router.apk")
[[ $(awk '/^Signer #[0-9]+ certificate SHA-256 digest:/ {print $NF}' <<< "$verified") == "$expected" ]] ||
    fail "signed APK has unexpected certificate"
(cd "$dir" && sha256sum sms-router.apk > sms-router.apk.sha256)
mkdir -p "$out"
mv "$dir/sms-router.apk" "$dir/sms-router.apk.sha256" "$out/"
