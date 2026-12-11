# Wspólne ustawienia skryptów wdrożenia (dołączane przez install.sh, update.sh i restore.sh).
APP_USER=virtualexchange
APP_DIR=/opt/virtualexchange
DATA_DIR=/var/lib/virtualexchange
BACKUP_DIR=/var/backups/virtualexchange
ENV_FILE=/etc/virtualexchange.env
SERVICE=virtualexchange
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "$HERE/../.." && pwd)"

say()  { printf '\033[1;36m[VirtualExchange]\033[0m %s\n' "$*"; }
warn() { printf '\033[1;33m[uwaga]\033[0m %s\n' "$*"; }
die()  { printf '\033[1;31m[błąd]\033[0m %s\n' "$*" >&2; exit 1; }

need_root() { [ "$(id -u)" -eq 0 ] || die "Uruchom przez sudo: sudo $0 $*"; }

# Kopiuje kod serwera z repozytorium (bez bazy, środowiska i testów) i instaluje zależności.
deploy_code() {
    say "Kopiuję kod serwera do $APP_DIR/backend"
    mkdir -p "$APP_DIR"
    rsync -a --delete \
        --exclude '.venv/' --exclude '__pycache__/' --exclude '*.sqlite3*' --exclude '*.db' \
        --exclude 'tests/' --exclude '.pytest_cache/' \
        "$REPO_DIR/backend/" "$APP_DIR/backend/"
    if [ ! -x "$APP_DIR/venv/bin/python" ]; then
        say "Tworzę środowisko Pythona"
        python3 -m venv "$APP_DIR/venv"
    fi
    "$APP_DIR/venv/bin/pip" install --quiet --upgrade pip
    "$APP_DIR/venv/bin/pip" install --quiet -r "$APP_DIR/backend/requirements.txt"
    "$APP_DIR/venv/bin/python" -m compileall -q "$APP_DIR/backend/app" >/dev/null || true
    chown -R root:root "$APP_DIR"
    chmod -R go-w "$APP_DIR"
}

# Czeka, aż serwer odpowie na /health (do 40 s); przy błędzie pokazuje końcówkę logu.
wait_healthy() {
    for _ in $(seq 1 40); do
        if curl -fsS --max-time 2 http://127.0.0.1:8000/health >/dev/null 2>&1; then
            say "Serwer działa (http://127.0.0.1:8000/health odpowiada)."
            return 0
        fi
        sleep 1
    done
    journalctl -u "$SERVICE" -n 40 --no-pager || true
    die "Serwer nie odpowiada po 40 s – log powyżej."
}

backup_now() {
    if [ -f "$DATA_DIR/virtualexchange.sqlite3" ] && [ -x "$APP_DIR/venv/bin/python" ]; then
        say "Kopia zapasowa bazy przed zmianą"
        runuser -u "$APP_USER" -- bash -c "set -a; . '$ENV_FILE'; set +a; cd '$APP_DIR/backend' && \
            '$APP_DIR/venv/bin/python' -m app.backup '$BACKUP_DIR' --keep 30"
    fi
}
