# VirtualExchange

Wieloosobowa gra ekonomiczna z giełdą w centrum. Gracze handlują akcjami i kryptowalutami
na wspólnym rynku z prawdziwą księgą zleceń, kopią monety, zakładają firmy, budują łańcuchy
produkcji i wprowadzają spółki na giełdę. Wszystkie pieniądze są wirtualne.

- `android/` — aplikacja Android (Kotlin, Jetpack Compose), działa online z serwerem albo offline z botami.
- `backend/` — serwer gry (Python, FastAPI, SQLite, REST + WebSocket).
- `tools/i18n/` — narzędzia do tłumaczeń interfejsu.

## Co jest w grze

**Giełda i handel**
- Księga zleceń z priorytetem ceny i czasu. Zlecenia z limitem i rynkowe, blokada środków dla otwartych zleceń, anulowanie.
- Ceny i świece powstają wyłącznie z dopasowanych zleceń graczy i botów.
- Ochrona ceny zleceń rynkowych: zlecenie nie wykona się dalej niż 10% od pierwszej transakcji
  (`VE_MARKET_PROTECTION_PCT`). Reszta jest anulowana, a gracz dostaje powód.
- Formularz w stylu giełd kryptowalutowych:
  - ilość albo wartość w USD (druga liczy się sama), przyciski 25/50/75/100%,
  - szacowana średnia cena zlecenia rynkowego policzona z księgi,
  - sprawdzanie środków przed wysłaniem,
  - potwierdzenie z ilością i średnią ceną wykonania.
- Handel prosto z wykresu, jak w TradingView:
  - pod wykresem przyciski „Sprzedaj” i „Kup” z najlepszymi cenami,
  - po dotknięciu panel zlecenia pod wykresem; dotknięcie poziomu w księdze bierze jego cenę,
  - na wykresie linie Twoich otwartych zleceń i średniej ceny pozycji.
- Pozycje jak u brokera: średnia cena zakupu, wynik niezrealizowany i zrealizowany. Do tego historia zleceń i moich transakcji.
- Wykres w stylu TradingView:
  - interwały od 1 minuty do 1 dnia; świece, Heikin Ashi, słupki, linia i obszar,
  - wskaźniki: SMA, EMA, Bollinger, VWAP, RSI, MACD,
  - rysowanie (trend, poziom, prostokąt, Fibonacci),
  - crosshair z OHLC i tag ostatniej ceny z odliczaniem do końca świecy.
- Gracze mogą emitować własne aktywa. Podejrzane aktywa da się zgłaszać.

**Kopalnia kryptowalut**
- Wspólne sieci BTC, VXC i KRN dla wszystkich graczy: trudność, halving, wypłaty z puli albo solo.
- Lokalizacje z limitem mocy, ramy z kartami, układy ASIC, chłodzenie, temperatura, zużycie i awarie.
- Hurtownia ze wspólnym magazynem i importem. Opis opłacalności sprzętu (zwrot, próg ceny prądu) liczony z bieżącego rynku.
- Karty konsumenckie (tańsze, mało pamięci) i profesjonalne akceleratory do centrów danych (dużo pamięci, ograniczone dostawy). Karty są wspólne dla kopalni i serwerowni AI.

**Serwerownia AI** (online, liczy serwer gry także przy zamkniętej aplikacji)
- Serwery buduje się z obudowy (stacja robocza 4× PCIe, serwer 4U 8× PCIe, HGX 8× SXM z NVLink) i części: procesor (czy nadąży z danymi), RAM (offload większych modeli), sieć (skalowanie między serwerami), dyski (miejsce na zbiory danych).
- Serwerownia: biuro, kolokacja albo własna hala – różny limit mocy, cena prądu, PUE i czynsz. Bezczynne karty biorą ok. 15% mocy.
- Każdy serwer ma rolę: trening, serwowanie albo wyłączony. Serwery jednej roli pracują razem.
- Pretrening według prawdziwych zależności: koszt ok. 6 × parametry × tokeny, jakość z prawa skalowania Chinchilla (optimum ok. 20 tokenów na parametr), ok. 16 B pamięci kart na parametr albo offload do RAM.
- Dostrajanie (LoRA albo pełne) w trzech dziedzinach: czat, kod, biznes. Modele otwarte można kupić na licencji i od razu dostrajać.
- Badania: filtrowanie danych, kwantyzacja, FP8, dekodowanie spekulatywne, RLHF, mieszanka ekspertów.
- Rynek API w trzech segmentach: klienci wybierają według jakości i ceny między modelami graczy a laboratoriami spoza gry. Własny model może też pracować jako asystent w firmach gracza i obniżać płace do 20%.
- Dane, licencje i pensje badaczy płaci się gospodarstwom domowym, a one płacą za dostęp do modeli – pieniądze krążą.

**Firmy i gospodarka**
- Zakładanie firmy krok po kroku, zaczynając od kraju: Polska, Niemcy, Wielka Brytania, USA albo Estonia. Każdy kraj ma własne formy prawne (np. JDG i sp. z o.o., Einzelunternehmen i GmbH, sole trader i Ltd, sole proprietorship i C corporation, FIE i OÜ), urzędy, podatki, składki właściciela (ZUS, Krankenversicherung, National Insurance, self-employment tax, sotsiaalmaks), podatek od wypłat i rejestr beneficjentów (CRBR, Transparenzregister). Do tego poziom płac, czynszów i popytu. Dalej: siedziba (metropolia, duże lub małe miasto, strefa ekonomiczna, jeśli kraj ją ma), lokal (od mieszkania po halę), forma opodatkowania i, w Polsce, umowa spółki przez S24 albo u notariusza. Każdy wybór zmienia płace, czynsz, liczbę klientów i limit pracowników. Prawo krajów jest uproszczone (stan na 2026) i zapisane w `backend/app/data/countries.json`.
- Formalności trwają godziny gry i zależą od kraju (np. CEIDG, ZUS i KRS w Polsce; notariusz, Handelsregister i Finanzamt w Niemczech; Companies House i HMRC w Wielkiej Brytanii). Polski sąd może wezwać do uzupełnienia, a tam, gdzie prawo tego wymaga, po wpisie trzeba zgłosić beneficjenta, inaczej jest kara.
- Podatki rozliczane co 24 h gry (progi, liniowy, ryczałt od przychodu, podatek spółek, estoński podatek dopiero od wypłaconego zysku) z odliczaniem strat, zaległościami i odsetkami. Do tego czynsz i składki właściciela. Wypłaty dla właściciela: z działalności jednoosobowej bez podatku, ze spółki z podatkiem kraju (np. 19% w Polsce, 26,375% w Niemczech).
- Zakłady, łańcuchy dostaw od surowca do sklepu, drzewa rozwoju dla każdej branży.
- Rynek towarów z cenami z podaży i popytu. Umowy dostaw między firmami graczy, z karami za braki.
- Przekształcenie w spółkę z o.o., IPO na giełdę i dywidendy dla akcjonariuszy.
- Księgowość: bilans, rachunek zysków i strat, przepływy pieniężne. Pieniądze krążą między graczami, firmami i gospodarstwami domowymi, nie biorą się znikąd.
- Konto usunięte: prywatne firmy są likwidowane, a spółki giełdowe działają dalej dla akcjonariuszy.

**Społeczność i konta**
- Konta z hasłem, czat graczy, powiadomienia, ranking i profile, prywatność portfela.
- Role (właściciel, administrator, developer, gracz), panel administratora w aplikacji i w przeglądarce.

**Aplikacja**
- Interfejs po polsku i po angielsku (Ustawienia → Język / Language). Liczby są w zapisie wybranego języka.
- Wprowadzenie z muzyką i dźwięk startu (do wyłączenia w Ustawieniach).
- Tryb offline: cała giełda, boty, kopalnia i firmy działają na telefonie bez serwera.

## Dwie wersje serwera

Obie uruchamiają ten sam kod gry, a różnią się sposobem uruchomienia i ustawieniami:

| | Lokalna (Windows) | Serwerowa (Oracle Cloud) |
|---|---|---|
| Start | `VirtualExchange.bat` → 1 | `deploy/oracle/install.sh` (usługa systemd) |
| Dostęp | sieć domowa albo Tailscale, `http://` | internet, `https://` (Caddy, Let's Encrypt) |
| Tryb | rozwojowy: `/docs`, konto demo na żądanie | produkcyjny (`VE_ENV=production`): bez `/docs` i CORS, zawsze limity |
| Kopie bazy | ręcznie | codziennie, 14 ostatnich |
| Aktualizacja | `git pull` i ponowne uruchomienie | `sudo deploy/oracle/update.sh` |

Instrukcja dla Oracle krok po kroku: [`deploy/oracle/README.md`](deploy/oracle/README.md). Bazę z Windowsa przenosi się jednym poleceniem (`restore.sh`).

## Szybki start: serwer na Windows

```powershell
.\VirtualExchange.bat
```

Jedno menu do wszystkiego (skrypty leżą w `tools\serwer`): **1** start serwera, **2** dostęp z internetu
(Cloudflare Tunnel), **3** zapowiedź dla graczy, **4** przywrócenie kopii bazy, **5** pomiar wydajności,
**6** aktualizacja (`git pull`). Bez menu: `VirtualExchange.bat start` (np. do autostartu), `tunel`, `status`,
`kopia`, `pomiar`, `aktualizuj`.

Start serwera:
- tworzy środowisko `.venv` i instaluje zależności,
- włącza boty rynku i gospodarkę,
- pokazuje adres serwera w sieci lokalnej i w Tailscale.

Podczas pracy wyłącza tryb QuickEdit konsoli (kliknięcie w okno wstrzymywałoby serwer) i usypianie komputera. Po awarii uruchamia serwer ponownie; Ctrl+C kończy pracę.

Serwer działa niezależnie od aplikacji: rynek, kopalnia i firmy idą dalej, także gdy nikt nie jest zalogowany.

### Gra przez internet (Cloudflare Tunnel)

Działa za CGNAT operatora, bez otwierania portów w routerze i bez uprawnień administratora:

`VirtualExchange.bat` → **2**:

1. **Stały adres z własną domeną (zalecane).** Potrzebna domena dodana do darmowego konta Cloudflare.
   Skrypt instaluje `cloudflared` (winget albo oficjalne wydanie Cloudflare ze sprawdzeniem podpisu), otwiera
   logowanie do Cloudflare w przeglądarce, tworzy tunel `virtualexchange`, kieruje na niego wybraną subdomenę
   (np. `gra.twojadomena.pl`) i zapisuje konfigurację.
2. **Szybki adres tymczasowy** `*.trycloudflare.com` – bez konta i domeny, do testów. Adres zmienia się przy każdym
   uruchomieniu, Cloudflare nie daje gwarancji działania i ogranicza go do 200 równoczesnych zapytań.

Potem wystarczy start serwera (`VirtualExchange.bat` → 1): uruchamia tunel razem z serwerem (i zamyka go razem z nim), pokazuje publiczny
adres i włącza tryb serwera publicznego (`VE_ENV=production`, `VE_PROXY=cloudflare`). Gracze wpisują w aplikacji
`https://<adres>/`. Stan i wyłączenie tunelu: w tym samym menu (2 → 3 albo 4).
Komputer z serwerem musi być włączony; logi tunelu: `backend\logs\cloudflared.log`.

### Lista serwerów – aplikacja łączy się sama

W trybie online aplikacja nie wymaga wpisywania adresu. Czyta listę `servers.json` z publicznego repozytorium
[vxgra](https://github.com/Konradek3055/vxgra) (tam są też APK do pobrania; kopia listy z
[`public/servers.json`](public/servers.json) jedzie w APK) i łączy się z pierwszym serwerem, który odpowiada.
Gdy serwer zmieni adres, wystarczy poprawić `servers.json` w vxgra – telefony graczy przełączą się same przy
następnym starcie albo po pierwszym błędzie połączenia, bez nowego APK.

```json
{ "format": 1, "servers": [ { "name": "Serwer główny", "url": "https://gra.twojadomena.dpdns.org/" } ] }
```

- Tylko adresy `https://` – lista prowadzi do serwerów w internecie.
- Kilka wpisów = serwery zapasowe; gracz może też wybrać konkretny serwer w Ustawieniach.
- Klucz konta jest przypięty do serwera (stały `server_id` z `/health`), więc nie trafi do innego serwera,
  nawet gdyby ktoś podmienił adres na liście.
- Własny adres (np. serwer w sieci domowej `192.168.1.20:8000`) wpisuje się w Ustawienia → Zaawansowane.

Status dla graczy: aplikacja (ekran główny, także w trybie offline) i odznaka w README vxgra sprawdzają serwer na
żywo – bez commitów. `VirtualExchange.bat` → 3 dopisuje tylko zapowiedzi właściciela w `servers.json` vxgra: `status`
(`on`, `off`, `maintenance`), `note` przy serwerze i `notice` dla wszystkich (np. godziny działania) – każda zmiana
to jeden commit, więc tylko gdy jest coś do ogłoszenia.

Stały adres za darmo: domena z [DigitalPlat FreeDomain](https://domain.digitalplat.org/) (np. `*.dpdns.org`)
dodana do darmowego konta Cloudflare i tryb „stały adres” w `VirtualExchange.bat` → 2.

### Kopie zapasowe

Serwer sam robi kopię bazy co 6 h i trzyma 14 ostatnich (3,5 dnia) – domyślnie w folderze `backups` w głównym folderze.
Lepiej wskazać inny dysk albo folder synchronizowany z chmurą, bo awaria dysku zabrałaby bazę razem z kopiami:

```powershell
setx VE_BACKUP_DIR "D:\Kopie\VirtualExchange"     # potem nowe okno i VirtualExchange.bat
```

Przywracanie (przy **zatrzymanym** serwerze): `VirtualExchange.bat` → 4 – lista kopii, próba na kopii tymczasowej,
potwierdzenie słowem TAK. Obecna baza nie jest kasowana, tylko odkładana do `backend\przed-przywroceniem\<data>`.
Raz na jakiś czas warto sprawdzić, czy kopie dają się przywrócić: `tools\serwer\restore_backup.ps1 -Check` (nic nie zmienia).

## Uruchomienie ręczne (Linux, macOS, Termux)

```bash
cd backend
python -m venv .venv
source .venv/bin/activate          # Windows: .venv\Scripts\activate
pip install -r requirements.txt
VE_MARKET_BOTS_ENABLED=1 VE_ECONOMY_ENABLED=1 uvicorn app.main:app --host 0.0.0.0 --port 8000
```

Dokumentacja API: `http://127.0.0.1:8000/docs`, panel administratora: `http://127.0.0.1:8000/admin/panel`.

### Właściciel serwera

Pierwsze konto nie dostaje uprawnień automatycznie. Właściciela wskazujesz z poziomu serwera, na jeden z trzech sposobów:
- jednorazowym kodem, który serwer wypisuje w konsoli przy starcie (podajesz go przy logowaniu w aplikacji),
- zmienną `VE_OWNER=<nazwa>`,
- poleceniem `python -m app.manage role <nazwa> owner`.

Tylko właściciel nadaje role administratora i developera, wymusza reset hasła i usuwa konta. Kod resetu hasła działa 24 godziny i tylko raz.

### Ustawienia serwera (zmienne środowiskowe)

| Zmienna | Znaczenie |
|---|---|
| `VE_MARKET_BOTS_ENABLED`, `VE_MARKET_BOTS_INTERVAL` | boty rynku i odstęp między ich ruchami (s) |
| `VE_ECONOMY_ENABLED`, `VE_ECONOMY_AUTOTICK_SECONDS` | gospodarka firm i co ile sekund mija godzina symulacji |
| `VE_MINING_TIME_SCALE` | tempo czasu kopalni (domyślnie 60: minuta = godzina gry) |
| `VE_MARKET_PROTECTION_PCT` | ochrona ceny zleceń rynkowych w % (domyślnie 10) |
| `VE_OWNER` | nazwa konta właściciela serwera |
| `VE_DB_PATH` | ścieżka bazy SQLite |
| `VE_WORKERS` | liczba procesów serwera (domyślnie 1). Np. `setx VE_WORKERS 4` rozkłada zapytania na kilka rdzeni; boty, gospodarka, kopalnia i kopie zapasowe działają dalej w jednym procesie (lider), a gdy padnie – przejmuje inny. Zapisy do bazy nadal idą po kolei (SQLite), limity zapytań i gniazd dzielą się między procesy. Opis i pomiar: `docs/perf.md`, etap 10 |
| `VE_RATE_LIMIT_ENABLED`, `VE_RATE_LIMIT` | limit zapytań na konto (poprawny klucz API) albo na adres (bez klucza), domyślnie 15/s |
| `VE_RATE_LIMIT_IP` | sufit zapytań z jednego adresu razem dla wszystkich kont, domyślnie 150/s |
| `VE_WS_PER_IP`, `VE_WS_TOTAL` | limit WebSocketów z jednego adresu / łącznie, domyślnie 50 / 2000 |
| `VE_WS_PENDING_PER_IP`, `VE_WS_PENDING_TOTAL` | gniazda `/ws/v2` czekające na logowanie (najwyżej 5 s) z jednego adresu / łącznie, domyślnie 20 / 200 |
| `VE_DEMO_ACCOUNT=1` | konto demo ze znanym kluczem, tylko do testów lokalnych |
| `VE_ENV=production` | tryb serwera publicznego: bez konta demo i dokumentacji API, limity zapytań zawsze (ustawia go start serwera przy tunelu) |
| `VE_BACKUP_DIR`, `VE_BACKUP_HOURS`, `VE_BACKUP_KEEP` | kopie bazy robione przez serwer: folder, co ile godzin (domyślnie 6), ile ostatnich zostawić (14) |
| `VE_PROXY=cloudflare` | serwer za tunelem Cloudflare: prawdziwy adres gracza z nagłówka `CF-Connecting-IP` (tylko od lokalnego `cloudflared`) – bez tego wszyscy gracze mają jeden adres i wspólne limity |

## Aplikacja Android

**Instalacja:** pobierz plik `VirtualExchange-APK` (zawiera `app-release.apk`) z ostatniego udanego przebiegu GitHub Actions na gałęzi `beta`. Wydanie ma około 2,5 MB, jest zoptymalizowane przez R8 i podpisane stałym kluczem, więc kolejne wersje instalują się jako aktualizacja bez utraty danych.

**Połączenie z serwerem:** w Ustawieniach wybierz „Online · serwer” i wpisz adres serwera:
- emulator: `http://10.0.2.2:8000/`,
- telefon w tej samej sieci Wi-Fi: IP komputera, np. `http://192.168.1.20:8000/`.

Potem załóż konto albo się zaloguj. Nowe konto dostaje na start 10 000 wirtualnych USD (właściciel może to zmienić w panelu).

**Tryb offline:** domyślny przy pierwszym uruchomieniu. Lokalny silnik giełdy, boty (market makerzy i traderzy), kopalnia i firmy działają na telefonie.
- Stan zapisuje się atomowo (`AtomicFile`): po każdej operacji gracza i cyklicznie dla botów.
- Gdy zapis jest nieczytelny, aplikacja zachowuje plik i nie nadpisuje go automatycznie.

**Budowanie ze źródeł:** otwórz folder `android/` w Android Studio i uruchom konfigurację `app`, albo z wiersza poleceń:

```bash
gradle -p android testDebugUnitTest assembleRelease
```

## Testy i CI

- Backend: `cd backend && python -m pytest -q`. Testy obejmują silnik zleceń, ochronę ceny, kopalnię, firmy, umowy, IPO, konta, uprawnienia i WebSockety.
- Android: testy jednostkowe (silnik offline, formaty, wskaźniki, pozycje, tłumaczenia) i zrzuty ekranów w Robolectric.
- GitHub Actions ma trzy zadania:
  - `backend`: testy serwera,
  - `android`: testy i budowa wydania APK,
  - `screens`: zrzuty ekranów w artefakcie `VirtualExchange-screens`, po polsku i po angielsku.

## Tłumaczenia

Teksty w kodzie są po polsku. Słownik angielski jest w `android/app/src/main/assets/i18n_en.json`, a miejsca na liczby oznacza się w nim `{}`. Po dodaniu nowych tekstów uruchom:

```bash
python3 tools/i18n/missing.py
```

Skrypt wypisze teksty bez tłumaczenia. Treści graczy (czat, nazwy) nie są tłumaczone.

## Bezpieczeństwo

- Hasła: PBKDF2-SHA256 z solą. Klucz API na telefonie jest szyfrowany w Android Keystore.
- Każde uprawnienie sprawdza serwer, a rola zapisana w aplikacji służy tylko do wyglądu.
- Administrator nie może przyznać środków sobie, a nikt nie ustawia hasła innemu graczowi.
- Limit prób logowania i zapytań.
- Sekrety podpisywania aplikacji są wyłącznie w GitHub Secrets.

## Znane ograniczenia

- Serwer używa SQLite; to wystarcza dla jednej instancji i kilkudziesięciu graczy.
- Android pozwala na nieszyfrowany HTTP dla wygody w sieci lokalnej i ostrzega, gdy taki adres prowadzi do internetu. Do grania przez internet użyj wersji na Oracle (HTTPS) albo Tailscale.
- Projekt jest rozwijany w kierunku wersji 1.0 i nie jest prawdziwą giełdą: nie ma prawdziwych pieniędzy, płatności ani brokera.

Szczegółowa lista wymagań i statusów: `docs/CHECKLISTA.md`.

## WARNING

THIS APP IS UNDER ACTIVE DEVELOPMENT AND MAY BECOME PRIVATE AFTER RELEASE. GITHUB IS USED FOR SOURCE CONTROL, CI WORKFLOWS AND CODE REVIEW. NOW ALSO THERE IS GOING UNDER DEVELOMPENT NEW PROGRAMMING LANGUAGE AND ENIGNE NOW USED FOR THIS GAME, MAYBE LATER THIS WILL BE OFFICIAL POSTED ON ANOTHER REPO BUT NOT CONFIRMED
