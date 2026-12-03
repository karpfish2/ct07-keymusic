#!/bin/bash
# Установка на CT07: выдаёт WRITE_SECURE_SETTINGS, убирает из «режима мыши», запускает,
# затем выдаёт доступ к памяти и право менять рингтон (WRITE_SETTINGS через appops).
set -e
"$(dirname "$0")/scripts/ct07-install.sh" "$(dirname "$0")/build/app.apk" .MusicActivity
S=$(adb devices | awk 'NR>1 && $2=="device" && $1 !~ /^emulator-/ {print $1; exit}')
for p in READ_EXTERNAL_STORAGE WRITE_EXTERNAL_STORAGE; do
    adb -s "$S" shell pm grant io.github.keymusic android.permission.$p
done
adb -s "$S" shell appops set io.github.keymusic WRITE_SETTINGS allow
