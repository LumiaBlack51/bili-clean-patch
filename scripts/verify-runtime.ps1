param([Parameter(Mandatory)][string]$Apk)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$official = Join-Path $root 'local/official-9.22.0.apk'
& (Join-Path $PSScriptRoot 'fetch-original.ps1') -Version '9.22.0'

function Get-LibraryHashes([string]$File) {
    $zip = [IO.Compression.ZipFile]::OpenRead((Resolve-Path -LiteralPath $File).Path)
    $hashes = @{}
    try {
        foreach ($entry in $zip.Entries) {
            if (!$entry.FullName.StartsWith('lib/') -or !$entry.Name) { continue }
            $stream = $entry.Open()
            try { $hashes.Add($entry.FullName, (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash) }
            finally { $stream.Dispose() }
        }
    } finally { $zip.Dispose() }
    return $hashes
}

$expected = Get-LibraryHashes $official
$actual = Get-LibraryHashes $Apk
if ($expected.Count -ne 94 -or $actual.Count -ne $expected.Count) { throw 'Unexpected native library count' }
$expected['lib/arm64-v8a/libbili.so'] = 'ba57caa379572ccc0a4f5a207b0361dd82822d25aec3cb77cfaf5c48a7dd2271'
foreach ($name in $expected.Keys) {
    if ($actual[$name] -ne $expected[$name]) { throw "Unexpected native library: $name" }
}
Write-Output 'Verified 93 original libraries and the BiliClean 0.4.9 compatibility runtime.'
