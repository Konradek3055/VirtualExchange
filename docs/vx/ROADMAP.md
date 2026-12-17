# VX – architecture and roadmap

This document is the starting point for every future VX session. It describes how VX is built today and what it should become, and it lists the order of work. Read it before changing the VM.

## 1. Goal

**VX** is a general-purpose programming language with its own VM. VX Engine is one of its uses, not the reason it exists.

**VXScript** is the game layer on top of VX: scenes, objects, physics, rendering, audio and events in VX Engine.

Both share **one VM core** (C++20, bytecode). We do not maintain two VMs.

```
                 VX ecosystem
        +-------------+-------------+
        |                           |
   VX (language)              VXScript (games)
   stdlib, tools,             Game API, Behaviour,
   files/net/json             scenes, sandbox profile
        |                           |
        +------ VX VM core (C++20) -+
                      |
     Windows x64 · Linux x64 · Linux ARM64 · Android ARM64
```

The two are separated by **capability profiles**, not by separate interpreters:

| Profile | Used by | Allowed |
|---|---|---|
| `sandbox` | VXScript in games, AI-generated code on the server | Pure computation and the game API. Hard limits on instructions, memory and depth. No files, network or OS access. |
| `standard` | `vx` command-line programs | `sandbox`, plus `io`, `fs`, `net`, `json`, `time`, `os.args`, all behind explicit modules. Limits are configurable. |
| `trusted` | Tools, the editor, native extensions | Everything, including C/C++ extensions and the optional Python bridge. |

The profile is chosen by the host (engine, `vx` CLI or server) and can never be raised from inside a script.

## 2. What exists today (December 2026)

All code is in `engine/src/vx/`.

| Part | File | State |
|---|---|---|
| Lexer + parser | `parse_vx.cpp`, `ast.h` | Indentation-based syntax. Nesting limit of 150 protects the C++ stack. |
| Compiler | `compiler.cpp` | AST to 32-bit bytecode (8-bit opcode, 24-bit argument). Includes superinstructions (`BIN_K`, `CMP_K`, `AUG_LOCAL`, `FOR_LOCAL`, `LOCAL_ATTR`) and global inline caches. |
| VM | `vm.cpp` | Stack VM with closures and upvalues. Exceptions are class-based and support `finally`. The budget is checked every 64 instructions; limit errors are fatal and cannot be caught. |
| Memory | `vm.cpp` | Mark-and-sweep GC at safe points. A per-VM object pool with a byte limit is freed together with the VM. Strings are interned. |
| Builtins | `builtins.cpp` | Collections, sets, native `Vec3`, `math`/`random`/`time`, events (`on`/`send`/`off`), error classes (VX prelude). |
| Game API (VXScript) | `engine/src/engine/engine.cpp` | `spawn`, `Behaviour`, camera, lights, physics, audio, 2D, tweens, timers. |
| CLI | `engine/tools/vx_cli.cpp` | `vx` REPL, `vx file.vx`, `vx --check`. |
| Tests | `engine/tests/vx_tests.cpp` | Language, regression and sandbox tests. CI also runs them under ASan + UBSan. |
| Benchmarks | `docs/VX_JEZYK.md` | Release build, warm-up plus 9 runs, median and spread, outputs compared with CPython. |

Platforms:
- **Windows x64:** `vx.exe` and `vxengine.exe` are built by `build_pc.bat` and in CI.
- **Linux x64:** built in CI.
- **Linux ARM64:** cross-compiled in CI and run under QEMU.
- **Android ARM64:** built with the NDK in CI. It runs as a CLI in Termux, and the engine is used through JNI.

### Known debts (fix before new features)

1. **Error messages and docs are in Polish.** VX must be English: keywords (already English), error messages, stdlib names, docs and examples. Plan:
   - move every message to one table `vx/messages.h` with English text;
   - keep an optional Polish catalog only for the VirtualExchange app UI;
   - update tests to the English messages.
2. **Numbers are one `double`.** Integers are exact only to 2^53. Planned: a separate `int` (int64 with an overflow check, big-int later) next to `float`.
3. **Values are 16 bytes.** NaN-boxing to 8 bytes would speed up allocation-heavy code (currently about 2x slower than CPython). It must come as its own stage with benchmarks.
4. **Missing language features:**
   - `import` of other `.vx` files;
   - generators (`yield`);
   - `match`;
   - stack traces with every frame.

## 3. What should make VX different (to evaluate, not add blindly)

| Idea | Why | Status |
|---|---|---|
| Capability profiles (`sandbox`/`standard`/`trusted`) | Run untrusted code safely; Python cannot do this | Partly (sandbox only) |
| Native math types (`Vec3`, `Vec2`, `Color`, `Mat4`, later SIMD) | About 7x faster than a class written in VX | `Vec3` done |
| Built-in events (`on`/`send`) | Communication between modules without frameworks | Done |
| Deterministic mode (seeded RNG per VM, fixed float ops) | Replays, lockstep multiplayer, reproducible tests | RNG per VM done |
| Hot reload of modules | Change code without restarting a game or server | Engine reloads scripts; generalise |
| Resource accounting per VM (instructions, memory, time) | Run many untrusted programs on one server | Done for sandbox |
| Tasks/coroutines (`spawn task`, `await`) on one VM, threads as isolated VMs with message passing | Concurrency without a GIL and without data races | Planned |
| Optional typing (`def f(x: int) -> str`) used by the compiler for checks and faster opcodes | Fewer bugs, better speed, better AI code generation | Planned |
| Reflection (`fields(obj)`, `methods(cls)`, `source(fn)`) | Tools, editors, serialisation | Planned |
| Native C/C++ extension API (stable ABI) | Use existing libraries at full speed | Planned |

## 4. Python library compatibility (pip): analysis

The idea is to use the millions of existing Python libraries from VX. This is possible, but it would **not** make them faster, and it must never reach the sandbox. Each pip library runs its own code:
- pure Python code runs in the Python interpreter;
- C extensions (numpy, pandas, torch) are written against the CPython C API.

| Option | What it means | Speed | Effort | Verdict |
|---|---|---|---|---|
| A. **Python bridge** (`import python` / `py.import_("numpy")`) that embeds CPython | VX objects are converted or proxied to Python objects. Libraries run in real CPython. | Library code at native or CPython speed. Every crossing between VX and Python costs something. | Medium | **Recommended**, `trusted`/`standard` profile only, as an optional module |
| B. Run Python source on the VX VM | Implement the full Python semantics plus the C API emulation that C extensions need | numpy etc. would not work without emulating the CPython C API (PyPy needed years for this) | Very large | No |
| C. Port selected libraries natively | e.g. `json`, `re`, `http`, `sqlite` written for VX | Fastest, fits VX | Per library | Yes, for the core stdlib |

Plan:
- The core stdlib comes from option C: `json`, `fs`, `path`, `re`, `http`, `sqlite`, `time`, `os.args`.
- Option A, `vx-python`, comes later as an optional plugin. It loads `python3.dll`/`libpython3.so` at runtime when installed and is disabled in `sandbox`.

Honest summary: a library called through the bridge is as fast as in Python, not faster. VX code around it is faster.

## 5. Stages (each with scope, tests, done-criteria and measurements)

Rules for every stage:
- no large rewrite without benchmarks and regression tests;
- measure memory as well as time;
- keep existing programs working;
- no JIT until the profiler shows the interpreter loop is the bottleneck in real programs.

| # | Stage | Scope | Done when |
|---|---|---|---|
| 0 | **Engine to planned state** (current priority) | Renderer, physics, assets, editor, API, Windows/Android builds; studio in VirtualExchange works with the engine | Demo games pass headless render tests; editor round-trip; CI green |
| 1 | **English VX + module system** | `messages.h` with English errors and docs in English; `import file` with a module cache and cycle detection; per-frame stack traces | All tests in English; multi-file program works; no regression in benchmarks |
| 2 | **Numbers + values** | `int`/`float` split, then NaN-boxing experiment behind a build flag | Benchmarks: allocation-heavy tests ≥1.5x faster, no other test >5% slower; ASan clean |
| 3 | **Standard library (standard profile)** | `fs`, `path`, `json`, `re`, `http` client, `sqlite`, `os.args`, `time` | Each module: docs, tests, sandbox denies it |
| 4 | **Generators, `match`, optional typing** | `yield`, `match`, type annotations checked at compile time | Tests and type errors with line numbers |
| 5 | **Concurrency** | Coroutine tasks, `await`, isolated worker VMs with channels | Stress tests, no data races (TSan) |
| 6 | **Tools** | Debugger (breakpoints, step, inspect), profiler (per function/line), formatter, `vx test`, package manager `vxpkg` | Usable from the CLI and the editor |
| 7 | **Native extensions + Python bridge** | Stable C ABI for extensions; `vx-python` plugin | Example extension and `numpy` call from VX |
| 8 | **VXScript as its own direction** | Game layer on the shared VM: components, scenes, AI for characters, hot reload | Games built only with VXScript; same VM benchmarks |
| 9 | **AI integration** | Server-side model generating VXScript games for the studio | Studio in VirtualExchange produces playable games |

Order agreed with the owner: engine first, then the server AI for the studio; the language stages continue in separate sessions.
