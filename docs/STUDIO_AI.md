# AI studia gier i animacji

Gracz opisuje grę albo film w projekcie studia, a AI składa go w silniku VX. Bez gry (albo filmu) w silniku
projektu nie da się wydać. Wydana produkcja trafia do listy wydanych i można w nią zagrać (obejrzeć) w aplikacji.

## Jak to działa

1. **Opis → projekt (design).** Słownik z danymi: klimat i miejsce, paleta kolorów, trudność, tempo, liczba poziomów,
   nazwy wrogów; przy filmie – obsada i 6–10 ujęć z dialogami.
   * Na serwerze z lokalnym modelem (Ollama) projekt pisze model z wymuszonym schematem JSON.
   * Bez modelu (i zawsze offline w telefonie) działa analizator opisu: słowa o klimacie („kosmos”, „las”, „zima”,
     „neon”…), trudności („łatwa”, „trudna”), tempie („szybka”, „turbo”), długości; imiona – słowa wielką literą.
2. **Czyszczenie.** Tylko znane pola, liczby w zakresach, kolory `#rrggbb`, krótkie napisy bez znaków specjalnych.
3. **Skład gry.** Szablon silnika (`engine/assets/vx/szablony/<szablon>.vx` + `wspolne.vx`) i projekt zapisany jako dane:
   `CONFIG = json.loads("...")`. Tekst od modelu nigdy nie staje się kodem.
4. **Wydanie.** Gra dostaje aktualną jakość działów (grafika, kod, dźwięk), procent błędów i postęp projektu:
   słaba grafika = prostszy wygląd, dużo błędów = gra „podskakuje” i ma usterki.

| Gatunek | Szablon | Sterowanie |
|---|---|---|
| Platformówka | `platformer` (3D z boku) | drążek/strzałki, skok: A/spacja/dotknięcie |
| Strzelanka | `shooter` (2D) | drążek albo palec, strzały same |
| Wyścigi | `racing` (3D) | drążek albo lewa/prawa połowa ekranu |
| Logiczna | `puzzle` (łącz po 3) | dotknij klejnot i sąsiedni |
| Tower defense | `tower` | dotknij pola – wieża, wieży – ulepszenie |
| Roguelike | `dungeon` | drążek albo dotknięcie obok bohatera |
| Rytmiczna | `rhythm` | dotknij toru, gdy nuta jest na linii |
| Animacja | `film` (3D) | sam się odtwarza, dotknięcie – następne ujęcie |

## Języki

* Teksty gry (menu, HUD, komunikaty) są w 5 językach: polski, angielski, niemiecki, hiszpański, francuski (`wspolne.vx`,
  słownik `_TR`). Aplikacja przy uruchomieniu dopisuje `CONFIG["ui"]` = język gracza, więc każdy widzi menu po swojemu.
* Dialogi filmu, wstęp i nazwy wrogów powstają w języku autora (aplikacja wysyła `lang`); model dostaje polecenie
  po angielsku, a teksty pisze w tym języku.
* Słowa kluczowe analizatora opisu, imiona i historia bez modelu – `szablony/ai_dane.json` (wspólne dla serwera i telefonu).
* Czcionka silnika ma pełną łacinkę (Latin-1 i Latin Extended-A): ä ö ü ß é è ç ñ á ą ł ż itd.

## Model na serwerze (komputer z serwerem)

1. Zainstaluj Ollama: https://ollama.com
2. Model: `qwen2.5` (3b/7b/14b) albo `qwen2.5-coder` – serwer sam wybiera pierwszy zainstalowany `qwen2.5*`.
   Konkretny model: `setx VE_AI_MODEL qwen2.5:14b` (14b mieści się w 12 GB VRAM).
3. Uruchom serwer jak zwykle – `start_server.ps1` sam wykryje Ollamę na `127.0.0.1:11434` i pokaże model
   w nagłówku („AI studia: …”). Inny adres: `setx VE_AI_URL http://adres:11434`.

Model pracuje w tle (jedno zadanie na gracza naraz, do kilku minut); postęp widać w projekcie. Gdy model nie
odpowie albo zwróci bzdury, zostaje projekt z samego opisu.

## Bezpieczeństwo

* Gracz nie wysyła kodu: `set_script` (edytor kodu) tylko dla ról owner/admin/developer – sprawdzane na serwerze.
* Gra działa w piaskownicy VX (bez plików, sieci, systemu; limity instrukcji i pamięci).

## Testy

* `backend/tests/test_studios.py` – wydanie wymaga gry, czyszczenie projektu od modelu, zadanie w tle.
* `tools/studio_ai_expected.py` – wzorzec dla telefonu (`StudioAiTest`: ten sam projekt i ten sam `CONFIG`).
* CI (`engine`): każdy szablon z przykładowym opisem działa 600 klatek z symulowanym graczem (`vx_headless … fuzz`).
