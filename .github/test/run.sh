#!/bin/bash
# Kör dappri på en emulator: slå på allt, skapa riktiga aktiviteter, ta bilder och spara loggar.
set -x
mkdir -p out
P=se.rob.dappri
shot() { sleep "${2:-2}"; adb exec-out screencap -p > "out/$1.png"; }
adb logcat -c
adb logcat > out/logcat_live.txt &
LC=$!
adb install -r dappri.apk
adb shell pm grant $P android.permission.READ_CALENDAR
adb shell cmd notification allow_listener $P/$P.ActivityListener
adb shell settings put secure enabled_accessibility_services $P/$P.DropService
adb shell settings put secure accessibility_enabled 1
adb shell svc power stayon true
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb shell am start -n $P/.MainActivity; shot 01_installningar 4
adb shell input keyevent HOME; shot 02_hem_tomt 3
# demoläge: låtsasmusik och timer
adb shell am start -n $P/.MainActivity -a se.rob.dappri.DEMO --ez on true; sleep 2
adb shell input keyevent HOME; shot 03_hem_demo 3
shot 03b_hem_demo_efter 1
# tryck på kortet
read W H < <(adb shell wm size | awk -F'[ x]' '/Physical/{print $3, $4}')
D=$(adb shell wm density | awk '/Physical/{print $3}')
px() { echo $(( $1 * D / 160 )); }
adb shell input tap $((W/2)) $(px 72); shot 04_utfallt 1.2
shot 05_utfallt_2s 2
shot 06_efter_10s 8
# svep i sidled på kortet (byt sak)
adb shell input swipe $((W/2 - 150)) $(px 72) $((W/2 + 150)) $(px 72) 250; shot 07_svep 1.5
# in i en app: remsan
adb shell am start -a android.settings.SETTINGS; shot 08_i_app 3
adb shell input tap $((W/2)) $(px 17); shot 09_i_app_tryck 1.5
adb shell input keyevent BACK; adb shell input keyevent HOME
# riktig timer i klockappen
adb shell am start -a android.intent.action.SET_TIMER --ei android.intent.extra.alarm.LENGTH 300 --ez android.intent.extra.alarm.SKIP_UI true; sleep 2
adb shell input keyevent HOME; shot 10_timer 3
# laddning: ur och i
adb shell dumpsys battery set ac 0; adb shell dumpsys battery set level 47; shot 11_laddare_ur 1
adb shell dumpsys battery set ac 1; shot 12_laddare_i 1
adb shell dumpsys battery set level 12; adb shell dumpsys battery set ac 0; shot 13_lagt 1
adb shell dumpsys battery reset
# ljudläge
adb shell cmd audio set-ringer-mode SILENT 2>/dev/null || adb shell cmd audio set-ringer-mode 0; shot 14_ljudlost 1
adb shell cmd audio set-ringer-mode NORMAL 2>/dev/null || adb shell cmd audio set-ringer-mode 2
# betalning via en vanlig notis
adb shell cmd notification post -t "Kortköp" betal "Du betalade 89 kr hos ICA" ; shot 15_betalning 1
# låsskärm
adb shell input keyevent KEYCODE_SLEEP; sleep 2; adb shell input keyevent KEYCODE_WAKEUP; shot 16_las 3; adb shell wm dismiss-keyguard; adb shell input keyevent HOME; shot 16b_hem_efter_las 3
adb shell input tap $((W/2)) $(px 72); shot 17_las_utfallt 1.5
# prestanda: hur många bildrutor hackar
adb shell dumpsys gfxinfo $P reset >/dev/null
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; adb shell input keyevent HOME; sleep 1
for i in 1 2 3; do adb shell input tap $((W/2)) $(px 72); sleep 1.2; adb shell input tap $((W/2)) $((H - 400)); sleep 1.2; done
adb shell dumpsys gfxinfo $P > out/gfxinfo.txt
adb shell dumpsys activity processes $P > out/process.txt 2>&1
adb shell dumpsys meminfo $P > out/meminfo.txt 2>&1
adb logcat -d > out/logcat.txt
adb logcat -d -b crash > out/crash.txt
adb logcat -d -s dappri:I > out/fg.txt
adb logcat -d | grep -iE "dappri|chromium|AndroidRuntime|FATAL|ANR" | tail -400 > out/dappri_logg.txt
exit 0
kill $LC 2>/dev/null; true
