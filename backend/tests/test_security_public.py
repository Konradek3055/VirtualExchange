"""Serwer publiczny (Cloudflare Tunnel): limity treści, hasła, panel administratora, wspólne reguły dostępu."""
import hashlib
import secrets

from app import social
from app.db import connect


def _register(client, name="gracz1", password="haslo1234"):
    r = client.post("/auth/register", json={"username": name, "password": password})
    assert r.status_code == 200, r.text
    return r.json()


def test_body_limit_by_header_and_by_stream(client):
    big = b'{"username":"' + b"a" * (300 * 1024) + b'"}'
    r = client.post("/auth/login", content=big, headers={"Content-Type": "application/json"})
    assert r.status_code == 413
    # Bez Content-Length (strumień) – limit liczy faktycznie odebrane bajty.
    def chunks():
        for _ in range(40):
            yield b"x" * 10_000
    r = client.post("/auth/login", content=chunks(), headers={"Content-Type": "application/json"})
    assert r.status_code == 413
    # Zwykłe zapytanie przechodzi.
    assert client.post("/auth/login", json={"username": "nikt", "password": "zle-haslo1"}).status_code in (400, 401)


def test_new_passwords_use_strong_format_and_old_ones_upgrade(client):
    acc = _register(client)
    with connect() as db:
        stored = db.execute("SELECT password_hash FROM accounts WHERE id=?", (acc["id"],)).fetchone()[0]
    assert stored.startswith(f"pbkdf2_sha256${social.PBKDF2_ITERATIONS}$")
    # Konto z dawnym formatem (120 000 powtórzeń) loguje się i dostaje nowy hash.
    salt = secrets.token_hex(12)
    legacy = "pbkdf2$" + salt + "$" + hashlib.pbkdf2_hmac("sha256", b"haslo1234", salt.encode(), 120_000).hex()
    with connect() as db:
        db.execute("UPDATE accounts SET password_hash=? WHERE id=?", (legacy, acc["id"]))
        db.commit()
    r = client.post("/auth/login", json={"username": "gracz1", "password": "haslo1234"})
    assert r.status_code == 200 and r.json()["api_key"] == acc["api_key"]
    with connect() as db:
        upgraded = db.execute("SELECT password_hash FROM accounts WHERE id=?", (acc["id"],)).fetchone()[0]
    assert upgraded.startswith("pbkdf2_sha256$") and social.check_password("haslo1234", upgraded)
    assert client.post("/auth/login", json={"username": "gracz1", "password": "haslo1234"}).status_code == 200
    assert client.post("/auth/login", json={"username": "gracz1", "password": "zle-haslo1"}).status_code == 401


def test_password_check_rejects_garbage():
    for stored in (None, "", "md5$abc", "pbkdf2_sha256$abc$s$d", "pbkdf2_sha256$10$s$d", "pbkdf2_sha256$99999999$s$d", "pbkdf2$only"):
        assert not social.check_password("x", stored)


def test_unknown_user_costs_a_password_check(client, monkeypatch):
    calls = []
    real = social.check_password
    monkeypatch.setattr(social, "check_password", lambda p, s: calls.append(s) or real(p, s))
    assert client.post("/auth/login", json={"username": "nie_ma_mnie", "password": "haslo1234"}).status_code == 401
    assert calls, "nieznana nazwa też liczy hash – czas odpowiedzi nie zdradza, czy konto istnieje"


def test_admin_panel_has_csp_and_escapes_data(client):
    r = client.get("/admin/panel")
    csp = r.headers["content-security-policy"]
    assert "connect-src 'self'" in csp and "frame-ancestors 'none'" in csp and "default-src 'none'" in csp
    html = r.text
    assert "const esc = " in html
    # Żadne pole z danych graczy nie trafia do HTML bez esc().
    for raw in ("${p.username}", "${m.username}", "${m.text", "${l.admin}", "${l.details", "${a.symbol}", "${k}</label>"):
        assert raw not in html, raw
    assert "content-security-policy" not in client.get("/health").headers


def test_economy_api_uses_the_same_access_rules(client):
    acc = _register(client, "gracz2")
    with connect() as db:
        db.execute("UPDATE accounts SET must_change_password=1 WHERE id=?", (acc["id"],))
        db.commit()
    r = client.get("/economy/player/firms", headers={"X-API-Key": acc["api_key"]})
    assert r.status_code == 403 and "nowe hasło" in r.json()["detail"]
    assert client.get("/economy/player/firms").status_code == 401
