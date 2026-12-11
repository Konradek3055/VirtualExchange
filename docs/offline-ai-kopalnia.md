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

## Stan zadań (2026-12-11)

1. **Zrobione – offline 1:1 z serwerem.** Kopalnia offline ma sprzęt AI jak serwer (NX 4080, karty
   profesjonalne, serwery z częściami, SXM tylko w HGX); serwerownia pracuje na wspólnym sprzęcie kopalni
   (jak `in_datacenter`), karty z magazynu kopalni idą do serwerów, rabat asystenta obniża płace firm gracza.
   Jedyna celowa różnica: offline sprzęt kupuje się od dostawców z gospodarki offline (Nerovia, Sileka; brak
   towaru = import z dopłatą) zamiast z hurtowni serwera – tak działała kopalnia offline od początku.
   Testy: `AiLabTest` (zgodność wzorów), `OfflineAiTest` (pełna gra, wspólny sprzęt, przeniesienie zapisu).
2. **Zrobione – zapisy offline:** 5 slotów (już były); poprawione: zapis przy zejściu aplikacji w tło
   i od razu po wyborze / wyczyszczeniu slotu.
3. **Zrobione – mózg botów** (`backend/app/bot_brain.py` = `local/BotBrain.kt`, test zgodności 2304 przypadków):
   średnia cena zakupu, zasady wyjścia każdej osobowości, limit udziału pozycji, powód decyzji w panelu.
   Sygnały wejścia botów bez zmian (offline kształtują ceny rynku – ich zmiana wymaga osobnych pomiarów).

Dalsze pomysły na boty (nie zaczęte): zlecenia z limitem dla cierpliwych osobowości, reakcja na wiadomości
i wyniki firm na serwerze, boty kupujące sprzęt do kopalni i serwerowni.
