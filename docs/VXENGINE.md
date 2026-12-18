# VX Engine

> Silnik i język rozwijają się teraz w osobnym repo **[Vexa](https://github.com/Konradek3055/vexa)**. Folder `engine/` to jego kopia
> (wersja w `engine/VEXA_VERSION`, aktualizacja: `python tools/vexa_sync.py`). Budowanie na PC: `build_engine.bat`
> albo `VirtualExchange.bat` → 7.

Własny silnik gier 2D/3D: rdzeń w C++ (VM języka VX, scena, fizyka, renderer OpenGL), jeden format projektu
i jedna aplikacja na PC (edytor + gra + testy + API). Na Androidzie ten sam rdzeń działa w VirtualExchange Studio.

## Moduły (C++)

| Moduł | Katalog | Zawartość |
|---|---|---|
| vx | `engine/src/vx` | język VX: lekser, parser, kompilator do kodu bajtowego, VM z GC i piaskownicą |
| core | `engine/src/core` | matematyka 3D, JSON, PNG |
| engine | `engine/src/engine` | scena (obiekty, zachowania), fizyka, kamera, cząsteczki, 2D, wejście, wiązania VX |
| render | `engine/src/render` | renderer: OpenGL ES 3 (Android) / OpenGL 3.3 (PC) – PBR, mapa cieni, niebo, wzory |
| app | `engine/src/app` | format projektu `.vxp` i API poleceń JSON (wspólne dla edytora, testów, AI i Androida) |
| platform | `engine/platform` | `desktop` (edytor Dear ImGui + tryby) i `android` (JNI) |

## Aplikacja na PC

```
vxengine.exe [projekt.vxp]                          edytor
vxengine.exe --play projekt.vxp                     gra w oknie
vxengine.exe --test projekt.vxp --frames 300 --shot test.png --keys right,space
vxengine.exe --api [projekt.vxp]                    polecenia JSON (jedno na linię) → odpowiedź JSON
```

Edytor: Hierarchia, Inspector (transformacja, materiał, fizyka, zachowanie, własne pola), Świat (niebo, słońce,
mgła, cienie, kamera startowa), Skrypty (pliki .vx ze sprawdzaniem składni), podgląd sceny z kamerą edytora,
przeciąganie obiektów (Shift – wysokość, Ctrl – siatka), Play/Stop (F5), cofnij/ponów, zapis (Ctrl+S), konsola.

## Format projektu `.vxp`

```json
{
  "format": "vx-project", "version": 1, "name": "Moja gra",
  "settings": {"start_scene": "main", "screen_width": 360},
  "scenes": {
    "main": {
      "environment": {"sky_top": "#4a90d9", "sky_bottom": "#cfe6f5", "sun": [-0.5, -1, -0.35], "sun_color": "#fff4e0",
                      "sun_power": 1, "ambient": "#8fa6c4", "fog": ["#cfe6f5", 40, 150], "shadows": true, "shadow_size": 25,
                      "exposure": 1, "gravity": 20, "camera": {"pos": [0, 6, 12], "target": [0, 0, 0], "fov": 60}},
      "entities": [
        {"id": 2, "name": "Gracz", "shape": "capsule", "pos": [0, 1.5, 0], "rot": [0, 0, 0], "scale": [1, 2, 1],
         "color": "#42a5f5", "roughness": 0.3, "metal": 0, "emissive": 0, "pattern": "", "pattern_color": "#00000040",
         "pattern_scale": 1, "body": "dynamic", "gravity": 1, "bounce": 0, "friction": 0.85, "tag": "", "parent": 0,
         "script": "Gracz", "props": {"speed": 6}}
      ]
    }
  },
  "scripts": {"main.vx": "def start(): ...", "gracz.vx": "class Gracz(Behaviour): ..."},
  "assets": {}
}
```

- `shape`: cube, sphere, plane, cylinder, cone, pyramid, disc, torus, capsule
- `body`: none, static, dynamic, kinematic
- `pattern`: checker, grid, noise, stripes, bricks, wood, tiles
- `script`: nazwa klasy zachowania (z dowolnego pliku `.vx`); `props` trafiają do pól obiektu (`self.entity.speed`)
- Przy starcie gry: najpierw wszystkie pliki skryptów poza `main.vx`, potem obiekty sceny i ich zachowania, na końcu `main.vx`.

## API dla AI (`--api`)

| Polecenie | Pola |
|---|---|
| `help` | lista poleceń |
| `new` / `open` / `save` | `name` / `path` / `path` |
| `get_project` / `set_project` | – / `project` |
| `list` | obiekty sceny |
| `add` / `set` / `remove` | `entity` / `id`, `entity` / `id` |
| `env` | `environment` (częściowa zmiana) |
| `set_script` / `get_script` / `delete_script` | `file`, `code` |
| `check` | błędy składni wszystkich skryptów |
| `run` | `frames`, `keys` albo `timeline`, `screenshot`, `width`, `height` |
| `screenshot` | `path`, `edit` |

Każda odpowiedź to jedna linia JSON z `ok` (i `error` przy błędzie).

## Język VX

Składnia jak w Pythonie: `def`, `class`, `if/elif/else`, `for`, `while`, listy, słowniki, f-napisy, wyrażenia listowe,
`lambda`, dekoratory, `*args/**kwargs`, zbiory `{a, b}`, operacje bitowe, `try/except/else/finally` z klasami błędów
(`class MojBlad(Error)`), zdarzenia `on/send/off`, moduły `math`, `random`, `time`. Audyt, poprawki i plan: `docs/VX_JEZYK.md`. Sam język bez silnika: `vx.exe`, porównanie z Pythonem: `docs/VX_vs_PYTHON.md`.
Funkcje silnika: podpowiedzi w edytorze kodu na PC (lista: spawn, camera, camera_follow, sun, ambient, sky, fog, shadows, exposure, emit,
raycast, find, with_tag, entities, rect, circle, line, tri, poly, text, screen, width, height, pad, taps, touches,
use_pad, key, sfx, tone, music, stop_music, time, after, every, tween, cancel, Behaviour, Vec3).

Piaskownica: skrypt nie ma dostępu do plików, sieci ani systemu; limity instrukcji na klatkę, rekurencji, pamięci.

## Edytor (PC)

Układ jak w Unity/Unreal: Hierarchia (lewo), Scena / Gra / Skrypty / Grafy (środek), Inspector / Świat (prawo),
Projekt / Konsola / Animacja (dół). Pasek u góry: narzędzia Q/W/E/R, osie świata/obiektu, przyciąganie, siatka,
Play / Pauza / Krok.

* Kamera sceny: PPM + ruch myszy i W S A D / Q E (Shift szybciej), Alt + LPM – obrót, środkowy – przesuwanie, kółko – zoom, F – pokaż zaznaczony.
* Uchwyty: przesuwanie po osiach i płaszczyznach, obrót pierścieniami, skala; Ctrl przyciąga, Alt + przeciągnięcie kopiuje.
* Import: przeciągnij pliki `.glb .gltf .obj .png .jpg .wav .mp3 .ogg .flac .vx` z Eksploratora na okno. Zasoby mogą leżeć
  obok projektu albo być osadzone w pliku `.vxp` (jeden plik – wygodny na telefon).
* Zasób z Projektu przeciągnięty na scenę: model → nowy obiekt (dopasowana skala, animacja startowa), obraz → tekstura,
  dźwięk → dźwięk 3D obiektu, skrypt → zachowanie, prefab → kopia.
* Tryb Play: Hierarchia i Inspector pokazują obiekty gry na żywo (zmiany znikają po Stop, jak w Unity).

## Zasoby i grafika

* Modele glTF 2.0 / GLB (siatki, materiały PBR, tekstury, szkielety, animacje) i OBJ + MTL.
* Animacje: `e.play("Run", fade=0.25, speed=1, loop=True)`, `e.stop_anim()`, `e.animations()`, `e.bone("Head")`,
  przyczepienie do kości: pole `parent_bone`.
* Materiały: `texture`, `normal_map`, `uv_scale`, `roughness`, `metal`, `emissive`, wzory proceduralne.
* Światła: `spawn("light", x, y, z, color=..., intensity=2, range=10)`, reflektor: `light="spot", spot_angle=40`.
* Efekty: `bloom(0.6)`, `ambient_occlusion(0.6)`, `vignette(0.3)` (albo w ustawieniach świata).
* 2D: `sprite("postac.png", x, y, w, h, cols=4, frame=k, flip=True)`, `image_size()`, `pixel_art()`.

## Fizyka i dźwięk

* Kolidery: `collider="box" | "sphere" | "capsule" | "none"` (pudełka mogą być obrócone), `mass`, `bounce`, `friction`.
* Wyzwalacze: `trigger=True` → metody `on_trigger_enter(other)`, `on_trigger_exit(other)`, `on_trigger_stay(other)`.
* Stawy: `joint(a, b, length=None, stiffness=1)`, `unjoint(a)`.
* Dźwięk z plików: `play_sound("boom.ogg", volume=1, loop=False, pitch=1)`, `e.play_sound(...)` (3D), `play_music("muzyka.mp3")`,
  `stop_sound(id)`, `volume(0.8)`; w edytorze komponent Dźwięk.

## Sceny i prefaby

* `load_scene("poziom2")`, `scene_name()`; prefab z obiektu i jego dzieci: Edycja → Utwórz prefab, w skrypcie `spawn_prefab("Wróg", x, y, z)`.

## Skrypty wizualne (graf / bloki)

Graf węzłów na PC i bloki (jak Scratch) na telefonie to ten sam format: `project.graphs[nazwa]`. Graf kompiluje się do
klasy `Graf_<Nazwa>`, którą przypina się do obiektu jak zwykłe zachowanie. Zdarzenia: na start, co klatkę, klawisz,
dotknięcie, zderzenie, strefa, co ileś sekund. Akcje: ruch, obrót, skok, zmienne, cechy obiektu, animacja, dźwięk,
prefab, usuwanie, cząsteczki, scena, kamera, odczekaj, jeśli, powtórz. Dane: liczby, porównania, losowanie, klawisze.

API: `graph_nodes`, `set_graph{name, graph}` (zwraca wygenerowany kod), `get_graph{name}`; zasoby: `assets`,
`import_asset{file, embed}`, `add_asset{name, data_base64}`; sceny: `scenes`, `add_scene`, `set_start_scene`;
prefaby: `prefabs`, `make_prefab{id, name}`, `delete_prefab`.

## Android

Ten sam rdzeń C++ (`libvxengine.so`). Edytor projektu na telefonie: scena 3D (palec – obrót, dwa palce – zoom),
obiekty, właściwości, dodawanie kształtów i modeli, bloki, kod VX, ustawienia świata, uruchomienie gry. Studio gier
w aplikacji zapisuje w projekcie cały plik `.vxp`.

## Budowanie na własnym komputerze

Windows: w folderze `engine` uruchom `build_pc.bat` (potrzebne Visual Studio 2022 z C++ – CMake jest w nim; przy
pierwszym razie internet). Gotowy program ląduje w `engine\out\VXEngine\vxengine.exe`. Linux: `engine/build_pc.sh`.
Ten sam program jest też w artefakcie `VXEngine-Windows` z GitHub Actions.
