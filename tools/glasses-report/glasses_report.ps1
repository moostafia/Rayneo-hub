# Read-only report on the RayNeo glasses. Usage: glasses_report.ps1 [script.sh] [output.txt]
param([string]$Script = 'glasses_report.sh', [string]$OutName = 'glasses_report.txt')
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$out  = Join-Path $here $OutName
$adb  = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { $adb = 'adb' }
$lines = New-Object System.Collections.Generic.List[string]
$lines.Add("=== $Script $(Get-Date -Format s) ===")
$devs = & $adb devices -l 2>&1 | ForEach-Object { "$_" }
$serial = $null
foreach ($l in $devs) { if ($l -match '^(\S+)\s+device\b' -and $l -notmatch 'SM-|samsung') { $serial = $Matches[1]; break } }
if (-not $serial) {
  $lines.AddRange([string[]]$devs)
  $lines.Add('!!! No glasses found. Plug them in, allow USB debugging, and run again.')
} else {
  $lines.Add("Using glasses: $serial")
  & $adb -s $serial push (Join-Path $here $Script) /data/local/tmp/gr.sh 2>&1 | Out-Null
  $r = & $adb -s $serial shell sh /data/local/tmp/gr.sh 2>&1 | ForEach-Object { "$_" }
  $lines.AddRange([string[]]$r)
  & $adb -s $serial shell rm -f /data/local/tmp/gr.sh 2>&1 | Out-Null
}
[IO.File]::WriteAllLines($out, $lines)
