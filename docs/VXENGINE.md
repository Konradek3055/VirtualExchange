# VX Engine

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
`lambda`, `try/except`, moduły `math`, `random`, `time`. Funkcje silnika: patrz „Pomoc API” w edytorze na Androidzie
albo `engine/platform/android`… (lista: spawn, camera, camera_follow, sun, ambient, sky, fog, shadows, exposure, emit,
raycast, find, with_tag, entities, rect, circle, line, tri, poly, text, screen, width, height, pad, taps, touches,
use_pad, key, sfx, tone, music, stop_music, time, after, every, tween, cancel, Behaviour, Vec3).

Piaskownica: skrypt nie ma dostępu do plików, sieci ani systemu; limity instrukcji na klatkę, rekurencji, pamięci.
