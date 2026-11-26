# Runs on the glasses. Read-only.
s(){ echo; echo "--- $1"; }
s identity; for p in ro.product.model ro.product.manufacturer ro.build.version.release ro.build.version.sdk ro.build.type ro.build.fingerprint ro.debuggable ro.secure; do echo "$p=$(getprop $p)"; done; id; which su; uptime
s 'memory overview'; head -20 /proc/meminfo
s 'current home'; cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
s 'all home apps'; cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME
s 'focused window'; dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'
dumpsys meminfo > /data/local/tmp/gr_mem.txt
s 'PSS by process'; sed -n '/Total PSS by process/,/Total PSS by OOM/p' /data/local/tmp/gr_mem.txt | head -80
s 'PSS by OOM'; sed -n '/Total PSS by OOM adjustment/,/Total PSS by category/p' /data/local/tmp/gr_mem.txt | head -70
s 'RAM summary'; sed -n '/Total RAM/,$p' /data/local/tmp/gr_mem.txt
rm -f /data/local/tmp/gr_mem.txt
s 'top'; top -b -n 1 -m 30
s 'system packages'; pm list packages -s
s 'third-party packages'; pm list packages -3
s 'disabled packages'; pm list packages -d
s 'accessibility'; settings get secure enabled_accessibility_services; settings get secure accessibility_enabled
s 'input devices'; dumpsys input | grep -E 'Name:|Sources:|Identifier' | head -80
s 'settings system'; settings list system
s 'settings secure'; settings list secure
s 'settings global'; settings list global
s 'settings screens'
for a in SETTINGS WIFI_SETTINGS BLUETOOTH_SETTINGS DISPLAY_SETTINGS SOUND_SETTINGS DATE_SETTINGS APPLICATION_DEVELOPMENT_SETTINGS ACCESSIBILITY_SETTINGS MANAGE_APPLICATIONS_SETTINGS INTERNAL_STORAGE_SETTINGS BATTERY_SAVER_SETTINGS LOCALE_SETTINGS; do echo "[$a]"; cmd package query-activities --brief -a android.settings.$a; done
s 'glasses app'; dumpsys package io.github.glassesapp | grep -E 'versionName|lastUpdateTime|granted=true' | head -60
s 'battery'; dumpsys battery
s 'bluetooth/wifi'; settings get global bluetooth_on; settings get global wifi_on
H=$(cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1)
P=${H%%/*}
s "home app detail $P"; dumpsys package "$P" | grep -E 'versionName|codePath|flags=|Activity|Service|android.intent|permission' | head -150
s 'rayneo/tcl services running'; dumpsys activity services | grep -E 'ServiceRecord' | head -80
echo; echo '=== done ==='
