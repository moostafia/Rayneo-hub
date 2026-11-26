# Read-only: copies RayNeo's launcher app file from the glasses to this folder (tools\glasses-report\mercury), so
# it can be looked at to find why it closes other apps. Nothing on the glasses is changed.
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$adb  = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { $adb = 'adb' }
$devs = & $adb devices -l 2>&1 | ForEach-Object { "$_" }
$serial = $null
foreach ($l in $devs) { if ($l -match '^(\S+)\s+device\b' -and $l -notmatch 'SM-|samsung') { $serial = $Matches[1]; break } }
if (-not $serial) { Write-Host '!!! No glasses found. Plug them in and run again.'; exit 1 }
$dest = Join-Path $here 'mercury'
New-Item -ItemType Directory -Force -Path $dest | Out-Null
$paths = & $adb -s $serial shell pm path com.ffalconxr.mercury.launcher 2>&1 | ForEach-Object { "$_" }
foreach ($p in $paths) {
  if ($p -match '^package:(.+)$') {
    $src = $Matches[1].Trim()
    Write-Host "Copying $src"
    & $adb -s $serial pull $src $dest 2>&1 | Out-Null
  }
}
Get-ChildItem $dest | ForEach-Object { Write-Host ("  {0}  {1:N1} MB" -f $_.Name, ($_.Length / 1MB)) }
