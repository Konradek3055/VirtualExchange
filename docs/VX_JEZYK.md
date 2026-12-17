# Język VX – audyt, poprawki i plan

VX to język skryptów VX Engine. Lexer, parser, kompilator do kodu bajtowego, maszyna wirtualna (VM) i odśmiecacz pamięci (GC)
są napisane od zera w C++ (od tej wersji **C++20**). Składnia jest celowo podobna do Pythona, bo jest czytelna i dobrze znana
zarówno ludziom, jak i modelom AI. Tożsamość VX wynika z tego, do czego służy (gry, silnik, AI w studiu), a nie z innych nazw.

## Jak działa

| Etap | Plik | Co robi |
|---|---|---|
| Lexer + parser | `engine/src/vx/parse_vx.cpp` | tekst → tokeny (wcięcia jak w Pythonie) → drzewo składni (`ast.h`) |
| Kompilator | `engine/src/vx/compiler.cpp` | drzewo → kod bajtowy 32-bit (8 bitów operacji + 24 bity argumentu) |
| VM | `engine/src/vx/vm.cpp` | stosowa maszyna wirtualna, ramki wywołań, domknięcia, wyjątki |
| GC | `vm.cpp` (`gc()`) | znakowanie i zamiatanie, uruchamiane tylko w bezpiecznych punktach |
| Funkcje wbudowane | `engine/src/vx/builtins.cpp` | `len`, `sorted`, metody list/napisów/słowników/zbiorów, moduły `math`, `random`, `time` |
| API silnika | `engine/src/engine/engine.cpp` | `spawn`, kamera, światło, fizyka, dźwięk, 2D, `Behaviour`, `Vec3`, timery |

Piaskownica: skrypt nie ma dostępu do plików, sieci ani systemu. Limity: instrukcji na jedno wejście (pętla bez końca kończy się
błędem), głębokość rekurencji, rozmiar list/napisów, liczba obiektów w pamięci.

## Co poprawiono w tej wersji

| Było | Jest |
|---|---|
| Wyjątki jako napisy, jedna klauzula `except`, `else` łapane razem z `try`, `finally` uproszczone | Prawdziwe klasy błędów (`Error` i `ValueError`, `TypeError`, `KeyError`, `IndexError`, `ZeroDivisionError`, `AttributeError`, …). Wiele klauzul `except Typ as e`, krotki typów, własne klasy `class MojBlad(Error)`, samo `raise` w `except`, poprawne `else` i `finally` (także przy `return`, `break`, `continue`). Błędy silnika mają właściwą klasę, np. dzielenie przez zero → `ZeroDivisionError`. |
| Dekoratory pomijane | Dekoratory działają dla funkcji, metod i klas (`@staticmethod`/`@classmethod`/`@property` zostają jak dawniej) |
| `*args`, `**kwargs` ignorowane | Działają w definicjach i w wywołaniach: `f(*lista, **slownik)` |
| Wycinek bez kroku | `a[::2]`, `a[::-1]`, `napis[::-1]` (również dla `range`) |
| Brak operacji bitowych | `& | ^ ~ << >>` (+ `&=` itd.), liczby `0b1010` – flagi warstw, masek kolizji, stanów |
| `set()` = lista bez powtórzeń (wolne) | Prawdziwy zbiór na tablicy mieszającej: `{1, 2}`, `{x for x in …}`, `add/remove/discard/has/union/intersection/difference/…`, operatory `| & - ^` |
| Brak zdarzeń | `on("moneta", f)` / `@on("moneta")`, `send("moneta", 5)`, `off(...)` |
| Wspólny generator losowy dla wszystkich gier | Osobny generator w każdej VM (projekcie), `random.seed()` działa lokalnie |
| Słowniki zawsze z tablicą mieszającą | Małe słowniki (≤ 8 kluczy) bez alokacji tablicy – szybsze tworzenie obiektów |
| C++17 | C++20 (MSVC, GCC, Clang w NDK); CI buduje dodatkowo testy VX pod AddressSanitizer + UBSan |
| Edytor kodu z definicją Pythona | Własna definicja języka VX i podpowiedzi zależne od kontekstu (obiekt, `self.`, `math.`, `random.`, nazwy z pliku) |

Zgodność: istniejące skrypty działają bez zmian. Jedyna różnica: `except Exception as e` daje teraz obiekt błędu zamiast napisu
(`print(e)` i `f"{e}"` wypisują to samo co wcześniej, komunikat jest też w `e.message`).

## Wydajność (pomiary, i7-13700F / runner CI, -O2)

| Test | VX | CPython 3.13 |
|---|---|---|
| Pętla 3 mln iteracji z arytmetyką | ~200 ms | ~170 ms |
| 300 tys. iteracji tworzących listę, napis i słownik | ~200 ms (wcześniej ~260) | ~40 ms |

Wniosek: arytmetyka i pętle są na poziomie CPythona. Tworzenie wielu małych obiektów jest wyraźnie wolniejsze – każdy obiekt to
osobne `new`, a pola obiektów są w `unordered_map`. To jest następny cel optymalizacji (pula pamięci dla obiektów, małe mapy pól,
natywny `Vec3`). Sama zmiana standardu na C++20 nie przyspiesza kodu – daje nowocześniejsze, bezpieczniejsze narzędzia
(`std::span`, `std::to_chars`, `[[likely]]`, koncepty) do dalszej pracy. JIT nie ma sensu bez dowodu z benchmarków, że VM jest
wąskim gardłem w prawdziwych grach.

## Czego dalej brakuje (priorytety)

| Priorytet | Co | Po co |
|---|---|---|
| Wysoki | Natywne typy `Vec2`/`Vec3`/`Color`/`Transform` w C++ | Matematyka gier bez alokacji, operatory, `length()`, `normalized()`, `dot()`, `cross()`, `lerp()` |
| Wysoki | Zapis danych gry: `save(klucz, wartość)`, `load(klucz, domyślna)` | Postęp, ustawienia – bezpiecznie, tylko w folderze danych gry, limit rozmiaru |
| Wysoki | Moduły projektu: `import gracz` z innego pliku `.vx` w projekcie | Duże gry podzielone na pliki |
| Wysoki | Ślad stosu w błędach (funkcja + linia dla każdej ramki) | Szybsze szukanie błędów, lepsze poprawki od AI |
| Średni | UI w grze: `button`, `slider`, `label`, `panel` (natychmiastowe, jak w ImGui) | Menu, ustawienia, ekwipunek |
| Średni | `assert` i `vx test` – testy skryptów uruchamiane bez okna | Automatyczne sprawdzanie gier tworzonych przez AI |
| Średni | Szum Perlina/Simplex, losowanie z wagami, `grid` | Proceduralne mapy i poziomy |
| Średni | Kolory: `hsv()`, `mix()`, przezroczystość | Efekty, UI |
| Niski | Generatory (`yield`) / korutyny do sekwencji w czasie | Przerywniki, AI przeciwników krok po kroku |
| Niski | `match` | Czytelniejsze maszyny stanów |

Nie planuję: `async`, statycznego typowania, odtwarzania biblioteki standardowej Pythona.

## Plan testów

- `engine/tests/vx_tests.cpp` – każda funkcja języka ma skrypt z oczekiwanym wynikiem (wyjątki, `finally` w pętli, dekoratory,
  `*args`, wycinki z krokiem, operacje bitowe, zbiory, zdarzenia) oraz testy błędów (piaskownica, limity, komunikaty).
- CI: testy w trybie `-O2` i pod sanitizerami (ASan + UBSan); render przykładów bez okna (`vx_headless`) – każda zmiana VM
  przechodzi przez prawdziwe gry.
- Benchmarki w `vx_tests` (pętla, obiekty) – wynik w logu CI; przed każdą optymalizacją VM porównanie przed/po.
