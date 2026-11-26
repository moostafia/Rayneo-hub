# Runs on the glasses. Read-only.
s(){ echo; echo "--- $1"; }
s 'device admin feature'; pm list features | grep -iE 'device_admin|managed_users'
s 'users'; pm list users
s 'accounts'; dumpsys account | sed -n '1,40p'
s 'current owners'; dpm list-owners 2>&1
s 'device policy'; dumpsys device_policy | head -40
s 'provisioning'; settings get global device_provisioned; settings get secure user_setup_complete
s 'usage (last 7 days)'
dumpsys usagestats > /data/local/tmp/oc_u.txt
awk '/In-memory weekly stats/{f=1} /In-memory monthly stats/{f=0} f && /package=/' /data/local/tmp/oc_u.txt | head -80
rm -f /data/local/tmp/oc_u.txt
echo; echo '=== done ==='
