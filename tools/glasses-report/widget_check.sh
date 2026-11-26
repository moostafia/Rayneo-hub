# Runs on the glasses. Read-only: did the CPU widgets start cleanly?
s(){ echo; echo "--- $1"; }
P=$(pidof xzr.perfmon); echo "pid=$P"
s 'widget + crash lines'; logcat -d -t 4000 | grep -E 'cpu widgets|CPU widget|cpu-meter|FATAL|AndroidRuntime|glassesapp.*Exception' | tail -40
s 'app log tail'; [ -n "$P" ] && logcat -d -t 60 --pid=$P
s 'cpu-meter thread'; [ -n "$P" ] && ls /proc/$P/task | while read t; do n=$(cat /proc/$P/task/$t/comm 2>/dev/null); [ "$n" = "cpu-meter" ] && echo "cpu-meter running (tid $t)"; done
echo; echo '=== done ==='
