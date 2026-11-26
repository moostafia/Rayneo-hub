# Runs on the glasses. Read-only CPU snapshot while the app is in use.
s(){ echo; echo "--- $1"; }
s 'focus'; dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'
s 'whole device (3 samples, 2s apart)'; top -b -n 3 -d 2 -m 20
P=$(pidof xzr.perfmon)
s "glasses app threads (pid $P)"; [ -n "$P" ] && top -H -b -n 2 -d 2 -p $P | head -80
s 'cpuinfo'; dumpsys cpuinfo | head -40
s 'thermal'; dumpsys thermalservice | grep -iE 'Temperature\{|status' | head -20
s 'glasses app log (last 300 lines)'; [ -n "$P" ] && logcat -d -t 300 --pid=$P
s 'warnings/errors all apps (last 150)'; logcat -d -t 150 '*:W'
echo; echo '=== done ==='
