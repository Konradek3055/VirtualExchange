# Konfiguracja dostępu do serwera z internetu przez Cloudflare Tunnel (działa za CGNAT, bez otwierania portów).
#
#   VirtualExchange.bat → 2            menu
#   cloudflare_tunnel.ps1 -Mode domain -Hostname gra.twojadomena.pl   stały adres (wymaga domeny dodanej do Cloudflare)
#   cloudflare_tunnel.ps1 -Mode quick  tymczasowy adres *.trycloudflare.com (bez konta, zmienia się przy każdym starcie)
#   cloudflare_tunnel.ps1 -Mode status sprawdzenie, czy serwer odpowiada pod publicznym adresem
#   cloudflare_tunnel.ps1 -Mode off    wyłączenie tunelu (start serwera przestaje go uruchamiać)
#
# Skrypt zapisuje ustawienie w pliku tunnel.json w głównym folderze. Start serwera sam uruchamia wtedy tunel razem
# z serwerem (i zamyka go przy wyłączeniu serwera) oraz włącza tryb serwera publicznego:
#   VE_ENV=production  – bez konta demo i dokumentacji API, limity zapytań zawsze włączone,
#   VE_PROXY=cloudflare – prawdziwy adres gracza z nagłówka Cloudflare (limity działają na graczy, nie na tunel).
# Nic nie jest instalowane jako usługa systemowa i nie są potrzebne uprawnienia administratora.
param(
    [ValidateSet("", "domain", "quick", "status", "off")][string]$Mode = "",
    [string]$Hostname = "",
    [int]$Port = 8000
)
$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..\..")).Path   # główny folder VirtualExchange
$ConfigFile = Join-Path $Root "tunnel.json"
$TunnelName = "virtualexchange"
$CfDir = Join-Path $env:USERPROFILE ".cloudflared"

function Say($text, $color = "Gray") { Write-Host $text -ForegroundColor $color }

function Find-Cloudflared {
    $cmd = Get-Command cloudflared -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $candidates = @(
        (Join-Path $env:LOCALAPPDATA "VirtualExchange\cloudflared.exe"),
        (Join-Path ${env:ProgramFiles(x86)} "cloudflared\cloudflared.exe"),
        (Join-Path $env:ProgramFiles "cloudflared\cloudflared.exe")
    )
    foreach ($c in $candidates) { if ($c -and (Test-Path $c)) { return $c } }
    return $null
}

function Install-Cloudflared {
    $found = Find-Cloudflared
    if ($found) { return $found }
    Say "Instaluję cloudflared (program Cloudflare do tuneli)..." Cyan
    if (Get-Command winget -ErrorAction SilentlyContinue) {
        & winget install --id Cloudflare.cloudflared -e --silent --accept-package-agreements --accept-source-agreements | Out-Host
        # winget dopisuje program do PATH dopiero w nowych oknach – szukamy go także w typowych miejscach.
        $env:Path = [Environment]::GetEnvironmentVariable("Path", "Machine") + ";" + [Environment]::GetEnvironmentVariable("Path", "User")
        $found = Find-Cloudflared
        if ($found) { return $found }
    }
    # Bez winget: oficjalne wydanie z GitHuba Cloudflare do folderu użytkownika.
    $dir = Join-Path $env:LOCALAPPDATA "VirtualExchange"
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $exe = Join-Path $dir "cloudflared.exe"
    $url = "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-windows-amd64.exe"
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    Invoke-WebRequest -Uri $url -OutFile "$exe.part" -UseBasicParsing
    $sig = Get-AuthenticodeSignature "$exe.part"
    if ($sig.Status -ne "Valid" -or $sig.SignerCertificate.Subject -notlike "*Cloudflare*") {
        Remove-Item "$exe.part" -Force
        throw "Pobrany cloudflared nie ma poprawnego podpisu Cloudflare – przerwano. Zainstaluj go ręcznie: winget install Cloudflare.cloudflared"
    }
    Move-Item "$exe.part" $exe -Force
    return $exe
}

function Get-Tunnel([string]$exe) {
    $raw = (& $exe tunnel list --output json --name $TunnelName | Out-String).Trim()
    if (-not $raw -or $raw -eq "null") { return $null }
    # Windows PowerShell 5.1 podaje tablicę z JSON jako jeden obiekt – rozwijamy ją ręcznie.
    $items = @(ConvertFrom-Json $raw) | ForEach-Object { $_ }
    foreach ($t in $items) {
        # cloudflared wypisuje deleted_at "0001-01-01T00:00:00Z" dla tuneli, które NIE są usunięte
        # (PowerShell 7 zamienia to na datę z rokiem 1).
        $d = $t.deleted_at
        $deleted = if ($d -is [datetime]) { $d.Year -gt 1 } else { $s = "$d"; [bool]$s -and -not $s.StartsWith("0001-") }
        if ($t.name -eq $TunnelName -and -not $deleted) { return $t }
    }
    return $null
}

function Save-Config($data) {
    $data | ConvertTo-Json | Set-Content -Path $ConfigFile -Encoding UTF8
}

function Test-Public($url) {
    try {
        $r = Invoke-WebRequest -Uri ($url.TrimEnd("/") + "/health") -UseBasicParsing -TimeoutSec 15
        return $r.StatusCode -eq 200
    } catch { return $false }
}

function Setup-Domain([string]$exe) {
    Say ""
    Say "Stały adres wymaga domeny dodanej do darmowego konta Cloudflare (Cloudflare → Add a site)." Yellow
    Say "Serwer będzie dostępny pod subdomeną, np. gra.twojadomena.pl – ten adres wpisują gracze w aplikacji." Yellow
    if (-not $Hostname) { $script:Hostname = (Read-Host "Adres serwera (np. gra.twojadomena.pl)").Trim() }
    $script:Hostname = $Hostname.Trim().ToLower() -replace "^https?://", "" -replace "/.*$", ""
    if ($Hostname -notmatch "^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$") { throw "Nieprawidłowy adres: $Hostname" }

    if (-not (Test-Path (Join-Path $CfDir "cert.pem"))) {
        Say "Za chwilę otworzy się przeglądarka: zaloguj się do Cloudflare i wybierz domenę $Hostname." Cyan
        & $exe tunnel login
        if ($LASTEXITCODE -ne 0) { throw "Logowanie do Cloudflare nie powiodło się" }
    }

    $tunnel = Get-Tunnel $exe
    if (-not $tunnel) {
        Say "Tworzę tunel '$TunnelName'..." Cyan
        & $exe tunnel create $TunnelName | Out-Host
        if ($LASTEXITCODE -ne 0) { throw "Nie udało się utworzyć tunelu" }
        $tunnel = Get-Tunnel $exe
        if (-not $tunnel) { throw "Tunel utworzony, ale cloudflared go nie widzi – uruchom skrypt ponownie" }
    }
    $id = $tunnel.id
    $cred = Join-Path $CfDir "$id.json"
    if (-not (Test-Path $cred)) {
        throw "Brak pliku poświadczeń tunelu ($cred). Tunel '$TunnelName' założono na innym komputerze – usuń go w panelu Cloudflare (Zero Trust → Networks → Tunnels) i uruchom ten skrypt ponownie."
    }

    Say "Kieruję $Hostname na tunel..." Cyan
    & $exe tunnel route dns --overwrite-dns $TunnelName $Hostname | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "Nie udało się ustawić DNS dla $Hostname (czy domena jest w tym koncie Cloudflare?)" }

    $yml = Join-Path $CfDir "$TunnelName.yml"
    $lines = @(
        "# Wygenerowane przez cloudflare_tunnel.ps1 (VirtualExchange)",
        "tunnel: $id",
        "credentials-file: $cred",
        "ingress:",
        "  - hostname: $Hostname",
        "    service: http://127.0.0.1:$Port",
        "  - service: http_status:404"
    )
    Set-Content -Path $yml -Value $lines -Encoding ASCII
    & $exe tunnel --config $yml ingress validate | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "Konfiguracja tunelu jest nieprawidłowa ($yml)" }

    Save-Config ([ordered]@{ mode = "domain"; hostname = $Hostname; config = $yml; port = $Port })
    Say ""
    Say "Gotowe. Uruchom VirtualExchange.bat → 1 (start serwera) – tunel wystartuje razem z serwerem." Green
    Say "Adres serwera dla graczy: https://$Hostname/" Green
    Say "Żeby aplikacja graczy łączyła się sama: wpisz ten adres w pliku servers.json w repozytorium vxgra na GitHubie" Yellow
    Say "  (np. {`"name`": `"Serwer główny`", `"url`": `"https://$Hostname/`"}). Nowe APK nie jest potrzebne." Yellow
}

function Setup-Quick {
    Save-Config ([ordered]@{ mode = "quick"; port = $Port })
    Say ""
    Say "Gotowe. Uruchom VirtualExchange.bat → 1 (start serwera) – po kilku sekundach pokaże adres https://...trycloudflare.com." Green
    Say "Uwaga: ten adres zmienia się przy każdym uruchomieniu (gracze muszą wpisać nowy), Cloudflare nie daje" Yellow
    Say "gwarancji działania i ogranicza go do 200 równoczesnych zapytań. Do stałej gry użyj własnej domeny." Yellow
}

function Show-Status {
    if (-not (Test-Path $ConfigFile)) { Say "Tunel wyłączony (brak tunnel.json)."; return }
    $cfg = Get-Content $ConfigFile -Raw | ConvertFrom-Json
    Say "Tryb: $($cfg.mode)"
    if ($cfg.mode -eq "domain") {
        $url = "https://$($cfg.hostname)/"
        Say "Adres: $url"
        if (Test-Public $url) { Say "Serwer odpowiada z internetu." Green }
        else { Say "Brak odpowiedzi – czy działa VirtualExchange.bat → 1 (start serwera)? (DNS nowej subdomeny może potrzebować kilku minut)" Yellow }
    } else {
        $log = Join-Path $Root "backend\logs\cloudflared.log"
        $m = if (Test-Path $log) { Select-String -Path $log -Pattern "https://[a-z0-9-]+\.trycloudflare\.com" | Select-Object -Last 1 } else { $null }
        if ($m) {
            $url = $m.Matches[0].Value
            Say "Ostatni adres: $url"
            if (Test-Public $url) { Say "Serwer odpowiada z internetu." Green } else { Say "Brak odpowiedzi pod tym adresem." Yellow }
        } else { Say "Adres pojawi się po uruchomieniu VirtualExchange.bat → 1 (start serwera)." }
    }
}

if (-not $Mode) {
    Say "VirtualExchange – dostęp z internetu przez Cloudflare Tunnel" Green
    Say "  1. Stały adres z własną domeną (zalecane)"
    Say "  2. Szybki tymczasowy adres bez domeny (do testów)"
    Say "  3. Sprawdź stan"
    Say "  4. Wyłącz tunel"
    switch ((Read-Host "Wybór [1]").Trim()) {
        "2" { $Mode = "quick" }
        "3" { $Mode = "status" }
        "4" { $Mode = "off" }
        default { $Mode = "domain" }
    }
}

switch ($Mode) {
    "domain" { Setup-Domain (Install-Cloudflared) }
    "quick" { [void](Install-Cloudflared); Setup-Quick }
    "status" { Show-Status }
    "off" {
        if (Test-Path $ConfigFile) { Remove-Item $ConfigFile -Force }
        Say "Tunel wyłączony – VirtualExchange.bat → 1 (start serwera) działa znowu tylko w sieci lokalnej." Green
        Say "(Tunel w koncie Cloudflare zostaje; usuniesz go w panelu: Zero Trust → Networks → Tunnels.)"
    }
}
