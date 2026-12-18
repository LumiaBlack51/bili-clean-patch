param([switch]$ExitReport)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
$bt = Join-Path $sdk 'build-tools/35.0.0'
$android = Join-Path $sdk 'platforms/android-35/android.jar'
function Build-TestApk([string]$out, [string]$apkName, [string]$manifest, [int]$minApi, [string[]]$sources) {
    New-Item -ItemType Directory -Force "$out/classes", "$out/dex" | Out-Null
    & javac -encoding UTF-8 -source 8 -target 8 -cp $android -d "$out/classes" @sources
    if ($LASTEXITCODE) { throw 'Test compilation failed' }
    & jar cf "$out/classes.jar" -C "$out/classes" .
    if ($LASTEXITCODE) { throw 'Test JAR creation failed' }
    & "$bt/d8.bat" --lib $android --min-api $minApi --output "$out/dex" "$out/classes.jar"
    if ($LASTEXITCODE) { throw 'Test DEX failed' }
    & "$bt/aapt2.exe" link -o "$out/tests-unsigned.apk" --manifest $manifest -I $android
    if ($LASTEXITCODE) { throw 'Test manifest failed' }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::Open("$out/tests-unsigned.apk",[IO.Compression.ZipArchiveMode]::Update)
    try { [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,"$out/dex/classes.dex",'classes.dex') | Out-Null } finally { $zip.Dispose() }
    & "$bt/zipalign.exe" -f 4 "$out/tests-unsigned.apk" "$out/$apkName"
    if ($LASTEXITCODE) { throw 'Test alignment failed' }
    & java -cp "$bt/lib/apksigner.jar;$root/local/revanced-cli.jar" com.android.apksigner.ApkSignerTool sign --ks "$root/local/avd-test.keystore" --ks-type BKS --ks-pass pass: --key-pass pass: --ks-key-alias 'ReVanced Key' --provider-class org.bouncycastle.jce.provider.BouncyCastleProvider "$out/$apkName"
    if ($LASTEXITCODE) { throw 'Test signing failed' }
    & "$bt/apksigner.bat" verify "$out/$apkName"
    if ($LASTEXITCODE) { throw 'Test signature verification failed' }
    Write-Output "Built and verified $out/$apkName"
}

if ($ExitReport) {
    $dir = Join-Path $root 'tests/exit-report'
    $sources = @(Get-ChildItem "$dir/*.java" -File | ForEach-Object FullName)
    Build-TestApk "$root/build/exit-report" 'BiliClean-crash-diagnostics.apk' "$dir/AndroidManifest.xml" 31 $sources
    return
}

$out = Join-Path $root 'build/host-tests'
New-Item -ItemType Directory -Force $out | Out-Null
$mapping = Get-Content "$root/upstream/integrations/app/build/outputs/mapping/release/mapping.txt" -Raw
function MappingBlock([string]$name) {
    # R8 metadata comments may start at column zero; stop only at the next class header.
    $match = [regex]::Match($mapping,'(?ms)^'+[regex]::Escape($name)+' -> (?<name>[^:]+):\r?\n(?<body>.*?)(?=^[^ #\r\n][^\r\n]* -> [^:]+:|\z)')
    if (!$match.Success) { throw "Missing mapping for $name" }
    return $match
}
$settingsMap = MappingBlock 'app.revanced.bilibili.settings.Settings'
$settingMap = MappingBlock 'app.revanced.bilibili.settings.Setting'
$ads = [regex]::Match($settingsMap.Groups['body'].Value,'BooleanSetting CleanAds -> (\w+)').Groups[1].Value
$banner = [regex]::Match($settingsMap.Groups['body'].Value,'BooleanSetting CleanHomeBanner -> (\w+)').Groups[1].Value
$promotion = [regex]::Match($settingsMap.Groups['body'].Value,'BooleanSetting CleanPromotion -> (\w+)').Groups[1].Value
$paid = [regex]::Match($settingsMap.Groups['body'].Value,'BooleanSetting CleanPaidPromotion -> (\w+)').Groups[1].Value
$drama = [regex]::Match($settingsMap.Groups['body'].Value,'BooleanSetting CleanShortDrama -> (\w+)').Groups[1].Value
if (!$drama) { throw 'Missing short drama mapping' }
$shopping = [regex]::Match($settingsMap.Groups['body'].Value,'BooleanSetting CleanShoppingBag -> (\w+)').Groups[1].Value
$courses = [regex]::Match($settingsMap.Groups['body'].Value,'BooleanSetting CleanSelectedCourses -> (\w+)').Groups[1].Value
$storyCourses = [regex]::Match($settingsMap.Groups['body'].Value,'BooleanSetting CleanStoryCourses -> (\w+)').Groups[1].Value
$lockedUpower = [regex]::Match($settingsMap.Groups['body'].Value,'BooleanSetting CleanLockedUpower -> (\w+)').Groups[1].Value
$mall = [regex]::Match($settingsMap.Groups['body'].Value,'BooleanSetting CleanMall -> (\w+)').Groups[1].Value
if (!$banner -or !$promotion -or !$mall -or !$paid -or !$shopping -or !$courses -or !$storyCourses -or !$lockedUpower) { throw 'Missing content setting mappings' }
$value = [regex]::Match($settingMap.Groups['body'].Value,'java.lang.Object value -> (\w+)').Groups[1].Value
if (!$ads -or !$value) { throw 'Missing settings field mappings' }
$runtimeMap = MappingBlock 'app.revanced.bilibili.clean.CleanRuntime'
$segmentMap = MappingBlock 'app.revanced.bilibili.clean.SkipEngine$Segment'
$engineField = [regex]::Match($runtimeMap.Groups['body'].Value,'SkipEngine engine -> (\w+)').Groups[1].Value
$segmentCategory = [regex]::Match($segmentMap.Groups['body'].Value,'java.lang.String category -> (\w+)').Groups[1].Value
$segmentAction = [regex]::Match($segmentMap.Groups['body'].Value,'java.lang.String action -> (\w+)').Groups[1].Value
if (!$engineField -or !$segmentCategory -or !$segmentAction) { throw 'Missing manual fixture mappings' }
@"
package app.biliclean.tests;
final class GeneratedNames {
static final String SETTINGS = "$($settingsMap.Groups['name'].Value)";
static final String SETTING = "$($settingMap.Groups['name'].Value)";
static final String ADS = "$ads";
static final String BANNER = "$banner";
static final String PROMOTION = "$promotion";
static final String PAID = "$paid";
static final String DRAMA = "$drama";
static final String SHOPPING = "$shopping";
static final String COURSES = "$courses";
static final String STORY_COURSES = "$storyCourses";
static final String LOCKED_UPOWER = "$lockedUpower";
static final String MALL = "$mall";
static final String VALUE = "$value";
static final String ENGINE_FIELD = "$engineField";
static final String SEGMENT = "$($segmentMap.Groups['name'].Value)";
static final String SEGMENT_CATEGORY = "$segmentCategory";
static final String SEGMENT_ACTION = "$segmentAction";
}
"@ | Set-Content "$out/GeneratedNames.java"
$sources = @(
    "$root/tests/android/SplashEntryTest.java"
    "$root/tests/android/HostModelTest.java"
    "$root/tests/android/ContentFilterTest.java"
    "$root/tests/android/PaidPromotionTest.java"
    "$root/tests/android/ShoppingBagTest.java"
    "$root/tests/android/CourseFilterTest.java"
    "$root/tests/android/UpowerFilterTest.java"
    "$root/tests/android/NavigationTest.java"
    "$root/tests/android/AirbornePlaybackTest.java"
    "$root/tests/android/PlaybackControlsTest.java"
    "$root/tests/android/StoryPlaybackTest.java"
    "$root/tests/android/ManualStoryEntryTest.java"
    "$root/tests/android/GlobalTimerTest.java"
    "$out/GeneratedNames.java"
)
Build-TestApk $out 'host-tests.apk' "$root/tests/android/AndroidManifest.xml" 24 $sources
