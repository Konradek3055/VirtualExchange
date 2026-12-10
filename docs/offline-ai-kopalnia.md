# Plan: serwerownia AI i nowa kopalnia w grze offline

Stan (2026-12-10, wieczór): **serwerownia AI działa offline** (`local/AiLab.kt`, logika 1:1 z `ai_lab.py`;
`AiLabTest` porównuje wzory, rynek, pule sprzętu i szacunki z wartościami wygenerowanymi przez serwer
i sprawdza pełną grę: trening → udostępnienie → przychód, bilans pieniądza). Uproszczenia offline: własny magazyn
serwerów i kart serwerowni (osobny od kopalni offline), hurtownia bez stanów i importu (zakup od razu), sprzęt się
nie zużywa, rabat asystenta na płace firm offline jeszcze nie działa.

Zostało: kopalnia offline (`Mining.kt`) nadal w starej wersji (bez serwerów z części, stanów hurtowni, importu) –
punkt 1 poniżej; potem wspólny magazyn kart kopalni i serwerowni jak na serwerze.

Odświeżenie danych testu po zmianie wzorów na serwerze: skrypt generujący `ai_lab_expected.json` jest w historii
commita „Serwerownia AI offline” (backend: `ai_lab.loss/score/ft_gain/_shares/pool/train_memory_ok/serve_capacity/
estimate_*` na stałym zestawie serwerów).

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
