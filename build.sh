#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
BASE="$PWD"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$BASE/.toolchain/sdk}}"
BT="${BUILD_TOOLS_DIR:-$SDK/build-tools/35.0.1}"
[[ -x "$BT/aapt2" ]] || BT="$SDK/android-15"
JAR="$SDK/platforms/android-35/android.jar"
[[ -f "$JAR" ]] || JAR="$SDK/android-35/android.jar"
if [[ -z "${JAVA_HOME:-}" && -x "$BASE/.toolchain/jdk/bin/javac" ]]; then
  export JAVA_HOME="$BASE/.toolchain/jdk"
fi
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
if [[ ! -f "$JAR" || ! -x "$BT/aapt2" ]] || ! command -v javac >/dev/null; then
  printf '%s\n' '需要完整 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.1。请设置 JAVA_HOME、ANDROID_SDK_ROOT。' >&2
  exit 2
fi
mkdir -p build/{classes,generated,dex,verification}
if [[ "${1:-}" == test ]]; then
  javac --release 8 -encoding UTF-8 -d build/verification src/main/java/cn/xybcm/eslpanel/{PanelProtocol,AssetProtocol,ImageFormats}.java tests/*Test.java
  java -ea -cp build/verification cn.xybcm.eslpanel.PanelProtocolTest
  java -ea -cp build/verification AssetProtocolTest
  java -ea -cp build/verification ImageFormatsTest
  exit 0
fi
"$BT/aapt2" compile --dir src/main/res -o build/res.zip
"$BT/aapt2" link -I "$JAR" --manifest src/main/AndroidManifest.xml --java build/generated -o build/resources.apk build/res.zip
javac --release 8 -encoding UTF-8 -cp "$JAR" -d build/classes src/main/java/cn/xybcm/eslpanel/*.java build/generated/cn/xybcm/eslpanel/R.java
jar cf build/classes.jar -C build/classes .
"$BT/d8" -JXmx512m --min-api 23 --lib "$JAR" --output build/dex build/classes.jar
cp build/resources.apk build/unsigned.apk
(cd build/dex && zip -q -0 ../unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
KEY="${ESL_SIGNING_KEYSTORE:-$BASE/.toolchain/debug.jks}"
if [[ -z "${ESL_SIGNING_KEYSTORE:-}" && ! -f "$KEY" ]]; then
  mkdir -p .toolchain
  keytool -genkeypair -alias androiddebugkey -keystore "$KEY" -storetype JKS -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=ESL Panel Local Debug,O=Android,C=US'
fi
if [[ -n "${ESL_SIGNING_KEYSTORE:-}" ]]; then
  : "${ESL_SIGNING_ALIAS:?请设置 ESL_SIGNING_ALIAS}"
  : "${ESL_SIGNING_STOREPASS:?请设置 ESL_SIGNING_STOREPASS}"
  export ESL_SIGNING_STOREPASS
  SIGN_OPTS=(--ks-key-alias "$ESL_SIGNING_ALIAS" --ks-pass env:ESL_SIGNING_STOREPASS)
  if [[ -n "${ESL_SIGNING_KEYPASS:-}" ]]; then export ESL_SIGNING_KEYPASS; SIGN_OPTS+=(--key-pass env:ESL_SIGNING_KEYPASS); fi
else
  SIGN_OPTS=(--ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android)
fi
"$BT/apksigner" sign --ks "$KEY" "${SIGN_OPTS[@]}" --out build/ESL-Panel-v1.2.0.apk build/aligned.apk
"$BT/apksigner" verify --verbose build/ESL-Panel-v1.2.0.apk
"$BT/zipalign" -c -p 4 build/ESL-Panel-v1.2.0.apk
