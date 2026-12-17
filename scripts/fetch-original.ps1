param(
    [ValidateSet('9.12.0', '9.21.0', '9.22.0')]
    [string]$Version = '9.22.0'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$local = Join-Path $root 'local'
New-Item -ItemType Directory -Force $local | Out-Null
$inputsByVersion = @{
    '9.22.0' = @('official-9.22.0.apk', 'd3809542d1fd05dd801f48ff3202a6f9343d6556e46f631c6eca93a4a4be70e1')
    '9.12.0' = @('official.apk', 'b9c62efed1452c21a070919a9d937428ab6b7308a4d9e066d282392f50333f31')
    '9.21.0' = @('official-9.21.0.apk', '2c6bdb29109252d2dd1654f5daa79decb1b475aa3d40269aef29d0da5eaf51c6')
}
$fileName, $expected = $inputsByVersion[$Version]
$target = Join-Path $local $fileName
if (!(Test-Path $target)) {
    $download = Join-Path $local ("official-download-{0}.apk" -f [guid]::NewGuid())
    if ($Version -ne '9.22.0') { throw "Supply the archived $Version input at $target" }
    $url = 'https://dl.hdslb.com/mobile/pack/android64/32338896/iBiliPlayer-release-9.22.0-b32338896.apk'
    Invoke-WebRequest -Uri $url -UserAgent 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/129.0.0.0 Mobile Safari/537.36' -OutFile $download -TimeoutSec 900 -MaximumRetryCount 2 -RetryIntervalSec 2
    if ((Get-FileHash -LiteralPath $download -Algorithm SHA256).Hash -ne $expected) {
        throw "Downloaded APK differs from the pinned $Version input. Retained for inspection at $download"
    }
    Move-Item -LiteralPath $download -Destination $target
}
if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -ne $expected) { throw "Unexpected SHA-256 for $target" }
Write-Output "Verified official $Version input at $target"
