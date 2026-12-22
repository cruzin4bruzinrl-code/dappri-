#!/bin/bash
# Kör dappri på en emulator: starta, slå på allt, öppna och stäng, ta bilder och spara loggar.
mkdir -p out; P=se.rob.dappri
shot() { sleep "${2:-2}"; timeout 25 adb exec-out screencap -p > "out/$1.png"; }
adb logcat -c; (timeout 600 adb logcat > out/logcat.txt) & LC=$!
adb install -r dappri.apk
adb shell pm grant $P android.permission.READ_CALENDAR; adb shell pm grant $P android.permission.WRITE_SECURE_SETTINGS
adb shell cmd notification allow_listener $P/$P.ActivityListener
adb shell settings put secure enabled_accessibility_services $P/$P.DropService; adb shell settings put secure accessibility_enabled 1
adb shell svc power stayon true; adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb shell am start -W -n $P/.MainActivity; shot 01_installningar 5
adb shell am start -n $P/.MainActivity -a se.rob.dappri.DEMO --ez on true; sleep 1; adb shell input keyevent HOME; shot 02_hem_demo 4
read W H < <(adb shell wm size | awk -F'[ x]+' '/Physical/{print $3, $4}'); D=$(adb shell wm density | awk '/Physical/{print $3}'); px() { echo $(( $1 * D / 160 )); }
adb shell input tap $((W/2 + $(px 28))) $(px 17); shot 03_falt 1.5
adb shell input tap $(px 120) $((H - $(px 90))); shot 04_stor 2
adb shell input tap $((W/2)) $(px 120); shot 05_stangd 2
adb shell cmd statusbar expand-notifications; shot 06_panel 1.5; adb shell cmd statusbar collapse
adb shell settings put secure enabled_accessibility_services null; shot 07_pausad 2
adb logcat -d -b crash > out/crash.txt; timeout 20 adb shell dumpsys meminfo $P > out/meminfo.txt; timeout 20 adb shell dumpsys gfxinfo $P > out/gfxinfo.txt
kill $LC 2>/dev/null; true
