# Wydajność serwera – pomiary

Pomiary robione narzędziami z `tools/loadtest` (opis w `tools/loadtest/README.md`). Każdy etap optymalizacji
dopisuje tu wynik **przed i po** na tej samej maszynie i tej samej bazie.

## Maszyna i baza pomiarowa

- Maszyna pomiarowa: kontener Linux, **2 rdzenie**, Python 3.12, SQLite 3.53 (nie komputer gracza – wartości
  bezwzględne na i7-13700F będą inne; porównujemy etapy między sobą).
- Baza: `seed.py --trades 300000 --days 3 --players 100` – ok. 3 dni handlu botów, 70% transakcji na AAPL.
- Symulowani gracze działają na tej samej maszynie co serwer i zabierają mu część z 2 rdzeni.
- Serwer to jeden proces Pythona: kod aplikacji korzysta praktycznie z jednego rdzenia (GIL), więc 16 rdzeni
  komputera gracza nie daje 8× więcej – pomaga głównie szybszy pojedynczy rdzeń, SQLite i pętle tła.
- Testy lokalne mają wszystkich graczy pod jednym adresem: limit 20 WebSocketów na adres zrywał gniazda
  (w etapie 0 przy 25 graczach „zerwania” to w dużej mierze ten limit). W etapie 1 mierzone z `VE_WS_PER_IP=1000`;
  limity na konto zamiast na adres to etap 7.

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

## Etap 1 – świece i statystyki przyrostowo (+ naprawa wycieku połączeń)

Zmiany: świece liczone wyzwalaczem SQLite przy zapisie transakcji (8 interwałów), uzupełnianie historii w tle
paczkami po 5000 transakcji, `/stats` ze świec minutowych (dokładność do minuty), liczba posiadaczy w pamięci 45 s,
gotowy JSON bez `jsonable_encoder`. Przy okazji wykryty i naprawiony **wyciek połączeń z bazą** (patrz niżej).

### Pojedyncze zapytania (ta sama baza, `bench.py`)

| grupa | zapytanie | status | mediana ms | p95 ms | KB |
|---|---|---|---|---|---|
| po sygnale | `assets` | 200 | 4.9 | 5.1 | 2.6 |
| po sygnale | `orderbook/AAPL` | 200 | 4.8 | 5.7 | 0.7 |
| po sygnale | `trades/AAPL` | 200 | 7.2 | 7.8 | 16.3 |
| po sygnale | `candles/AAPL?limit=2000&interval=1m` | 200 | 13.1 | 16.2 | 101.9 |
| po sygnale | `stats` | 200 | 14.6 | 26.9 | 2.0 |
| po sygnale | `me` | 200 | 5.2 | 11.2 | 0.1 |
| po sygnale | `portfolio` | 200 | 4.8 | 5.4 | 0.1 |
| po sygnale | `orders` | 200 | 6.0 | 8.7 | 0.0 |
| co 5 s | `market/sentiment` | 200 | 10.8 | 16.4 | 0.2 |
| co 5 s | `notifications` | 200 | 6.3 | 16.6 | 0.2 |
| co 5 s | `me/trades?limit=200` | 200 | 6.1 | 9.4 | 0.0 |
| co 5 s | `me/positions` | 200 | 6.0 | 10.7 | 0.0 |
| miniwykresy | 18 × `candles/*?limit=60&interval=5m` | – | 96.7 (suma) | – | 107.7 |
| **razem po sygnale** | 8 zapytań | – | **60.5** | – | **123.7** |

| zapytanie | przed | po |
|---|---|---|
| `candles` 1000×1m | 606 ms | 13 ms |
| `stats` | 253 ms | 15 ms |
| miniwykresy (18 instrumentów) | 1366 ms | 97 ms |
| razem po sygnale | 886 ms | 60 ms |

Rozmiar odpowiedzi bez zmian (124 KB po sygnale) – to etapy 2–5.

### Symulowani gracze (40 s, `VE_WS_PER_IP=1000`, limity zapytań wyłączone)

| graczy | zapytań/s | po sygnale p50 / p95 ms | miniwykresy p95 ms | CPU procesu | RAM MB | zerwania WS | kody |
|---|---|---|---|---|---|---|---|
| 10 | 93.7 | 37 / 148 | 46 | 67% | 110 | 0 | {'200': 4172} |
| 25 | 143.2 | 128 / 469 | 329 | 119% | 157 | 0 | {'200': 6420} |
| 50 | 137.1 | 411 / 1079 | 596 | 120% | 179 | 0 | {'200': 6453} |

Porównanie z etapem 0: przy 10 graczach 6,4 → 94 zapytań/s, p95 po sygnale 18,7 s → 0,15 s; przy 25 graczach
p95 > 30 s (przekroczenia czasu) → 0,47 s. Przy 50 graczach procesor jest pełny (p95 ok. 1 s) – zostaje koszt
sposobu odświeżania w aplikacji (8 zapytań po każdym sygnale), czyli etapy 2–3.

### Wyciek połączeń (błąd sprzed etapu 1, ujawniony przez większy ruch)

`with sqlite3.connect() as db:` w Pythonie tylko zatwierdza transakcję – **nie zamyka** połączenia. Przy ruchu
połączenia czekały na odśmiecacz: po 25 s testu 5641 otwartych uchwytów do bazy, po teście 7705 (nie wracało),
pamięć procesu 2,9 GB, a w końcu `unable to open database file` (84 i 71 odpowiedzi 500 w dwóch rundach).
Poprawka: `connect()` zwraca połączenie zamykane po bloku `with` (zatwierdzanie bez zmian). Przed zmianą sprawdzone
analizą składni całego kodu (app, testy, narzędzia), że nigdzie połączenie ani kursor nie są używane po bloku.
Po poprawce: 0–3 uchwyty, 110–179 MB pamięci, zero błędów 500. Test regresji: `test_connections_close_after_with_block_and_do_not_leak`.

### Koszt i poprawność

- Wyzwalacz: +24 µs na wstawiany wiersz transakcji; pojedyncza transakcja z COMMIT 0,80 → 1,13 ms
  (więcej stron do zapisania). Zlecenie trwa kilka ms, więc narzut jest akceptowalny.
- Uzupełnienie 300 tys. transakcji historii: 8,9 s w tle (62 paczki, najdłuższa blokada zapisu 159 ms);
  do końca uzupełniania `candles`/`stats` liczą starym sposobem (poprawnie).
- Kontrola zgodności (`python -m app.candles verify`): liczba transakcji i wolumen w każdym interwale = tabela `trades`.
- Testy (`tests/test_candles.py`): zgodność ze starym algorytmem we wszystkich 8 interwałach, transakcje ze zleceń,
  uzupełnianie przerwane w środku paczki (cała paczka wycofana, wznowienie bez podwójnego liczenia), transakcje
  dopisywane w trakcie uzupełniania, przesunięcie czasu / zmiana ceny / usunięcie transakcji (przeliczenie
  instrumentu), wycofane zlecenie, błędna data nie blokuje zapisu, pełny limit świec, statystyki = stara semantyka,
  zatrzymanie i wznowienie uzupełniania.
- Poprawiony błąd: `candles` zwracało mniej świec niż żądano (np. 861 zamiast 1000), bo zakładało ≤ 60 transakcji
  na minutę.
