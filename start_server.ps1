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

$lanIp = (Get-NetIPAddress -AddressFamily IPv4 | Where-Object {
    $_.IPAddress -notlike "127.*" -and $_.IPAddress -notlike "169.254.*" -and $_.PrefixOrigin -ne "WellKnown"
} | Select-Object -First 1 -ExpandProperty IPAddress)

Write-Host ""
Write-Host "====================================================" -ForegroundColor Green
Write-Host "  VirtualExchange Local Server (Live Bots + Economy)" -ForegroundColor Green
Write-Host "====================================================" -ForegroundColor Green
Write-Host "  Emulator Android : http://10.0.2.2:8000/" -ForegroundColor Yellow
if ($lanIp) {
    Write-Host "  Telefon (Wi-Fi)  : http://$lanIp`:8000/" -ForegroundColor Yellow
}
Write-Host "  API Docs         : http://127.0.0.1:8000/docs" -ForegroundColor Cyan
Write-Host "  Klucz demo       : demo-token" -ForegroundColor Gray
Write-Host "====================================================" -ForegroundColor Green
Write-Host ""

& ".venv\Scripts\python.exe" -m uvicorn app.main:app --host 0.0.0.0 --port 8000
