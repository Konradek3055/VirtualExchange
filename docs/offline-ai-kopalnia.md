# Plan: serwerownia AI i nowa kopalnia w grze offline

Stan (2026-12-10, wieczór): **serwerownia AI działa offline** (`local/AiLab.kt`, logika 1:1 z `ai_lab.py`;
`AiLabTest` porównuje wzory, rynek, pule sprzętu i szacunki z wartościami wygenerowanymi przez serwer
i sprawdza pełną grę: trening → udostępnienie → przychód, bilans pieniądza). Uproszczenia offline: własny magazyn
serwerów i kart serwerowni (osobny od kopalni offline), hurtownia bez stanów i importu (zakup od razu), sprzęt się
nie zużywa, rabat asystenta na płace firm offline jeszcze nie działa.

Zostało: kopalnia offline (`Mining.kt`) nadal w starej wersji (bez serwerów z części, stanów hurtowni, importu) –
punkt 1 poniżej; potem wspólny magazyn kart kopalni i serwerowni jak na serwerze.

Odświeżenie danych testu po zmianie wzorów na serwerze: `cd backend && python ../tools/ai_lab_expected.py >
../android/app/src/test/resources/ai_lab_expected.json`, potem dostosować `AiLab.kt`, aż `AiLabTest` przejdzie.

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

## Następne zadania (zlecone 2026-12-10 wieczorem)

1. **Pełne 1:1 z serwerem, bez uproszczeń.** Najpierw kopalnia offline jak `mining.py` (serwery z części,
   stany hurtowni z dostawami, import z czasem dostawy, zużycie i naprawy, temperatura), potem serwerownia na
   wspólnym magazynie sprzętu z kopalnią (karty z ram, karty w drodze, `cards_in_rigs`) i rabat asystenta
   w płacach firm offline. Usunąć z `AiLab.kt` listę uproszczeń i rozszerzyć `AiLabTest` o kroki symulacji.
2. **Zapisy gry offline (sloty).** Kilka niezależnych gier offline: wybór/utworzenie/usunięcie zapisu (nazwa,
   data, stan konta), każdy slot to osobny plik stanu `OfflinePersistence`; migracja obecnego zapisu do slotu 1.
3. **Lepsze boty rynku** (serwer `market_bots.py` i offline) – po punktach 1–2.
