# Runs on the glasses. Stops the floating-windows helper.
pkill -f gw_helper.sh && echo 'helper stopped' || echo 'no helper was running'
pkill -f 'logcat -v raw -s GwCmd' 2>/dev/null
rm -f /data/local/tmp/gw_helper.sh
echo; echo '=== done ==='
