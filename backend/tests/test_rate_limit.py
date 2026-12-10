"""Etap 7: limity zapytań na konto (gracze za wspólnym adresem – CGNAT – nie dzielą jednego limitu),
sufit na adres, losowe/złe klucze bez nowych kubełków, ban i zmiana klucza od razu zabierają limit konta."""
import pytest

from app import main, social


def _reg(client, name, pw="sekret123", code=""):
    r = client.post("/auth/register", json={"username": name, "password": pw, "owner_code": code})
    assert r.status_code == 200, r.text
    return r.json()


def _owner_code():
    from app.db import connect
    with connect() as db:
        return db.execute("SELECT value FROM server_settings WHERE key='owner_setup_code'").fetchone()["value"]


@pytest.fixture
def limits(monkeypatch):
    """Włącza limity z małymi, deterministycznymi kubełkami (bez uzupełniania w trakcie testu) i adresem z nagłówka."""
    def setup(per_key=5, per_ip=1000):
        monkeypatch.setenv("VE_RATE_LIMIT_ENABLED", "1")
        monkeypatch.setattr(social, "api_limiter", social.RateLimiter(rate=0.0001, burst=per_key))
        monkeypatch.setattr(social, "ip_ceiling", social.RateLimiter(rate=0.0001, burst=per_ip))
        monkeypatch.setattr(main, "client_ip", lambda conn: conn.headers.get("x-test-ip", "10.0.0.1"))
        social.forget_rate_keys()
    yield setup
    social.forget_rate_keys()


def _hits(client, n, key=None, ip="10.0.0.1"):
    headers = {"X-Test-IP": ip}
    if key:
        headers["X-API-Key"] = key
    return [client.get("/assets", headers=headers).status_code for _ in range(n)]


def test_players_behind_one_address_have_own_limits(client, limits):
    a, b = _reg(client, "Gracz1"), _reg(client, "Gracz2")
    limits(per_key=5)
    assert _hits(client, 5, a["api_key"]) == [200] * 5
    assert _hits(client, 1, a["api_key"]) == [429]           # A wyczerpał swój limit…
    assert _hits(client, 5, b["api_key"]) == [200] * 5       # …a B z tego samego adresu ma własny
    assert _hits(client, 5) == [200] * 5                     # bez klucza: osobny kubełek adresu


def test_one_account_from_many_addresses_shares_limit(client, limits):
    a = _reg(client, "Wedrowiec")
    limits(per_key=4)
    assert _hits(client, 2, a["api_key"], ip="10.0.0.1") == [200, 200]
    assert _hits(client, 2, a["api_key"], ip="10.0.0.2") == [200, 200]
    assert _hits(client, 1, a["api_key"], ip="10.0.0.3") == [429]


def test_random_keys_do_not_create_new_buckets(client, limits):
    limits(per_key=5)
    codes = [client.get("/assets", headers={"X-API-Key": f"losowy-{i}", "X-Test-IP": "10.9.9.9"}).status_code
             for i in range(8)]
    assert codes.count(429) == 3                             # wszystkie złe klucze liczą się do limitu adresu
    long_key = "x" * 5000                                    # bardzo długi nagłówek też – bez pytania bazy
    assert client.get("/assets", headers={"X-API-Key": long_key, "X-Test-IP": "10.9.9.9"}).status_code == 429


def test_address_ceiling_caps_many_accounts(client, limits):
    keys = [_reg(client, f"Konto{i}")["api_key"] for i in range(4)]
    limits(per_key=100, per_ip=6)
    codes = [client.get("/assets", headers={"X-API-Key": k, "X-Test-IP": "10.1.1.1"}).status_code
             for k in keys for _ in range(2)]
    assert codes.count(200) == 6 and codes.count(429) == 2
    assert _hits(client, 1, keys[0], ip="10.1.1.2") == [200]  # inny adres – osobny sufit


def test_ban_and_key_rotation_drop_account_bucket(client, limits):
    _reg(client, "Szef")
    owner = client.post("/auth/login", json={"username": "Szef", "password": "sekret123",
                                             "owner_code": _owner_code()}).json()
    p = _reg(client, "Podejrzany")
    q = _reg(client, "Inny")
    limits(per_key=50)
    assert social.rate_account(p["api_key"]) == p["id"]
    client.post(f"/admin/players/{p['id']}/ban", json={"banned": True},
                headers={"X-API-Key": owner["api_key"], "X-Test-IP": "10.5.5.5"})
    assert social.rate_account(p["api_key"]) is None         # zbanowany → limit adresu, nie konta
    assert client.get("/me", headers={"X-API-Key": p["api_key"]}).status_code == 403

    old = q["api_key"]
    assert social.rate_account(old) == q["id"]
    new = client.post("/auth/rotate", headers={"X-API-Key": old}).json()["api_key"]
    assert social.rate_account(old) is None                  # stary klucz od razu bez kubełka konta
    assert social.rate_account(new) == q["id"]
