# Runs on the glasses. Read-only: watches for ~110 seconds while you use an app window, and records
# exactly what happens if the Glasses App or the app in the window stops. Changes nothing.
T=/data/local/tmp/gw_watch.txt
rm -f $T
echo '--- helper running? (a number = yes)'; pgrep -f gw_helper.sh
echo '--- free memory right now'; cat /proc/meminfo | grep -E 'MemTotal|MemAvailable|SwapFree'
# Capture everything that would explain a crash or a kill, live.
logcat -c 2>/dev/null
logcat -v time *:F DEBUG:V AndroidRuntime:E lowmemorykiller:V lmkd:V ActivityManager:I XrPhone:I GwHelper:I > $T 2>/dev/null </dev/null &
LP=$!
echo 'WATCHING for ~110 s. On the glasses: open Apps, tap FX, go into folders, tap things, press Back, until it misbehaves.'
sleep 110
kill $LP 2>/dev/null
echo '--- did the Glasses App or the window app stop? (deaths, kills, force-stops)'
grep -E 'has died|Killing|Force stopping|lowmemory|lmkd|kill' $T | tail -n 30
echo '--- native crash / fatal signal (the cause, if it was a native crash)'
grep -E 'F/libc|FATAL|signal |backtrace|DEBUG|>>> |pid: |#0[0-9] |abort' $T | tail -n 40
echo '--- Kotlin crash (if it was a Java exception)'
grep -E 'AndroidRuntime' $T | tail -n 30
echo '--- the Glasses App around the end'
grep -E 'XrPhone' $T | tail -n 25
echo '--- tombstones (may say permission denied; that is fine)'
ls -l /data/tombstones/ 2>&1 | tail -n 5
echo "--- memory after"; cat /proc/meminfo | grep -E 'MemAvailable'
echo "--- lines heard: $(wc -l < $T)"
rm -f $T
echo; echo '=== done ==='
