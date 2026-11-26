# Runs on the glasses. Undoes settings_permission.
pm revoke xzr.perfmon android.permission.WRITE_SECURE_SETTINGS && echo 'WRITE_SECURE_SETTINGS revoked'
appops set xzr.perfmon WRITE_SETTINGS default && echo 'WRITE_SETTINGS back to default'
echo; echo '=== done ==='
