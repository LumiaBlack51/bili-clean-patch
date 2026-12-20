# Run on the staging APK before zipalign and signing. The patcher only merges dex.
param([Parameter(Mandatory)][string]$Apk, [ValidateSet('arm64-v8a','x86_64')][string]$Abi='arm64-v8a', [switch]$SM8550, [switch]$SM8750)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$zip = [IO.Compression.ZipFile]::Open((Resolve-Path -LiteralPath $Apk).Path,[IO.Compression.ZipArchiveMode]::Update)
try {
    function Add-SsnEntry([string]$Source,[string]$Name) {
        if ($zip.GetEntry($Name)) { throw "Duplicate SSN entry: $Name" }
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,$Source,$Name,[IO.Compression.CompressionLevel]::NoCompression) | Out-Null
    }
    foreach ($name in 'libbiliclean_ssn.so','libonnxruntime.so') {
        Add-SsnEntry "$root/build/ssn/$Abi/$name" "lib/$Abi/$name"
    }
    foreach ($name in 'sensevoice_encoder.onnx','sponsor_head.onnx','LICENSE.ssn','ort-LICENSE','ort-ThirdPartyNotices.txt') {
        Add-SsnEntry "$root/local/ssn/$name" "assets/ssn/$name"
    }
    if ($SM8550 -or $SM8750) {
        if ($SM8550 -and $SM8750) { throw 'Select one NPU architecture' }
        if ($Abi -ne 'arm64-v8a') { throw 'QNN requires arm64-v8a' }
        $arch = if ($SM8750) { 'V79' } else { 'V73' }
        $phone = "$root/local/phone-ssn"
        foreach ($name in 'libonnxruntime_providers_qnn.so','libQnnHtp.so',"libQnnHtp${arch}Skel.so","libQnnHtp${arch}Stub.so",'libQnnSystem.so') {
            Add-SsnEntry "$phone/qnn/$name" "lib/$Abi/$name"
        }
        Add-SsnEntry "$phone/qnn/LICENSE.pdf" 'assets/ssn/QNN-LICENSE.pdf'
        if ($SM8750) { $phone = "$phone/SM8750" }
        foreach ($name in 'hybrid.onnx','hybrid_qnn.bin') {
            Add-SsnEntry "$phone/$name" "assets/ssn/$name"
        }
    }
} finally { $zip.Dispose() }
