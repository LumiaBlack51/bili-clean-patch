# Build the local feature pack with the selected signed BiliClean host.
param([ValidateSet("SM8550","SM8750")][string]$Soc = "SM8550", [switch]$Host912,
      [ValidatePattern('^[a-zA-Z0-9_-]{1,40}$')][string]$Trial)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$local = Join-Path $root 'local'
$bt = "$env:ANDROID_HOME/build-tools/35.0.0"
$base = "$local/BiliClean-0.5.3-bilibili-9.22.0-arm64.apk"
$stage = "$local/ssn-app-stage.apk"
$unsigned = "$local/phone-ssn/intermediate.apk"
$output = "$local/BiliClean-0.5.11-ssn16-$Soc-arm64.apk"
$key = "$local/avd-test.keystore"
$cli = "$local/revanced-cli.jar"
$packageArgs = @()
$baseHash = '0D80B57534AD1731B27D13B7F2E30B95708E18D7371223AB7891D6DFF7801179'
if ($Host912) {
    $base = "$local/release-0.4.7/BiliClean-0.4.7-bilibili-9.12.0-arm64.apk"
    $baseHash = '65c2dbe6fe00edb570a30eebf042aa38ad90871aa3ab1f3ebe120ecba885c15c'
    $stage = "$root/build/host912/local/ssn-app-stage.apk"
    $unsigned = "$root/build/host912/local/intermediate.apk"
    $output = "$local/BiliClean-9.12.0-ssn16-$Soc-9220300.apk"
    $packageArgs = @('--host912')
}
if ($Trial) {
    $output = $output.Replace('.apk', "-trial-$Trial.apk")
    if (Test-Path -LiteralPath $output) { throw "Trial already exists: $output" }
}
if ((Get-FileHash $base).Hash -ne $baseHash) { throw 'Wrong base app' }
if ((Get-FileHash $cli).Hash -ne 'f2e396c9e631334098daf10e2c31525158180a4887ee99d37192110ffad171a0') { throw 'Wrong signing provider' }
if ($Soc -eq "SM8750") {
    if ((Get-FileHash "$local/phone-ssn/SM8750/hybrid.onnx").Hash -ne '9b7eca9af99b3e971fda6bf305ef0dfdf5d1d21691ac2d6fd91697e1f543b484' -or
        (Get-FileHash "$local/phone-ssn/SM8750/hybrid_qnn.bin").Hash -ne '5dc2b8fd9142fb6544ddd1a6baa5e49fcc04e18cabd721a39b65ee6907cd6a55') { throw 'Unexpected SM8750 context' }
} elseif ((Get-FileHash "$local/phone-ssn/hybrid.onnx").Hash -ne 'eb99b9051bec1ff596c3eefe35de7d3e3a8c9228b46fca1b97bd6990d9bdf258' -or
    (Get-FileHash "$local/phone-ssn/hybrid_qnn.bin").Hash -ne '504e12093e25d27f61b3e6ad4c0a5cf4747ce0f2e37df45c908618e281f57b94') { throw 'Check the compiled SM8550 context and update its version before packaging' }
$manifest = & "$bt/aapt.exe" dump xmltree $stage AndroidManifest.xml
if ($LASTEXITCODE -or !($manifest -match 'libcdsprpc.so') -or !($manifest -match 'extractNativeLibs.*0xffffffff')) { throw 'Missing Android DSP configuration' }
python "$PSScriptRoot/package-ssn-phone.py" @packageArgs
if ($LASTEXITCODE) { throw 'Feature packaging failed' }
& "$PSScriptRoot/add-ssn.ps1" -Apk $unsigned -SM8550:($Soc -eq 'SM8550') -SM8750:($Soc -eq 'SM8750')
& "$bt/zipalign.exe" -P 16 -f 4 $unsigned $output
if ($LASTEXITCODE) { throw 'zipalign failed' }
& java -cp "$bt/lib/apksigner.jar;$cli" com.android.apksigner.ApkSignerTool sign --ks $key --ks-type BKS --ks-pass pass: --key-pass pass: --ks-key-alias 'ReVanced Key' --provider-class org.bouncycastle.jce.provider.BouncyCastleProvider --v4-signing-enabled false $output
if ($LASTEXITCODE) { throw 'Signing failed' }
& "$bt/zipalign.exe" -c -P 16 4 $output
if ($LASTEXITCODE) { throw 'Misaligned app' }
$certs = & "$bt/apksigner.bat" verify --print-certs $output
if ($LASTEXITCODE -or !($certs -match 'SHA-256 digest: c57bb6b4cbf047a27e5782a5c1fc4e823beaae5f31232a79aa460b0f12d29fd8')) { throw 'Invalid BiliClean signature' }
python "$PSScriptRoot/package-ssn-phone.py" @packageArgs $output
if ($LASTEXITCODE) { throw 'Invalid package' }
if ($Host912) {
    $info = & "$bt/aapt.exe" dump badging $output
    if ($LASTEXITCODE -or !($info -match "name='tv.danmaku.bili' versionCode='9220300' versionName='9.12.0'")) { throw 'Wrong 9.12 update track' }
}
Get-FileHash $output | Format-List
