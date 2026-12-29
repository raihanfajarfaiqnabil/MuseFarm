@echo off
set "SELF=%~f0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$s = Get-Content -Raw -LiteralPath $env:SELF; Invoke-Expression $s.Substring($s.IndexOf('#PS#' + 'BEGIN'))"
echo.
pause
exit /b

#PS#BEGIN
$ErrorActionPreference = 'Stop'
# Di luar Documents: folder itu sering dialihkan ke OneDrive atau dijaga Windows.
$folder = Join-Path $env:USERPROFILE 'MuseFarm-kunci'
$store = Join-Path $folder 'debug.keystore'

function Find-Keytool {
    $cmd = Get-Command keytool -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $places = "$env:ProgramFiles\Eclipse Adoptium\*\bin\keytool.exe",
              "$env:ProgramFiles\Java\*\bin\keytool.exe",
              "$env:ProgramFiles\Android\Android Studio\jbr\bin\keytool.exe"
    Get-Item $places -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty FullName
}

$keytool = Find-Keytool
if (-not $keytool) {
    Write-Host 'Java belum ada di laptop ini.'
    if ((Read-Host 'Pasang Java gratis (Eclipse Temurin 17) sekarang? (y/t)') -ne 'y') { return }
    winget install --id EclipseAdoptium.Temurin.17.JDK -e
    $keytool = Find-Keytool
    if (-not $keytool) { Write-Host 'Java belum terbaca. Tutup jendela ini, lalu jalankan file ini lagi.'; return }
}

New-Item -ItemType Directory -Force -Path $folder | Out-Null
if (Test-Path $store) {
    Write-Host 'Kunci sudah ada, dipakai lagi (tidak ditimpa).'
} else {
    & $keytool -genkeypair -keystore $store -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=MuseFarm'
    if ($LASTEXITCODE -ne 0) { Write-Host 'Gagal membuat kunci.'; return }
}

$sha1 = & $keytool -list -v -keystore $store -storepass android -alias androiddebugkey | Select-String 'SHA1:'
[Convert]::ToBase64String([IO.File]::ReadAllBytes($store)) | Set-Clipboard

Write-Host ''
Write-Host "Kunci disimpan di: $store"
Write-Host 'Cadangkan file itu di tempat aman. Jangan dikirim ke siapa pun.'
Write-Host ''
Write-Host 'LANGKAH 1 - GitHub (halamannya akan terbuka):'
Write-Host '  Name  : ANDROID_KEYSTORE_BASE64'
Write-Host '  Secret: tekan Ctrl+V (sudah tersalin), lalu klik Add secret'
Start-Process 'https://github.com/raihanfajarfaiqnabil/MuseFarm/settings/secrets/actions/new'
Read-Host 'Sudah? Tekan Enter' | Out-Null
Set-Clipboard -Value ' '

Write-Host ''
Write-Host 'LANGKAH 2 - Firebase (halamannya akan terbuka):'
Write-Host '  Pilih MuseFarm Android, klik Add fingerprint, tempel SHA-1 ini, lalu Save:'
Write-Host "  $sha1"
($sha1 -replace '.*SHA1:\s*', '') | Set-Clipboard
Write-Host '  (SHA-1 sudah tersalin, tinggal Ctrl+V)'
Start-Process 'https://console.firebase.google.com/project/musefarmapp/settings/general'
