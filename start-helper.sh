#!/bin/zsh
# Starts DOP's window helper over USB, as an alternative to Shizuku. Runs until the app stops or the phone restarts.
APK=$(adb shell pm path app.op13.desktop </dev/null | head -1 | tr -d '\r' | sed 's/^package://')
[ -z "$APK" ] && { echo "DOP is not installed"; exit 1; }
adb shell "CLASSPATH=$APK nohup setsid app_process /system/bin app.op13.desktop.DeskHelper >/data/local/tmp/opdesk.log 2>&1 </dev/null & sleep 2; cat /data/local/tmp/opdesk.log" </dev/null
