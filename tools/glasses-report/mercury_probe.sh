# Runs on the glasses. Read-only: looks at how RayNeo's launcher (the part that closes the Glasses App) is set up.
P=com.ffalconxr.mercury.launcher
echo '--- where the launcher lives'; pm path $P
echo '--- settings that mention it or app-closing'
for t in global secure system; do settings list $t 2>/dev/null | grep -i -E 'mercury|ffalcon|rayneo|leiniao|kill|white|clean|keep|protect|background|recent' | sed "s/^/$t: /"; done
echo '--- system properties'
getprop | grep -i -E 'mercury|ffalcon|rayneo|leiniao|kill|whitelist' | head -n 40
echo '--- its running services'
dumpsys activity services $P 2>/dev/null </dev/null | grep -E 'ServiceRecord|intent=' | head -n 40
echo '--- what the task commands can do here'
cmd activity help 2>&1 </dev/null | grep -i -E 'task|stack|focus|windowing|display' | head -n 40
echo '--- wm commands'
cmd window help 2>&1 </dev/null | grep -v '^ *$' | cut -c1-110 | head -n 60
echo '--- launcher files a shell can read'
ls -la /system/etc/ /product/etc/ /vendor/etc/ /system_ext/etc/ 2>/dev/null | grep -i -E 'mercury|ffalcon|rayneo|white|display_settings' | head -n 20
echo; echo '=== done ==='
