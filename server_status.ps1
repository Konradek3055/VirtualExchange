# Status serwera dla graczy: pole "status" w servers.json i linijka „Aktualny status serwerów” w README
# publicznego repozytorium vxgra. Aplikacja pokazuje go na ekranie głównym, gdy serwer nie odpowiada.
#
#   server_status.bat                         menu
#   server_status.ps1 -Setup                  zapisanie tokenu GitHub (raz)
#   server_status.ps1 -Set on|off|maintenance [-Note "wraca o 18:00"] [-Notice "Serwer działa 16–23"]
#
# start_server.bat ustawia "on", gdy serwer wstanie, i "off" po zamknięciu (Ctrl+C) – jeśli token jest zapisany.
# Zamknięcie okna krzyżykiem albo wyłączenie prądu nie zdąży ustawić "off"; aplikacja i tak sprawdza serwer
# na żywo, więc gracz zobaczy „wyłączony”, tylko bez Twojej notki.
#
# Token: github.com → Settings → Developer settings → Fine-grained tokens → Generate new token,
# Repository access: Only select repositories → vxgra, Permissions → Contents: Read and write.
# Zapisany jest zaszyfrowany dla Twojego konta Windows (DPAPI) – inny użytkownik ani inny komputer go nie odczyta.
param(
    [switch]$Setup,
    [ValidateSet("", "on", "off", "maintenance")][string]$Set = "",
    [string]$Note = $null,
    [string]$Notice = $null,
    [switch]$WaitForServer,
    [switch]$Quiet
)
$ErrorActionPreference = "Stop"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$Repo = if ($env:VE_STATUS_REPO) { $env:VE_STATUS_REPO } else { "Konradek3055/vxgra" }
$TokenFile = Join-Path $env:LOCALAPPDATA "VirtualExchange\github_status_token.txt"
$Labels = @{ on = "Włączony"; off = "Wyłączony"; maintenance = "Przerwa techniczna" }

function Say($t, $c = "Gray") { if (-not $Quiet) { Write-Host $t -ForegroundColor $c } }

function Get-Token {
    if (-not (Test-Path $TokenFile)) { return $null }
    # Set-Content dopisuje znak nowej linii – bez Trim() ConvertTo-SecureString zgłasza „nieprawidłowy format”.
    $secure = (Get-Content $TokenFile -Raw).Trim() | ConvertTo-SecureString
    return [Runtime.InteropServices.Marshal]::PtrToStringBSTR([Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure))
}

function Invoke-GitHub($method, $path, $body = $null) {
    $headers = @{ Authorization = "Bearer $(Get-Token)"; Accept = "application/vnd.github+json"; "X-GitHub-Api-Version" = "2022-11-28"; "User-Agent" = "VirtualExchange-status" }
    $req = @{ Method = $method; Uri = "https://api.github.com/repos/$Repo/$path"; Headers = $headers; TimeoutSec = 20; UseBasicParsing = $true }
    if ($body) { $req.Body = [Text.Encoding]::UTF8.GetBytes(($body | ConvertTo-Json -Depth 6 -Compress)); $req.ContentType = "application/json; charset=utf-8" }
    $r = Invoke-WebRequest @req
    return [Text.Encoding]::UTF8.GetString($r.RawContentStream.ToArray()) | ConvertFrom-Json
}

function Get-RepoFile($name) {
    $f = Invoke-GitHub GET "contents/$name"
    $text = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String(($f.content -replace "\s", "")))
    return @{ sha = $f.sha; text = $text }
}

function Put-RepoFile($name, $text, $sha, $message) {
    $content = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($text))
    [void](Invoke-GitHub PUT "contents/$name" @{ message = $message; content = $content; sha = $sha })
}

function Set-Status([string]$value) {
    if (-not (Get-Token)) { Say "Brak tokenu – uruchom server_status.ps1 -Setup" Yellow; return }
    # servers.json: status (i notka) każdego serwera z listy, opcjonalnie ogłoszenie dla wszystkich.
    $f = Get-RepoFile "servers.json"
    $json = $f.text | ConvertFrom-Json
    foreach ($s in @($json.servers)) {
        $s | Add-Member -NotePropertyName status -NotePropertyValue $value -Force
        if ($null -ne $Note) { $s | Add-Member -NotePropertyName note -NotePropertyValue $Note.Trim() -Force }
    }
    if ($null -ne $Notice) { $json | Add-Member -NotePropertyName notice -NotePropertyValue $Notice.Trim() -Force }
    $newText = ($json | ConvertTo-Json -Depth 6) + "`n"
    Put-RepoFile "servers.json" $newText $f.sha "Status serwera: $($Labels[$value])"
    # README: linijka „Aktualny status serwerów: …”, jeśli jest.
    try {
        $r = Get-RepoFile "README.md"
        $pattern = "(?m)^(Aktualny status serwer[^:\r\n]*:)[^\r\n]*"
        if ($r.text -match $pattern) {
            $updated = [Regex]::Replace($r.text, $pattern, { param($m) $m.Groups[1].Value + " " + $Labels[$value] })
            if ($updated -ne $r.text) { Put-RepoFile "README.md" $updated $r.sha "Status serwera: $($Labels[$value])" }
        }
    } catch { Say "  README bez zmian: $($_.Exception.Message)" DarkGray }
    Say "Status serwera ustawiony: $($Labels[$value])" Green
}

if ($Setup) {
    Say "Token GitHub tylko do repozytorium $Repo (Contents: Read and write) – opis na początku tego pliku." Cyan
    $secure = Read-Host "Wklej token (nie będzie widoczny)" -AsSecureString
    New-Item -ItemType Directory -Force -Path (Split-Path $TokenFile) | Out-Null
    ($secure | ConvertFrom-SecureString).Trim() | Set-Content -Path $TokenFile -Encoding ASCII -NoNewline
    try { [void](Invoke-GitHub GET "contents/servers.json"); Say "Token działa – zapisany." Green }
    catch { Say "Token zapisany, ale GitHub go nie przyjął: $($_.Exception.Message)" Red }
    exit 0
}

if ($Set) {
    if ($WaitForServer) {
        # Wywołanie ze start_server: „włączony” dopiero, gdy serwer naprawdę odpowiada.
        $ok = $false
        for ($i = 0; $i -lt 90 -and -not $ok; $i++) {
            try { $ok = (Invoke-WebRequest "http://127.0.0.1:8000/health" -UseBasicParsing -TimeoutSec 3).StatusCode -eq 200 } catch { Start-Sleep -Seconds 2 }
        }
        if (-not $ok) { exit 1 }
    }
    try { Set-Status $Set } catch { Say "Nie udało się ustawić statusu: $($_.Exception.Message)" Red; exit 1 }
    exit 0
}

# Menu
Say "VirtualExchange – status serwera dla graczy (repozytorium $Repo)" Green
Say "  1. Włączony    2. Wyłączony    3. Przerwa techniczna"
Say "  4. Ustaw ogłoszenie (np. godziny działania)    5. Zapisz token GitHub"
$c = Read-Host "Wybór"
switch ($c) {
    "1" { Set-Status "on" }
    "2" { $Note = Read-Host "Notka dla graczy (Enter = bez notki)"; Set-Status "off" }
    "3" { $Note = Read-Host "Notka dla graczy (Enter = bez notki)"; Set-Status "maintenance" }
    "4" {
        $Notice = Read-Host "Ogłoszenie (Enter = usuń)"
        $current = (Get-RepoFile "servers.json").text | ConvertFrom-Json
        $state = @($current.servers)[0].status
        Set-Status ($(if ($state) { $state } else { "on" }))
    }
    "5" { & $PSCommandPath -Setup }
    default { Say "Nic nie zmieniono." }
}
