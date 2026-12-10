# Wydajność serwera – pomiary

Pomiary robione narzędziami z `tools/loadtest` (opis w `tools/loadtest/README.md`). Każdy etap optymalizacji
dopisuje tu wynik **przed i po** na tej samej maszynie i tej samej bazie.

## Maszyna i baza pomiarowa

- Maszyna pomiarowa: kontener Linux, **2 rdzenie**, Python 3.12, SQLite 3.53 (nie komputer gracza – wartości
  bezwzględne na i7-13700F będą inne; porównujemy etapy między sobą).
- Baza: `seed.py --trades 300000 --days 3 --players 100` – ok. 3 dni handlu botów, 70% transakcji na AAPL.

## Etap 0 – stan wyjściowy (commit przed optymalizacjami)

### Pojedyncze zapytania (`bench.py`, w procesie, bez sieci, mediana z 15)

| grupa | zapytanie | status | mediana ms | p95 ms | KB |
|---|---|---|---|---|---|
| po sygnale | `assets` | 200 | 3.8 | 4.4 | 2.6 |
| po sygnale | `orderbook/AAPL` | 200 | 3.7 | 4.8 | 0.7 |
| po sygnale | `trades/AAPL` | 200 | 5.5 | 6.8 | 16.3 |
| po sygnale | `candles/AAPL?limit=2000&interval=1m` | 200 | 606.3 | 699.2 | 101.8 |
| po sygnale | `stats` | 200 | 253.1 | 345.5 | 2.0 |
| po sygnale | `me` | 200 | 4.1 | 7.0 | 0.1 |
| po sygnale | `portfolio` | 200 | 4.7 | 5.8 | 0.1 |
| po sygnale | `orders` | 200 | 4.7 | 11.6 | 0.0 |
| co 5 s | `market/sentiment` | 200 | 6.6 | 10.5 | 0.2 |
| co 5 s | `notifications` | 200 | 4.9 | 6.8 | 0.2 |
| co 5 s | `me/trades?limit=200` | 200 | 5.0 | 6.6 | 0.0 |
| co 5 s | `me/positions` | 200 | 4.3 | 4.7 | 0.0 |
| miniwykresy | 18 × `candles/*?limit=60&interval=5m` | – | 1366.4 (suma) | – | 107.6 |
| **razem po sygnale** | 8 zapytań | – | **885.9** | – | **123.7** |

### Symulowani gracze (`clients.py` + `sample.py`, uvicorn lokalnie, boty i kopalnia włączone, limity wyłączone, 40 s)

| graczy | zapytań/s | po sygnale p50 / p95 ms | miniwykresy p95 ms | CPU procesu | RAM MB | zerwania WS | kody |
|---|---|---|---|---|---|---|---|
| 10 | 6.4 | 78 / 18690 | 4343 | 111% | 479 | 0 | {'200': 460} |
| 25 | 5.6 | 4782 / 30003 | 11222 | 117% | 747 | 100 | {'200': 841} |

CPU 100% = jeden rdzeń. Blokada zapisu SQLite (`VE_PROFILE_DB=1`): czekanie do 1,4 s, najdłuższe trzymanie 2,9 s
(pętle tła walczą o procesor z zapytaniami).

**Wnioski:** już 10 graczy wysyca serwer. Prawie cały czas zabierają `candles` (liczone od zera z do 200 000
transakcji przy każdym zapytaniu – 606 ms) i `stats` (wszystkie transakcje z 24 h – 253 ms), a aplikacja woła je
po każdym sygnale i co 30 s dla miniwykresów. Przy 25 graczach zapytania przekraczają 30 s, gniazda się rozłączają.
Do tego `candles` zwraca mniej świec niż żądano (limit skanowanych transakcji zakłada ≤ 60 transakcji na minutę).
