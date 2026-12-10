# Plan: serwerownia AI i nowa kopalnia w grze offline

Stan (2026-12-10): serwerownia AI (`backend/app/ai_lab.py`, ok. 1000 linii) i nowa kopalnia z serwerami z części
(`backend/app/mining.py`, 1089 linii) działają tylko na serwerze. Gra offline (`android/.../local/`) ma starą
kopalnię (`Mining.kt`, 365 linii: same karty, bez serwerów, części, chłodzenia i AI) i nie ma serwerowni AI –
ekran AI pokazuje offline komunikat „działa na razie tylko online”.

## Kolejność

1. **Kopalnia do zgodności z serwerem** (`Mining.kt`): serwery z części (`_servers`, `_cards`, `_part`), pobór
   mocy i ciepło, operacje `/mining/{op}` w `LocalApi.kt` w tym samym formacie JSON co serwer (ekran
   `MiningScreen.kt` korzysta z obu). Migracja zapisu offline (`OfflinePersistence.kt`) ze starej farmy.
2. **Serwerownia AI** (`AiLab.kt`, nowy): wzory `loss`, `score`, `ft_scale`, `ft_gain`, `quality`, pula sprzętu
   `pool`, `train_memory_ok`, `serve_capacity`, `servable`, krok `step` (trening, dostrajanie, badania, rynek
   z `_shares`/`_utility` i ofertami NPC), `estimate_pretrain` / `estimate_finetune`, `action` (wszystkie `op`)
   i `_view`. Trasy `GET /ai`, `POST /ai/{op}` w `LocalApi.kt`; krok wołany z pętli rynku offline.
3. **Testy zgodności**: te same dane wejściowe → te same liczby co w Pythonie (wzory, pula, szacunki, kilka kroków
   symulacji). Wygenerować przypadki skryptem z `backend` do pliku JSON w `android/app/src/test/resources`
   i porównać w teście JVM.

Zasada: offline to kopia logiki serwera, nie osobna gra – każda zmiana wzorów na serwerze wymaga zmiany
w Kotlinie i odświeżenia przypadków testowych.
