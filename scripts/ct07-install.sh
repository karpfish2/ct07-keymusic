#!/bin/bash
# Установка APK на CT07 с обходом «режима мыши» прошивки и запуском.
# Использование: ct07-install.sh <apk> [.ActivityName]   (по умолчанию — launchable activity из APK)
set -euo pipefail
APK="$1"; ACT="${2:-}"
: "${ANDROID_HOME:=$HOME/Library/Android/sdk}"
BT="$ANDROID_HOME/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)"
BADGING="$("$BT/aapt2" dump badging "$APK")"
PKG=$(echo "$BADGING" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")
[ -z "$ACT" ] && ACT=$(echo "$BADGING" | sed -n "s/^launchable-activity: name='\([^']*\)'.*/\1/p" | head -1)
# Если подключено несколько устройств — берём первое реальное (не эмулятор).
if [ -z "${ANDROID_SERIAL:-}" ]; then
    ANDROID_SERIAL=$(adb devices | awk 'NR>1 && $2=="device" && $1 !~ /^emulator-/ {print $1; exit}')
    export ANDROID_SERIAL
fi
[ -z "$ANDROID_SERIAL" ] && { echo "телефон не подключён (adb devices пуст)"; exit 1; }

# Старый adb возвращает 0 даже при Failure — проверяем вывод.
out=$(adb install -r "$APK" 2>&1); echo "$out" | grep -E "Success|Failure"
echo "$out" | grep -q "^Success" || { echo "установка не удалась"; exit 1; }
# Нужен приложению, чтобы самому убирать себя из mouse_support_list (если объявлен в манифесте).
if echo "$BADGING" | grep -q "WRITE_SECURE_SETTINGS"; then
    adb shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS || true
fi
# Прошивка дописала пакет в список курсора — убрать ДО запуска.
cur=$(adb shell settings get global mouse_support_list | tr -d '\r')
if [[ ",$cur" == *",$PKG,"* ]]; then
    new=$(echo "$cur" | tr ',' '\n' | grep -vxF "$PKG" | grep -v '^$' | tr '\n' ',')
    adb shell settings put global mouse_support_list "'$new'"
    echo "• убран из mouse_support_list"
fi
# force-stop + start: прошивка решает про курсор при смене пакета наверху.
adb shell am force-stop "$PKG"
case "$ACT" in .*) ACT="$PKG$ACT";; esac
adb shell am start -n "$PKG/$ACT"
sleep 2
adb logcat -d | grep "MouseObserverController: Application $PKG" | tail -1 || true
