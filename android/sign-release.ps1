# Run in PowerShell 7 on the original signing machine after :app:assembleRelease.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$keys = Join-Path $root 'private/android-release'
$tools = Join-Path $root 'qa/private/sdk/build-tools/35.0.0'
$signer = Join-Path $tools 'lib/apksigner.jar'
$build = Join-Path $PSScriptRoot 'app/build/outputs/apk/release'
$metadata = Get-Content -LiteralPath "$build/output-metadata.json" -Raw | ConvertFrom-Json
$apk = $metadata.elements[0]
if ($metadata.applicationId -ne 'com.local.coursetable.preview' -or $apk.outputFile -ne 'app-release-unsigned.apk') {
    throw 'Unexpected Android release output'
}
$dir = Join-Path $root "dist/android-$($apk.versionName)"
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$out = Join-Path $dir "course-table-$($apk.versionName)-$($apk.versionCode).apk"
if (Test-Path -LiteralPath $out) { throw 'APK exists. Check the version code.' }
$secret = [Security.Cryptography.ProtectedData]::Unprotect(
    [IO.File]::ReadAllBytes("$keys/password.dpapi"), $null, [Security.Cryptography.DataProtectionScope]::CurrentUser)
$env:COURSE_KEY_PASS = [Convert]::ToBase64String($secret)
try {
    java -jar $signer sign --ks "$keys/release.p12" --ks-key-alias course-table --ks-pass env:COURSE_KEY_PASS --v4-signing-enabled false --out $out "$build/$($apk.outputFile)"
    if ($LASTEXITCODE) { throw 'Signing failed' }
} finally {
    Remove-Item Env:COURSE_KEY_PASS
    [Array]::Clear($secret, 0, $secret.Length)
}
java -jar $signer verify --verbose --print-certs $out
if ($LASTEXITCODE) { throw 'Verification failed' }
$sha = (Get-FileHash -LiteralPath $out -Algorithm SHA256).Hash.ToLowerInvariant()
"$sha  $(Split-Path -Leaf $out)" | Set-Content -LiteralPath "$dir/SHA256SUMS.txt" -Encoding ascii
Get-Item -LiteralPath $out | Select-Object Name, Length
Get-Content -LiteralPath "$dir/SHA256SUMS.txt"
