"""Tryb produkcyjny (serwer publiczny) i kopia zapasowa bazy."""
import os
import sqlite3
import subprocess
import sys
from pathlib import Path

from app import backup
from app.db import connect

BACKEND = Path(__file__).resolve().parents[1]


def _run(code: str, **env) -> str:
    e = {k: v for k, v in os.environ.items() if not k.startswith("VE_") and k != "PYTEST_CURRENT_TEST"}
    e.update(env)
    out = subprocess.run([sys.executable, "-c", code], cwd=BACKEND, env=e, capture_output=True, text=True, timeout=120)
    assert out.returncode == 0, out.stderr
    return out.stdout.strip()


def test_production_hides_api_docs_and_cors_and_forces_limits(tmp_path):
    code = ("from app import main, social, engine;"
            "print(main.app.openapi_url, main.app.docs_url, any('CORS' in str(m) for m in main.app.user_middleware),"
            " social.rate_limit_enabled(), engine.demo_enabled())")
    prod = _run(code, VE_ENV="production", VE_RATE_LIMIT_ENABLED="0", VE_DEMO_ACCOUNT="1", VE_DB_PATH=str(tmp_path / "p.db"))
    assert prod == "None None False True False"
    dev = _run(code, VE_DB_PATH=str(tmp_path / "d.db"), VE_DEMO_ACCOUNT="1")
    assert dev == "/openapi.json /docs True True True"


def test_security_headers_on_every_response(client):
    r = client.get("/health")
    assert r.headers["x-content-type-options"] == "nosniff"
    assert r.headers["x-frame-options"] == "DENY"
    assert r.headers["cache-control"] == "no-store"


def test_backup_is_consistent_and_rotates(client, tmp_path):
    with connect() as db:
        n = db.execute("SELECT COUNT(*) FROM assets").fetchone()[0]
    paths = [backup.backup(tmp_path, keep=2) for _ in range(3)]
    files = sorted(tmp_path.glob("virtualexchange-*.sqlite3"))
    assert len(files) <= 2 and paths[-1] in files
    copy = sqlite3.connect(paths[-1])
    assert copy.execute("SELECT COUNT(*) FROM assets").fetchone()[0] == n
    copy.close()
    assert backup.main([str(tmp_path / "x"), "--keep", "1"]) == 0
