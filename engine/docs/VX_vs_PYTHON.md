# VX a Python – czym się różnią

VX wygląda jak Python celowo: wcięcia, `def`, `class`, listy i f-napisy znają ludzie i modele AI. Pod spodem to zupełnie
inny program – własny lexer, parser, kompilator i maszyna wirtualna w C++20, zrobione pod gry i bezpieczne uruchamianie
cudzego kodu (np. gier tworzonych przez AI na serwerze).

## Jak uruchomić sam język

Po zbudowaniu (`engine\build_pc.bat`) w `engine\out\VXEngine\` jest `vx.exe`:

```
vx                      konsola: wpisujesz kod, od razu widzisz wynik (jak "python")
vx program.vx           uruchamia program
vx program.vx a b c     argumenty są w liście args
vx --check program.vx   sprawdza składnię bez uruchamiania
```

Przykłady: `examples/jezyk/witaj.vx`, `zgadywanka.vx`, `szybkosc.vx` (ten ostatni działa też w Pythonie – porównaj czasy).

## Jak działa w środku

| Etap | Python (CPython) | VX |
|---|---|---|
| Napisany w | C | C++20 |
| Tekst → | tokeny → drzewo → kod bajtowy | tokeny → drzewo → kod bajtowy (32-bitowe instrukcje) |
| Wykonanie | maszyna stosowa | maszyna stosowa + instrukcje złożone (np. `x += 1`, `self.x`, pętla `for` w jednej instrukcji) |
| Liczby | int bez limitu + float | jedna liczba (double): całkowite dokładne do 2^53 |
| Pamięć | liczniki referencji + GC cykli | GC znakuj-i-zamiataj, pula pamięci na obiekty, zwalniana razem z VM |
| Napisy | obiekty | internowane (te same napisy = ten sam obiekt, porównanie w czasie stałym) |

## Szybkość (te same programy, mediana z 9 pomiarów)

| Test | VX | CPython 3.13 |
|---|---|---|
| pętla 3 mln obrotów z arytmetyką | ~92 ms | ~150 ms |
| 1 mln wywołań funkcji | ~40 ms | ~52 ms |
| lista 300 tys. + sortowanie | ~47 ms | ~51 ms |
| 100 tys. działań na wektorach 3D | **~7 ms** (wbudowany Vec3) | ~40 ms (klasa) |
| 300 tys. list + napisów + słowników | ~91 ms | ~45 ms |

VX wygrywa w pętlach, wywołaniach i matematyce gier; Python jest szybszy przy masowym tworzeniu drobnych obiektów
(ma do tego lata optymalizacji). Pełne pomiary: `docs/VX_JEZYK.md`.

## Czego VX nie ma (celowo)

| Python | VX | Dlaczego |
|---|---|---|
| `open()`, `os`, `sys`, `socket`, `subprocess` | brak | piaskownica: skrypt gry nie może czytać plików, sieci ani uruchamiać programów |
| `pip` i tysiące bibliotek | brak | VX ma wbudowane to, czego potrzebują gry; obcy kod nie wchodzi do piaskownicy |
| nieograniczony czas i pamięć | limity (instrukcje na klatkę, liczba obiektów, długość list i napisów) | błąd w grze nie może zawiesić silnika ani serwera; limitu nie da się złapać przez `except` |
| liczby całkowite dowolnej wielkości | double | szybciej; gry nie potrzebują 100-cyfrowych liczb |
| `yield`, `async`, `match`, adnotacje typów | brak / ignorowane | może w przyszłości (`yield` do sekwencji w grach jest w planie) |

`input()` i `exit()` są tylko w `vx.exe` (konsola), nie w grach.

## Co VX ma, a Python nie (bez bibliotek)

- `Vec3` w rdzeniu języka: `a + b`, `v * 2`, `length()`, `normalized()`, `dot()`, `cross()`, `distance()`, `lerp()`.
- Zdarzenia: `@on("moneta")`, `send("moneta", 5)`, `off(...)`.
- `clamp(x, a, b)`, `lerp(a, b, t)` jako funkcje wbudowane.
- Komunikaty błędów po polsku z numerem linii.
- W silniku: `spawn`, kamera, światła, fizyka, dźwięk, sceny, `Behaviour` (zachowania obiektów jak w Unity), timery
  `after/every`, animacje `tween`.

## To samo co w Pythonie

`def`, `lambda`, domknięcia (`nonlocal`), klasy i dziedziczenie, `super()`, metody specjalne (`__add__`, `__str__`, `__iter__`,
`__next__`, …), dekoratory, `*args/**kwargs`, listy, krotki, słowniki, zbiory, wyrażenia listowe, f-napisy z formatem,
wycinki z krokiem, operacje bitowe, `try/except/else/finally` z klasami błędów, `import math / random / time`.
