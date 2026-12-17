param(
    [Parameter(Mandatory)][string]$Serial,
    [ValidateRange(1, 3600)][int]$Seconds = 45,
    [string]$Adb = 'adb'
)

$ErrorActionPreference = 'Stop'
$package = 'tv.danmaku.bili'
if ((& $Adb -s $Serial get-state) -ne 'device') { throw 'Test device is unavailable' }

# The regular launcher path runs without an instrumentation process.
$launch = & $Adb -s $Serial shell am start -W -S -n "$package/tv.danmaku.bili.MainActivityV2"
if ($LASTEXITCODE -or !($launch -match '^Status: ok\s*$')) {
    throw "Cold start failed: $($launch -join ' ')"
}
$initial = (& $Adb -s $Serial shell pidof -s $package) -as [string]
if (!$initial -or $initial.Trim() -notmatch '^\d+$') { throw 'Main process missing after launch' }
$initial = $initial.Trim()
$clock = [Diagnostics.Stopwatch]::StartNew()
do {
    Start-Sleep -Seconds 1
    $current = (& $Adb -s $Serial shell pidof -s $package) -as [string]
    if (!$current -or $current.Trim() -ne $initial) {
        if ((& $Adb -s $Serial get-state) -ne 'device') { throw 'Device disconnected during observation' }
        throw "Main process $initial exited or restarted after $([int]$clock.Elapsed.TotalSeconds) s"
    }
} while ($clock.Elapsed.TotalSeconds -lt $Seconds)

Write-Output "PASS: launcher main process $initial survived $Seconds s"
