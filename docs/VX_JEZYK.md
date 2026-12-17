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

## Wydajność

Pomiar: Release (-O2), 1 rozgrzewka + 9 pomiarów, mediana i rozrzut (min–max) w ms; kompilacja skryptu poza pomiarem;
te same programy w VX i CPython 3.13, wyniki obliczeń sprawdzane (muszą być identyczne). „przed” = VX sprzed optymalizacji.

```
test          przed (med min-max)   po                    python               
petla_arytm    212.1 (197.7-234.9)    91.7 ( 91.4- 98.8)   152.9 (150.3-219.3) wynik zgodny
obiekty        193.1 (177.3-271.1)    91.1 ( 89.4- 92.5)    44.9 ( 40.4- 69.2) wynik zgodny
wywolania       75.1 ( 73.0-116.7)    40.4 ( 39.8- 42.2)    51.9 ( 49.8- 86.8) wynik zgodny
klasy          101.2 ( 85.9-146.8)    41.7 ( 40.6- 44.7)    38.7 ( 37.7- 40.0) wynik zgodny
listy_sort      72.0 ( 69.1- 79.2)    47.4 ( 46.6- 49.2)    50.8 ( 48.7- 52.9) wynik zgodny
rekurencja      19.4 ( 18.6- 20.0)    10.7 ( 10.7- 11.1)     9.0 (  8.7- 10.1) wynik zgodny
slowniki        52.4 ( 31.9- 55.6)    24.0 ( 23.7- 25.1)    23.8 ( 22.5- 29.9) wynik zgodny
napisy          54.7 ( 53.2- 68.9)    10.8 ( 10.2- 11.8)     7.4 (  6.5- 10.3) wynik zgodny
wektory_vx     115.7 (106.5-195.2)    52.2 ( 51.5- 55.0)    36.7 ( 34.4- 72.3) wynik zgodny
zbiory_while    22.9 ( 22.6- 24.1)    16.5 ( 16.2- 17.0)    14.1 ( 13.4- 14.9) wynik zgodny
```

Co dało zysk (każda zmiana mierzona osobno, przy każdej testy + ASan/UBSan):
- instrukcje złożone w kompilatorze: `x op= v` na zmiennej lokalnej, działanie/porównanie ze stałą, pętla `for` z zapisem do
  zmiennej lokalnej, `obiekt.pole` na zmiennej lokalnej (mniej instrukcji na obrót pętli),
- pamięć podręczna zmiennych globalnych w instrukcjach (indeks sprawdzany przy każdym użyciu),
- pola obiektów w tablicy zamiast `unordered_map` (bez alokacji na każde pole), małe słowniki bez tablicy mieszającej,
- pula pamięci obiektów należąca do VM (zwalniana razem z VM, z limitem `maxPoolBytes`),
- własna tablica internowania napisów, f-napisy bez napisów pośrednich, metody specjalnych operatorów bez tworzenia obiektu metody,
- limit pracy sprawdzany co 64 instrukcje (licznik w rejestrze) zamiast przy każdej instrukcji.

Natywny `Vec3` (w rdzeniu języka, C++): test „100 000 kroków `p = p + v * 0.016`” – klasa Vec3 napisana w VX ok. 52 ms,
natywny Vec3 **ok. 7 ms**, CPython (klasa z `__slots__`) ok. 40 ms. Vec3 ma pola `x, y, z`, działania `+ - * /`, `-v`, `==`,
indeks `v[0]`, rozpakowanie `x, y, z = v` oraz `length()`, `length_sq()`, `normalized()`, `dot()`, `cross()`, `distance()`,
`lerp()`, `copy()`, `tuple()`; `lerp(a, b, t)` działa też dla wektorów. Zgodny z dawną klasą Vec3 (te same nazwy i wypisywanie).

Sprawdzone i odrzucone: własny alokator dla tablic list/słowników (zysk niestały, pogarszał inne testy), zmiana `VT` na
`uint32_t` (brak zysku). VX jest szybszy od CPythona w pętlach, wywołaniach i listach; wolniejszy przy masowym tworzeniu
drobnych obiektów i napisów – następny krok to natywne `Vec3` i mniejsza reprezentacja wartości.

## Bezpieczeństwo (piaskownica)

- Limit pracy obejmuje każdą instrukcję (co 64), wywołania, wyjątki i kosztowne funkcje wbudowane (sortowanie, zamiana na listę,
  mnożenie list i napisów). Przekroczenie limitu czasu lub pamięci jest **nie do złapania** przez `except` (także `except:` i
  zagnieżdżone `try/finally`).
- Rozmiary sprawdzane bez przepełnienia mnożenia (`'a' * 2**62`), szerokość/precyzja formatowania ograniczona już podczas
  parsowania.
- Brak rekurencji C++ sterowanej przez skrypt: limit zagnieżdżenia kodu w parserze (150), limit głębokości przy wypisywaniu,
  porównywaniu i haszowaniu danych (lista zawierająca samą siebie, 100 000 zagnieżdżonych krotek), iteratory `__iter__`/`__next__`
  bez rekurencji.
- Testy CI: wszystkie przypadki także pod AddressSanitizer + UBSan.

## Czego dalej brakuje (priorytety)

| Priorytet | Co | Po co |
|---|---|---|
| Wysoki | Natywne `Vec2`/`Color`/`Transform` (Vec3 już jest) | Matematyka 2D i kolory bez wywołań metod VX |
| Średni | Mniejsza reprezentacja wartości (8 zamiast 16 bajtów, „NaN-boxing”) | Szybsze tworzenie drobnych obiektów; duża zmiana – tylko z pełnymi testami i pomiarem |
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
