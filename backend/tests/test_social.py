def _reg(client, name, pw="sekret123", code=""):
    r = client.post("/auth/register", json={"username": name, "password": pw, "owner_code": code})
    assert r.status_code == 200, r.text
    return r.json()


def _owner_code():
    from app.db import connect
    with connect() as db:
        return db.execute("SELECT value FROM server_settings WHERE key='owner_setup_code'").fetchone()["value"]


def test_owner_only_by_console_code(client):
    a = _reg(client, "Konrad")
    assert a["role"] == "player"          # pierwsze konto nie dostaje już automatycznie uprawnień
    assert client.post("/auth/login", json={"username": "Konrad", "password": "sekret123", "owner_code": "ZLY-KOD"}).json()["role"] == "player"
    r = client.post("/auth/login", json={"username": "Konrad", "password": "sekret123", "owner_code": _owner_code()})
    assert r.json()["role"] == "owner"
    b = _reg(client, "gracz2")
    hb = {"X-API-Key": b["api_key"]}
    assert client.get("/admin/overview", headers=hb).status_code == 403
    ha = {"X-API-Key": r.json()["api_key"]}
    assert client.post(f"/admin/players/{b['id']}/role", json={"role": "admin"}, headers=ha).status_code == 200
    # admin nie może nadawać ról
    c = _reg(client, "gracz3")
    assert client.post(f"/admin/players/{c['id']}/role", json={"role": "developer"}, headers=hb).status_code == 403


def test_password_rules(client):
    assert client.post("/auth/register", json={"username": "slabe", "password": "abc"}).status_code == 400
    assert client.post("/auth/register", json={"username": "slabe", "password": "12345678"}).status_code == 400


def test_register_login(client):
    _reg(client, "Konrad")
    b = _reg(client, "gracz2")
    assert b["role"] == "player"
    assert client.post("/auth/register", json={"username": "gracz2", "password": "xxxxxx12"}).status_code == 409
    assert client.post("/auth/login", json={"username": "gracz2", "password": "zle"}).status_code == 401
    r = client.post("/auth/login", json={"username": "GRACZ2", "password": "sekret123"})
    assert r.status_code == 200 and r.json()["api_key"] == b["api_key"]
    me = client.get("/me", headers={"X-API-Key": b["api_key"]}).json()
    assert me["role"] == "player"


def test_chat_mute_and_admin_tools(client):
    _reg(client, "Szef")
    admin = client.post("/auth/login", json={"username": "Szef", "password": "sekret123", "owner_code": _owner_code()}).json()
    p = _reg(client, "Gadula")
    ha, hp = {"X-API-Key": admin["api_key"]}, {"X-API-Key": p["api_key"]}
    assert client.post("/chat", json={"text": "cześć wszystkim"}, headers=hp).status_code == 200
    msgs = client.get("/chat?channel=global", headers=hp).json()
    assert msgs[-1]["text"] == "cześć wszystkim"
    assert client.get("/admin/overview", headers=hp).status_code == 403
    ov = client.get("/admin/overview", headers=ha).json()
    assert ov["stats"]["players"] >= 2
    client.post(f"/admin/players/{p['id']}/mute", json={"minutes": 30}, headers=ha)
    assert client.post("/chat", json={"text": "a teraz?"}, headers=hp).status_code == 403
    client.post(f"/admin/players/{p['id']}/grant", json={"amount": "500", "symbol": "USD"}, headers=ha)
    n = client.get("/notifications", headers=hp).json()
    assert n["unread"] >= 2
    client.post("/notifications/read", headers=hp)
    assert client.get("/notifications", headers=hp).json()["unread"] == 0
    client.post("/admin/broadcast", json={"text": "Restart o 20:00"}, headers=ha)
    assert client.get("/notifications", headers=hp).json()["items"][0]["text"] == "Restart o 20:00"
    client.post(f"/admin/players/{p['id']}/ban", json={"banned": True}, headers=ha)
    assert client.get("/me", headers=hp).status_code == 403
    client.post("/admin/settings", json={"maintenance": "1"}, headers=ha)
    assert client.get("/me", headers=ha).status_code == 200
    prof = client.get("/profile/Szef").json()
    assert prof["username"] == "Szef" and prof["rank"] >= 1
    assert "panel" in client.get("/admin/panel").text


def test_privilege_escalation_is_blocked(client, monkeypatch):
    _reg(client, "Wlasciciel")
    owner = client.post("/auth/login", json={"username": "Wlasciciel", "password": "sekret123", "owner_code": _owner_code()}).json()
    ho = {"X-API-Key": owner["api_key"]}
    p = _reg(client, "Gracz")
    hp = {"X-API-Key": p["api_key"]}
    adm = _reg(client, "Admin1")
    ha = {"X-API-Key": adm["api_key"]}
    assert client.post(f"/admin/players/{adm['id']}/role", json={"role": "admin"}, headers=ho).status_code == 200

    # Zwykły gracz: żadnych funkcji administracyjnych ani zespołu, także na samym sobie.
    for path, body in [(f"/admin/players/{p['id']}/role", {"role": "admin"}), (f"/admin/players/{p['id']}/grant", {"amount": "1000000"}),
                       ("/admin/settings", {"maintenance": "1"}), ("/admin/broadcast", {"text": "x"}),
                       ("/admin/mining/step", {"hours": 1}), ("/admin/assets/BTC/price", {"price": "1"})]:
        assert client.post(path, json=body, headers=hp).status_code == 403, path
    assert client.get("/admin/overview", headers=hp).status_code == 403
    # Nie da się podać roli przy rejestracji ani podnieść jej polem w logowaniu.
    r = client.post("/auth/register", json={"username": "Cwaniak", "password": "haslo1234", "role": "owner"}).json()
    assert r["role"] == "player"
    assert client.post("/auth/login", json={"username": "Cwaniak", "password": "haslo1234", "role": "admin"}).json()["role"] == "player"
    # Kod właściciela jest jednorazowy: po przejęciu znika.
    assert client.post("/auth/login", json={"username": "Cwaniak", "password": "haslo1234", "owner_code": "AAAA-BBBB-CCCC"}).json()["role"] == "player"

    # Admin: nie nadaje ról (ani sobie, ani innym), nie rusza właściciela.
    assert client.post(f"/admin/players/{adm['id']}/role", json={"role": "owner"}, headers=ha).status_code == 403
    assert client.post(f"/admin/players/{p['id']}/role", json={"role": "admin"}, headers=ha).status_code == 403
    assert client.post(f"/admin/players/{p['id']}/role", json={"role": "developer"}, headers=ha).status_code == 403
    assert client.post(f"/admin/players/{owner['id']}/ban", json={"banned": True}, headers=ha).status_code == 403
    assert client.post(f"/admin/players/{owner['id']}/password", json={"password": "przejete123"}, headers=ha).status_code == 403
    # Właściciel też nie zrobi drugiego właściciela przez API.
    assert client.post(f"/admin/players/{p['id']}/role", json={"role": "owner"}, headers=ho).status_code == 400
    # Developer: narzędzia testowe tak, administracja graczami nie.
    assert client.post(f"/admin/players/{p['id']}/role", json={"role": "developer"}, headers=ho).status_code == 200
    assert client.post("/admin/mining/step", json={"hours": 0.1}, headers=hp).status_code == 403
    assert client.get("/admin/overview", headers=hp).status_code == 403
    assert client.post("/admin/settings", json={"bots_paused": "1"}, headers=hp).status_code == 403
    # Admin może zarządzać graczami (np. przyznać USD), to jego zakres.
    assert client.post(f"/admin/players/{p['id']}/grant", json={"amount": "10"}, headers=ha).status_code == 200


def test_owner_from_env_secret(client, monkeypatch):
    monkeypatch.setenv("VE_OWNER_SETUP_SECRET", "moj-tajny-sekret-123")
    _reg(client, "JaSzef")
    r = client.post("/auth/login", json={"username": "JaSzef", "password": "sekret123", "owner_code": "moj-tajny-sekret-123"})
    assert r.json()["role"] == "owner"


def test_legacy_accounts_disabled_by_default(client, monkeypatch):
    monkeypatch.delenv("VE_LEGACY_ACCOUNTS")
    assert client.post("/accounts", json={"username": "stary_klient"}).status_code == 410


def test_every_admin_route_requires_staff(client):
    """Audyt: każda trasa /admin/* (poza stroną panelu) odrzuca brak klucza i zwykłego gracza."""
    from app.main import app
    p = _reg(client, "ZwyklyGracz")
    hp = {"X-API-Key": p["api_key"]}
    checked = 0
    for route in app.routes:
        path = getattr(route, "path", "")
        if not path.startswith("/admin") or path == "/admin/panel":
            continue
        url = path.replace("{player_id}", str(p["id"])).replace("{op}", "role").replace("{symbol}", "BTC").replace("{message_id}", "1")
        for method in getattr(route, "methods", []):
            call = getattr(client, method.lower())
            kwargs = {"json": {}} if method in ("POST", "PUT") else {}
            assert call(url, **kwargs).status_code == 401, (method, url)
            assert call(url, headers=hp, **kwargs).status_code == 403, (method, url)
            checked += 1
    assert checked >= 7
