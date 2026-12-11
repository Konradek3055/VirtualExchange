"""Martwe gniazdo (telefon zamknął aplikację bez rozłączenia) nie może zatrzymać botów ani zleceń."""
import asyncio
import time

from app import main


class _Hanging:
    closed = False

    async def send_json(self, payload):
        await asyncio.sleep(3600)

    async def close(self, code=1000):
        self.closed = code


class _Ok:
    def __init__(self):
        self.got = []

    async def send_json(self, payload):
        self.got.append(payload)


def test_dead_socket_is_dropped_without_blocking(monkeypatch):
    monkeypatch.setattr(main, "WS_SEND_TIMEOUT", 0.2)
    dead, live = _Hanging(), _Ok()
    main.sockets.clear()
    main.sockets["*"] = {dead, live}
    start = time.monotonic()
    asyncio.run(main.notify("btc"))
    assert time.monotonic() - start < 2.0
    assert live.got == [{"type": "update", "symbol": "BTC"}]
    assert main.sockets["*"] == {live} and dead.closed == 1011   # klient ma się połączyć ponownie
    main.sockets.clear()
