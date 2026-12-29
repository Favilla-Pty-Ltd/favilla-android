# sign-release.ps1 - sign the Favilla Android release build on the Forge, the owner's air-gapped
# Windows station. It needs no internet and downloads nothing.
#
# The build leaves GitHub unsigned (artifact favilla-android-release-unsigned). The app signing key
# is made, kept and used on the Forge. It never goes to GitHub, a secret included, and never touches
# a computer that is online.
#
# The artifact is one folder, copied to a USB stick as it is:
#   favilla-android-<build>-release-unsigned.apk   the build, already aligned
#   sign-release.ps1                               this script
#   sign-release.cmd                               double-click this to run the script
#   apksigner.jar, apksigner-LICENSE.txt           Android's signer (Apache 2.0)
#   SHA256SUMS                                     the checksums of the APK and of apksigner.jar
#
# What the script does, in order:
#   1. checks the unsigned APK and apksigner.jar against SHA256SUMS, and stops if either differs
#   2. checks the APK's alignment itself (it does not run zipalign: no other tool is needed)
#   3. signs with the key at C:\FavillaKeys\favilla-release.jks, alias favilla, v2 and v3
#   4. verifies the signed file, and that its certificate is the app signing key's (else deletes it)
#   5. prints the file's SHA-256 and the signing certificate's SHA-256
#
# What it writes: the signed APK and its checksum (<signed>.apk.sha256), beside the unsigned APK.
# Nothing else. It never copies the key and never writes a log.
#
# The password: apksigner asks for it at its own prompt and does not show it. This script never
# sees it, and it is never written to a file, a log or the command line.
#
# Needs Java (17 or newer; 21 is on the Forge). Double-click sign-release.cmd in the same folder: it
# runs this script from that folder and keeps the window open. By hand it is:
#   powershell -ExecutionPolicy Bypass -File .\sign-release.ps1
param(
    [string]$Apk = "",              # default: the newest *-release-unsigned.apk beside this script
    [string]$Alias = "favilla",
    [string]$Out = "",              # default: the same name without "-unsigned", beside the unsigned APK
    [string]$TestKeystore = "",     # CI only: a throwaway key. The owner's key is read from one place only.
    [string]$TestCertificate = ""   # CI only, with -TestKeystore: the certificate the throwaway key must have.
)
# The app signing key's certificate (SHA-256). Anything signed with another key is deleted and the script
# stops: a file signed with the wrong key would not install over the app people already have.
$Certificate = "F8:B9:52:2D:E1:63:CA:85:50:72:D4:F5:CD:34:C2:0D:B5:03:CD:0D:8E:1A:56:23:54:EB:50:EC:39:70:50:72"
if ($TestKeystore) { $Certificate = $TestCertificate }
# The one place the app signing key is read from.
$Keystore = "C:\FavillaKeys\favilla-release.jks"
if ($TestKeystore) { $Keystore = $TestKeystore }
$Apksigner = ""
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
$Apksigner = Join-Path $here "apksigner.jar"
if (-not $Apk) {
    $found = Get-ChildItem -Path $here -Filter "*-release-unsigned.apk" | Sort-Object LastWriteTime | Select-Object -Last 1
    if (-not $found) { Stop-With "No *-release-unsigned.apk beside this script. Unzip the whole artifact into one folder, or give -Apk." }
    $Apk = $found.FullName
}
if (-not (Test-Path -LiteralPath $Apk)) { Stop-With "No such APK: $Apk" }
if (-not (Test-Path -LiteralPath $Apksigner)) { Stop-With "apksigner.jar is not beside this script. Unzip the whole artifact into one folder." }
if (-not (Test-Path -LiteralPath $Keystore)) { Stop-With "No keystore at $Keystore. The app signing key is read from there and nowhere else." }
if (-not (Get-Command java -ErrorAction SilentlyContinue)) { Stop-With "Java is not installed (or not on the PATH). Install Java 17 or newer, open a new window, and run this again." }
$Apk = (Resolve-Path -LiteralPath $Apk).Path
if (-not $Out) { $Out = $Apk -replace "-unsigned\.apk$", ".apk" }
if ($Out -eq $Apk) { $Out = $Apk -replace "\.apk$", "-signed.apk" }

if ($TestKeystore) { Write-Host "TEST: signing with a throwaway key, not the app signing key." -ForegroundColor Yellow }

# 1. The files on the stick are the ones CI made: check them against SHA256SUMS before anything else.
$sums = Join-Path (Split-Path -Parent $Apk) "SHA256SUMS"
if (-not (Test-Path -LiteralPath $sums)) { Stop-With "No SHA256SUMS beside the APK. Copy the whole folder to the stick as it is." }
$want = @{}
foreach ($line in Get-Content -LiteralPath $sums) {
    if ($line -match "^([0-9a-fA-F]{64})\s+\*?(.+)$") { $want[$Matches[2].Trim()] = $Matches[1].ToLower() }
}
foreach ($f in @($Apk, $Apksigner)) {
    $name = Split-Path -Leaf $f
    if (-not $want.ContainsKey($name)) { Stop-With "SHA256SUMS does not list $name. Do not sign: copy the whole folder again." }
    $got = (Get-FileHash -LiteralPath $f -Algorithm SHA256).Hash.ToLower()
    if ($got -ne $want[$name]) { Stop-With "$name does not match SHA256SUMS (it has $got). Do not sign: the file changed on the way. Copy the whole folder again." }
    Write-Host "Checksum ok    : $name"
}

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

# Windows PowerShell 5.1 turns anything a program prints as a warning into an error that stops the
# script when errors are set to stop. apksigner may print warnings while it verifies, so for this one
# call errors do not stop the script; its own exit code is what is checked.
$ErrorActionPreference = "Continue"
$report = & java -jar $Apksigner verify --min-sdk-version 24 --verbose --print-certs $Out 2>&1 | ForEach-Object { "$_" }
$verified = $LASTEXITCODE
$ErrorActionPreference = "Stop"
if ($verified -ne 0) {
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
if ($Certificate -and ($certColons -ne $Certificate.ToUpper())) {
    Remove-Item -LiteralPath $Out -ErrorAction SilentlyContinue
    Stop-With "This was signed with another key than the app signing key (its certificate is $certColons), so the signed file was deleted. The keystore at $Keystore is not the right one."
}
$file = (Get-FileHash -LiteralPath $Out -Algorithm SHA256).Hash.ToLower()

Write-Host ""
Write-Host "Signed and verified (v2 and v3)." -ForegroundColor Green
Write-Host "Signed by            : $who"
# The signed file's checksum goes back on the stick beside it. Nothing else is written.
$sumFile = "$Out.sha256"
[System.IO.File]::WriteAllText($sumFile, "$file  $(Split-Path -Leaf $Out)`n")
Write-Host "File                 : $Out"
Write-Host "Checksum file        : $sumFile"
Write-Host "File SHA-256         : $file"
Write-Host "Certificate SHA-256  : $cert"
Write-Host "  for assetlinks.json: $certColons"
if ($who -match "debug" -or $who -match "throwaway") {
    Write-Host ""
    Write-Host "WARNING: this looks like a debug or throwaway key, not the app signing key. Do not publish this file." -ForegroundColor Yellow
}
