# Runs on the glasses. Removes the OLD copy of the Glasses App (io.github.glassesapp). The new copy is installed
# under the name xzr.perfmon and is not touched.
pm list packages | grep -E 'io.github.glassesapp|xzr.perfmon'
if pm list packages | grep -q 'package:xzr.perfmon'; then pm uninstall io.github.glassesapp; else echo 'The new copy is not installed yet, so the old one is left alone.'; fi
echo; echo '=== done ==='
