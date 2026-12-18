
from fastapi.testclient import TestClient
from app.main import app

def test_health():
    with TestClient(app) as c:
        r = c.get("/health")
        assert r.status_code == 200
        assert r.json()["ok"]

def test_demo_assets():
    with TestClient(app) as c:
        r = c.get("/assets")
        assert r.status_code == 200
        assert any(x["symbol"]=="BTC" for x in r.json())

def test_create_asset():
    with TestClient(app) as c:
        r = c.post("/assets",headers={"X-API-Key":"demo-token"},json={
            "symbol":"VXTST","name":"Virtual Test","description":"Test",
            "total_supply":"100000"
        })
        assert r.status_code in (201,409)

def test_portfolio():
    with TestClient(app) as c:
        r = c.get("/portfolio",headers={"X-API-Key":"demo-token"})
        assert r.status_code == 200


def test_health_server_id_is_stable(tmp_path, monkeypatch):
    from app import social
    with TestClient(app) as c:
        first = c.get("/health").json()["server_id"]
        assert len(first) == 16 and first == c.get("/health").json()["server_id"]
    # Restart procesu (pusta pamięć podręczna): ta sama baza = ten sam serwer.
    social._SERVER_IDS.clear()
    with TestClient(app) as c:
        assert c.get("/health").json()["server_id"] == first
    # Inna baza to inny serwer.
    monkeypatch.setenv("VE_DB_PATH", str(tmp_path / "inny.sqlite3"))
    with TestClient(app) as c:
        assert c.get("/health").json()["server_id"] != first
    # Identyfikator nie wycieka do ustawień serwera.
    assert "server_id" not in social.all_settings()


def test_health_reports_maintenance():
    from app import social
    from app.db import connect
    with TestClient(app) as c:
        assert c.get("/health").json()["maintenance"] is False
        with connect() as db:
            social.set_setting(db, "maintenance", "1")
            db.commit()
        assert c.get("/health").json()["maintenance"] is True
