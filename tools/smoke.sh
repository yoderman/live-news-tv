#!/bin/bash
# Drives the app on an Android TV emulator with remote keys and saves a picture of each screen.
P=app.livenews.tv; mkdir -p shots
shot() { adb exec-out screencap -p > "shots/$1.png"; adb shell dumpsys window | grep -m1 mCurrentFocus; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 1; done; }
adb install -r LiveNews.apk
adb logcat -c
adb shell am start -W -n $P/.MainActivity; sleep 15; shot 01-watch
key DPAD_CENTER; sleep 1; shot 02-ok-opens-list
key BACK; sleep 1; shot 03-back-to-video
key DPAD_LEFT; sleep 1; shot 04-left-opens-list-again
key DPAD_RIGHT; sleep 1; key BACK; sleep 1; shot 05-back-opens-list
key DPAD_LEFT DPAD_DOWN; sleep 1; shot 06-next-group
key DPAD_RIGHT; key DPAD_LEFT DPAD_UP DPAD_RIGHT DPAD_DOWN; shot 07-second-row
adb shell input keyevent --longpress DPAD_CENTER; sleep 2; shot 08-menu
key DPAD_CENTER; sleep 1; shot 09-links
key BACK; sleep 1; key DPAD_CENTER; sleep 12; shot 10-tuned
key DPAD_DOWN; sleep 2; shot 11-channel-down
adb shell am start -n $P/.MainActivity -a android.intent.action.VIEW -d "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"; sleep 3; shot 12-settings
key DPAD_CENTER; sleep 8; shot 13-added
key BACK; sleep 1; key DPAD_LEFT DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN; shot 14-my-links
key DPAD_CENTER; sleep 1; shot 15-first-row
key DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN; shot 16-ten-down
key BACK; sleep 1; key DPAD_CENTER; sleep 1; key DPAD_LEFT DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_CENTER; sleep 1
key DPAD_UP; shot 17-tools
key DPAD_RIGHT DPAD_CENTER; sleep 1; shot 18-filter
key DPAD_DOWN DPAD_DOWN DPAD_DOWN; adb shell input keyevent --longpress DPAD_CENTER; sleep 2; shot 19-category-hidden
key DPAD_DOWN DPAD_DOWN DPAD_CENTER; sleep 1; shot 20-one-category
key DPAD_UP DPAD_CENTER; sleep 2; adb shell input text "news"; sleep 1; shot 21-search
adb shell input keyevent BACK; sleep 1; key DPAD_DOWN DPAD_CENTER; sleep 1; shot 22-results
key DPAD_CENTER; sleep 12; shot 23-playing
key DPAD_CENTER; sleep 1; shot 24-list-again
adb shell am force-stop $P; adb shell am start -W -n $P/.MainActivity; sleep 10; key DPAD_CENTER; sleep 1; shot 25-reopened
adb logcat -d > shots/log.txt
grep -A25 'FATAL EXCEPTION' shots/log.txt > shots/crash.txt; tail -c 300000 shots/log.txt > shots/l; mv shots/l shots/log.txt
exit 0
