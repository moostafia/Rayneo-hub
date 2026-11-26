# Runs on the glasses. Makes the Glasses App the home screen. First switch "Home screen" on in the app's Menu (Glasses page).
# Undo: undo_home.bat
echo '--- home apps before'; cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME
echo; cmd package set-home-activity xzr.perfmon/xzr.perfmon.Home
echo; echo '--- home now'; cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
echo; echo '=== done ==='
