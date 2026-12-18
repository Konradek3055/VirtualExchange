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

1. **English:** **done for the VX core and the `vx` CLI.** All messages of the lexer, parser, compiler, VM, builtins and CLI are now English, type names follow Python (`int`, `float`, `str`, `list`, …), and the errors read `Line N: …`. Still Polish: VXScript game-API messages in `engine.cpp`, editor UI texts, code comments and the old docs (`docs/VX_JEZYK.md`, `docs/VX_vs_PYTHON.md`).
2. **Numbers:** **int/float distinction done**, like Python:
   - every number carries a float flag (free: it uses padding, so a value is still 16 bytes);
   - `26` vs `26.0`, `/` always gives a float, `//`, `%` and `**` follow Python, `isinstance(x, int)`, `float()`, and `math.floor` returns an int;
   - a mixed test script gives output identical to CPython.
   
   Integers beyond 2^53 switch to exact big integers automatically (see the checklist).
3. **Values are 16 bytes.** NaN-boxing to 8 bytes would speed up allocation-heavy code (currently about 2x slower than CPython). It must come as its own stage with benchmarks.
4. **Missing language features:**
   - ~~`import` of other `.vx` files~~ **done**: each module has its own globals, with builtins as the fallback. Modules are cached and run once; circular imports raise `ImportError`. `from m import *` skips `_private` names, and `import a.b as x` loads `a/b.vx` or `a/b/init.vx`. The host supplies `VM::moduleLoader`: the `vx` CLI uses the program's folder plus `VX_PATH`, and the sandbox has no loader, so it gets no file access;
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

## 4. Python ecosystem (PyPI) compatibility

### 4.1 Goal

VX programs should be able to use PyPI packages and still keep VX's own VM, standard library and performance. Python is an **optional** dependency: native VX programs never need it. We do not claim PyPI compatibility for a package until it passes that package's own tests (see 4.6).

### 4.2 Measured starting point

The owner ran the same stress test on Windows x64 (i7-13700F) with `vx.exe` and with CPython 3.14:

| Part | VX | CPython |
|---|---|---|
| Benchmark loop, 1M iterations | 0.023 s | 0.040 s |
| Decorated function | 0.0013 s | 0.0025 s |

Everything else produced the same results, with two exceptions:
- **`26` vs `26.0` and `1` vs `1.0`:** VX has only one number type, so a whole float prints as an integer. This is the first semantic difference Python code will hit, and it is fixed by the `int`/`float` split (stage 2).
- **Random samples differ:** the generators differ and are not meant to be compatible. For bit-exact Python randomness, a Mersenne Twister with Python's seeding would be needed in the compatibility layer.

### 4.3 Audit: what the current VM offers for Python compatibility

| Area | Today | Gap for running real Python packages |
|---|---|---|
| Syntax | Python-like: classes, closures, `nonlocal`, decorators, `*args/**kwargs`, comprehensions, f-strings, slices, `try/except/else/finally`, walrus | No `yield`, `with`, `async/await`, `assert`, `match`, star-unpacking assignment, `global` in all forms, type annotations (parsed and ignored only in simple cases) |
| Numbers | One `double` | Python needs `int` (arbitrary precision), `float`, `bool` as int, `complex`. **Blocker.** |
| Strings | UTF-8 with codepoint indexing (O(n) per index) | Needs O(1) indexing (cached index or Latin-1/UCS-2/UCS-4 like PEP 393), plus `bytes`/`bytearray`/`memoryview` |
| Object model | Single inheritance (`base` pointer), fields in a flat map, special methods via `instanceOp` | Multiple inheritance with C3 MRO, `__getattr__`/`__getattribute__`, descriptors (`property`, `classmethod`, `staticmethod` are currently ignored), `__slots__`, metaclasses, `__init_subclass__`, `type()` as a real class object |
| Exceptions | Class-based, typed `except`, `finally`, fatal sandbox limits | Exception chaining (`__cause__`, `__context__`), `BaseException` hierarchy, tracebacks with every frame |
| Iteration | `__iter__`/`__next__`/`StopIteration` | Generators and generator-based coroutines need resumable frames: the VM must be able to suspend a frame (today frames live on one C++ `execute` call) |
| Modules | `import` only for built-in native modules (`math`, `random`, `time`); `import *` | Loading files, packages (`__init__`), relative imports, `sys.path`, module cache, `importlib` hooks, bytecode cache |
| Native interface | `ObjNative` = `std::function(VM&, argc, Value*, KwArgs*)`, all inside the binary | No stable C ABI, no dynamic loading, no handle or GC-pinning API for external code |
| GC | Precise mark-and-sweep at safe points, objects move to nothing (non-moving) | Non-moving is **good** for a bridge, because pointers stay valid. A bridge needs pinning plus a finalizer for proxy objects. |
| Sandbox | Instruction, memory and depth limits; limit errors are fatal | Profiles `standard`/`trusted` need a capability check at `import` |

Conclusion: the bytecode VM, the non-moving GC, class-based exceptions and the native call path are a usable base. The foundations that are missing, in order of importance:
1. real `int`/`float`;
2. resumable frames (generators/async);
3. a file and package module system;
4. a full object model (MRO, descriptors);
5. a stable native ABI.

No layer below can be done properly without the first three.

### 4.4 Architecture: three execution paths behind one `import`

```
VX source ──► import pkg
                 │
           VXPM resolver (lockfile says which path a package uses)
     ┌───────────┼──────────────────┐
     ▼           ▼                  ▼
A. VX-native   B. Native extension  C. CPython bridge
   Python        (C ABI: C, C++,       (embedded libpython,
   frontend      Rust via C ABI)       optional, isolated)
     │           │                  │
  VX bytecode   .dll/.so/.so(arm64)  real CPython objects
     └──────── VX VM (one heap, one GC) ────┘
```

**A. VX-native Python compatibility.** This path is for pure-Python packages and gives the real speed-up.
- A Python 3 frontend (its own parser for the full Python grammar, separate from the VX parser) produces the same AST/IR as VX and compiles to VX bytecode.
- It runs on the VX VM, so all VM optimisations apply: superinstructions, inline caches and a future JIT.
- Compiled modules are cached (`.vxc` with a source hash).
- Compatibility is declared per feature. When a package uses an unsupported feature (`exec`/`eval` of arbitrary strings, `sys._getframe`, some metaclass tricks, `ctypes`), it fails at import with a precise error and VXPM falls back to path C.
- Expected speed: the same order as VX code, so faster than CPython for loops and calls. This must be proven per package with benchmarks.

**B. Native extension bridge.**
- A small, stable C ABI: `vx_value`, handles, `vx_call`, `vx_new_list`, errors as return codes, explicit `vx_pin`/`vx_unpin`.
- Libraries are loaded with `LoadLibrary`/`dlopen`.
- C++ and Rust go through the same C ABI, with a thin header-only C++ wrapper and a Rust crate later.
- Ownership: the VM owns VX objects, and extensions hold handles, never raw pointers across GC points.
- This is the fastest way to use existing native libraries without Python: sqlite, zlib, image codecs, physics libraries.

**C. CPython runtime bridge.**
- Optional plugin `vx-python` that loads `python3.x` at runtime.
- Packages with CPython C extensions use it: numpy, pandas, Pillow, torch.
- Proxy objects in both directions: a VX proxy holds a strong reference to the Python object (`Py_DECREF` in a finalizer when the GC sweeps the proxy), and a Python proxy holds a pinned VX handle.
- Exceptions are converted both ways, keeping the type name and message.
- Bulk data goes zero-copy through the buffer protocol into a VX `buffer`/`array` type: numpy arrays are not converted element by element.
- Per-call overhead must be measured: target under 1 µs for a simple call.
- Runs in-process for speed. A later option is an out-of-process worker for isolation.
- Uses the venv created by VXPM.

Honest limits:
- Path C is as fast as Python for the library code. Only the VX code around it is faster.
- Path A cannot run C extensions.
- Bit-exact behaviour of the whole of CPython is not the goal; passing the package's tests is.

### 4.5 VXPM (package manager)

VXPM is not a renamed pip. Every package entry in `vx.lock` records how the package is executed:

```
[[package]]
name = "requests"         version = "2.32.3"   source = "pypi"
path = "vx-native"        # A: compiled to VX bytecode; dependencies resolved the same way
hash = "sha256:…"
[[package]]
name = "numpy"            version = "2.1.0"    source = "pypi"
path = "cpython"          # C: needs CPython + platform wheel
platforms = ["win-x64", "linux-x64", "linux-arm64"]   # no Android wheel → import error on Android
```

Features:
- dependency resolution with version constraints;
- lockfile with hashes;
- global cache;
- native VX packages (`vx.toml`);
- PyPI sdists/wheels;
- platform-specific native binaries;
- integrity verification;
- reproducible installs;
- a `vxpm check` command that runs a package's tests on path A and reports what works.

### 4.6 Security

| Profile | Path A | Path B | Path C |
|---|---|---|---|
| `sandbox` (games, AI code) | Only modules on an allow-list of pure computation | Denied | Denied |
| `standard` (`vx` programs) | Allowed | Allowed for packages listed in `vx.lock` | Allowed when installed |
| `trusted` (tools) | Allowed | Allowed | Allowed |

The profile is set by the host. `import` checks it, and no script can raise it. A Python object reached through the bridge can never be passed into a sandboxed VM.

### 4.7 Platforms and risks

| Platform | Path A | Path B | Path C |
|---|---|---|---|
| Windows x64 | yes | `.dll` | official CPython and wheels |
| Linux x64 | yes | `.so` | yes (manylinux wheels) |
| Linux ARM64 | yes | `.so` | yes (aarch64 wheels exist for major packages) |
| Android ARM64 | yes | `.so` (bundled in the APK, or in Termux) | **Risky**: CPython on Android exists (Termux, Chaquopy), but most PyPI wheels are not built for Android, so numpy and similar need special builds. Path A packages work. |

## 4.7b Python-compatibility checklist (from the CPython comparison, December 2026)

Status of the concrete gaps found by comparing VX with CPython 3.14. This list is the work queue for the language. Each item needs a test that compares output with CPython.

| Item | Status |
|---|---|
| `int`/`float` distinction, `/` `//` `%` `**` like Python | done (stage 2a) |
| int exact beyond 2^53: arbitrary precision (`ObjBigInt`, `bigint.cpp`) used only outside ±2^53 so small ints keep the fast path; `+ - * // % **`, `pow(a, b, m)`, comparisons, hashing, `int(str, base)` strict like Python, big literals; limit ≈ 39 000 digits, work charged to the budget | done, identical to CPython on the test script; bit operations on big ints todo |
| `chr`/`ord` full Unicode (4-byte UTF-8, range checks) | done |
| `math.isclose(rel_tol, abs_tol)` | done |
| `str.format` with format spec, `!r`, safe index parsing | done |
| `hash()`/`id()` 53-bit, `hash(1) == hash(1.0)` | done |
| `assert` | done |
| `json`, file API, http/socket (standard profile) | done (basic) |
| Multiple imports `import a, b`; `from m import x as y` | done |
| `bytes`: `b"..."` literals (\\xHH), `str.encode`/`bytes.decode` (utf-8 with validation, ascii, latin-1; errors="replace"), indexing → int, slicing, `+ *`, `in`, compare/hash, `hex`/`split`/`join`/`find`/`count`/`startswith`/`endswith`, `bytes(...)`; `fs.read_bytes/write_bytes`, `socket.recv_bytes` | done, identical to CPython on the test script; `bytearray`/`memoryview` todo |
| Unicode case: `upper`/`lower`/`swapcase`/`casefold`/`title`/`capitalize`, `isalpha`/`isupper`/`islower`/`isalnum`/`isspace` for Latin (incl. Polish), Greek, Cyrillic (`unicode.h`) | done, identical to CPython on the test script; other scripts keep their case |
| `map`/`filter`/`zip`/`enumerate` lazy (native `ObjLazy`), `map` with several iterables, `enumerate(start=)`, short-circuit `any`/`all` | done, identical to CPython |
| `yield` generators, `yield from`, `next()`, `iter()` | done: resumable frames that save the frame's stack slice and try-blocks; output identical to CPython on the test script. Limit: a closure created inside a generator gets a snapshot of the generator's locals at each `yield`; `send()`, `throw()`, `close()` (with `GeneratorExit`) and their delegation through `yield from` are done |
| `with` (`__enter__`/`__exit__`, several managers, suppression by returning True, return/break inside) | done (desugared to try/except/finally); identical to CPython |
| `match` (literals, captures, `_`, `|`, `as`, guards, sequence with `*rest`, mapping, class patterns with keywords and `__match_args__`, value patterns) and walrus `:=` | done (desugared to an if/elif chain with bindings); identical to CPython on the test script. `{**rest}` binds a copy of the whole dict |
| `async/await` | todo |
| Multiple inheritance with C3 MRO, `super()` along the MRO, `issubclass` | done (identical to CPython on the test script) |
| `property` (with `.setter`, read-only error), `staticmethod`, `classmethod` | done (real descriptors, `ObjDesc`) |
| `__getattr__` fallback | done |
| `__setattr__`, general descriptor protocol (`__get__`/`__set__`), `__slots__`, metaclasses | todo |
| `hashlib` (sha256, sha1, md5 with update/digest/hexdigest; every profile, loaded on first import) | done, identical to CPython |
| `collections` (Counter, defaultdict, deque, namedtuple) and `statistics` (mean, median, mode, multimode, variance, stdev, …) written in VX (`modules_vx.cpp`), loaded on first import | done, identical to CPython on the test script |
| Special methods `__call__`, `__bool__`, `__delitem__` | done |
| `re` (own backtracking engine in `regex.cpp`: groups, named groups, backreferences, lazy quantifiers, lookahead, `\b \A \Z`, flags I/M/S and inline `(?ims)`, Unicode code-point positions; match/search/fullmatch/findall/finditer/sub/subn/split/escape; every step charged to the instruction budget, so catastrophic patterns stop instead of hanging; available in every profile) and raw strings `r"…"`, `rb`, `rf` | done — identical to CPython on the test script |
| Exception hierarchy `BaseException` → `Error` (= `Exception`) and `GeneratorExit`; `KeyError` str is the repr of the key; `args == ()` when raised without arguments; string repr picks quotes like Python | done |
| `datetime` (date, time, datetime, timedelta: arithmetic, comparisons, isoformat/fromisoformat, strftime/strptime, ISO calendar; naive times only, `now()`/`timestamp()` use UTC — `tzinfo` not yet), `NotImplemented` with reflected operators, `__abs__`/`__pos__`/`__round__`/`__hash__`/`__format__`/`__repr__`, `format()`, `print(end=, flush=)` | done — identical to CPython (TZ=UTC) on the test script |
| Instances with `__hash__`/`__eq__` as dict keys and set items (currently identity) | todo |
| `complex`, `cmath`, `zlib`, `sqlite`, threading, lookbehind in `re`, `tzinfo` | todo (stage 3 continued) |
| Quickening (adaptive specialisation), hidden classes, generational GC | todo (4.8) |
| Old Polish docs (`docs/VX_JEZYK.md`, `docs/VX_vs_PYTHON.md`) contradict this roadmap | this file is the source of truth; old docs to be rewritten in English |

## 4.8 VM performance path (JVM-class, own design)

The goal is a VM with the qualities of the JVM (fast steady state, good GC, portability) designed for a dynamic language. Each step is taken only when the profiler shows it is the bottleneck, and each needs a benchmark gate.

1. **Hidden classes (shapes) + inline caches** for attribute access and method calls. Objects with the same field layout share a shape, and a call site caches shape plus offset. This is the biggest win for OOP code and for path A.
2. **NaN-boxed 8-byte values** (stage 2 experiment).
3. **Generational GC**: a young-generation bump allocator with a nursery and a precise card table, keeping the non-moving old generation for bridge safety. Target: allocation-heavy benchmark at or below CPython.
4. **Quickening**: rewrite bytecode in place to type-specialised opcodes after the first runs (int add, float add, field load at a known offset).
5. **Baseline JIT** (template JIT for x64 and ARM64) only after steps 1–4 and only if hot loops still dominate. It must have a pure interpreter fallback on every platform, including Android, where W^X rules apply.
6. **Optimising tier** (inlining, escape analysis, SIMD for `Vec3`/arrays) is long-term research, not a commitment.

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
| 2 | **Numbers + values** | `int`/`float` split (int64 fast path, big-int on overflow; `26` vs `26.0` like Python), O(1) string indexing, then NaN-boxing experiment behind a build flag | Benchmarks: allocation-heavy tests ≥1.5x faster, no other test >5% slower; ASan clean |
| 3 | **Standard library (standard profile)** — *started:* `json` (every profile), `fs`, `os`, `socket` (TCP client/server), `http` (http:// get/post) in `stdlib.cpp`; sockets are limited to those the program opened; sandbox VMs cannot import any of them | `fs`, `path`, `json`, `re`, networking (`socket` TCP/UDP, `http` client and simple server, `url`), `sqlite`, `os.args`/`env`, `time`, `subprocess` (trusted only) | Each module: docs, tests, sandbox denies it |
| 4 | **Resumable frames: generators, `with`, `match`, optional typing** | Frames that can be suspended (prerequisite for `yield`, async and path A); `yield`, `with`, `assert`, `match`; annotations checked at compile time | Tests; no benchmark slower than 5% |
| 5 | **Concurrency** | Coroutine tasks, `await`, isolated worker VMs with channels | Stress tests, no data races (TSan) |
| 6 | **Tools** | Debugger (breakpoints, step, inspect), profiler (per function/line), formatter, `vx test`, package manager `vxpkg` | Usable from the CLI and the editor |
| 7 | **Native extension ABI (path B)** | `vx_api.h` C ABI, dynamic loading, handles and pinning, an example sqlite binding | Extension works on Windows, Linux x64 and ARM64; ASan clean; call overhead measured |
| 7a | **Python frontend (path A), phase 1** | Full Python 3 parser into the VX IR; pure-Python subset: functions, classes with MRO, generators, `with`, exceptions with chaining, modules and packages; `.vxc` cache | Passes the test suites of 5 pure-Python packages (candidates: `six`, `idna`, `toml`, `colorama`, `chardet`); speed vs CPython reported per package |
| 7b | **VXPM** | `vx.toml`, `vx.lock`, resolver, cache, hashes, PyPI download, choosing path A/B/C per package | `vxpm install` reproduces the same tree on all platforms; tampered hash refused |
| 7c | **CPython bridge (path C)** | `vx-python` plugin: proxies, refcount and finalizer, exception mapping, buffer protocol (zero-copy), venv | `numpy`, `Pillow` and `requests` usable from VX on Windows and Linux; simple-call overhead under 1 µs; no leaks under ASan/LSan |
| 7d | **Python frontend, phase 2** | Descriptors, metaclasses, `async`, more of the stdlib in VX | `requests`-level pure-Python packages pass their tests on path A |
| 8 | **VXScript as its own direction** | Game layer on the shared VM: components, scenes, AI for characters, hot reload | Games built only with VXScript; same VM benchmarks |
| 9 | **AI integration** | Server-side model generating VXScript games for the studio | Studio in VirtualExchange produces playable games |

Order agreed with the owner: engine first, then the server AI for the studio; the language stages continue in separate sessions.
