#!/usr/bin/env bash
# Instalacja serwera VirtualExchange na Oracle Cloud (Ubuntu 22.04/24.04, ARM Ampere albo AMD).
#
#   sudo ./install.sh                      # adres: <publiczne-IP>.sslip.io (HTTPS bez własnej domeny)
#   sudo ./install.sh gra.mojadomena.pl    # własna domena (rekord A → publiczne IP serwera)
#   sudo ./install.sh gra.mojadomena.pl ja@example.com   # z adresem e-mail do Let's Encrypt
#
# Bezpieczne do ponownego uruchomienia: nie nadpisuje bazy ani /etc/virtualexchange.env.
set -euo pipefail
# shellcheck source=common.sh
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
need_root "$@"

DOMAIN="${1:-}"
EMAIL="${2:-}"

. /etc/os-release
[ "${ID:-}" = "ubuntu" ] || warn "Skrypt jest sprawdzany na Ubuntu; na $PRETTY_NAME może wymagać poprawek."

say "Instaluję pakiety systemowe"
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -y -q python3 python3-venv python3-pip sqlite3 rsync curl git ca-certificates gnupg \
    debian-keyring debian-archive-keyring apt-transport-https iptables-persistent unattended-upgrades fail2ban
python3 -c 'import sys; sys.exit(0 if sys.version_info >= (3, 10) else 1)' \
    || die "Potrzebny Python 3.10+ (Ubuntu 22.04 albo nowsze)."

if ! command -v caddy >/dev/null; then
    say "Instaluję Caddy (HTTPS z automatycznym certyfikatem)"
    curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | gpg --dearmor --yes -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
    curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' > /etc/apt/sources.list.d/caddy-stable.list
    chmod o+r /usr/share/keyrings/caddy-stable-archive-keyring.gpg /etc/apt/sources.list.d/caddy-stable.list
    apt-get update -q
    apt-get install -y -q caddy
fi

# Mała maszyna (AMD micro, 1 GB): plik wymiany, żeby instalacja i serwer nie padły z braku pamięci.
MEM_MB=$(awk '/MemTotal/ {print int($2/1024)}' /proc/meminfo)
if [ "$MEM_MB" -lt 2000 ] && ! swapon --show | grep -q .; then
    say "Mało pamięci (${MEM_MB} MB) – tworzę 2 GB pliku wymiany"
    fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile >/dev/null && swapon /swapfile
    grep -q '^/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi

say "Użytkownik systemowy i katalogi"
id "$APP_USER" >/dev/null 2>&1 || useradd --system --home-dir "$DATA_DIR" --shell /usr/sbin/nologin "$APP_USER"
install -d -o "$APP_USER" -g "$APP_USER" -m 700 "$DATA_DIR" "$BACKUP_DIR"

if [ ! -f "$ENV_FILE" ]; then
    install -o root -g "$APP_USER" -m 640 "$HERE/virtualexchange.env.example" "$ENV_FILE"
    say "Utworzono $ENV_FILE (ustawienia serwera)"
fi

deploy_code

say "Usługi systemd"
install -m 644 "$HERE/virtualexchange.service" "$HERE/virtualexchange-backup.service" "$HERE/virtualexchange-backup.timer" /etc/systemd/system/
install -m 755 "$HERE/ve-manage" /usr/local/bin/ve-manage
systemctl daemon-reload
systemctl enable --now "$SERVICE" virtualexchange-backup.timer >/dev/null
systemctl restart "$SERVICE"
wait_healthy

# Adres publiczny: podana domena, wcześniej użyta (ponowne uruchomienie nie zmienia adresu graczom)
# albo darmowe <ip>.sslip.io (kieruje na to IP, pozwala na certyfikat).
DOMAIN_FILE=/etc/virtualexchange.domain
if [ -z "$DOMAIN" ] && [ -s "$DOMAIN_FILE" ]; then
    DOMAIN=$(cat "$DOMAIN_FILE")
fi
if [ -z "$DOMAIN" ]; then
    IP=$(curl -fsS --max-time 5 https://api.ipify.org || true)
    [[ "$IP" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]] || die "Nie znam publicznego IP. Podaj domenę: sudo $0 twoja.domena"
    DOMAIN="${IP//./-}.sslip.io"
fi
DOMAIN=$(printf '%s' "$DOMAIN" | tr '[:upper:]' '[:lower:]')
[[ "$DOMAIN" =~ ^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$ ]] || die "Nieprawidłowa domena: $DOMAIN"
[ -z "$EMAIL" ] || [[ "$EMAIL" =~ ^[^[:space:]@{}]+@[^[:space:]@{}]+$ ]] || die "Nieprawidłowy e-mail: $EMAIL"
printf '%s\n' "$DOMAIN" > "$DOMAIN_FILE"
GLOBAL=""
[ -n "$EMAIL" ] && GLOBAL="{
	email $EMAIL
}"
say "HTTPS dla $DOMAIN"
python3 - "$HERE/Caddyfile.template" "$DOMAIN" "$GLOBAL" > /etc/caddy/Caddyfile <<'PY'
import sys
t = open(sys.argv[1]).read()
print(t.replace("{{DOMAIN}}", sys.argv[2]).replace("{{GLOBAL}}", sys.argv[3]), end="")
PY
# Sprawdzenie składni jako użytkownik caddy (bez tworzenia plików z właścicielem root).
runuser -u caddy -- caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile >/dev/null
systemctl enable caddy >/dev/null
systemctl reload caddy 2>/dev/null || systemctl restart caddy

# Zapora w obrazie Ubuntu od Oracle (iptables) blokuje 80/443 nawet przy otwartej Security List.
say "Zapora: otwieram porty 80 i 443"
for port in 80 443; do
    iptables -C INPUT -p tcp -m state --state NEW --dport "$port" -j ACCEPT 2>/dev/null \
        || iptables -I INPUT 1 -p tcp -m state --state NEW --dport "$port" -j ACCEPT
done
netfilter-persistent save >/dev/null

systemctl enable --now unattended-upgrades fail2ban >/dev/null 2>&1 || true

cat <<MSG

==================================================================
  VirtualExchange działa:  https://$DOMAIN/
  W aplikacji: Ustawienia → Online · serwer → adres  https://$DOMAIN/

  1. W Oracle Console otwórz porty 80 i 443 (Security List, opis w README).
  2. Załóż konto w aplikacji, potem nadaj sobie właściciela:
         sudo ve-manage role <twoja_nazwa> owner
  3. Panel administratora: https://$DOMAIN/admin/panel
  Logi:        journalctl -u $SERVICE -f
  Kopie bazy:  $BACKUP_DIR (codziennie o 3:30, 14 ostatnich)
  Aktualizacja: sudo $HERE/update.sh
==================================================================
MSG
