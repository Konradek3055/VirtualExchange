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

### Pełny pomiar po naprawie wycieku (powtórzony, `sample.py --db` liczy uchwyty co sekundę)

Wszystkie wartości z jednego przebiegu skryptu (10, 25, 50 graczy po 40 s, `VE_WS_PER_IP=1000`, limity zapytań wyłączone).
„Uchwyty bazy maks / po” – najwięcej otwartych uchwytów do pliku bazy w trakcie i 2 s po teście (połączenia w użyciu,
każde to plik bazy + plik WAL; liczba jest ograniczona pulą wątków, a po teście wraca do zera).

| graczy | zapytań/s | po sygnale p50/p95/p99 ms | co 5 s p50/p95/p99 ms | miniwykresy p50/p95/p99 ms | CPU śr / maks | RAM maks MB | uchwyty bazy maks / po | HTTP 5xx | błędy sieci | zerwania WS | KB/s na gracza |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 10 | 86.0 | 33/130/171 | 8/65/113 | 6/23/58 | 55% / 108% | 99 | 32 / 0 | 0 | 0 | 0 | 118.7 |
| 25 | 154.2 | 113/431/641 | 132/435/718 | 87/237/297 | 116% / 133% | 152 | 92 / 0 | 0 | 2 | 0 | 87.2 |
| 50 | 153.2 | 378/906/1173 | 461/964/1335 | 409/637/765 | 114% / 133% | 173 | 106 / 0 | 0 | 1 | 0 | 40.8 |

W logu serwera: 0 wyjątków. Błędy sieci (1–2) to wyjątki klienta testowego bez zapisanego typu – od etapu 2
`clients.py` zapisuje typ każdego błędu (`error_kinds`); w etapie 2 nie wystąpiły.

Uwaga do wycieku na komputerze gracza: przyczyna jest w kodzie (`with sqlite3.connect()` w Pythonie nie zamyka
połączenia na żadnym systemie), ale jego skala na Windows i i7-13700F nie była mierzona – tylko tutaj.

## Etap 2 – kompresja odpowiedzi (GZip)

`GZipMiddleware`, poziom 5, od 1 KB, jako warstwa najbliższa aplikacji (pod limiterem i nagłówkami – inaczej
kompresowałby też kilkubajtowe odpowiedzi, bo tamte warstwy przekazują odpowiedź strumieniowo). Działa tylko,
gdy klient wysyła `Accept-Encoding: gzip` (OkHttp w aplikacji i Cloudflare robią to same) – stary APK dostaje
skompresowane odpowiedzi bez zmian w kodzie aplikacji.

Wybór poziomu (świece 1000×1m, 101 KB): poziom 1 – 22,4 KB / 0,5 ms, 4 – 19,7 KB / 0,8 ms, **5 – 18,4 KB / 1,4 ms**,
6 – 18,1 KB / 1,7 ms, 9 (domyślny) – 17,6 KB / 5,1 ms.

### Pojedyncze zapytania

| grupa | zapytanie | status | mediana ms | p95 ms | KB | KB w sieci |
|---|---|---|---|---|---|---|
| po sygnale | `assets` | 200 | 5.0 | 5.4 | 2.6 | 0.5 |
| po sygnale | `orderbook/AAPL` | 200 | 4.3 | 4.9 | 0.7 | 0.7 |
| po sygnale | `trades/AAPL` | 200 | 5.8 | 6.7 | 16.3 | 1.4 |
| po sygnale | `candles/AAPL?limit=2000&interval=1m` | 200 | 14.1 | 15.4 | 101.9 | 18.5 |
| po sygnale | `stats` | 200 | 12.5 | 14.8 | 2.0 | 0.6 |
| po sygnale | `me` | 200 | 5.2 | 5.6 | 0.1 | 0.1 |
| po sygnale | `portfolio` | 200 | 5.9 | 6.5 | 0.1 | 0.1 |
| po sygnale | `orders` | 200 | 6.1 | 6.6 | 0.0 | 0.0 |
| co 5 s | `market/sentiment` | 200 | 9.1 | 9.9 | 0.2 | 0.2 |
| co 5 s | `notifications` | 200 | 6.8 | 8.0 | 0.2 | 0.2 |
| co 5 s | `me/trades?limit=200` | 200 | 6.4 | 7.7 | 0.0 | 0.0 |
| co 5 s | `me/positions` | 200 | 6.4 | 7.9 | 0.0 | 0.0 |
| miniwykresy | 18 × `candles/*?limit=60&interval=5m` | – | 105.7 (suma) | – | – | 21.8 |
| **razem po sygnale** | 8 zapytań | – | **58.9** | – | **123.7** | **21.8** |

### Symulowani gracze (ten sam skrypt co pomiar po etapie 1)

| graczy | zapytań/s | po sygnale p50/p95/p99 ms | co 5 s p50/p95/p99 ms | miniwykresy p50/p95/p99 ms | CPU śr / maks | RAM maks MB | uchwyty bazy maks / po | HTTP 5xx | błędy sieci | zerwania WS | KB/s na gracza |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 10 | 92.6 | 35/122/158 | 9/65/113 | 6/16/59 | 62% / 109% | 101 | 32 / 0 | 0 | 0 | 0 | 22.9 |
| 25 | 156.6 | 133/408/566 | 131/356/518 | 183/365/427 | 121% / 133% | 151 | 71 / 0 | 0 | 0 | 0 | 15.7 |
| 50 | 146.7 | 432/882/1230 | 536/986/1327 | 483/671/716 | 118% / 136% | 177 | 95 / 0 | 0 | 0 | 0 | 7.0 |

Porównanie z etapem 1: dane na gracza 119 → 23 KB/s (10 graczy), 87 → 16 KB/s (25), 41 → 7 KB/s (50), czyli
ok. −81%. Czasy i CPU bez istotnej zmiany – kompresja kosztuje ok. 1,4 ms na dużą odpowiedź, a procesor zajmuje
liczba zapytań (8 po każdym sygnale), czyli etap 3.

## Etap 3 – planista odświeżania w aplikacji

Serwer bez zmian (stary APK działa jak dotąd). Zmiany tylko w aplikacji: `data/RefreshPlanner.kt` (czysta logika,
testy `RefreshPlannerTest`), `ui/Store.kt` (jedna pętla i blokada), `MainActivity.kt`, `data/Api.kt`.

### Co pobierał każdy mechanizm

| mechanizm | przed | po |
|---|---|---|
| sygnał z `/ws/market` | **każdy** (transakcja na dowolnym instrumencie, też czat): assets, orderbook, trades, candles 1000, stats, me, portfolio, orders | tylko zapamiętanie sygnału; czat ignorowany |
| pętla co 5 s | **równolegle** z powyższym: to samo + leaderboard, sentiment, notifications, miniwykresy (co 30 s), moje transakcje | – (zastąpiona planistą) |
| rynek oglądanego instrumentu | po każdym sygnale i co 5 s | po sygnale **dla tego instrumentu**, najwyżej raz na 1 s; bez sygnałów co 5 s |
| lista aktywów, konto | po każdym sygnale i co 5 s | po dowolnym sygnale najwyżej co 3 s, inaczej co 5 s |
| statystyki 24 h | po każdym sygnale | co 15 s |
| ranking, nastroje | co 5 s | co 15 s |
| powiadomienia | co 5 s | co 5 s |
| miniwykresy | co 30 s | co 30 s |
| ekrany po akcji gracza (`refreshAll`, `refreshAccount`, zmiana instrumentu) | równolegle z pętlami | pod tą samą blokadą – bez nakładania; pobrane części liczą się jako świeże |

Nakładanie: jedna pętla + `Mutex` – dwa pobrania nigdy nie idą naraz. Sygnał, który przyjdzie w trakcie
pobierania, nie ginie (planista liczy sygnały numerami i odhacza tylko te znane w chwili planowania – test
`signalDuringFetchIsNotLost`). Zrealizowane zlecenie na innym instrumencie widać w koncie najpóźniej po ok. 3 s
(dokładnie – kanał konta, etap 4). Tryb offline: lokalne boty wysyłają sygnał „*”, czyli odświeżenie oglądanego
instrumentu najwyżej raz na 1 s.

### Pomiar: ten sam serwer, dwa zachowania klienta (`clients.py --mode legacy` / `--mode v2`)

„Świeżość rynku” – czas od sygnału transakcji na oglądanym instrumencie (AAPL, 70% wszystkich transakcji)
do końca pobrania danych, które ją uwzględniają.

Stara aplikacja (legacy):

| graczy | zapytań/s | zapytań/s na gracza | świeżość rynku p50 / p95 ms | najwolniejsza grupa p95 ms | CPU śr / maks | RAM maks MB | uchwyty bazy maks / po | 5xx | błędy | zerwania WS | KB/s na gracza |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 10 | 94.7 | 9.5 | 439 / 620 | po sygnale: 122 | 61% / 118% | 100 | 35 / 0 | 0 | 0 | 0 | 23.6 |
| 25 | 159.5 | 6.4 | 2290 / 3847 | po sygnale: 404 | 122% / 133% | 151 | 77 / 0 | 0 | 1 | 0 | 16.1 |
| 50 | 145.1 | 2.9 | 3012 / 3491 | co 5 s: 929 | 122% / 139% | 176 | 92 / 0 | 0 | 0 | 0 | 6.9 |

Nowa aplikacja (v2):

| graczy | zapytań/s | zapytań/s na gracza | świeżość rynku p50 / p95 ms | najwolniejsza grupa p95 ms | CPU śr / maks | RAM maks MB | uchwyty bazy maks / po | 5xx | błędy | zerwania WS | KB/s na gracza |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 10 | 33.3 | 3.3 | 224 / 438 | co 15 s: 122 | 20% / 106% | 90 | 15 / 0 | 0 | 0 | 0 | 5.7 |
| 25 | 85.4 | 3.4 | 478 / 828 | co 15 s: 372 | 49% / 131% | 119 | 35 / 0 | 0 | 0 | 0 | 7.1 |
| 50 | 132.3 | 2.6 | 998 / 1776 | co 15 s: 830 | 82% / 138% | 146 | 98 / 1 | 0 | 0 | 0 | 5.0 |

- Przy 10 graczach: zapytania na gracza 9,5 → 3,3/s, CPU 61% → 20%, dane 24 → 6 KB/s, świeżość p50 439 → 224 ms.
- Przy 25 graczach serwer przestaje być nasycony (CPU 122% → 49%), świeżość p50 2,3 s → 0,48 s.
- Przy 50 graczach (na 2 rdzeniach dzielonych z klientami) CPU 82% średnio, świeżość p50 1,0 s.
- Ograniczenie zapytań nie pogorszyło aktualności wykresu – poprawiło ją, bo serwer nie jest zapchany.
- Jeden „błąd sieci” w trybie legacy (25 graczy): `RemoteProtocolError` na `/assets` – serwer zamknął bezczynne
  połączenie keep-alive w chwili jego ponownego użycia (serwer testowy miał domyślne 5 s; `tools/serwer/start_server.ps1`
  używa 30 s, a OkHttp w aplikacji takie zapytanie ponawia sam).

## Etap 5 – przyrostowe świece (`?since=`)

Serwer: `GET /candles/{symbol}?interval=…&since=<unix s>` zwraca tylko świece od podanej chwili (zaokrąglonej w dół
do początku świecy). Bez `since` – jak dotąd, więc stara aplikacja działa bez zmian; `since` spoza 0..2^40 → 400.
Ścieżka zapasowa (gdy tabela świec jeszcze się buduje) filtruje tak samo.

Aplikacja (`CandleSync.kt`): pamięta surowe świece oglądanego instrumentu i interwału, po sygnale pyta tylko
od ostatniej świecy i ją **zastępuje** (jest wciąż otwarta; sumowanie podwoiłoby wolumen). Pełne pobranie:
przy zmianie instrumentu/interwału, co 5 min i gdy przyrost jest niespójny (w odpowiedzi brak świecy `since`
albo zdublowane świece). Stary serwer i tryb offline ignorują `since` i zwracają całość – aplikacja bierze z niej
tylko świece od `since`, wynik jest ten sam (test `fullResponseFromOldServerOrOfflineIsTrimmedToSince`).

### Pomiar (`clients.py --mode v3` = v2 + przyrostowe świece, ten sam serwer i baza)

| graczy | zapytań/s | zapytań/s na gracza | świeżość rynku p50 / p95 ms | najwolniejsza grupa p95 ms | CPU śr / maks | RAM maks MB | uchwyty bazy maks / po | 5xx | błędy | zerwania WS | KB/s na gracza |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 10 | 33.9 | 3.4 | 250 / 718 | co 15 s: 94 | 18% / 86% | 87 | 19 / 0 | 0 | 0 | 0 | 2.4 |
| 25 | 82.7 | 3.3 | 271 / 834 | co 15 s: 345 | 44% / 138% | 111 | 44 / 0 | 0 | 0 | 0 | 2.4 |
| 50 | 126.6 | 2.5 | 1327 / 9226 | co 15 s: 950 | 72% / 137% | 138 | 87 / 0 | 0 | 0 | 0 | 2.0 |

- Dane na gracza: 5,0–7,1 → 2,0–2,4 KB/s (−60…66%; razem z etapem 2 z 23,6 KB/s na starcie).
- CPU przy tej samej liczbie graczy niższe o 2–10 pkt. proc.; liczba zapytań bez zmian (zmienia się ich rozmiar).
- Świeżość p50 przy 25 graczach 478 → 271 ms.
- p95 przy 50 graczach to szum wysyconego 2-rdzeniowego środowiska, nie regresja: dwa dodatkowe przebiegi po
  50 graczy dały v3 p50/p95 646/7764 i 565/1820 ms, a v2 1221/8512 i 1532/3638 ms. Mediana w v3 jest ok. 2× lepsza.

## Etap 7 – limity zapytań na konto

Dotąd limit 15 zapytań/s (zapas 40) był na adres IP. Gracze za wspólnym adresem – CGNAT operatora komórkowego,
szkolne/akademikowe wi-fi – dzieliliby jeden limit i blokowali się nawzajem. Teraz:

- **poprawny klucz API → kubełek konta** (15/s, zapas 40). Klucz jest sprawdzany w bazie (konto istnieje, nie jest
  zbanowane ani usunięte) – sam nagłówek jest dowolny, więc losowe klucze nie dają nowych kubełków;
- **bez klucza, zły klucz, klucz zbanowanego konta, logowanie → kubełek adresu** jak dotąd (logowanie ma dodatkowo
  osobny limit prób);
- **sufit na adres** dla wszystkich zapytań razem: `VE_RATE_LIMIT_IP`, domyślnie 150/s (zapas 300) – jeden adres
  nie zaleje serwera dowolną liczbą kont;
- klucz → konto w pamięci 30 s, czyszczone od razu przy zmianie klucza, zmianie hasła, usunięciu konta i każdej
  akcji administratora na graczu (ban, reset hasła, usunięcie). Pamięć wybiera tylko kubełek – uprawnienia są
  sprawdzane w bazie przy każdym zapytaniu jak dotąd. Przy braku w pamięci zapytanie do bazy idzie w wątku,
  nie blokuje pętli zdarzeń;
- WebSockety rynku są publiczne (bez konta), więc zostają na adres; domyślny `VE_WS_PER_IP` 20 → 50
  (aplikacja otwiera jedno gniazdo). Limity gniazd na konto przyjdą z etapem 4 (gniazdo z logowaniem).

Testy (`tests/test_rate_limit.py`): dwóch graczy z jednego adresu ma osobne limity; jedno konto z wielu adresów
dzieli limit; 8 losowych kluczy z jednego adresu → 3× 429; sufit adresu przy wielu kontach; ban i zmiana klucza
od razu zabierają kubełek konta.

### Pomiar (v3, limity WŁĄCZONE: 15/s na konto; sufit adresu podniesiony, bo wszyscy testowi gracze są na 127.0.0.1)

| graczy | zapytań/s | zapytań/s na gracza | świeżość rynku p50 / p95 ms | najwolniejsza grupa p95 ms | CPU śr / maks | RAM maks MB | uchwyty bazy maks / po | 5xx | błędy | zerwania WS | KB/s na gracza |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 10 | 34.4 | 3.4 | 198 / 778 | co 15 s: 120 | 19% / 99% | 86 | 18 / 2 | 0 | 0 | 0 | 2.4 |
| 25 | 79.9 | 3.2 | 305 / 964 | co 15 s: 440 | 44% / 129% | 114 | 52 / 3 | 0 | 0 | 0 | 2.4 |
| 50 | 130.5 | 2.6 | 645 / 2024 | co 15 s: 773 | 75% / 136% | 138 | 84 / 0 | 0 | 0 | 0 | 2.1 |

- **Zero odpowiedzi 429** u zwykłych graczy (1384 / 3214 / 5657 zapytań, wszystkie 200) – aplikacja z etapów 3 i 5
  mieści się w limicie z dużym zapasem.
- CPU i opóźnienia jak w etapie 5 (różnice w granicach szumu) – koszt warstwy limitów jest niewidoczny.
- „Uchwyty po” 2–3 to zapytania jeszcze w toku w chwili ostatniej próbki; 3000 wyszukań klucza w jednym procesie
  nie zmienia liczby otwartych plików (brak wycieku).

## Etap 4 – jedno gniazdo z logowaniem (`/ws/v2`)

Dotąd każdy gracz słuchał `/ws/market`: komunikat po KAŻDEJ zmianie na DOWOLNYM instrumencie, a aplikacja po
każdym takim sygnale (najwyżej co 3 s) pobierała konto – także gdy jej właściciel nic nie robił. Zmiana instrumentu
zamykała gniazdo i otwierała nowe. Teraz (protokół opisany w `backend/app/ws_hub.py`):

- logowanie pierwszą wiadomością (klucz nie trafia do adresu URL ani logów pośredników), najpóźniej po 5 s;
  limit gniazd czekających na logowanie z adresu (20) i łącznie (200); po zalogowaniu najwyżej 5 gniazd na konto,
  limit wiadomości od klienta (5/s, zapas 20), najwyżej 20 subskrypcji, wiadomość do 4 KB;
- `update` od razu tylko dla zasubskrybowanego (oglądanego) instrumentu; zmiany reszty rynku w jednej paczce
  `market` najwyżej raz na sekundę;
- zdarzenia konta (`account`: transakcja, zlecenie, powiadomienie) **tylko do gniazd właściciela** – z obserwacji
  tabel `trades` i `notifications` (sam odczyt po id), więc obejmują też boty, kopanie i gospodarkę bez zmian
  w ścieżce pieniędzy. Zdarzenie mówi tylko „coś się zmieniło”; dane aplikacja pobiera zwykłym API z kluczem;
- ban, zmiana klucza, zmiana/reset hasła, usunięcie konta, zmiana ustawień serwera (przerwa techniczna) – gniazda
  sprawdzane od razu i zamykane (4403 / 4401 / 4503); pełne sprawdzenie co 30 s (zmiany z konsoli `manage.py`);
- każde gniazdo ma własną kolejkę wysyłki (64): telefon, który przestał odbierać, nie spowalnia zleceń ani innych
  graczy – przy przepełnieniu jego gniazdo jest zamykane (1013), aplikacja łączy się ponownie;
- `/ws/market` i `/ws/{symbol}` zostają dla starej aplikacji; nowa aplikacja na starym serwerze (który `/ws/v2`
  bierze za instrument „V2”) sama wraca do `/ws/market`.

Aplikacja: jedno gniazdo, zmiana instrumentu = `subscribe`/`unsubscribe`; przy działającym v2 konto odświeża się
po zdarzeniach własnego konta (najwyżej co 1 s) i dodatkowo co 10 s (zmiany bez zdarzenia, np. narastające
wydobycie), powiadomienia po zdarzeniu albo co 15 s. Po zerwaniu gniazda – częste odpytywanie jak w etapie 3.

Testy (`tests/test_ws_v2.py`, 8): zdarzenia konta tylko u właściciela (transakcja A↔C nie dociera do B; osobiste
powiadomienie A nie dociera do B; ogłoszenie dociera do wszystkich), subskrypcje i paczki, logowanie wymagane
i sprawdzane (brak, zły klucz, za długi klucz, śmieci, przekroczony czas), limity przed i po zalogowaniu, ban i
zmiana klucza zamykają gniazdo od razu, stare gniazda działają. Test izolacji sprawdzony mutacją: po zmianie
wysyłki zdarzeń konta na „do wszystkich” test się wywraca.

### Pomiar (`clients.py --mode v4` = v3 + gniazdo v2; limity zapytań wyłączone jak w etapach 1–5)

| graczy | zapytań/s | zapytań/s na gracza | świeżość rynku p50 / p95 ms | najwolniejsza grupa p95 ms | CPU śr / maks | RAM maks MB | uchwyty bazy maks / po | 5xx | błędy | zerwania WS | KB/s na gracza |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 10 | 26.6 | 2.7 | 135 / 254 | co 15 s: 105 | 16% / 94% | 89 | 15 / 0 | 0 | 0 | 0 | 2.4 |
| 25 | 65.5 | 2.6 | 777 / 1040 | co 15 s: 353 | 35% / 133% | 114 | 42 / 0 | 0 | 0 | 0 | 2.3 |
| 50 | 101.3 | 2.0 | – | co 15 s: 847 | 55% / 133% | 138 | 90 / 0 | 0 | 0 | 0 | 2.0 |

Porównanie z v3 (etap 5) na tej samej bazie:

- zapytania na gracza 3,4 / 3,3 / 2,5 → 2,7 / 2,6 / 2,0 na s (−20…25%) – konto nie jest już pobierane po każdej
  transakcji cudzych graczy;
- CPU średnio 18 / 44 / 72% → 16 / 35 / 55% (przy 50 graczach −17 pkt. proc.);
- komunikaty gniazda na gracza 1,1–1,3 → 0,6–0,7 na s;
- świeżość rynku w v4 liczona jest tylko z aktualizacji oglądanego instrumentu (AAPL), a boty handlują nim teraz
  rzadko – próbka jest mała (przy 50 graczach w 40 s nie było ani jednej transakcji AAPL), więc tej kolumny nie
  porównuję. Aktualizacja zasubskrybowanego instrumentu wychodzi od razu, bez czekania na paczkę;
- pierwszy przebieg wykazał 5 / 27 / 56 zerwań: limit 5 gniazd czekających na logowanie z jednego adresu był za
  ciasny, gdy wielu graczy łączy się naraz zza jednego adresu (tu wszyscy z 127.0.0.1; w praktyce CGNAT po
  restarcie serwera). Domyślny limit podniesiony do 20 (`VE_WS_PENDING_PER_IP`), w pomiarze 1000 – zerwań 0.

## Etap 8 – kopie zapasowe i przywracanie na Windows

- Serwer robi kopie sam, gdy ustawiono `VE_BACKUP_DIR` (`tools/serwer/start_server.ps1` ustawia domyślnie folder `backups`):
  co `VE_BACKUP_HOURS` (6) godzin, zostawia `VE_BACKUP_KEEP` (14) ostatnich. Po restarcie nie czeka pełnego okresu,
  jeśli ostatnia kopia jest stara, ani nie robi nowej, jeśli jest świeża; pierwsza kopia minutę po starcie.
  Kopia przez mechanizm kopii SQLite (spójna w trakcie zapisów), kontrola spójności, zapis przez plik tymczasowy;
  nieudana kopia (pełny dysk, odłączony dysk sieciowy) nie zatrzymuje gry – ponowna próba za godzinę.
- Kopia to jeden samodzielny plik (tryb dziennika DELETE, bez `-wal`/`-shm` obok); serwer po przywróceniu sam wraca
  do WAL.
- `python -m app.restore` / `VirtualExchange.bat` → 4:
  - `--check` – próba na kopii w katalogu tymczasowym: spójność, wymagane tabele, migracje jak przy starcie
    serwera (w osobnym procesie), porównanie liczby kont i transakcji przed i po – bieżąca baza nie jest ruszana;
  - przywrócenie odmawia, gdy serwer odpowiada na `/health` albo baza jest otwarta przez inny proces; obecna baza
    razem z `-wal` i `-shm` (mogą zawierać zatwierdzone zmiany) jest przenoszona do `przed-przywroceniem\<data>`,
    nowa trafia na miejsce dopiero po kontroli (plik tymczasowy + podmiana).

Testy (`tests/test_backup_restore.py`, 7): przywrócenie z odłożeniem poprzedniej bazy (i jej danymi), próba bez
zmian w bazie, odmowa dla uszkodzonego pliku, obcej bazy, brakującego pliku i samej bieżącej bazy, odmowa przy
działającym serwerze i przy bazie otwartej przez inny proces, harmonogram, pętla serwera z rotacją kopii.

### Próba na bazie z pomiarów (300 346 transakcji, 108 kont, 41 MB; Linux, 2 rdzenie)

| krok | czas | wynik |
|---|---|---|
| kopia przy działającym serwerze | 0,6 s | zapisana, spójna |
| przywrócenie przy działającym serwerze | 0,6 s | odmowa: „Serwer działa – zatrzymaj go…”, kod 1 |
| próba (`--check`) | 1,5 s | udana, liczby kont i transakcji zgodne po migracjach |
| przywrócenie po zatrzymaniu serwera | 1,3 s | przywrócona, poprzednia baza w `przed-przywroceniem\20261210-200125` |

Ta sama procedura **na Windowsie jest jeszcze do sprawdzenia** (tu nie ma Windowsa): `tools\serwer\restore_backup.ps1 -Check`
przy działającym serwerze, potem zatrzymanie serwera, `VirtualExchange.bat` → 4, start serwera i zalogowanie się.
Na Windowsie jest dodatkowa ochrona: otwartego pliku bazy nie da się przenieść, więc przywrócenie przy
działającym serwerze zawiedzie także wtedy, gdyby sprawdzenie `/health` coś przeoczyło.

Przy okazji znaleziony błąd w samym narzędziu: sprawdzanie kopii zostawiało obok niej pliki `-shm`/`-wal`
(kopia była w trybie WAL) – poprawione (kopie w trybie DELETE, sprawdzanie z `immutable=1`).

## Pomiar na komputerze właściciela (Windows 11, i7-13700F 16 rdzeni / 24 wątki, 64 GB, Python 3.14)

`VirtualExchange.bat pomiar`, tryb v4 (stan po etapie 8), 40 s na rundę, limity zapytań na konto włączone:

| graczy | zapytań/s | na gracza | p50 / p95 / p99 ms | świeżość rynku p50 / p95 ms | CPU śr / maks | RAM MB | 5xx / 429 / błędy / zerwania WS |
|---|---|---|---|---|---|---|---|
| 10 | 26.0 | 2.6 | 12 / 37 / 63 | 151 / 241 | 25% / 214% | 75 | 0 / 0 / 0 / 0 |
| 25 | 61.0 | 2.4 | 27 / 127 / 206 | 168 / 1030 | 74% / 750% | 89 | 0 / 0 / 0 / 0 |
| 50 | 123.8 | 2.5 | 79 / 279 / 703 | 384 / 728 | 318% / 1827% | 128 | 0 / 0 / 0 / 0 |
| 100 | 159.8 | 1.6 | 233 / 609 / 1026 | 7850 / 8181 | 378% / 1721% | 157 | 0 / 0 / 0 / 0 |
| 200 | 211.4 | 1.1 | 729 / 1540 / 2276 | – | 706% / 2250% | 211 | 0 / 0 / 0 / 0 |

- Bez błędów w żadnej rundzie; uchwyty bazy wracają do 0.
- Powyżej ok. 50–80 graczy serwer przestaje nadążać (zapytań na gracza 2,5 → 1,6 → 1,1/s), choć procesor jest
  zajęty średnio w ~30% (706% z 2400%). Ograniczeniem jest jeden proces Pythona (GIL): kod Pythona wykonuje się
  naraz na jednym rdzeniu, na kolejnych liczą tylko zapytania SQLite w wątkach. Limit to ok. 210 zapytań/s.
- Świeżość 7,8 s przy 100 graczach: odświeżenie rynku czekało w kolejce za 32 kolejnymi zapytaniami o miniwykresy
  (patrz etap 6).
- Najdłuższe trzymanie blokady zapisu 4,1 s w pierwszej minucie – przeliczanie świec całej bazy testowej (patrz
  etap 6, „przy okazji”).

## Etap 6 – miniwykresy jednym zapytaniem (`/sparks`)

Pomiar wyżej pokazał potrzebę: aplikacja co 30 s pobierała miniwykresy 32 aktywów osobnymi zapytaniami
`/candles`, jedno po drugim – ok. 1,1 z 2,5 zapytania na gracza na sekundę, a odświeżenie rynku czekało za nimi.

- `GET /sparks?symbols=A,B,…` (najwyżej 64): `{symbol: [[czas, zamknięcie], …]}` – ostatnie 60 świec 5 min,
  liczone raz na 10 s dla wszystkich graczy (wspólna pamięć). Tylko czas i zamknięcie – miniwykres rysuje same
  zamknięcia; aplikacja buduje z nich świece i uzupełnia luki tym samym kodem, więc miniwykres jest identyczny
  (`SparkTest`: 200 losowych serii z przerwami, pełne świece = same zamknięcia).
- Aplikacja na starym serwerze i w trybie offline (brak `/sparks`) pobiera jak dotąd, po jednym.
- Testy serwera (`tests/test_sparks.py`): te same zamknięcia co `/candles`, wspólna pamięć (5 zapytań = jedno
  liczenie), limity, tryb zapasowy podczas uzupełniania historii świec.

Przy okazji (z logu pomiaru): blokada zapisu 4–7 s w pierwszej minucie to `candles.rebuild_dirty` – przeliczenie
od nowa wszystkich instrumentów, w których przygotowanie botów przestawiło daty transakcji, w JEDNEJ transakcji.
Na prawdziwym serwerze zdarza się to raz (pierwszy start na pustej bazie) i dotyczy instrumentów z kilkoma
transakcjami, ale w bazie testowej obejmowało AAPL z 210 tys. transakcji. Poprawki: przeliczanie każdego
instrumentu we własnej transakcji; narzędzie tworzące bazę testową kończy przeliczaniem (baza jak na działającym
serwerze); profilowanie blokad zapisuje, który kod trzymał blokadę najdłużej (w logu i w tabeli pomiaru).

### Pomiar w piaskownicy (2 rdzenie, ta sama baza, 40 s)

| | 25 graczy v4 → v5 | 50 graczy v4 → v5 |
|---|---|---|
| zapytań na gracza | 2,6 → 1,8 /s | 2,3 → 1,6 /s |
| CPU średnio | 35% → 26% | 58% → 45% |
| dane na gracza | 2,3 → 1,5 KB/s | 2,3 → 1,4 KB/s |
| świeżość rynku p95 | 655 → 507 ms | 6700 → 551 ms |

Po nowej bazie testowej (bez przeliczania przy starcie): najdłuższe czekanie na zapis 23 ms (wcześniej 4,6–5,4 s),
najdłuższe trzymanie blokady 197 ms (krok gospodarki).

## Drugi pomiar u właściciela (v5, po etapie 6) i poprawki z niego

| graczy | zapytań/s | na gracza | p50 / p95 / p99 ms | świeżość rynku p50 / p95 ms | CPU śr / maks | 5xx / 429 / błędy / zerwania WS |
|---|---|---|---|---|---|---|
| 10 | 17.5 | 1.8 | 6 / 28 / 44 | 122 / 232 | 11% / 107% | 0 / 0 / 0 / 0 |
| 25 | 41.9 | 1.7 | 11 / 145 / 433 | 198 / 291 | 80% / 1505% | 0 / 0 / 0 / 0 |
| 50 | 86.0 | 1.7 | 23 / 376 / 873 | 278 / 386 | 200% / 1605% | 0 / 0 / 0 / 0 |
| 100 | 146.3 | 1.5 | 114 / 789 / 1489 | 720 / 8769 | 508% / 2082% | 0 / 0 / 0 / 0 |
| 200 | 229.7 | 1.1 | 437 / 1673 / 3135 | 1566 / 4947 | 806% / 1950% | 0 / 0 / 0 / 0 |

W porównaniu z pierwszym pomiarem: zapytań na gracza 2,5 → 1,7/s, CPU przy 50 graczach 318% → 200%, p50 przy 50
graczach 79 → 23 ms, przy 100: 233 → 114 ms, świeżość p50 przy 100 graczach 7,9 s → 0,7 s. Start serwera bez
długiej blokady (pierwsza minuta: najdłużej 9,6 ms).

Dwie rzeczy z tego pomiaru, poprawione:

1. **Krok gospodarki trzymał blokadę zapisu 14,8 s przy 200 graczach** (przy 100: 40–150 ms). Cały krok to jedna
   transakcja z dużą ilością obliczeń w Pythonie; w procesie serwera dzielił GIL z obsługą graczy i rozciągał się,
   a zlecenia i boty czekały (najdłużej 5,8 s). Teraz krok liczy się w **osobnym procesie** (`VE_ECONOMY_PROCESS=0`
   przywraca stary sposób). Transakcja i jej atomowość bez zmian – blokadę między procesami pilnuje SQLite. Czas
   kroku trafia do statystyk blokad („gospodarka (osobny proces)”); krok > 2 s jest logowany. Test: krok
   w osobnym procesie przesuwa świat i zachowuje ilość pieniądza.
   **Uwaga:** proces gospodarki nadal trzyma blokadę zapisu bazy przez cały krok (SQLite: jeden zapisujący naraz),
   więc zlecenia i boty dalej czekają na koniec kroku. Zmiana skraca tylko czas tej blokady, bo krok nie walczy już
   o GIL z obsługą graczy (u właściciela przy 100 graczach krok trwał 40–150 ms, przy 200 rozciągnął się do 14,8 s).
   Gdyby krok sam urósł (np. dużo firm), trzeba go podzielić albo liczyć poza transakcją i zapisywać tylko wynik.
2. **`/sparks` wolne pod obciążeniem (p95 1,3–2,5 s)**: po wygaśnięciu pamięci każde równoczesne zapytanie
   liczyło i składało odpowiedź od nowa. Teraz gotowa odpowiedź dla całej listy jest w pamięci, a po wygaśnięciu
   liczy ją jedno zapytanie (pozostałe czekają chwilę na wynik). Test: 8 równoczesnych zapytań = jedno liczenie.

Piaskownica (2 rdzenie) po poprawkach: najdłuższe trzymanie blokady 264 ms (wcześniej rosło z obciążeniem),
0 wyjątków, 0 błędów przy 25 / 50 / 100 graczach. Efekt przy 200 graczach do sprawdzenia kolejnym pomiarem u właściciela.

## Etap 10 – kilka procesów serwera (`VE_WORKERS`, opcjonalnie)

Jeden proces Pythona liczy tylko na jednym rdzeniu naraz (GIL), więc przy ~200 graczach i7-13700F miał wolne 15 rdzeni.
Zamiast przepisywać serwer (np. na C++), serwer może teraz działać jako kilka procesów (`uvicorn --workers N`):

- **Włączenie:** `setx VE_WORKERS 4`, nowe okno, `VirtualExchange.bat` → 1. Domyślnie 1, czyli jak dotąd.
- **Jeden lider prac w tle** (`app/leader.py`): blokada pliku `<baza>.leader`. Boty, gospodarka, kopalnia, kopie
  i ogłoszenie kodu właściciela robi tylko proces, który ją trzyma. Gdy padnie, system zwalnia blokadę, a inny proces
  przejmuje ją w ciągu ~5 s. Start (migracje, seed) przechodzi po kolei pod `<baza>.init`.
- **Pieniądze i zlecenia:** jak dotąd chronią je transakcje SQLite, bez blokad w pamięci procesu. Zapisy nadal idą
  po kolei, ale odczyty, JSON, gzip i gniazda liczą się równolegle.
- **Gniazda między procesami:** każdy proces co chwilę widzi nowe transakcje w tabeli `trades` i wysyła aktualizacje
  swoim graczom. Ban albo odebrany klucz w jednym procesie podbija `access_version` w bazie, a pozostałe od razu
  sprawdzają swoje gniazda.
- **Limity** (zapytania na konto/IP, gniazda na IP i łącznie) dzielą się przez liczbę procesów, żeby suma była taka sama.

Testy: `tests/test_workers.py` (blokada lidera, podział limitów, aktualizacja z „innego procesu”, ban z innego procesu).
Ręcznie: 3 procesy, zabicie lidera, nowy lider przejął boty po kilku sekundach, transakcje szły dalej.

Piaskownica (2 rdzenie), 100 graczy, 30 s, `run_all.py --workers 1` vs `--workers 2`:

| procesy | odpowiedzi p50 / p95 / p99 ms | najdłuższe czekanie na zapis |
|---|---|---|
| 1 | 88 / 802 / 1238 | 68 ms |
| 2 | 95 / 480 / 640 | 28 ms |

Na 2 rdzeniach zysk jest mały. Na 16 rdzeniach powinien być dużo większy: zmierz u siebie
`VirtualExchange.bat pomiar --workers 1` i `VirtualExchange.bat pomiar --workers 4`. Z ustawionym `VE_WORKERS` pomiar sam
bierze tę liczbę.
