# Runs on the glasses. Read-only: shows what happened the last time an app was opened in a floating window.
# Run it straight after trying an app (within a minute or two), so the log still has it.
echo '--- helper running? (a number = yes)'; pgrep -f gw_helper.sh
echo '--- what the Glasses App asked for, and what the helper did'
logcat -d -v time 2>/dev/null | grep -E 'GwHelper|app windows|launched ComponentInfo|couldn.t launch' | tail -n 60
echo '--- what Android did with those apps'
logcat -d -v time 2>/dev/null | grep -E 'START u0|Displayed |GwHelper|FATAL EXCEPTION|Force stopping|has died|SecurityException|not allowed|Abort|display=|displayId' | grep -v -E 'io.github.glassesapp/.LinkActivity|Mercury|VoiceInteraction|BroadcastQueue' | tail -n 60
echo '--- crashes'
logcat -d -b crash -v time 2>/dev/null | tail -n 40
echo '--- screens Android has right now'
dumpsys display 2>/dev/null | grep -E 'mDisplayId=|DisplayDeviceInfo\{"' | head -n 20
echo '--- which app is on which screen'
dumpsys activity activities 2>/dev/null | grep -E '^Display #|\* Task\{|mResumedActivity|ResumedActivity' | head -n 40
echo '--- what is using the processor (top 15)'
top -b -n 1 -m 15 -d 1 2>/dev/null </dev/null | tail -n 17
echo '--- helper pieces still running'
ps -A -o PID,PPID,ARGS 2>/dev/null | grep -E 'gw_helper|GwCmd|47231' | grep -v grep
echo; echo '=== done ==='
