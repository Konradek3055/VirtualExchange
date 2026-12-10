$ErrorActionPreference = "Stop"
Set-Location "$PSScriptRoot\backend"

if (-not (Test-Path ".venv\Scripts\python.exe")) {
    Write-Host "[VirtualExchange] Tworzenie środowiska .venv..." -ForegroundColor Cyan
    python -m venv .venv
    & ".venv\Scripts\python.exe" -m pip install --upgrade pip
    & ".venv\Scripts\pip.exe" install -r requirements.txt
}

$env:VE_MARKET_BOTS_ENABLED = "1"
$env:VE_MARKET_BOTS_INTERVAL = "1.5"
$env:VE_ECONOMY_ENABLED = "1"
$env:VE_ECONOMY_AUTO_BOOTSTRAP = "1"
$env:VE_ECONOMY_AUTOTICK_SECONDS = "15"

# Kopie zapasowe bazy robi sam serwer (co 6 h, 14 ostatnich). Domyślnie folder "backups" obok skryptu;
# lepiej wskazać inny dysk albo folder OneDrive/Google Drive (awaria dysku zabrałaby bazę razem z kopiami):
#   setx VE_BACKUP_DIR "D:\Kopie\VirtualExchange"   (potem nowe okno PowerShell)
if (-not $env:VE_BACKUP_DIR) { $env:VE_BACKUP_DIR = Join-Path $PSScriptRoot "backups" }

# Wybór prawdziwego adresu IPv4 w sieci lokalnej (pomija vEthernet, WSL, Tailscale i link-local)
$lanIp = (Get-NetIPAddress -AddressFamily IPv4 | Where-Object {
    $_.InterfaceAlias -notlike "*vEthernet*" -and
    $_.InterfaceAlias -notlike "*WSL*" -and
    $_.InterfaceAlias -notlike "*Tailscale*" -and
    $_.IPAddress -notlike "127.*" -and
    $_.IPAddress -notlike "169.254.*" -and
    $_.PrefixOrigin -ne "WellKnown"
} | Sort-Object InterfaceMetric | Select-Object -First 1 -ExpandProperty IPAddress)

# Opcjonalnie pobiera też adres Tailscale (przydatne poza domem)
$tailscaleIp = (Get-NetIPAddress -AddressFamily IPv4 | Where-Object {
    $_.InterfaceAlias -like "*Tailscale*"
} | Select-Object -First 1 -ExpandProperty IPAddress)

Write-Host ""
Write-Host "====================================================" -ForegroundColor Green
Write-Host "  VirtualExchange Local Server (Live Bots + Economy)" -ForegroundColor Green
Write-Host "====================================================" -ForegroundColor Green
Write-Host "  Emulator Android : http://10.0.2.2:8000/" -ForegroundColor Yellow
if ($lanIp) {
    Write-Host "  Telefon (Wi-Fi)  : http://$lanIp`:8000/" -ForegroundColor Yellow
}
if ($tailscaleIp) {
    Write-Host "  Tailscale (VPN)  : http://$tailscaleIp`:8000/" -ForegroundColor Magenta
}
Write-Host "  API Docs         : http://127.0.0.1:8000/docs" -ForegroundColor Cyan
Write-Host "  Panel admina     : http://localhost:8000/admin/panel" -ForegroundColor Cyan
Write-Host "  Role na serwerze : .venv\Scripts\python.exe -m app.manage list" -ForegroundColor Gray
Write-Host "  Kopie bazy       : $env:VE_BACKUP_DIR (co 6 h; przywracanie: restore_backup.bat)" -ForegroundColor Gray
Write-Host "====================================================" -ForegroundColor Green
Write-Host ""

# Kliknięcie w okno konsoli (tryb QuickEdit) wstrzymuje proces – wtedy serwer „staje”, dopóki nie wciśniesz Enter.
# Wyłączamy QuickEdit i usypianie komputera na czas pracy serwera.
try {
    Add-Type -Namespace VeWin -Name Native -MemberDefinition @"
[DllImport("kernel32.dll")] public static extern IntPtr GetStdHandle(int h);
[DllImport("kernel32.dll")] public static extern bool GetConsoleMode(IntPtr h, out uint m);
[DllImport("kernel32.dll")] public static extern bool SetConsoleMode(IntPtr h, uint m);
[DllImport("kernel32.dll")] public static extern uint SetThreadExecutionState(uint f);
"@
    $hIn = [VeWin.Native]::GetStdHandle(-10)
    $mode = 0
    if ([VeWin.Native]::GetConsoleMode($hIn, [ref]$mode)) {
        # ENABLE_EXTENDED_FLAGS (0x80) bez ENABLE_QUICK_EDIT_MODE (0x40)
        [void][VeWin.Native]::SetConsoleMode($hIn, ($mode -band (-bnot 0x40)) -bor 0x80)
    }
    # ES_CONTINUOUS | ES_SYSTEM_REQUIRED: komputer nie zaśnie, ekran może się wyłączyć.
    [void][VeWin.Native]::SetThreadExecutionState([uint32]"0x80000001")
} catch {
    Write-Host "  (Nie udało się wyłączyć QuickEdit/uśpienia: $($_.Exception.Message))" -ForegroundColor DarkGray
}

# Serwer działa niezależnie od telefonu. Gdyby proces padł, uruchamiamy go ponownie (Ctrl+C kończy na dobre).
while ($true) {
    & ".venv\Scripts\python.exe" -m uvicorn app.main:app --host 0.0.0.0 --port 8000 --ws-ping-interval 20 --ws-ping-timeout 20 --ws-max-size 65536 --timeout-keep-alive 30
    $code = $LASTEXITCODE
    if ($code -eq 0) { break }
    Write-Host "[VirtualExchange] Serwer zatrzymał się (kod $code) – restart za 3 s. Ctrl+C, aby zakończyć." -ForegroundColor Red
    Start-Sleep -Seconds 3
}
