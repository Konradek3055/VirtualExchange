# Przywracanie bazy VirtualExchange z kopii zapasowej.
#   VirtualExchange.bat → 4            – wybór kopii z listy, próba, potwierdzenie, przywrócenie
#   tools\serwer\restore_backup.ps1 -Check          – tylko próba (np. raz w miesiącu: czy kopie da się przywrócić)
#   tools\serwer\restore_backup.ps1 -File <plik>    – konkretny plik
# Przywracanie wymaga zatrzymanego serwera (Ctrl+C w jego oknie). Obecna baza nie jest kasowana – trafia do
# backend\przed-przywroceniem\<data>, więc całą operację da się cofnąć.
param([string]$File = "", [switch]$Check)
$ErrorActionPreference = "Stop"

$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path   # główny folder VirtualExchange
Set-Location "$Root\backend"
$py = ".venv\Scripts\python.exe"
if (-not (Test-Path $py)) { Write-Host "Brak środowiska .venv – uruchom najpierw serwer (VirtualExchange.bat → 1)." -ForegroundColor Red; exit 1 }
$dir = if ($env:VE_BACKUP_DIR) { $env:VE_BACKUP_DIR } else { Join-Path $Root "backups" }

if (-not $File) {
    $copies = @(Get-ChildItem -Path $dir -Filter "virtualexchange-*.sqlite3" -File -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 15)
    if ($copies.Count -eq 0) { Write-Host "Brak kopii w $dir" -ForegroundColor Red; exit 1 }
    Write-Host "Kopie w $dir (od najnowszej):" -ForegroundColor Cyan
    for ($i = 0; $i -lt $copies.Count; $i++) {
        $c = $copies[$i]
        Write-Host ("  {0,2}. {1}  {2:yyyy-MM-dd HH:mm}  {3,7:N1} MB" -f ($i + 1), $c.Name, $c.LastWriteTime, ($c.Length / 1MB))
    }
    $pick = Read-Host "Numer kopii [1]"
    if (-not $pick) { $pick = "1" }
    $n = 0
    if (-not [int]::TryParse($pick, [ref]$n) -or $n -lt 1 -or $n -gt $copies.Count) { Write-Host "Nieprawidłowy numer." -ForegroundColor Red; exit 1 }
    $File = $copies[$n - 1].FullName
}

Write-Host "Próba na kopii tymczasowej (baza serwera nie jest ruszana)..." -ForegroundColor Cyan
& $py -m app.restore --check "$File"
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
if ($Check) { exit 0 }

$answer = Read-Host "Przywrócić tę kopię? Zmiany od jej utworzenia przepadną (obecna baza zostanie odłożona). Wpisz TAK"
if ($answer -ne "TAK") { Write-Host "Anulowano." -ForegroundColor Yellow; exit 0 }
& $py -m app.restore "$File"
if ($LASTEXITCODE -eq 0) { Write-Host "Gotowe. Uruchom serwer: VirtualExchange.bat → 1" -ForegroundColor Green }
exit $LASTEXITCODE
