# Runs on the glasses. READ ONLY — changes nothing. Finds what the Glasses App could use to control the glasses.
s(){ echo; echo "===== $1"; }

s 'home now'; cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
s 'glasses-app permissions held'; dumpsys package xzr.perfmon | grep -iE 'granted=true|WRITE_SECURE|WRITE_SETTINGS|WAKE_LOCK'
s 'glasses-app appops'; appops get xzr.perfmon

s 'system services (settings/display/power/xr likely useful)'; service list | grep -iE 'settings|display|power|window|overlay|xr|mercury|ffalcon|rayneo|audio|wifi|bluetooth'

s 'cmd settings help'; cmd settings 2>&1 | head -5
s 'cmd display help'; cmd display 2>&1 | head -20
s 'cmd power help'; cmd power 2>&1 | head -20
s 'cmd overlay list (RRO overlays togglable without root?)'; cmd overlay list 2>&1 | head -40

s 'writable-looking system settings now'; settings list system | head -60
s 'global settings now'; settings list global | grep -iE 'brightness|timeout|wearing|suspend|animat|low_power|wifi|bluetooth|device_' 
s 'secure settings now'; settings list secure | grep -iE 'brightness|location|accessib|assist|default_input|night|ui_mode'

s 'RayNeo/FFalcon packages'; pm list packages | grep -iE 'rayneo|ffalcon|leiniao|mercury|iap.mobile'

s 'exported components that might change a setting (no permission) in RayNeo pkgs'
for p in com.ffalconxr.mercury.launcher com.rayneo.xr.runtime com.ffalcon.calibration com.rayneo.live.ai com.rayneo.airuntime; do
  echo "--- $p exported activities/receivers/providers"
  dumpsys package "$p" 2>/dev/null | grep -iE 'exported=true|Activity|Receiver|Provider' | grep -iE 'exported=true' | head -20
done

s 'assistant / voice-interaction role (can we become the default assistant?)'
settings get secure assistant
settings get secure voice_interaction_service
cmd role get-role-holders android.app.role.ASSISTANT 2>&1

s 'device owner / accounts (for the bigger lever)'; dpm list-owners 2>&1; echo; dumpsys account | grep -iE 'Account \{|type=' | head
echo; echo '===== done ====='
