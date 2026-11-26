# Read-only. Finds why the glasses and phone can't connect for screen mirroring.
# Plug BOTH into the PC by USB. Changes nothing on either device.
$ErrorActionPreference='SilentlyContinue'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$adb  = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { $adb = 'adb' }
$out  = Join-Path $here 'link_check.txt'
function W($t){ Add-Content $out $t }
"=== link_check $(Get-Date -Format s) ===" | Out-File $out

$phone=$null; $glasses=$null
& $adb start-server | Out-Null
foreach ($l in (& $adb devices)) {
  if ($l -match '^(\S+)\s+device\b') {
    $s=$Matches[1]; $model=((& $adb -s $s shell getprop ro.product.model) -join '').Trim()
    if ($model -match 'SM-|Galaxy') { $phone=$s } else { $glasses=$s }
  }
}
W "phone (Samsung) = $phone"
W "glasses         = $glasses"
function sh($serial,$cmd){ if($serial){ ((& $adb -s $serial shell $cmd) -join "`n").Trim() } else { '(not connected)' } }
function ports($serial,$uid){
  $raw = sh $serial "cat /proc/net/tcp /proc/net/tcp6 2>/dev/null"
  $list=@()
  foreach($ln in ($raw -split "`n")){
    $f=($ln -replace '^\s+','') -split '\s+'
    if($f.Count -gt 7 -and $f[3] -eq '0A' -and $f[7] -eq "$uid"){
      $hex=($f[1] -split ':')[1]; if($hex){ $list += [Convert]::ToInt32($hex,16) }
    }
  }
  $list | Sort-Object -Unique
}

W "`n########## PHONE ##########"
if ($phone) {
  W "--- Phone App running? (a number = yes)"; W (sh $phone 'pidof io.github.phoneapp')
  W "--- 'Phone App input' accessibility on? (want io.github.phoneapp/...)"; W (sh $phone 'settings get secure enabled_accessibility_services')
  W "--- phone addresses"; W (sh $phone "ip -4 -o addr | sed -E 's/  +/ /g'")
  $uid = (sh $phone "dumpsys package io.github.phoneapp | grep -m1 -oE 'userId=[0-9]+'") -replace '\D',''
  W "--- phone app uid = $uid"
  $plist = ports $phone $uid
  W ("--- phone app LISTENING ports = " + ($plist -join ', '))
  W "--- PIN the Phone App is showing"; W (sh $phone "run-as io.github.phoneapp cat shared_prefs/*.xml 2>/dev/null | grep -iE 'pin'")
}
W "`n########## GLASSES ##########"
if ($glasses) {
  W "--- glasses addresses"; W (sh $glasses "ip -4 -o addr | sed -E 's/  +/ /g'")
  W "--- glasses default route"; W (sh $glasses "ip route | grep default")
  W "--- Glasses App saved prefs (host it last used, pin stored?)"; W (sh $glasses "run-as xzr.perfmon cat shared_prefs/xrphone.xml 2>/dev/null")
}
if ($phone -and $glasses) {
  W "`n########## CAN THE GLASSES REACH THE PHONE? ##########"
  $pips = @()
  foreach($ln in ((sh $phone "ip -4 -o addr") -split "`n")){
    if($ln -match 'inet (\d+\.\d+\.\d+\.\d+)' -and $ln -notmatch '127\.0\.0\.1'){ $pips += $Matches[1] }
  }
  W ("phone addresses to try: " + ($pips -join ', '))
  $plist = ports $phone ((sh $phone "dumpsys package io.github.phoneapp | grep -m1 -oE 'userId=[0-9]+'") -replace '\D','')
  if(-not $plist){ $plist = @(47123) }
  foreach($pip in $pips){
    foreach($port in $plist){
      $r = sh $glasses "echo | toybox nc -w 2 $pip $port >/dev/null 2>&1 && echo REACHED || echo no"
      W "glasses -> ${pip}:${port}  =>  $r"
    }
  }
}
W "`n=== done ==="
Write-Host "Done. Result in link_check.txt"
