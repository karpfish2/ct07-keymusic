#!/bin/bash
# Сборка APK без Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
# Использование: build.sh <каталог проекта> [minSdk=23]
# Проект: AndroidManifest.xml, res/, src/ (Java). Результат: <проект>/build/app.apk
# Лямбды/method refs НЕ компилируются с android.jar новых платформ при -source 8 — пиши анонимные классы.
set -euo pipefail
PROJ="$(cd "${1:-.}" && pwd)"; MIN="${2:-23}"
: "${JAVA_HOME:=/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
: "${ANDROID_HOME:=$HOME/Library/Android/sdk}"
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
BT="$ANDROID_HOME/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)"
JAR="$ANDROID_HOME/platforms/$(ls "$ANDROID_HOME/platforms" | sort -V | tail -1)/android.jar"
KS="${KEYSTORE:-$HOME/.android/debug.keystore}"
OUT="$PROJ/build"
# Растущий versionCode (минуты от эпохи), чтобы install -r никогда не ловил VERSION_DOWNGRADE.
VC="${VERSION_CODE:-$(( $(date +%s) / 60 ))}"; VN="${VERSION_NAME:-1.0}"
cd "$PROJ"
rm -rf "$OUT" && mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

echo "• ресурсы"
if [ -d res ]; then "$BT/aapt2" compile --dir res -o "$OUT/res.zip"; RES="$OUT/res.zip"; else RES=""; fi
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$JAR" --manifest AndroidManifest.xml --java "$OUT/gen" \
    --min-sdk-version "$MIN" --target-sdk-version "$MIN" \
    --version-code "$VC" --version-name "$VN" ${RES:+"$RES"}

echo "• java"
javac -nowarn -Xlint:-options -source 8 -target 8 -encoding UTF-8 \
    -bootclasspath "$JAR" -d "$OUT/classes" $(find src "$OUT/gen" -name '*.java')

echo "• dex"
"$BT/d8" --release --min-api "$MIN" --lib "$JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
(cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex)
# Нативные библиотеки: <проект>/lib/<abi>/*.so кладутся в APK как есть (на API 23 система распакует их сама).
if [ -d lib ]; then echo "• lib/"; zip -qr "$OUT/unsigned.apk" lib; fi

echo "• подпись"
if [ ! -f "$KS" ]; then
    mkdir -p "$(dirname "$KS")"
    keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey \
        -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
fi
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
    --out "$OUT/app.apk" "$OUT/aligned.apk" 2> >(grep -v WARNING >&2)
echo "готово: $OUT/app.apk ($(stat -f %z "$OUT/app.apk") байт; размер кратен 4 КБ из-за подписи v2)"
