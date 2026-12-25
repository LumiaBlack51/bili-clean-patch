# Local matched builds. No installs, account changes or native library edits.
param(
    [Parameter(Mandatory)][ValidateSet('control','idle8')][string]$Profile,
    [Parameter(Mandatory)][ValidatePattern('^[a-zA-Z0-9_-]{1,40}$')][string]$Trial
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$upstream = Join-Path $root 'upstream'
$delegate = Join-Path $upstream 'integrations/app/src/main/java/app/revanced/bilibili/patches/main/ApplicationDelegate.java'
$output = Join-Path $root "local/BiliClean-0.5.11-ssn16-SM8550-arm64-trial-$Trial.apk"
if (Test-Path -LiteralPath $output) { throw 'Use a fresh trial name' }
& "$PSScriptRoot/bootstrap.ps1"
& "$PSScriptRoot/test.ps1"
$before = [IO.File]::ReadAllText($delegate)
$marker = 'private static boolean attached = false;'
if ($before.Contains('kotlinx.coroutines.scheduler.keep.alive.sec') -or
    [regex]::Matches($before, [regex]::Escape($marker)).Count -ne 1) {
    throw 'Unexpected application startup code'
}
# Only retire surplus idle coroutine workers. Do not cap concurrency or cancel jobs.
$idle = @'

    static {
        if (android.os.Build.VERSION.SDK_INT >= 28 && "tv.danmaku.bili".equals(android.app.Application.getProcessName())
                && System.getProperty("kotlinx.coroutines.scheduler.keep.alive.sec") == null) {
            System.setProperty("kotlinx.coroutines.scheduler.keep.alive.sec", "8");
        }
    }
'@
$source = if ($Profile -eq 'idle8') { $before.Replace($marker,$marker+$idle) } else { $before }
Push-Location $upstream
try {
    if ($source -ne $before) { [IO.File]::WriteAllText($delegate,$source) }
    & ./gradlew.bat dist --offline --no-daemon --console=plain --max-workers=3 '-Dorg.gradle.jvmargs=-Xmx2600m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8'
    if ($LASTEXITCODE) { throw 'Gradle build failed' }
} finally {
    Pop-Location
    if ($source -ne $before -and [IO.File]::ReadAllText($delegate) -ceq $source) {
        [IO.File]::WriteAllText($delegate,$before)
    }
}
& "$PSScriptRoot/patch-experimental.ps1" -StageOnly
& "$PSScriptRoot/package-ssn-phone.ps1" -Soc SM8550 -Trial $Trial
Write-Output "Profile $Profile packaged at $output"
