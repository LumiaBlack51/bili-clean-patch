param([string]$Serial='emulator-5572', [switch]$Video, [switch]$Full, [switch]$RepeatReal)
if ($Full -and $RepeatReal) { throw 'Select one video test mode' }
if ($Full -or $RepeatReal) { $Video = $true }
$ErrorActionPreference='Stop'
if ($Serial -notmatch '^emulator-[0-9]+$') { throw 'Use a test AVD' }
$root=Split-Path $PSScriptRoot -Parent
$sdk=$env:ANDROID_HOME
$bt="$sdk/build-tools/35.0.0"
$android="$sdk/platforms/android-35/android.jar"
$out="$root/build/ssn/test"
function Invoke-SsnTool([string]$Tool,[string[]]$Arguments) {
    & $Tool @Arguments
    if ($LASTEXITCODE) { throw "Failed: $Tool" }
}
New-Item -ItemType Directory -Force "$out/classes","$out/dex" | Out-Null
Invoke-SsnTool javac @('-encoding','UTF-8','-source','8','-target','8','-cp',$android,'-d',"$out/classes","$root/tests/ssn/SsnTest.java","$root/tests/ssn/VideoProbeActivity.java","$root/tests/ssn/VideoProbeTest.java")
Invoke-SsnTool jar @('cf',"$out/test.jar",'-C',"$out/classes",'.')
Invoke-SsnTool "$bt/d8.bat" @('--lib',$android,'--min-api','24','--output',"$out/dex","$out/test.jar")
Invoke-SsnTool "$bt/aapt2.exe" @('link','-o',"$out/test.apk",'--manifest',"$root/tests/ssn/AndroidManifest.xml",'-I',$android)
$zip=[IO.Compression.ZipFile]::Open("$out/test.apk",[IO.Compression.ZipArchiveMode]::Update)
try {
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,"$out/dex/classes.dex",'classes.dex') | Out-Null
    if ($Video) {
        $clips = if ($Full) { @('full480.mp4') } elseif ($RepeatReal) { @('real480.mp4') } else { @('real480.mp4','stress1080.mp4') }
        foreach ($clip in $clips) {
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,"$root/local/ssn/$clip","assets/$clip",[IO.Compression.CompressionLevel]::NoCompression) | Out-Null
        }
    }
    foreach ($bv in 'BV1CsgczHEXF','BV1UUXhBvEos','BV1DNQUYsEqU','BV19drWB4ELi') {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,"$root/local/ssn/$bv.m4a","assets/$bv.m4a") | Out-Null
    }
} finally { $zip.Dispose() }
& "$PSScriptRoot/add-ssn.ps1" -Apk "$out/test.apk" -Abi x86_64
Invoke-SsnTool "$bt/zipalign.exe" @('-f','-P','16','4',"$out/test.apk","$out/aligned.apk")
if (!(Test-Path "$out/test.jks")) {
    Invoke-SsnTool keytool @('-genkeypair','-keystore',"$out/test.jks",'-storepass','android','-alias','debug','-keyalg','RSA','-dname','CN=SSN local debug','-validity','365')
}
Invoke-SsnTool "$bt/apksigner.bat" @('sign','--ks',"$out/test.jks",'--ks-pass','pass:android',"$out/aligned.apk")
$adb="$sdk/platform-tools/adb.exe"
Invoke-SsnTool $adb @('-s',$Serial,'install','-r',"$out/aligned.apk")
$testName = if ($Video) { 'VideoProbeTest' } else { 'SsnTest' }
$result = Invoke-SsnTool $adb @('-s',$Serial,'shell','am','instrument','-w','-e','full',($Full.ToString().ToLowerInvariant()),'-e','repeatReal',($RepeatReal.ToString().ToLowerInvariant()),"app.biliclean.ssntest/app.revanced.bilibili.clean.$testName")
$result
if ($result -notcontains 'INSTRUMENTATION_CODE: -1') { throw 'SSN smoke test failed' }
