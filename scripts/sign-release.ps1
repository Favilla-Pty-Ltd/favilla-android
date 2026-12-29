# sign-release.ps1 - sign the Favilla Android release build on the owner's own computer.
#
# The build leaves GitHub unsigned (artifact favilla-android-release-unsigned): the app signing key is
# the owner's, made and kept on their computer, and never goes to GitHub, a secret included.
# This script signs that APK with the owner's keystore, checks the result, and prints the file's
# SHA-256 and the signing certificate's SHA-256 (the one the website's assetlinks.json needs).
#
# Needs only Java (17 or newer). apksigner.jar comes in the same folder as this script.
#
# The password: apksigner asks for it at the prompt and does not show it. This script never sees it,
# and it is never written to a file, a log or the command line.
#
# Run it from the folder the artifact was unzipped into:
#   powershell -ExecutionPolicy Bypass -File .\sign-release.ps1
#
# It does not run zipalign (that is not a Java tool). The build is aligned when it is made, and CI
# refuses a build that is not; this script checks the alignment again itself and stops if it is off.
param(
    [string]$Apk = "",                                         # default: the newest *-release-unsigned.apk beside this script
    [string]$Keystore = "C:\FavillaKeys\favilla-release.jks",
    [string]$Alias = "favilla",
    [string]$Out = "",                                         # default: the same name without "-unsigned"
    [string]$Apksigner = ""                                    # default: apksigner.jar beside this script
)
$ErrorActionPreference = "Stop"

function Stop-With([string]$why) {
    Write-Host ""
    Write-Host "STOPPED: $why" -ForegroundColor Red
    exit 1
}

# Every stored (uncompressed) file in an APK must start on a 4-byte boundary, or Android refuses to
# install it. Returns "" when the APK is aligned, else the first file that is not.
function Test-Aligned([string]$path) {
    $b = [System.IO.File]::ReadAllBytes($path)
    $i = $b.Length - 22
    while ($i -ge 0 -and -not ($b[$i] -eq 0x50 -and $b[$i + 1] -eq 0x4b -and $b[$i + 2] -eq 0x05 -and $b[$i + 3] -eq 0x06)) { $i-- }
    if ($i -lt 0) { return "(not a zip file)" }
    $count = [int][BitConverter]::ToUInt16($b, $i + 10)
    $p = [int][BitConverter]::ToUInt32($b, $i + 16)
    for ($n = 0; $n -lt $count; $n++) {
        if ([BitConverter]::ToUInt32($b, $p) -ne 0x02014b50) { return "(a damaged zip file)" }
        $method = [int][BitConverter]::ToUInt16($b, $p + 10)
        $nameLen = [int][BitConverter]::ToUInt16($b, $p + 28)
        $extraLen = [int][BitConverter]::ToUInt16($b, $p + 30)
        $commentLen = [int][BitConverter]::ToUInt16($b, $p + 32)
        $local = [int][BitConverter]::ToUInt32($b, $p + 42)
        if ($method -eq 0) {
            $data = $local + 30 + [int][BitConverter]::ToUInt16($b, $local + 26) + [int][BitConverter]::ToUInt16($b, $local + 28)
            if (($data % 4) -ne 0) { return [System.Text.Encoding]::UTF8.GetString($b, $p + 46, $nameLen) }
        }
        $p += 46 + $nameLen + $extraLen + $commentLen
    }
    return ""
}

$here = Split-Path -Parent $MyInvocation.MyCommand.Path
if (-not $Apksigner) { $Apksigner = Join-Path $here "apksigner.jar" }
if (-not $Apk) {
    $found = Get-ChildItem -Path $here -Filter "*-release-unsigned.apk" | Sort-Object LastWriteTime | Select-Object -Last 1
    if (-not $found) { Stop-With "No *-release-unsigned.apk beside this script. Unzip the whole artifact into one folder, or give -Apk." }
    $Apk = $found.FullName
}
if (-not (Test-Path -LiteralPath $Apk)) { Stop-With "No such APK: $Apk" }
if (-not (Test-Path -LiteralPath $Apksigner)) { Stop-With "apksigner.jar is not beside this script. Unzip the whole artifact into one folder." }
if (-not (Test-Path -LiteralPath $Keystore)) { Stop-With "No keystore at $Keystore. Give its place with -Keystore." }
if (-not (Get-Command java -ErrorAction SilentlyContinue)) { Stop-With "Java is not installed (or not on the PATH). Install Java 17 or newer, open a new window, and run this again." }
$Apk = (Resolve-Path -LiteralPath $Apk).Path
if (-not $Out) { $Out = $Apk -replace "-unsigned\.apk$", ".apk" }
if ($Out -eq $Apk) { $Out = $Apk -replace "\.apk$", "-signed.apk" }

Write-Host "Unsigned build : $Apk"
Write-Host "Keystore       : $Keystore (alias $Alias)"
Write-Host "Signed build   : $Out"

$off = Test-Aligned $Apk
if ($off) { Stop-With "This APK is not aligned ($off). Do not sign it: download the artifact again, and if it is the same, tell the app chat." }

Write-Host ""
Write-Host "apksigner now asks for the keystore's password. It is not shown as you type."
# The app needs Android 14, where v3 alone would do, and apksigner then leaves v2 out. Naming an older
# Android here makes it write both v2 and v3, as asked for (firmware issue #174). It does not change
# which phones can install the app.
& java -jar $Apksigner sign --ks $Keystore --ks-key-alias $Alias --min-sdk-version 24 `
    --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false `
    --out $Out $Apk
if ($LASTEXITCODE -ne 0) { Stop-With "apksigner did not sign it (a wrong password, or a wrong alias). Nothing was changed." }

$report = & java -jar $Apksigner verify --min-sdk-version 24 --verbose --print-certs $Out 2>&1 | ForEach-Object { "$_" }
if ($LASTEXITCODE -ne 0) {
    $report | ForEach-Object { Write-Host $_ }
    Remove-Item -LiteralPath $Out -ErrorAction SilentlyContinue
    Stop-With "The signed file did not verify, so it was deleted."
}
$v2 = $report | Where-Object { $_ -match "APK Signature Scheme v2\): true" }
$v3 = $report | Where-Object { $_ -match "APK Signature Scheme v3\): true" }
if (-not $v2 -or -not $v3) {
    $report | ForEach-Object { Write-Host $_ }
    Remove-Item -LiteralPath $Out -ErrorAction SilentlyContinue
    Stop-With "The signed file is not signed with both v2 and v3, so it was deleted."
}
$who = ($report | Where-Object { $_ -match "certificate DN:" } | Select-Object -First 1) -replace "^.*certificate DN:\s*", ""
$cert = ($report | Where-Object { $_ -match "certificate SHA-256 digest:" } | Select-Object -First 1) -replace "^.*digest:\s*", ""
if (-not $cert) { Stop-With "Could not read the certificate's SHA-256 from apksigner. The signed file is at $Out but was not fully checked." }
$certColons = (($cert.ToUpper() -split "(.{2})") | Where-Object { $_ }) -join ":"
$file = (Get-FileHash -LiteralPath $Out -Algorithm SHA256).Hash.ToLower()

Write-Host ""
Write-Host "Signed and verified (v2 and v3)." -ForegroundColor Green
Write-Host "Signed by            : $who"
Write-Host "File                 : $Out"
Write-Host "File SHA-256         : $file"
Write-Host "Certificate SHA-256  : $cert"
Write-Host "  for assetlinks.json: $certColons"
if ($who -match "debug" -or $who -match "throwaway") {
    Write-Host ""
    Write-Host "WARNING: this looks like a debug or throwaway key, not the app signing key. Do not publish this file." -ForegroundColor Yellow
}
