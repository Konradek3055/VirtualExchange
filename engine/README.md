# Vexa

Vexa is the home of the **VX language** and **VX Engine**:

- **VX** – a fast, Python-like programming language with its own compiler and VM (C++20), a sandbox for games,
  generators, `match`, big integers, `re`, `datetime`, `collections`, `hashlib` and more. Runs as a standalone
  program (`vx.exe`) on Windows, Linux (x64/ARM64) and Android ARM64.
- **VX Engine** – a 2D/3D game engine on top of VX: PBR renderer (OpenGL 3.3 / OpenGL ES 3), physics, particles,
  glTF models, audio, visual scripting (graphs/blocks), an editor for PC and Android, and a JSON API for AI tools.

The engine powers the game studio in [VirtualExchange](https://github.com/Konradek3055/VirtualExchange)
(games and films made from a description by the studio AI, templates in `assets/vx/szablony`).

> The language will get its final name later; commands and file extensions are still `vx` / `.vx`.

## Build on Windows

Requirements: Visual Studio 2022 or 2026 (or Build Tools) with *Desktop development with C++* (includes CMake), Git,
internet on the first build (downloads GLFW, Dear ImGui and the code editor).

Double-click **`build.bat`** (or run `build.bat Debug`). Result in `out\VXEngine\`:

| Program | What it does |
|---|---|
| `vxengine.exe [project.vxp]` | editor |
| `vxengine.exe --play game.vxp` | run a game |
| `vxengine.exe --test game.vxp --frames 300 --shot test.png` | test without a window |
| `vxengine.exe --api game.vxp` | JSON commands for AI |
| `vx.exe` / `vx.exe program.vx` | the VX language alone: console or a program |

Linux: `./build_pc.sh`.

## Layout

| Folder | Contents |
|---|---|
| `src/vx` | VX language: lexer, parser, compiler, VM, GC, standard library |
| `src/core`, `src/engine`, `src/render`, `src/audio`, `src/app` | engine: math/JSON/PNG, scene and physics, renderer, sound, project format and API |
| `platform/desktop`, `platform/android` | PC editor (Dear ImGui) and Android (JNI) |
| `tools` | `vx` CLI, headless renderer for tests, font generator |
| `tests` | language tests (output compared with CPython) |
| `assets/vx` | examples, models, textures, studio game templates |
| `docs` | engine and language docs, roadmap |

## Tests

```
g++ -std=c++20 -O2 src/vx/*.cpp tests/vx_tests.cpp -o vx_tests && ./vx_tests
```

CI runs the tests (also under ASan/UBSan), renders the examples headless and builds Windows, Linux and Android.
