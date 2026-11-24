param(
    [Parameter(Mandatory)][string]$UnsignedApk,
    [Parameter(Mandatory)][string]$OutputApk,
    [string]$SigningDirectory = "$env:USERPROFILE/.android/boluomi-release",
    [string]$LegacyKeystore = "$env:USERPROFILE/.android/debug.keystore",
    [string]$ApkSigner = "$env:LOCALAPPDATA/Android/Sdk/build-tools/36.0.0/apksigner.bat"
)

$ErrorActionPreference = 'Stop'
$inputPath = (Resolve-Path -LiteralPath $UnsignedApk).Path
$outputPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputApk)
if ($inputPath -eq $outputPath) { throw 'Specify a separate path for the signed APK.' }

$releaseKey = (Resolve-Path -LiteralPath (Join-Path $SigningDirectory 'release.p12')).Path
$lineage = (Resolve-Path -LiteralPath (Join-Path $SigningDirectory 'signing-lineage.bin')).Path
$legacyKey = (Resolve-Path -LiteralPath $LegacyKeystore).Path
$passwordPath = Join-Path $SigningDirectory 'release-password.dpapi'
$tempApk = "$outputPath.$([Guid]::NewGuid().ToString('N')).apk"
$previousPassword = $env:BOLUOMI_RELEASE_PASSWORD

try {
    if (-not $env:BOLUOMI_RELEASE_PASSWORD) {
        $secret = Get-Content -LiteralPath $passwordPath | ConvertTo-SecureString
        $env:BOLUOMI_RELEASE_PASSWORD = [pscredential]::new('release', $secret).GetNetworkCredential().Password
    }
    & $ApkSigner sign --rotation-min-sdk-version 33 --lineage $lineage `
        --ks $legacyKey --ks-key-alias androiddebugkey --ks-pass pass:android `
        --next-signer --ks $releaseKey --ks-key-alias boluomi-release --ks-pass env:BOLUOMI_RELEASE_PASSWORD `
        --out $tempApk $inputPath
    if ($LASTEXITCODE -ne 0) { throw 'APK signing failed.' }

    & $ApkSigner verify --min-sdk-version 33 --print-certs $tempApk
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
    Move-Item -LiteralPath $tempApk -Destination $outputPath -Force
} finally {
    $env:BOLUOMI_RELEASE_PASSWORD = $previousPassword
    foreach ($file in @($tempApk, "$tempApk.idsig")) {
        if (Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file }
    }
}
