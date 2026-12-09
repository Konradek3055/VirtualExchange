def _reg(client, name, pw="sekret123"):
    r = client.post("/auth/register", json={"username": name, "password": pw})
    assert r.status_code == 200, r.text
    return r.json()


def test_register_login_first_is_admin(client):
    a = _reg(client, "Konrad")
    assert a["role"] == "admin"
    b = _reg(client, "gracz2")
    assert b["role"] == "player"
    assert client.post("/auth/register", json={"username": "gracz2", "password": "xxxxxx"}).status_code == 409
    assert client.post("/auth/login", json={"username": "gracz2", "password": "zle"}).status_code == 401
    r = client.post("/auth/login", json={"username": "GRACZ2", "password": "sekret123"})
    assert r.status_code == 200 and r.json()["api_key"] == b["api_key"]
    me = client.get("/me", headers={"X-API-Key": b["api_key"]}).json()
    assert me["role"] == "player"


def test_chat_mute_and_admin_tools(client):
    admin = _reg(client, "Szef")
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
