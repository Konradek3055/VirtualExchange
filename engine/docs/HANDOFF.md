# Vexa – handoff for a new chat

Paste this file (or point the assistant at it) when starting a new conversation about the language or the engine.
It summarises everything decided and built so far. Source of truth for the language plan: `docs/ROADMAP.md`.

## 1. What Vexa is

- **Repo:** https://github.com/Konradek3055/vexa (public). Object format **SHA-256**: a SHA-1 repo cannot use it as a git
  submodule. Work on branch `beta`; the owner merges to `main`. Owner-requested migrations may go straight to `main`.
- **VX language** (`src/vx`, C++20): Python-like, its own lexer → parser → bytecode compiler → stack VM with
  mark-and-sweep GC and a sandbox. Runs standalone as `vx` / `vx.exe` (`tools/vx_cli.cpp`) on Windows x64, Linux
  x64/ARM64 and Android ARM64. The name *Vexa* is the project name; the command and the extension are still `vx` / `.vx`.
  A rename of commands, extensions and messages is planned once the owner settles the details.
- **VX Engine** (`src/core`, `src/engine`, `src/render`, `src/audio`, `src/app`, `platform/*`): a 2D/3D engine with
  - a PBR renderer (OpenGL 3.3 on PC, OpenGL ES 3 on Android) with shadow maps, sky and procedural materials;
  - physics, particles, glTF/OBJ models with animation, and audio;
  - visual scripting (graphs on PC, blocks on the phone);
  - a desktop editor (Dear ImGui) and an Android JNI layer;
  - a JSON API for AI tools (`vxengine --api`).
- **Language split:** **VX** is the general-purpose language. **VXScript** is the game layer (engine API on top of the
  same VM core).
- **Consumer:** VirtualExchange (Android + FastAPI game, repo `Konradek3055/VirtualExchange`).
  - It keeps a **copy** of this repo in `engine/`; the version is in `engine/VEXA_VERSION`.
  - It is updated with `python tools/vexa_sync.py [ref]`. Never edit VirtualExchange's `engine/` directly: change Vexa,
    then sync.
  - The game studio there builds games and films from a player's description. The studio uses
    `assets/vx/szablony/*.vx`: `wspolne.vx` plus one template per genre, `film.vx`, and `ai_dane.json` (keywords, names
    and story lines in 5 languages).
  - The final script is `import json` + `CONFIG = json.loads("...")` + `wspolne.vx` + the template. Model output is only
    ever data, never code.

## 2. Rules the owner set (keep them)

- **Language of the project is English:** keywords, error messages, docs, API, build output. Answer the owner in Polish.
- **Never weaken the sandbox.** Prefer strengthening it:
  - games and the studio get no files, network or OS access;
  - instruction, recursion and memory budgets apply;
  - limit errors are fatal and cannot be caught.
- **Every change needs:**
  - regression tests (outputs compared with CPython where it applies);
  - ASan + UBSan clean;
  - a Release benchmark before and after (warm-up + 9 runs, median and spread, identical outputs);
  - no functionality removed.
  - If a change does not help, revert it.
- Do not claim PyPI packages work until they pass their own tests.
- **Commits:** author `Claude <noreply@anthropic.com>`, trailer `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`,
  no session links. Push with `git -c push.negotiate=true push`.
- **CI must be green** (`.github/workflows/ci.yml`: language, engine, cli, windows).

## 3. Language state (December 2026)

Done and verified identical to CPython on test scripts:

- **Numbers:** int and float with an exact int/float flag; exact big integers beyond 2^53 (`bigint.cpp`); `pow(a, b, m)`;
  strict `int(str, base)`; `OverflowError`.
- **Strings and bytes:** Unicode strings (case mapping for Latin incl. Polish, Greek and Cyrillic); `str.format` with
  specs; f-strings; raw strings `r""`, `rb""`, `rf""`; `bytes` with UTF-8 validation.
- **Collections and iteration:** lists, dicts, sets, tuples, slices, comprehensions; lazy `map`/`filter`/`zip`/`enumerate`;
  `any`/`all`.
- **Generators:** `yield`, `yield from`, `send`, `throw`, `close` with `GeneratorExit` and delegation.
- **Object model:**
  - classes with multiple inheritance (C3 MRO), `super()`;
  - `property` (with setter), `staticmethod`, `classmethod`;
  - dunders: `__getattr__`, `__call__`, `__bool__`, `__len__`, `__delitem__`, `__abs__`, `__pos__`, `__round__`,
    `__hash__` (for `hash()`), `__format__`, `__repr__`;
  - `NotImplemented` with reflected operators.
- **Statements:** `with`, `match` (all pattern kinds), walrus `:=`, `assert`; `try/except/else/finally`.
- **Exceptions:** hierarchy `BaseException` → `Error` (= `Exception`) and `GeneratorExit`; `KeyError` str shows the repr of
  the key.
- **Modules:**
  - built-in: `json`, `math`, `random`, `time`;
  - written in VX: `hashlib` (sha256/sha1/md5), `collections` (Counter, defaultdict, deque, namedtuple), `statistics`,
    `re` (own backtracking engine, budget-limited, Unicode), `datetime` (date, time, datetime, timedelta, strftime/strptime;
    naive only).
- **Imports:** per-module globals, `import a, b`, `from m import x as y`, cycle detection.
- **Profiles:**
  - `sandbox`: games and AI;
  - `standard` (the `vx` CLI): `fs`, `os`, `socket`, `http` (http:// only);
  - `trusted`: planned.
- **VM:**
  - 16-byte `Value`; superinstructions (BIN_K, CMP_K, AUG_LOCAL, FOR_LOCAL, LOCAL_ATTR, PICK);
  - global inline caches; flat field maps; small dicts without a hash index; a per-VM object pool;
  - string interning; budget checked every 64 instructions;
  - inline frame stack.
  - Method-name checks in `invokeBuiltinMethod` use the always-inlined `meq()` (length + memcmp).
- **Speed vs Python 3** (ms, median, this machine):
  - loop: 105 vs 150
  - calls: 45 vs 52
  - lists: 48 vs 51
  - objects: 91 vs 45 (slower: next target)
  - Vec3: 4.7 vs 40

Next, in this order unless the owner says otherwise:

1. Instances with `__hash__`/`__eq__` as dict keys and set items. Currently identity; needs the VM inside
   `ValueHash`/`ValueEq`.
2. `async`/`await` and a task scheduler; generator `return` value in `StopIteration.value`.
3. `__setattr__`, the descriptor protocol (`__get__`/`__set__`), `__slots__`, metaclasses.
4. Bit operations on big ints, `bytearray`/`memoryview`, `complex`/`cmath`, `zlib`, `sqlite`, threading, lookbehind in
   `re`, `tzinfo`.
5. VM performance: attribute inline caches / hidden classes (the objects benchmark), quickening, a NaN-boxing
   experiment, generational GC. Each change needs a benchmark gate.
6. Later stages (ROADMAP §4):
   - a native C ABI;
   - **VXPM** (package manager);
   - a VX-native Python frontend;
   - an optional CPython bridge;
   - `https` (TLS).
7. Remaining English cleanup: engine/VXScript messages, editor UI texts, the old Polish docs `docs/VX_JEZYK.md` and
   `docs/VX_vs_PYTHON.md`.
8. Rename to the final name (command, extensions, messages) when the owner decides.

## 4. Engine state and next steps

- **Works:**
  - renderer, scene, physics, particles, models and animation, audio;
  - editor (PC): hierarchy, inspector, scripts, graphs, play mode, import;
  - Android editor and player (JNI);
  - JSON API for AI (`--api`).
- **Font atlas** (`tools/gen_font.py` → `src/render/font_atlas.h`): ASCII + Latin-1 + Latin Extended-A, 512×512.
- **Studio templates:**
  - Game templates: platformer (3D side view), shooter (2D), racing (3D track with rivals), puzzle (match-3),
    tower defense, dungeon (roguelike), rhythm.
  - Film template: 3D cast, shots, camera moves, subtitles.
  - UI texts in 5 languages via `tr()` in `wspolne.vx`; `CONFIG["ui"]` is set by the app to the viewer's language.
  - CI runs each template 600 frames under a simulated player (`tools/headless.cpp ... fuzz`).
- **Next for the engine:** finish and audit the engine (renderer, physics, assets, editor, API, tests, Windows and
  Android builds), then deeper AI integration. Code mode: a larger model writes VX code checked with `vxengine --api`
  `check`/`run` and repaired in a loop.

## 5. Build and test

Windows: `build.bat` (Visual Studio 2022 or 2026 with C++) gives `out\VXEngine\vxengine.exe` and `vx.exe`.
Linux: `./build_pc.sh`.

```
g++ -std=c++20 -O2 -Wall src/vx/*.cpp tests/vx_tests.cpp -o vx_tests && ./vx_tests          # language tests
g++ -std=c++20 -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined src/vx/*.cpp tests/vx_tests.cpp -o vx_asan && ./vx_asan
g++ -std=c++20 -O2 src/vx/*.cpp tools/vx_cli.cpp -o vx                                       # the vx program
# headless engine (Linux, Mesa):
g++ -std=c++20 -O2 -DVXE_GLES -DVXE_NO_AUDIO_DEVICE src/vx/*.cpp src/core/json.cpp src/engine/*.cpp src/app/visual.cpp \
    src/audio/audio.cpp src/render/renderer.cpp tools/headless.cpp -lEGL -lGLESv2 -lpthread -ldl -o vx_headless
EGL_PLATFORM=surfaceless ./vx_headless game.vx shots/game 600 720 1280 300 fuzz
```

Owner's PC: Windows 11, i7-13700F, RTX 4070 12 GB, 64 GB RAM; local AI through Ollama (qwen2.5 / qwen2.5-coder).
