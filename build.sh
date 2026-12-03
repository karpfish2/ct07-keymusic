#!/bin/bash
# Сборка без Gradle (скрипт из скилла ctyon-ct07). Результат: build/app.apk
exec "$(dirname "$0")/scripts/build.sh" "$(dirname "$0")" "$@"
