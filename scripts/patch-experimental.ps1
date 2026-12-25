param([switch]$StageOnly)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$local = Join-Path $root 'local'
& (Join-Path $PSScriptRoot 'fetch-original.ps1') -Version '9.22.0'
$apk = Join-Path $local 'official-9.22.0.apk'
$key = Join-Path $local 'avd-test.keystore'
if (!(Test-Path -LiteralPath $key -PathType Leaf)) { throw 'Project test signing key missing' }
$cli = Join-Path $local 'revanced-cli.jar'
if ((Get-FileHash $cli -Algorithm SHA256).Hash.ToLowerInvariant() -ne 'f2e396c9e631334098daf10e2c31525158180a4887ee99d37192110ffad171a0') { throw 'CLI hash mismatch' }
$bundle = Join-Path $root 'upstream/build/BiliRoamingX-patches-1.23.3.jar'
$integrations = Join-Path $root 'upstream/build/BiliRoamingX-integrations-1.23.3.apk'
$stage = Join-Path $local $(if ($StageOnly) { 'ssn-app-stage.apk' } else { 'candidate-9.22.0-stage.apk' })
$work = if ($StageOnly) { 'ssn-stage-work' } else { 'patch-work-9.22.0' }
$params = @('-Xmx3072m','-jar',$cli,'patch','--exclusive','--merge',$integrations,'--patch-bundle',$bundle,
    '--out',$stage,'--keystore',$key,
    '--temporary-files-path',(Join-Path $local $work),'--purge','--signing-levels','1,2,3')
# Explicit selections keep unrelated enhancements outside this experiment.
$features = @('Integrations',
    'Clean metadata','Json','Clean feed','BiliRoamingX settings entrance',
    'Clean player','Clean pause ads','Clean splash','Block up recommend ads')
foreach ($name in $features) {
    $params += @('--include',$name)
}
$params += $apk
$log = Join-Path $local 'patch-output.log'
& java @params 2>&1 | Tee-Object $log
$code = $LASTEXITCODE
if ($code -or (Select-String -Path $log -Pattern 'failed:|Invalid register|Exception' -Quiet)) {
    throw 'Patching failed: candidate is not approved for installation'
}
foreach ($name in $features) {
    if (!(Select-String -LiteralPath $log -SimpleMatch "$name succeeded" -Quiet)) {
        throw "Missing successful patch result for $name"
    }
}
if ($StageOnly) { Write-Output "Staged $stage"; return }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
$bt = Join-Path $sdk 'build-tools/35.0.0'
& (Join-Path $PSScriptRoot 'add-ssn.ps1') -Apk $stage
$aligned = Join-Path $local 'candidate-9.22.0-aligned.apk'
& "$bt/zipalign.exe" -P 16 -f 4 $stage $aligned
if ($LASTEXITCODE) { throw 'APK alignment failed' }
& java -cp "$bt/lib/apksigner.jar;$cli" com.android.apksigner.ApkSignerTool sign --ks $key --ks-type BKS --ks-pass pass: --key-pass pass: --ks-key-alias 'ReVanced Key' --provider-class org.bouncycastle.jce.provider.BouncyCastleProvider --v4-signing-enabled false $aligned
if ($LASTEXITCODE) { throw 'APK signing failed' }
& "$bt/zipalign.exe" -c -P 16 4 $aligned
if ($LASTEXITCODE) { throw 'Final APK alignment check failed' }
& "$bt/apksigner.bat" verify $aligned
if ($LASTEXITCODE) { throw 'Final APK signature check failed' }
$candidate = Join-Path $local 'candidate-9.22.0.apk'
Move-Item -LiteralPath $aligned -Destination $candidate -Force
Remove-Item -LiteralPath $stage
# Keep the stock-library build for reproducing regressions. Ship only the
# project runtime already used by 0.4.9, verified against the pinned host.
$output = Join-Path $local 'BiliClean-0.5.11-ssn16-bilibili-9.22.0-arm64.apk'
& (Join-Path $PSScriptRoot 'native-compat.ps1') -InputApk $candidate -OutputApk $output
& "$bt/zipalign.exe" -c -P 16 4 $output
if ($LASTEXITCODE) { throw 'Final APK alignment failed' }
& (Join-Path $PSScriptRoot 'verify-runtime.ps1') -Apk $output -WithSsn
Write-Output "Built test candidate at $output"
