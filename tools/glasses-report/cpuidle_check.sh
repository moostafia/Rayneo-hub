# Runs on the glasses. Read-only: can CPU usage be worked out from sysfs?
s(){ echo; echo "--- $1"; }
s 'cores'; cat /sys/devices/system/cpu/possible /sys/devices/system/cpu/online
for c in 0 1 2 3; do
  d=/sys/devices/system/cpu/cpu$c
  s "cpu$c"
  echo "online=$(cat $d/online 2>/dev/null) gov=$(cat $d/cpufreq/scaling_governor 2>/dev/null)"
  echo "cur=$(cat $d/cpufreq/scaling_cur_freq) min=$(cat $d/cpufreq/scaling_min_freq) smax=$(cat $d/cpufreq/scaling_max_freq) hwmax=$(cat $d/cpufreq/cpuinfo_max_freq)"
  ls -Z $d/cpuidle 2>&1 | head -3
  for st in $d/cpuidle/state*; do echo "$(basename $st) $(cat $st/name) time=$(cat $st/time) disable=$(cat $st/disable 2>/dev/null)"; done
done
s 'idle time over 2s (us), per core'
a=""; for c in 0 1 2 3; do t=0; for f in /sys/devices/system/cpu/cpu$c/cpuidle/state*/time; do t=$((t+$(cat $f))); done; a="$a $t"; done
sleep 2
b=""; for c in 0 1 2 3; do t=0; for f in /sys/devices/system/cpu/cpu$c/cpuidle/state*/time; do t=$((t+$(cat $f))); done; b="$b $t"; done
echo "before:$a"; echo "after: $b"
s 'labels'; ls -Zd /sys/devices/system/cpu/cpu0/cpufreq /sys/devices/system/cpu/cpu0/cpuidle /sys/devices/system/cpu/cpu0/cpuidle/state0 /proc/stat 2>&1
s 'power'; dumpsys battery | grep -E 'powered|level'
echo; echo '=== done ==='
