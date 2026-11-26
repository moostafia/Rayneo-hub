# Takes just the program code (classes*.dex) and the manifest out of the launcher file copied earlier, into
# mercury\dex, so it is small enough to read. Works only on the copy on this PC.
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$apk  = Join-Path $here 'mercury\RayNeoLauncher.apk'
$dest = Join-Path $here 'mercury\dex'
if (-not (Test-Path $apk)) { Write-Host '!!! mercury\RayNeoLauncher.apk is not there. Run mercury_probe.bat first.'; exit 1 }
New-Item -ItemType Directory -Force -Path $dest | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($apk)
try {
  foreach ($e in $zip.Entries) {
    if ($e.FullName -match '^classes\d*\.dex$' -or $e.FullName -eq 'AndroidManifest.xml') {
      $out = Join-Path $dest $e.FullName
      [IO.Compression.ZipFileExtensions]::ExtractToFile($e, $out, $true)
      Write-Host ("  {0}  {1:N1} MB" -f $e.FullName, ($e.Length / 1MB))
    }
  }
} finally { $zip.Dispose() }
