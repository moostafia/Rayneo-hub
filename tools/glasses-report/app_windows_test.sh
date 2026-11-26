# Runs on the glasses. Read-only: listens for 75 seconds while you try an app window, then shows what happened.
T=/data/local/tmp/gw_test.txt
rm -f $T
echo '--- helper running? (a number = yes)'; pgrep -f gw_helper.sh
logcat -v time -T 1 -s GwHelper:I GwCmd:I XrPhone:I ActivityManager:I ActivityTaskManager:I AndroidRuntime:E > $T 2>/dev/null </dev/null &
LP=$!
echo 'Listening for 75 seconds: on the glasses open Apps, tap FX, go into a folder, tap something.'
sleep 45
echo '--- which app is on which screen (45 seconds in)'
dumpsys activity activities 2>/dev/null </dev/null | grep -E '^Display #|\* Task\{|topResumedActivity|ResumedActivity|mFocusable|isFocusable' | head -n 40
sleep 30
kill $LP 2>/dev/null
echo '--- the helper and the Glasses App'
grep -E 'GwHelper|GwCmd|app windows' $T | tail -n 60
echo '--- what Android did'
grep -E 'Force stopping|START u0|FATAL|has died|Killing|AndroidRuntime' $T | tail -n 40
echo '--- the Glasses App, last lines'
grep -E 'XrPhone' $T | grep -v 'app windows' | tail -n 25
echo "--- lines heard: $(wc -l < $T)"
rm -f $T
echo; echo '=== done ==='
