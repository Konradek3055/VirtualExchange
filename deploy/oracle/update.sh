#!/usr/bin/env bash
# Aktualizacja serwera do najnowszego kodu z repozytorium (gałąź z klonu, domyślnie beta).
#   sudo ./update.sh            # git pull + kopia bazy + wdrożenie + restart
#   sudo ./update.sh --no-pull  # bez git pull (np. kod skopiowany ręcznie)
set -euo pipefail
# shellcheck source=common.sh
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
need_root "$@"

if [ "${1:-}" != "--no-pull" ]; then
    owner=$(stat -c %U "$REPO_DIR")
    say "Pobieram zmiany (git pull)"
    runuser -u "$owner" -- git -C "$REPO_DIR" pull --ff-only
fi
backup_now
deploy_code
install -m 644 "$HERE/virtualexchange.service" "$HERE/virtualexchange-backup.service" "$HERE/virtualexchange-backup.timer" /etc/systemd/system/
install -m 755 "$HERE/ve-manage" /usr/local/bin/ve-manage
systemctl daemon-reload
systemctl restart "$SERVICE"
wait_healthy
say "Zaktualizowano do $(git -C "$REPO_DIR" log -1 --format='%h %s' 2>/dev/null || echo 'bieżącej wersji')."
