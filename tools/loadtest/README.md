# Testy wydajności serwera

## Najprościej: jeden skrypt

Windows: `VirtualExchange.bat pomiar` albo menu → 5 (wymaga `.venv` – powstaje przy pierwszym starcie serwera).
Linux: `python tools/loadtest/run_all.py`.

Tworzy (raz) bazę testową, uruchamia OSOBNY serwer testowy na porcie 8765 (gra na 8000 może działać dalej; bez
kopii zapasowych, żeby nie wypchnęły prawdziwych), mierzy 10, 25, 50, 100 i 200 graczy po 40 s i zapisuje tabelę
w `tools/loadtest/wyniki/pomiar-<data>.md` (plus log serwera). Opcje: `--players 10,50,100`, `--duration 60`,
`--mode legacy|v2|v3|v4|v5` (v5 = obecna aplikacja, v4 = przed etapem 6), `--reseed`, `--help`.


Narzędzia do powtarzalnych pomiarów. Wyniki kolejnych etapów zapisujemy w `docs/perf.md`.

```
pip install -r backend/requirements.txt -r tools/loadtest/requirements.txt
```

## 1. Baza testowa

```
python tools/loadtest/seed.py --db data/loadtest.sqlite3 --trades 300000 --days 3 --players 100 --keys data/loadtest_keys.txt
```

Tworzy **nową** bazę (nazwa pliku musi zawierać `loadtest`, żeby nie nadpisać bazy gry) z wielodniową historią rynku
i kontami graczy testowych. Klucze API trafiają do pliku `--keys`.

## 2. Pojedyncze zapytania (bez sieci)

```
python tools/loadtest/bench.py --db data/loadtest.sqlite3 --keys data/loadtest_keys.txt --out bench.md
```

Czas serwera i rozmiar odpowiedzi dla zapytań, które wysyła aplikacja. Pętle tła są wyłączone – wynik jest powtarzalny.

## 3. Symulowani gracze (przez sieć)

Serwer na kopii bazy testowej (w osobnym oknie):

```
set VE_DB_PATH=data\loadtest.sqlite3          (Linux: export VE_DB_PATH=data/loadtest.sqlite3)
set VE_PROFILE_DB=1
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --ws-ping-interval 20 --ws-ping-timeout 20
```

(uruchamiane z katalogu `backend`). Gracze i próbkowanie procesu (dwa okna):

```
python tools/loadtest/clients.py --url http://127.0.0.1:8000 --keys data/loadtest_keys.txt --clients 50 --duration 60 --json klienci.json
python tools/loadtest/sample.py --port 8000 --duration 60 --out probki.json
```

- `VE_PROFILE_DB=1` – co minutę w logu serwera: ile transakcji zapisu czekało na blokadę SQLite i jak długo.
- Przy wszystkich graczach z jednego adresu (test lokalny) limity zapytań na adres blokują test – na czas pomiaru
  pojemności ustaw `VE_RATE_LIMIT_ENABLED=0`, a limity mierz osobno.
- Test przez Cloudflare Tunnel: `--url https://twoja-domena`, klienty uruchomione z innej sieci niż serwer,
  `sample.py` na komputerze z serwerem (licznik wysłanych bajtów karty sieciowej = obciążenie łącza).
  Szybki tunel (`trycloudflare.com`) ma limit 200 jednoczesnych zapytań – do testu potrzebny jest stały tunel.
