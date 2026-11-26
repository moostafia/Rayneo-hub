# Runs on the glasses. Read-only: asks RayNeo's launcher two things that decide the next fix.
echo '--- is a phone paired with the launcher? (an address = yes, empty = no)'
content call --uri content://com.ffalconxr.mercury.launcher.InteractProvider --method getMobileAddress 2>&1 </dev/null | sed -E 's/([0-9A-Fa-f]{2}:){4}/xx:xx:xx:xx:/'
echo '--- what the system says is in front'
for k in top_app top_app_leave top_activity; do echo "$k = $(settings get secure $k 2>/dev/null)"; done
echo '--- the launcher, on closing apps (last lines)'
logcat -d -v time -s Mercury:V 2>/dev/null | grep -E 'force stop App|forceStop|become top app|inWhiteList|noUnlock|became top' | cut -c1-200 | tail -n 30
echo '--- accounts on the glasses (matters for one fallback)'
dumpsys account 2>/dev/null </dev/null | grep -E 'Accounts:|Account \{' | head -n 5
echo '--- device owner'
dpm list-owners 2>&1 </dev/null | head -n 5
echo; echo '=== done ==='
