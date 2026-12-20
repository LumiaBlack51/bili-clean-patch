param([ValidateSet('arm64-v8a','x86_64')][string]$Abi='arm64-v8a')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$cache = Join-Path $root 'local/ssn'
$out = Join-Path $root "build/ssn/$Abi"
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
$bin = Join-Path $sdk 'ndk/28.2.13676358/toolchains/llvm/prebuilt/windows-x86_64/bin'
New-Item -ItemType Directory -Force $out, $cache | Out-Null

function Get-SsnAsset([string]$name,[string]$url,[string]$sha) {
    $file = Join-Path $cache $name
    if (!(Test-Path -LiteralPath $file)) {
        $temp = "$file.part"
        & curl.exe --fail --location --silent --show-error --retry 4 --continue-at - --output $temp $url
        if ($LASTEXITCODE -or (Get-FileHash $temp).Hash -ne $sha) { throw "Failed to fetch verified SSN file: $name" }
        Move-Item -LiteralPath $temp -Destination $file
    }
    if ((Get-FileHash $file).Hash -ne $sha) { throw "Unexpected SSN file: $name" }
}
$repo = 'https://raw.githubusercontent.com/std-microblock/SponsorSkipperNet/262771f36'
$ort = 'https://raw.githubusercontent.com/microsoft/onnxruntime/v1.31.0'
Get-SsnAsset 'sensevoice_encoder.onnx' "$repo/weights/sensevoice_encoder.onnx" '3c329d6578e1ca0da8bd7eea6858cb514076b930c4024954a8f848b20e7c34c2'
Get-SsnAsset 'sensevoice_cmvn.json' "$repo/weights/sensevoice_cmvn.json" '802cdc65fb0d51f656e067aead2dc7fd88cc63e2cbd50c8e13b655838e305be3'
Get-SsnAsset 'sponsor_head.onnx' "$repo/weights/sponsor_head.onnx" '1f4da522548af2270e2c1269acfbdd3ae8addb9493e512e43bc00bee2363c81d'
Get-SsnAsset 'LICENSE.ssn' "$repo/LICENSE" 'dd55d8a0f02673f8db037ecaf235311bc50c635126178048bfe7bc885a4c7106'
Get-SsnAsset 'ort.aar' 'https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.31.0/onnxruntime-android-1.31.0.aar' '72683787a80d0608a3121b967d8e1239aef48286826661c953211626690540a7'
Get-SsnAsset 'ort-LICENSE' "$ort/LICENSE" '2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c'
Get-SsnAsset 'ort-ThirdPartyNotices.txt' "$ort/ThirdPartyNotices.txt" '143764b952fdb1a7c69ce653bfba74a7744d6a8a573bfb73e235fba356c83de3'

$aar = [IO.Compression.ZipFile]::OpenRead("$cache/ort.aar")
try {
    foreach ($item in $aar.Entries) {
        if ($item.FullName -like 'headers/*.h' -or $item.FullName -like 'headers/*.inc' -or $item.FullName -eq "jni/$Abi/libonnxruntime.so") {
            [IO.Compression.ZipFileExtensions]::ExtractToFile($item, (Join-Path $out $item.Name), $true)
        }
    }
} finally { $aar.Dispose() }

$cmvn = (Get-Content -LiteralPath "$cache/sensevoice_cmvn.json" -Raw | ConvertFrom-Json).cmvn
$header = @('Mean','Scale') | ForEach-Object {
    $values = $cmvn[[int]($_ -eq 'Scale')]
    if ($values.Count -ne 560) {throw 'Expected 560 CMVN constants'}
    $numbers = ($values | ForEach-Object { $_.ToString('R',[Globalization.CultureInfo]::InvariantCulture) }) -join ','
    "static constexpr float cmvn$($_)[] = {$numbers};"
}
[IO.File]::WriteAllLines("$out/cmvn.h",$header)
$arch = if ($Abi -eq 'arm64-v8a') { 'aarch64' } else { 'x86_64' }
& "$bin/clang++.exe" "--target=$arch-linux-android24" -std=c++17 -O3 -fPIC -fvisibility=hidden -shared -static-libstdc++ '-Wl,--exclude-libs,ALL' '-Wl,-z,max-page-size=16384' '-Wl,--no-undefined' "-I$out" "$root/native/ssn/ssn.cpp" "-L$out" -lonnxruntime -lmediandk -landroid -llog -o "$out/libbiliclean_ssn.so"
if ($LASTEXITCODE) { throw 'SSN native build failed' }
Write-Output "Built SponsorSkipperNet 1.6 for $Abi"
