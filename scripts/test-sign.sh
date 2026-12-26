#!/usr/bin/env bash
set -euo pipefail
umask 077
dir=$(mktemp -d "$RUNNER_TEMP/test-sign.XXXXXXXX")
trap 'rm -rf "$dir"' EXIT
apk=app/build/outputs/apk/release/app-release-unsigned.apk
export PATH="$ANDROID_HOME/build-tools/36.0.0:$PATH"
test -x scripts/sign.sh || { echo "Missing scripts/sign.sh" >&2; exit 1; }
export STORE_PASSWORD
STORE_PASSWORD=$(openssl rand -hex 24)
keytool -genkeypair -storetype PKCS12 -keystore "$dir/test.p12" -storepass:env STORE_PASSWORD \
    -alias router -keyalg RSA -keysize 3072 -dname CN=Test -validity 2
export KEYSTORE_BASE64
KEYSTORE_BASE64=$(base64 -w0 "$dir/test.p12")
keytool -exportcert -alias router -keystore "$dir/test.p12" -storepass:env STORE_PASSWORD |
    sha256sum | cut -d' ' -f1 > "$dir/expected"
printf '%064d\n' 0 > "$dir/wrong"
badging=$(aapt2 dump badging "$apk")
tag=v$(sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" <<< "$badging")
code=$(sed -n "s/^package: .*versionCode='\([0-9]*\)'.*/\1/p" <<< "$badging")
refuse() {
    local reason=$1
    shift
    if scripts/sign.sh "$apk" "$@" "$dir/out" 2>"$dir/error"; then
        echo "Expected refusal for $reason" >&2
        exit 1
    fi
    grep -q "$reason" "$dir/error"
    test ! -e "$dir/out/sms-router.apk"
}
refuse versionName v0.0.0 "$code" "$dir/expected"
refuse versionCode "$tag" "$code" "$dir/expected"
refuse versionCode "$tag" "$((code+1))" "$dir/expected"
refuse certificate "$tag" 0 "$dir/wrong"
scripts/sign.sh "$apk" "$tag" "$((code-1))" "$dir/expected" "$dir/out"
unset STORE_PASSWORD KEYSTORE_BASE64
cd "$dir/out"
apksigner verify sms-router.apk
sha256sum --check sms-router.apk.sha256
