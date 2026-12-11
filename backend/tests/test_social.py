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


def _owner(client, name="Wlasc"):
    _reg(client, name)
    return client.post("/auth/login", json={"username": name, "password": "sekret123", "owner_code": _owner_code()}).json()


def test_password_change_requires_old_and_rotates_key(client):
    p = _reg(client, "Zmieniacz")
    h = {"X-API-Key": p["api_key"]}
    assert client.post("/auth/password", json={"old_password": "zle", "password": "nowe12345"}, headers=h).status_code == 403
    r = client.post("/auth/password", json={"old_password": "sekret123", "password": "nowe12345"}, headers=h)
    assert r.status_code == 200
    assert client.get("/me", headers=h).status_code == 401                 # stary klucz nie działa
    assert client.get("/me", headers={"X-API-Key": r.json()["api_key"]}).status_code == 200
    assert client.post("/auth/rotate", headers={"X-API-Key": r.json()["api_key"]}).status_code == 200


def test_nobody_sets_someone_elses_password(client):
    owner = _owner(client)
    ho = {"X-API-Key": owner["api_key"]}
    adm = _reg(client, "AdminX")
    client.post(f"/admin/players/{adm['id']}/role", json={"role": "admin"}, headers=ho)
    p = _reg(client, "Ofiara")
    ha = {"X-API-Key": adm["api_key"]}
    assert client.post(f"/admin/players/{p['id']}/password", json={"password": "przejete123"}, headers=ho).status_code == 400
    assert client.post(f"/admin/players/{p['id']}/reset_password", json={}, headers=ha).status_code == 403
    r = client.post(f"/admin/players/{p['id']}/reset_password", json={}, headers=ho).json()
    code = r["reset_code"]
    assert client.get("/me", headers={"X-API-Key": p["api_key"]}).status_code == 401
    login = client.post("/auth/login", json={"username": "Ofiara", "password": code}).json()
    assert login["must_change_password"] is True
    hp = {"X-API-Key": login["api_key"]}
    assert client.get("/portfolio", headers=hp).status_code == 403          # najpierw nowe hasło
    new = client.post("/auth/password", json={"old_password": code, "password": "mojeNowe99"}, headers=hp).json()
    assert client.get("/me", headers={"X-API-Key": new["api_key"]}).status_code == 200


def test_admin_cannot_grant_to_self(client):
    owner = _owner(client)
    ho = {"X-API-Key": owner["api_key"]}
    assert client.post(f"/admin/players/{owner['id']}/grant", json={"amount": "1000"}, headers=ho).status_code == 403


def test_ban_cancels_orders_and_releases_funds(client):
    from app.db import connect
    from app.engine import get_balance
    owner = _owner(client)
    ho = {"X-API-Key": owner["api_key"]}
    p = _reg(client, "Handlarz")
    hp = {"X-API-Key": p["api_key"]}
    r = client.post("/orders", json={"symbol": "BTC", "side": "buy", "order_type": "limit", "quantity": "0.01", "price": "100"}, headers=hp)
    assert r.status_code in (200, 201), r.text
    with connect() as db:
        assert get_balance(db, p["id"], "USD")[1] > 0
    client.post(f"/admin/players/{p['id']}/ban", json={"banned": True}, headers=ho)
    with connect() as db:
        av, lk = get_balance(db, p["id"], "USD")
        assert lk == 0 and av == 10000
        assert db.execute("SELECT COUNT(*) FROM orders WHERE account_id=? AND status IN ('OPEN','PARTIAL')", (p["id"],)).fetchone()[0] == 0


def test_delete_own_account_keeps_history(client):
    p = _reg(client, "Odchodze")
    hp = {"X-API-Key": p["api_key"]}
    client.post("/chat", json={"text": "pa pa"}, headers=hp)
    assert client.post("/auth/delete", json={"password": "sekret123", "confirm": "nie"}, headers=hp).status_code == 400
    assert client.post("/auth/delete", json={"password": "zle", "confirm": "USUŃ"}, headers=hp).status_code == 403
    assert client.post("/auth/delete", json={"password": "sekret123", "confirm": "USUŃ"}, headers=hp).status_code == 200
    assert client.get("/me", headers=hp).status_code == 401
    assert client.post("/auth/login", json={"username": "Odchodze", "password": "sekret123"}).status_code == 401
    assert client.get("/profile/Odchodze").status_code == 404
    msgs = client.get("/chat", headers=_reg(client, "Inny")["api_key"] and {"X-API-Key": _reg(client, "Inny2")["api_key"]}).json()
    assert any(m["username"] == "Usunięty gracz" and m["text"] == "pa pa" for m in msgs)
    # Nazwa jest wolna dla nowego gracza.
    assert client.post("/auth/register", json={"username": "Odchodze", "password": "sekret123"}).status_code == 200


def test_owner_deletes_player_but_not_owner(client):
    owner = _owner(client)
    ho = {"X-API-Key": owner["api_key"]}
    adm = _reg(client, "AdminY")
    client.post(f"/admin/players/{adm['id']}/role", json={"role": "admin"}, headers=ho)
    p = _reg(client, "DoUsuniecia")
    assert client.post(f"/admin/players/{p['id']}/delete", json={}, headers={"X-API-Key": adm["api_key"]}).status_code == 403
    assert client.post(f"/admin/players/{owner['id']}/delete", json={}, headers=ho).status_code in (400, 403)
    assert client.post(f"/admin/players/{p['id']}/delete", json={}, headers=ho).status_code == 200
    assert client.get("/profile/DoUsuniecia").status_code == 404


def test_hidden_portfolio(client):
    p = _reg(client, "Skryty")
    hp = {"X-API-Key": p["api_key"]}
    client.post("/auth/privacy", json={"hide_portfolio": True}, headers=hp)
    pub = client.get("/profile/Skryty").json()
    assert pub["equity"] is None and pub["holdings"] == []
    mine = client.get("/profile/Skryty", headers=hp).json()
    assert mine["equity"] is not None
    assert all(e["username"] != "Skryty" for e in client.get("/leaderboard").json())


def test_squatting_deleted_name_cannot_block_deletion(client):
    p = _reg(client, "Ofiara2")
    for i in range(1, 8):
        client.post("/auth/register", json={"username": f"usuniety_{i}", "password": "sekret123"})
    r = client.post("/auth/delete", json={"password": "sekret123", "confirm": "USUŃ"}, headers={"X-API-Key": p["api_key"]})
    assert r.status_code == 200


def test_hidden_profile_hides_rank(client):
    p = _reg(client, "SkrytyRank")
    client.post("/auth/privacy", json={"hide_portfolio": True}, headers={"X-API-Key": p["api_key"]})
    assert client.get("/profile/SkrytyRank").json()["rank"] is None


def _reset(client, ho, player_id):
    r = client.post(f"/admin/players/{player_id}/reset_password", json={}, headers=ho)
    assert r.status_code == 200, r.text
    assert r.json()["reset_valid_hours"] == 24
    return r.json()["reset_code"]


def test_reset_code_expires_after_24h(client, monkeypatch):
    import time as _time
    owner = _owner(client)
    ho = {"X-API-Key": owner["api_key"]}
    p = _reg(client, "Spozniony")
    code = _reset(client, ho, p["id"])
    login = client.post("/auth/login", json={"username": "Spozniony", "password": code}).json()
    hp = {"X-API-Key": login["api_key"]}
    real = _time.time
    monkeypatch.setattr(_time, "time", lambda: real() + 24 * 3600 + 5)
    # Po 24 h nie działa ani kod, ani wydany do niego klucz, ani zmiana hasła.
    assert client.post("/auth/login", json={"username": "Spozniony", "password": code}).status_code == 401
    assert client.get("/me", headers=hp).status_code == 401
    assert client.post("/auth/password", json={"old_password": code, "password": "mojeNowe99"}, headers=hp).status_code == 401
    monkeypatch.setattr(_time, "time", real)
    # Właściciel wydaje nowy kod – ten działa.
    code2 = _reset(client, ho, p["id"])
    assert client.post("/auth/login", json={"username": "Spozniony", "password": code2}).status_code == 200


def test_new_reset_code_invalidates_previous_and_code_is_single_use(client):
    owner = _owner(client)
    ho = {"X-API-Key": owner["api_key"]}
    p = _reg(client, "Dwukrotny")
    first = _reset(client, ho, p["id"])
    second = _reset(client, ho, p["id"])
    assert client.post("/auth/login", json={"username": "Dwukrotny", "password": first}).status_code == 401
    login = client.post("/auth/login", json={"username": "Dwukrotny", "password": second}).json()
    hp = {"X-API-Key": login["api_key"]}
    new = client.post("/auth/password", json={"old_password": second, "password": "mojeNowe99"}, headers=hp)
    assert new.status_code == 200
    # Po zmianie hasła kod jest bezużyteczny, a stary klucz z logowania kodem też.
    assert client.post("/auth/login", json={"username": "Dwukrotny", "password": second}).status_code == 401
    assert client.get("/me", headers=hp).status_code == 401
    ok = client.post("/auth/login", json={"username": "Dwukrotny", "password": "mojeNowe99"}).json()
    assert ok["must_change_password"] is False
    from app.db import connect
    with connect() as db:
        assert db.execute("SELECT reset_expires FROM accounts WHERE id=?", (p["id"],)).fetchone()[0] == 0
