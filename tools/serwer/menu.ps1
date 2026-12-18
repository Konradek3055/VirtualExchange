# Jedno wejście do wszystkich narzędzi serwera (VirtualExchange.bat w głównym folderze).
#
#   VirtualExchange.bat              menu
#   VirtualExchange.bat start        od razu start serwera (np. do autostartu)
#   VirtualExchange.bat tunel | status | kopia | pomiar [parametry]
param([string]$Action = "", [Parameter(ValueFromRemainingArguments = $true)][string[]]$Rest = @())
$ErrorActionPreference = "Stop"
$Here = $PSScriptRoot
$Root = (Resolve-Path (Join-Path $Here "..\..")).Path

function Quote([string[]]$items) { ($items | ForEach-Object { if ($_ -match '[\s"]') { '"' + ($_ -replace '"', '\"') + '"' } else { $_ } }) -join ' ' }

# Każde narzędzie w osobnym procesie, ale w tym samym oknie i bez przechwytywania wyjścia – działa jak dawne
# pliki .bat (kolory, pytania, Ctrl+C kończy serwer).
function Run-Ps($file, [string[]]$extra = @()) {
    $argLine = "-NoProfile -ExecutionPolicy Bypass -File `"$(Join-Path $Here $file)`" " + (Quote $extra)
    Start-Process -FilePath powershell -ArgumentList $argLine -NoNewWindow -Wait
}

function Do-Action($a, [string[]]$extra = @()) {
    switch ($a) {
        "start"  { Run-Ps "start_server.ps1" $extra; return $true }
        "tunel"  { Run-Ps "cloudflare_tunnel.ps1" $extra; return $true }
        "status" { Run-Ps "server_status.ps1" $extra; return $true }
        "kopia"  { Run-Ps "restore_backup.ps1" $extra; return $true }
        "pomiar" {
            $bat = Join-Path $Here "pomiar_wydajnosci.bat"
            Start-Process -FilePath cmd -ArgumentList "/c `"`"$bat`" $(Quote $extra)`"" -NoNewWindow -Wait
            return $true
        }
        "silnik" {
            $bat = Join-Path $Root "engine\build_pc.bat"
            Start-Process -FilePath cmd -ArgumentList "/c `"`"$bat`" $(Quote $extra)`"" -NoNewWindow -Wait
            return $true
        }
        "aktualizuj" {
            Push-Location $Root
            try {
                if (Get-Command git -ErrorAction SilentlyContinue) { git pull | Out-Host } else { Write-Host "Brak programu git w PATH." -ForegroundColor Red }
            } finally { Pop-Location }
            return $true
        }
    }
    return $false
}

if ($Action) {
    if (-not (Do-Action $Action.ToLower() $Rest)) { Write-Host "Nieznana akcja: $Action (start, tunel, status, kopia, pomiar, aktualizuj, silnik)" -ForegroundColor Red; exit 1 }
    exit 0
}

while ($true) {
    Clear-Host
    Write-Host ""
    Write-Host "  VirtualExchange – serwer" -ForegroundColor Green
    Write-Host "  ────────────────────────" -ForegroundColor DarkGray
    Write-Host "   1. Uruchom serwer"
    Write-Host "   2. Dostęp z internetu (Cloudflare Tunnel)"
    Write-Host "   3. Zapowiedź dla graczy (status, notka, ogłoszenie)"
    Write-Host "   4. Przywróć kopię zapasową bazy"
    Write-Host "   5. Pomiar wydajności"
    Write-Host "   6. Aktualizuj (git pull)"
    Write-Host "   7. Zbuduj silnik gier (Vexa: edytor i język VX)"
    Write-Host "   0. Wyjście"
    Write-Host ""
    $c = Read-Host "  Wybór [1]"
    if (-not $c) { $c = "1" }
    $map = @{ "1" = "start"; "2" = "tunel"; "3" = "status"; "4" = "kopia"; "5" = "pomiar"; "6" = "aktualizuj"; "7" = "silnik" }
    if ($c -eq "0") { break }
    if (-not $map.ContainsKey($c)) { continue }
    try { [void](Do-Action $map[$c]) } catch { Write-Host $_.Exception.Message -ForegroundColor Red }
    Write-Host ""
    Read-Host "  Enter – powrót do menu" | Out-Null
}
