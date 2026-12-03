# Checklista wymagań VirtualExchange

Stan: audyt repozytorium `main`, commit `4f36859`. Ostatni znany GitHub Actions run #41 zakończył się sukcesem (backend tests + Android unit tests + assembleDebug). Zmiany z kolejnego patcha wymagają ponownego CI.

| Wymaganie | Status | Uwagi |
|---|---|---|
| Android: Kotlin, Compose, Material 3, Gradle KTS | ✅ | folder `android/` (w specyfikacji: `/android-app`) |
| Backend: FastAPI, WebSocket, SQLite | ✅ | testy backendu przechodzą |
| PostgreSQL jako docelowa baza | ❌ | zaplanowane; dostęp przez `db.py`, SQL jest prosty |
| Wirtualne konto i saldo startowe | ✅ | 10 000 USD, `POST /accounts` |
| Fikcyjne aktywa BTC/ETH/NVDA/AAPL | ✅ | seed demo (online) / symulacja z botami (offline) |
| Market i Limit orders | ✅ | testy: priorytet cena->czas, partial fill, market bez płynności = odrzucone |
| Order book, historia zleceń i transakcji | ✅ | `/orderbook`, `/orders`, `/trades`, UI: Handel / Zlecenia |
| Świece OHLC + wolumen z prawdziwych transakcji | ✅ | `/candles?interval=1m|5m|1h`; brak transakcji = brak świec (test) |
| Realtime przez WebSocket | ✅ | `/ws/{symbol}` + odświeżanie zapasowe co 5 s |
| Wspólny rynek, ceny z transakcji | ✅ | tryb ONLINE; nowe aktywo startuje z ceną 0 |
| Brak fikcyjnych transakcji | ✅ | transakcja tylko z dopasowania; self-trade zablokowany (test) |
| Atomowe salda, brak wydawania ponad stan | ✅ | `BEGIN IMMEDIATE`, blokady, test niezmienników na losowym handlu |
| Walidacja po stronie serwera, klient nie ustala ceny/salda | ✅ | testy walidacji |
| Własne aktywa: unikalny ticker, stała podaż | ✅ | testy |
| Twórca nie ustala ceny | ✅ | `last_price=0` do pierwszej transakcji |
| Opłata emisji, limit 3 aktywów/gracz (anty-spam) | ✅ | `VX_LISTING_FEE`, `VX_MAX_ASSETS_PER_USER` |
| Publiczne informacje o aktywie | ✅ | `/assets/{symbol}`: twórca, podaż, posiadacze, kapitalizacja |
| Zgłaszanie oszustw / moderacja | 🟡 | zgłoszenia + flaga po 3 unikalnych; brak panelu admina i akcji moderatora |
| Logo aktywa | ❌ | zaplanowane (pole + bezpieczne ładowanie) |
| Firmy prywatne, rozwój, pracownicy, dywidendy i IPO | 🟡 | Funkcje istnieją w `CompanyScreen.kt`, `OfflineMarket.kt` i backendzie; wymagana dalsza weryfikacja całego przepływu online/offline. |
| Trwały zapis trybu offline | 🟡 | `OfflinePersistence` używa `AtomicFile`; `OfflineMarket` zapisuje i odtwarza snapshot silnika. Końcowy zapis przy pauzie i zmianie trybu wymaga ponownego CI po poprawce. |
| Gospodarka serwerowa w Androidzie | 🟡 | `EconomyScreen.kt` pobiera dane gospodarki i udostępnia wybrane operacje online; nie jest to pełny panel wszystkich funkcji Economy Core. |
| GitHub Actions: JDK, SDK, testy, APK, artifact | ✅ | `.github/workflows/build.yml` |
| UI w stylu Binance/OKX/TradingView | 🟡 | wykres jak w TradingView: pełny ekran, oś cen z ładnymi krokami, tag ostatniej ceny z odliczaniem, wolumen nałożony, crosshair (przytrzymaj), pinch-zoom/przesuwanie, arkusz Zakres dat/Interwał (1m-1D), lista rynku jak watchlista (filtry Krypto/Akcje/Społeczność, zmiana kwotowa i %), ekran handlu jak Binance/OKX (formularz po lewej, księga z paskami głębokości po prawej, zakładki zleceń/transakcji/aktywów), portfel jak Paper Trading, czarna paleta TradingView, dolna nawigacja z ikonami; wskaźniki: Wolumen, SMA 20, EMA 20, Bollinger, VWAP (na cenie) oraz RSI 14 i MACD (podokna); rysowanie: linia trendu, pozioma, prostokąt, Fibonacci (zakotwiczone w czasie i cenie, tylko w pamięci sesji) |

## Boty
Tryb offline ma boty **regułowe** (market makerzy + traderzy z losowymi zleceniami) - to nie AI/LLM.
Składają zwykłe zlecenia przez ten sam silnik. W trybie online boty nie działają.

## Znane ryzyka
- Konto demo i aktywa startowe nie mają pokrycia w `total_supply`; cena startowa seedów to cena referencyjna, nie transakcja.
- Klucze API jawnym tekstem, brak rate limitów - do poprawy przed publicznym serwerem.
