# Runs on the glasses. Puts RayNeo's launcher back as the home screen.
cmd package set-home-activity com.ffalconxr.mercury.launcher/.home.MainActivity
echo; echo '--- home now'; cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME
echo; echo '=== done ==='
