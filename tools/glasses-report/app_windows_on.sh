# Runs on the glasses. Starts the helper that lets the Glasses App open other apps in floating windows.
# It runs with adb's rights until the glasses restart; app_windows_off.bat stops it sooner.
# The helper only ever does three things, and only when the Glasses App asks: start an app on a display,
# send a tap / swipe / key to a display, stop an app. It follows the Glasses App's requests in the glasses' log
# (tag GwCmd) and ignores any that are more than a few seconds old.
H=/data/local/tmp/gw_helper.sh
# The permission that lets the Glasses App keep a window's app from being closed by RayNeo's launcher.
pm grant xzr.perfmon android.permission.WRITE_SECURE_SETTINGS 2>&1 | head -n 2
pkill -f gw_helper.sh 2>/dev/null
pkill -f 'logcat -v raw -s GwCmd' 2>/dev/null
pkill -f 'nc 127.0.0.1 47231' 2>/dev/null   # the first version's helper could leave this behind, busy
cat > $H <<'HELPER'
here() { am broadcast -a io.github.glassesapp.HELPER_HERE -p xzr.perfmon </dev/null >/dev/null 2>&1; }
here
while true; do
  logcat -v raw -s GwCmd:I -T 1 2>/dev/null | while read -r t a b rest; do
    case "$t" in ''|*[!0-9]*) continue;; esac
    now=$(date +%s)
    [ $((now - t)) -gt 5 ] && continue
    case "$a $b" in
      "ping ") here; log -t GwHelper "ping answered";;
      "input -d")
        # Taps, swipes and Back: run each one on its own, in the background, so a quick second tap is not stuck
        # waiting ~300 ms for the first one's "input" to finish. Order between near-together taps does not matter.
        $a $b $rest >/dev/null 2>&1 </dev/null &
        ;;
      "am start"|"am force-stop")
        out=$($a $b $rest 2>&1 </dev/null | tail -n 1)
        log -t GwHelper "$a $b $rest -> $out";;
      *) log -t GwHelper "refused: $a $b";;
    esac
  done
  sleep 2
done
HELPER
setsid nohup sh $H >/dev/null 2>&1 </dev/null &
sleep 2
echo '--- helper running? (a number = yes)'; pgrep -f gw_helper.sh
echo '--- does it hear a request? (expect "ping answered")'
log -t GwCmd "$(date +%s) ping"; sleep 3
logcat -d -v time -s GwHelper:I 2>/dev/null | tail -n 3
echo '--- may the Glasses App keep windows open? (expect granted=true)'; dumpsys package xzr.perfmon | grep -E 'WRITE_SECURE_SETTINGS: granted' | head -n 1
echo '--- shell rights that matter'; dumpsys package com.android.shell | grep -E 'INTERNAL_SYSTEM_WINDOW|ACTIVITY_EMBEDDING|INJECT_EVENTS' | head
echo; echo '=== done ==='
