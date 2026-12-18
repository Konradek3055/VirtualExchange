$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path   # główny folder VirtualExchange
Set-Location "$Root\backend"

if (-not (Test-Path ".venv\Scripts\python.exe")) {
    Write-Host "[VirtualExchange] Tworzenie środowiska .venv..." -ForegroundColor Cyan
    python -m venv .venv
    & ".venv\Scripts\python.exe" -m pip install --upgrade pip
}
# Zależności doinstalowywane także po aktualizacji repozytorium (gdy zmienił się requirements.txt).
$reqHash = (Get-FileHash "requirements.txt" -Algorithm SHA256).Hash
$reqStamp = ".venv\requirements.sha256"
if (-not (Test-Path $reqStamp) -or (Get-Content $reqStamp -Raw).Trim() -ne $reqHash) {
    Write-Host "[VirtualExchange] Instalacja zależności serwera..." -ForegroundColor Cyan
    & ".venv\Scripts\python.exe" -m pip install -q -r requirements.txt
    if ($LASTEXITCODE -eq 0) { Set-Content -Path $reqStamp -Value $reqHash -Encoding ASCII }
}

$env:VE_MARKET_BOTS_ENABLED = "1"
$env:VE_MARKET_BOTS_INTERVAL = "1.5"
$env:VE_ECONOMY_ENABLED = "1"
$env:VE_ECONOMY_AUTO_BOOTSTRAP = "1"
$env:VE_ECONOMY_AUTOTICK_SECONDS = "15"

# Kopie zapasowe bazy robi sam serwer (co 6 h, 14 ostatnich). Domyślnie folder "backups" obok skryptu;
# lepiej wskazać inny dysk albo folder OneDrive/Google Drive (awaria dysku zabrałaby bazę razem z kopiami):
#   setx VE_BACKUP_DIR "D:\Kopie\VirtualExchange"   (potem nowe okno PowerShell)
if (-not $env:VE_BACKUP_DIR) { $env:VE_BACKUP_DIR = Join-Path $Root "backups" }

# AI studia gier: lokalny model przez Ollama (https://ollama.com). Na start wystarczy mały model:
#   ollama pull qwen2.5:3b          (ok. 2 GB; potem większy, np. qwen2.5:14b mieści się w 12 GB VRAM)
#   setx VE_AI_MODEL qwen2.5:14b    (zmiana modelu, nowe okno PowerShell)
# Gdy Ollama działa na tym komputerze, serwer podłącza ją sam. Bez niej AI studia składa gry z samego opisu.
if (-not $env:VE_AI_URL) {
    try {
        $tags = Invoke-RestMethod -Uri "http://127.0.0.1:11434/api/tags" -TimeoutSec 2
        $env:VE_AI_URL = "http://127.0.0.1:11434"
        if (-not $env:VE_AI_MODEL) {
            $names = @($tags.models | ForEach-Object { $_.name })
            $pick = $names | Where-Object { $_ -like "qwen2.5*" } | Select-Object -First 1
            if (-not $pick) { $pick = $names | Select-Object -First 1 }
            if ($pick) { $env:VE_AI_MODEL = $pick }
        }
    } catch { }
}
if (-not $env:VE_OLLAMA_URL -and $env:VE_AI_URL) { $env:VE_OLLAMA_URL = $env:VE_AI_URL; $env:VE_OLLAMA_MODEL = $env:VE_AI_MODEL }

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
Write-Host "  Kopie bazy       : $env:VE_BACKUP_DIR (co 6 h; przywracanie: VirtualExchange.bat → 4)" -ForegroundColor Gray
if ($env:VE_AI_URL -and $env:VE_AI_MODEL) {
    Write-Host "  AI studia        : $env:VE_AI_MODEL (Ollama)" -ForegroundColor Cyan
} else {
    Write-Host "  AI studia        : bez modelu (projekt z opisu); model: ollama pull qwen2.5:3b" -ForegroundColor Gray
}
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

# Dostęp z internetu przez Cloudflare Tunnel – gdy skonfigurowany (VirtualExchange.bat → 2 zapisuje tunnel.json).
$tunnelProc = $null
$bindHost = "0.0.0.0"
$tunnelFile = Join-Path $Root "tunnel.json"
if (Test-Path $tunnelFile) {
    $tcfg = Get-Content $tunnelFile -Raw | ConvertFrom-Json
    $cf = (Get-Command cloudflared -ErrorAction SilentlyContinue | Select-Object -First 1).Source
    if (-not $cf) {
        foreach ($c in @((Join-Path $env:LOCALAPPDATA "VirtualExchange\cloudflared.exe"),
                         (Join-Path ${env:ProgramFiles(x86)} "cloudflared\cloudflared.exe"),
                         (Join-Path $env:ProgramFiles "cloudflared\cloudflared.exe"))) {
            if ($c -and (Test-Path $c)) { $cf = $c; break }
        }
    }
    if (-not $cf) {
        Write-Host "  Tunel: nie znaleziono cloudflared – uruchom VirtualExchange.bat → 2. Serwer działa tylko w sieci lokalnej." -ForegroundColor Red
    } else {
        # Serwer publiczny: bez konta demo i dokumentacji API, limity zawsze; adres gracza z nagłówka Cloudflare.
        $env:VE_ENV = "production"
        $env:VE_PROXY = "cloudflare"
        $logDir = Join-Path $Root "backend\logs"
        New-Item -ItemType Directory -Force -Path $logDir | Out-Null
        $cfLog = Join-Path $logDir "cloudflared.log"
        $cfErr = Join-Path $logDir "cloudflared-console.log"
        Remove-Item $cfLog, $cfErr -ErrorAction SilentlyContinue
        $port = if ($tcfg.port) { $tcfg.port } else { 8000 }
        if ($tcfg.mode -eq "domain") {
            $cfArgs = "tunnel --no-autoupdate --logfile `"$cfLog`" --config `"$($tcfg.config)`" run"
        } else {
            $cfArgs = "tunnel --no-autoupdate --logfile `"$cfLog`" --url http://127.0.0.1:$port"
        }
        $tunnelProc = Start-Process -FilePath $cf -ArgumentList $cfArgs -WindowStyle Hidden -PassThru -RedirectStandardError $cfErr
        # Z tunelem gracze wchodzą przez Cloudflare (HTTPS), więc serwer słucha tylko na tym komputerze – nikt w sieci
        # lokalnej nie połączy się zwykłym http:// z pominięciem tunelu. Gra w domu po LAN: setx VE_LAN 1.
        if ($env:VE_LAN -ne "1") {
            $bindHost = "127.0.0.1"
            Write-Host "  Sieć lokalna     : wyłączona (tylko przez tunel; włączenie: setx VE_LAN 1)" -ForegroundColor Gray
        }
        if ($tcfg.mode -eq "domain") {
            Write-Host "  Internet (tunel) : https://$($tcfg.hostname)/" -ForegroundColor Green
        } else {
            $url = $null
            for ($i = 0; $i -lt 30 -and -not $url; $i++) {
                Start-Sleep -Seconds 1
                $hit = Select-String -Path $cfLog, $cfErr -Pattern "https://[a-z0-9-]+\.trycloudflare\.com" -ErrorAction SilentlyContinue | Select-Object -First 1
                if ($hit) { $url = $hit.Matches[0].Value }
            }
            if ($url) { Write-Host "  Internet (tunel) : $url/  (adres tymczasowy – zmieni się po restarcie)" -ForegroundColor Green }
            else { Write-Host "  Tunel: adres jeszcze się nie pojawił – sprawdź $cfLog" -ForegroundColor Yellow }
        }
        Write-Host ""
    }
}

# Kilka procesów serwera na wielu rdzeniach: setx VE_WORKERS 4 (nowe okno). Domyślnie 1 – jak dotąd.
# Prace w tle (boty, gospodarka, kopalnia, kopie) robi zawsze jeden proces; pieniądze pilnuje baza (app/leader.py).
$workerArgs = @()
if ($env:VE_WORKERS -and [int]$env:VE_WORKERS -gt 1) {
    $workerArgs = @("--workers", [int]$env:VE_WORKERS)
    Write-Host "  Procesy serwera  : $($env:VE_WORKERS) (VE_WORKERS)" -ForegroundColor Gray
}

# Serwer działa niezależnie od telefonu. Gdyby proces padł, uruchamiamy go ponownie (Ctrl+C kończy na dobre).
try {
    while ($true) {
        & ".venv\Scripts\python.exe" -m uvicorn app.main:app --host $bindHost --port 8000 --no-proxy-headers --no-server-header --no-access-log --ws-ping-interval 20 --ws-ping-timeout 20 --ws-max-size 65536 --timeout-keep-alive 30 @workerArgs
        $code = $LASTEXITCODE
        if ($code -eq 0) { break }
        Write-Host "[VirtualExchange] Serwer zatrzymał się (kod $code) – restart za 3 s. Ctrl+C, aby zakończyć." -ForegroundColor Red
        Start-Sleep -Seconds 3
    }
} finally {
    # Tunel bez serwera tylko pokazywałby graczom błąd 502 – kończymy go razem z serwerem.
    if ($tunnelProc -and -not $tunnelProc.HasExited) { Stop-Process -Id $tunnelProc.Id -Force -ErrorAction SilentlyContinue }
}

