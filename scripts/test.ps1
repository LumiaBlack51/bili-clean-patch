param([string]$PatchedApk)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$out = Join-Path $root 'build/core-test'
New-Item -ItemType Directory -Force $out | Out-Null
& javac -encoding UTF-8 -d $out (Join-Path $root 'src/app/revanced/bilibili/clean/SkipEngine.java') (Join-Path $root 'tests/SkipEngineTest.java') `
    (Join-Path $root 'src/app/revanced/bilibili/clean/AirborneSources.java') (Join-Path $root 'tests/AirborneSourcesTest.java')
if ($LASTEXITCODE) { throw 'javac failed' }
& java -cp $out SkipEngineTest
if ($LASTEXITCODE) { throw 'Core tests failed' }
& java -cp $out AirborneSourcesTest
if ($LASTEXITCODE) { throw 'Airborne source tests failed' }
& javac -encoding UTF-8 -d $out (Join-Path $root 'src/app/revanced/bilibili/clean/PlaybackGate.java') (Join-Path $root 'tests/PlaybackGateTest.java')
if ($LASTEXITCODE) { throw 'Playback gate compilation failed' }
& java -cp $out app.revanced.bilibili.clean.PlaybackGateTest
if ($LASTEXITCODE) { throw 'Playback gate tests failed' }
& javac -encoding UTF-8 -cp $out -d $out (Join-Path $root 'src/app/revanced/bilibili/clean/LocalAnalysisGate.java') (Join-Path $root 'tests/LocalAnalysisGateTest.java')
if ($LASTEXITCODE) { throw 'SSN gate compilation failed' }
& java -cp $out app.revanced.bilibili.clean.LocalAnalysisGateTest
if ($LASTEXITCODE) { throw 'SSN gate tests failed' }
& javac -encoding UTF-8 -cp $out -d $out (Join-Path $root 'src/app/revanced/bilibili/clean/ReplayGate.java') (Join-Path $root 'tests/ReplayGateTest.java')
if ($LASTEXITCODE) { throw 'Replay gate compilation failed' }
& java -cp $out app.revanced.bilibili.clean.ReplayGateTest
if ($LASTEXITCODE) { throw 'Replay gate tests failed' }


& javac -encoding UTF-8 -d $out (Join-Path $root 'src/app/revanced/bilibili/clean/PlaybackPressure.java') (Join-Path $root 'tests/PlaybackPressureTest.java')
if ($LASTEXITCODE) { throw 'Playback pressure compilation failed' }
& java -cp $out app.revanced.bilibili.clean.PlaybackPressureTest
if ($LASTEXITCODE) { throw 'Playback pressure tests failed' }

# The pinned input is deliberately excluded from Git. Run this regression when available.
$cli = Join-Path $root 'local/revanced-cli.jar'
$apk = Join-Path $root 'local/official-9.22.0.apk'
if ((Test-Path -LiteralPath $cli) -and (Test-Path -LiteralPath $apk)) {
    & javac -encoding UTF-8 -cp $cli -d $out (Join-Path $root 'patches/NotificationArtwork.java') `
        (Join-Path $root 'tests/NotificationArtworkTest.java')
    if ($LASTEXITCODE) { throw 'Notification artwork compilation failed' }
    & java -Xmx1200m -cp "$out$([IO.Path]::PathSeparator)$cli" NotificationArtworkTest $apk
    if ($LASTEXITCODE) { throw 'Notification artwork tests failed' }
} else {
    Write-Output 'Skipped notification artwork test. Requires the 9.22.0 APK and patch CLI.'
}

if ($PatchedApk) {
    if (!(Test-Path -LiteralPath $PatchedApk -PathType Leaf)) { throw 'Patched APK not found' }
    & javac -encoding UTF-8 -cp $cli -d $out (Join-Path $root 'tests/StoryPreloadTest.java')
    if ($LASTEXITCODE) { throw 'Story preload test compilation failed' }
    & java -Xmx1200m -cp "$out$([IO.Path]::PathSeparator)$cli" StoryPreloadTest $PatchedApk
    if ($LASTEXITCODE) { throw 'Story preload routing check failed' }
}
