#!/usr/bin/env bash
# Wgranie bazy na serwer: przeniesienie gry z Windowsa albo powrót do kopii zapasowej.
#   sudo ./restore.sh ~/virtualexchange.sqlite3
#   sudo ./restore.sh /var/backups/virtualexchange/virtualexchange-20261210-033000.sqlite3
# Obecna baza trafia najpierw do kopii zapasowych, więc tę operację da się cofnąć.
set -euo pipefail
# shellcheck source=common.sh
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
need_root "$@"

SRC="${1:-}"
[ -f "$SRC" ] || die "Podaj plik bazy: sudo $0 <plik.sqlite3>"
result=$(sqlite3 "file:$SRC?mode=ro" 'PRAGMA integrity_check;' 2>&1 || true)
[ "$result" = "ok" ] || die "Plik nie jest poprawną bazą SQLite: $result"

backup_now
say "Zatrzymuję serwer"
systemctl stop "$SERVICE"
rm -f "$DATA_DIR/virtualexchange.sqlite3-wal" "$DATA_DIR/virtualexchange.sqlite3-shm"
install -o "$APP_USER" -g "$APP_USER" -m 600 "$SRC" "$DATA_DIR/virtualexchange.sqlite3"
systemctl start "$SERVICE"
wait_healthy
say "Baza wgrana z $SRC."
