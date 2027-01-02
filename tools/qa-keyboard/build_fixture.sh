#!/usr/bin/env bash
# Fixture only: no existing repo signing keys, no Gradle or external test deps.
set -euo pipefail
: "${ANDROID_SDK_ROOT:?}" "${QA_FIXTURE_BUILD:?}"
src="$(cd "$(dirname "$0")/fixture" && pwd)"
out="$QA_FIXTURE_BUILD"
sdk="$ANDROID_SDK_ROOT"
android="$sdk/platforms/android-35/android.jar"
bt="$sdk/build-tools/35.0.0"
mkdir -p "$out/classes" "$out/dex"
test -f "$android" && test -x "$bt/aapt2" && test -x "$bt/d8"
javac -source 8 -target 8 -classpath "$android" -d "$out/classes" "$src/"*.java
mapfile -t classes < <(find "$out/classes" -type f -name '*.class' | sort)
test "${#classes[@]}" -gt 0
"$bt/d8" --min-api 35 --lib "$android" --output "$out/dex" "${classes[@]}"
"$bt/aapt2" link --manifest "$src/AndroidManifest.xml" -I "$android" -o "$out/unsigned.apk"
zip -q -j "$out/unsigned.apk" "$out/dex/classes.dex"
"$bt/zipalign" -p 4 "$out/unsigned.apk" "$out/aligned.apk"
# Fresh isolated disposable test key; not the keyboard's existing signing key.
keytool -genkeypair -keystore "$out/fixture.jks" -storepass disposablefixture -keypass disposablefixture \
  -alias fixture -keyalg RSA -keysize 2048 -validity 2 -dname 'CN=Synthetic QA fixture' >/dev/null 2>&1
"$bt/apksigner" sign --ks "$out/fixture.jks" --ks-pass pass:disposablefixture \
  --key-pass pass:disposablefixture --out "$out/fixture.apk" "$out/aligned.apk"
"$bt/apksigner" verify "$out/fixture.apk"
"$bt/aapt" dump badging "$out/fixture.apk" | grep -F "package: name='com.ghost.keyboardlab.synthetic'" >/dev/null
sha256sum "$out/fixture.apk"
