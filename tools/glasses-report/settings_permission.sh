# Runs on the glasses. Lets the Glasses App change brightness, the sleep timeout and (for Boost) the system animations.
# Undo: settings_permission_undo.bat
pm grant xzr.perfmon android.permission.WRITE_SECURE_SETTINGS && echo 'WRITE_SECURE_SETTINGS granted'
appops set xzr.perfmon WRITE_SETTINGS allow && echo 'WRITE_SETTINGS allowed'
echo; echo '--- now'
dumpsys package xzr.perfmon | grep -E 'WRITE_SECURE_SETTINGS'
appops get xzr.perfmon WRITE_SETTINGS
echo; echo '=== done ==='
