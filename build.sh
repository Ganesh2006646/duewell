#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK path}"
: "${ECJ_JAR:?Set ECJ_JAR to the Eclipse compiler JAR}"
: "${APK_KEYSTORE:?Set APK_KEYSTORE to a keystore path}"
: "${APK_KEY_ALIAS:?Set APK_KEY_ALIAS}"
: "${APK_STORE_PASS:?Set APK_STORE_PASS}"
export APK_KEY_PASS="${APK_KEY_PASS:-$APK_STORE_PASS}"
sdk="$ANDROID_HOME/platforms/android-35/android.jar"
tools="$ANDROID_HOME/build-tools/35.0.0"
out="$PWD/build"
mkdir -p "$out"
rm -rf "$out/classes" "$out/dex"
mkdir -p "$out/classes" "$out/dex" "$out/generated/app/duewell/ledger"
rm -f "$out"/{resources.zip,base.apk,unaligned.apk,aligned.apk,classes.jar,Duewell.apk}
python3 - "$out/generated/app/duewell/ledger/Config.java" <<'PY'
import json, os, sys
from urllib.parse import urlsplit
url = os.getenv("DUEWELL_URL", "").rstrip("/")
share = os.getenv("SHARE_BUILD", "0") == "1"
if url and (urlsplit(url).scheme != "https" or not urlsplit(url).hostname):
    sys.exit("DUEWELL_URL must use HTTPS")
open(sys.argv[1], "w").write(
    "package app.duewell.ledger; final class Config { static final String URL = "
    + json.dumps(url) + "; static final boolean LISTENER_ENABLED = "
    + ("false" if share else "true") + "; }"
)
PY
manifest="android/AndroidManifest.xml"
out_apk="$out/Duewell.apk"
if [[ "${SHARE_BUILD:-0}" == "1" ]]; then
  manifest="android/AndroidManifest.share.xml"
  out_apk="$out/Duewell-Share.apk"
fi
"$tools/aapt2" compile --dir android/res -o "$out/resources.zip"
"$tools/aapt2" link -I "$sdk" --manifest "$manifest" --java "$out/generated" --version-code 8 --version-name 0.8.0 -o "$out/base.apk" "$out/resources.zip"
java -jar "$ECJ_JAR" -proc:none -source 1.8 -target 1.8 -classpath "$sdk" -d "$out/classes" android/src/*.java "$out/generated/app/duewell/ledger/"*.java
python3 - "$out" <<'PY'
import pathlib, sys, zipfile
d = pathlib.Path(sys.argv[1])
with zipfile.ZipFile(d / "classes.jar", "w") as z:
    for p in (d / "classes").rglob("*.class"):
        z.write(p,p.relative_to(d / "classes"))
PY
"$tools/d8" --lib "$sdk" --min-api 26 --output "$out/dex" "$out/classes.jar"
cp "$out/base.apk" "$out/unaligned.apk"
(cd "$out/dex" && zip -q "$out/unaligned.apk" classes.dex)
"$tools/zipalign" -p -f 4 "$out/unaligned.apk" "$out/aligned.apk"
"$tools/apksigner" sign --ks "$APK_KEYSTORE" --ks-key-alias "$APK_KEY_ALIAS" --ks-pass env:APK_STORE_PASS --key-pass env:APK_KEY_PASS --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --min-sdk-version 26 --out "$out_apk" "$out/aligned.apk"
"$tools/apksigner" verify --verbose --print-certs "$out_apk"
