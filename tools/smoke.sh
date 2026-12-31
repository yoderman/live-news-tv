#!/bin/bash
# Drives the app on an Android TV emulator with remote keys and saves a picture of each screen.
P=app.livenews.tv; mkdir -p shots
shot() { adb exec-out screencap -p > "shots/$1.png"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 1; done; }
D=DPAD_DOWN U=DPAD_UP L=DPAD_LEFT R=DPAD_RIGHT OK=DPAD_CENTER
hold() { adb shell input keyevent --longpress DPAD_CENTER; sleep 2; }
adb install -r LiveNews.apk
adb push tools/smoke-prefs.xml /data/local/tmp/p.xml; adb push tools/smoke.m3u /data/local/tmp/l.m3u; adb shell chmod 644 /data/local/tmp/p.xml /data/local/tmp/l.m3u
adb shell "run-as $P mkdir -p shared_prefs files; run-as $P cp /data/local/tmp/p.xml shared_prefs/news.xml; run-as $P cp /data/local/tmp/l.m3u files/list-2ed99894.m3u"
adb logcat -c
adb shell am start -W -n $P/.MainActivity; sleep 25; shot 01-watch
key $OK; sleep 2; shot 02-guide
key BACK; shot 03-back-to-tiles
key $R $R; shot 04-tile-right
key $D; shot 05-guide-top
key $D $D $D $D $D $D $D; shot 06-further-down
key BACK; shot 07-back-to-top
key $D $D; hold; shot 08-menu
key $OK; shot 09-moving
key $U $U; shot 10-moved
key $OK; shot 11-move-done
hold; shot 12-menu-with-reset; key BACK
key BACK; key $U; shot 13-top-bar
key $R; sleep 1; shot 14-news
key $D $R; key $OK; shot 15-news-one-kind
key $D $D; shot 16-news-list
key BACK; shot 17-news-back-top
key BACK; shot 18-back-to-favorites
key $U $R $R; sleep 1; shot 19-my-links
key $R; sleep 1; shot 20-all
key $R; key $OK; sleep 2; adb shell input text "news"; sleep 1; key BACK; key $D; key $OK; sleep 1; shot 21-results
key $U $U $R; shot 22-bar-right
key $R $R $OK; sleep 1; shot 23-settings
key BACK; sleep 1; key BACK; key $D; key $OK; sleep 12; shot 24-tuned
key $R; sleep 1; shot 25-info
key BACK; shot 25b-back-opens-guide; key BACK; shot 25c-back-to-tiles; key BACK; sleep 2; adb shell dumpsys window | grep -m1 mCurrentFocus > shots/after-back.txt
adb shell am start -W -n $P/.MainActivity; sleep 12; key $OK; sleep 1; shot 26-reopened
adb logcat -d > shots/log.txt
grep -A25 'FATAL EXCEPTION' shots/log.txt > shots/crash.txt; tail -c 300000 shots/log.txt > shots/l; mv shots/l shots/log.txt
exit 0
