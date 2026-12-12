# Run with PowerShell 7 on the release machine after :app:assembleRelease.
# Signing happens outside Gradle to keep the password out of build caches.
param(
    [Parameter(Mandatory)][string]$OutputApk,
    [string]$KeyDir = (Join-Path $HOME '.termfold-signing'),
    [string]$BuildTools = (Join-Path $env:ANDROID_HOME 'build-tools/36.0.0')
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$apk = Join-Path $root 'app/build/outputs/apk/release/TermFold-release.apk'
$signer = Join-Path $BuildTools 'apksigner.bat'
$expected = 'fd47e6e52e2224bc86edfecffbdd04747410999cd0570724b527a6071ce6605a'
$keystore = Join-Path $KeyDir 'termfold-release.p12'
if (Test-Path -LiteralPath $OutputApk) { throw 'Choose an unused output path.' }
if (!(Test-Path -LiteralPath $keystore)) { throw 'Restore the original Mobile keystore before signing.' }
$secure = Get-Content -LiteralPath (Join-Path $KeyDir 'signing.dpapi') | ConvertTo-SecureString
try {
    $env:TF_APKSIGN_SECRET = [Net.NetworkCredential]::new('', $secure).Password
    & $signer sign --ks $keystore --ks-key-alias termfold --ks-pass env:TF_APKSIGN_SECRET --out $OutputApk $apk
    if ($LASTEXITCODE) { throw 'Signing failed.' }
} finally {
    Remove-Item Env:TF_APKSIGN_SECRET -ErrorAction SilentlyContinue
    $secure.Dispose()
}
$report = & $signer verify --verbose --print-certs $OutputApk
if ($LASTEXITCODE -or $report -notcontains "Signer #1 certificate SHA-256 digest: $expected") {
    throw 'Unexpected signer or invalid signature. Do not distribute this APK.'
}
Get-FileHash -LiteralPath $OutputApk -Algorithm SHA256
