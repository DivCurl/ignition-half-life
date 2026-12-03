# Multiplayer feasibility study (server on the gateway)

Can Xash3D FWGS's dedicated server and hlsdk's `hl` game code run on the gateway as **separate**
WebAssembly modules in Chicory? Separate, because hlsdk's license isn't compatible with the GPL:
the game code must stay its own binary, loaded at run time, as it is in the browser.

## Findings (2026-11-29)

- **Dynamic linking works.** wasi-sdk 34 builds position-independent shared modules (`-fPIC -shared
  -fvisibility=default`; clang's default visibility for WebAssembly is hidden) and ships shared
  `libc.so`, `libc++.so` and `libc++abi.so`. `Link.java` gives all modules one memory, function
  table and stack pointer, places each module's data and table slots, resolves imports by name,
  fills `GOT.mem` / `GOT.func`, and runs relocations and constructors.
- **hlsdk's server builds for WASI unmodified** (108 files, a few string-function defines) as a
  1.85 MB module; loaded with libc and libc++, `GetEntityAPI` fills its function table.
- **Chicory needs a fix:** an indirect call into another instance's function (shared table) is
  checked against the wrong module's types and fails. A 16-line patch fixes the interpreter
  (`chicory-cross-instance-call-indirect.patch`); the compiler, needed for speed, needs an upstream
  change (`chicory-issue.md`).
- **The dedicated server compiles for WASI** apart from a platform layer: sockets backed by the
  host, a console, `dlopen` answered by the linker, the main loop driven by the host.
- **Calls between modules** cost about 50–110 ns more than calls within one (interpreter).
- **Estimate:** 2–4 weeks for multiplayer: the Chicory fix, the engine's WASI platform layer, the
  linker made robust, game server management with a WebSocket bridge, the browser client connecting
  to it, and the start page's Multiplayer card.

| File | What |
|---|---|
| `Link.java` | A minimal dynamic linker for wasm-ld shared modules (dylink.0) on Chicory: one memory, table and stack pointer for all; data from the shared libc's allocator; `GOT.mem` / `GOT.func`; relocations and constructors |
| `toy/` | Two-module test (`eng.c`, `game.c`, `api.h`): function-pointer tables both ways, data pointers, shared `malloc`, call benchmarks |
| `probe-game.sh` | Builds hlsdk's `hl` server for WASI as `game-probe/hl.so` |
| `probe-server.sh` | Compiles the FWGS dedicated server's sources for WASI (no link yet) and lists failures |
| `chicory-cross-instance-call-indirect.patch` | Fix for Chicory 1.7.5's interpreter: `call_indirect` into another instance's function (shared table) compared type indices across modules |

Run (Git Bash; wasi-sdk 34 and the Chicory 1.7.5 jars from the local Maven repository):

```
bash probe-game.sh
mkdir -p chicory-src && (cd chicory-src && unzip -q ~/.m2/repository/com/dylibso/chicory/runtime/1.7.5/runtime-1.7.5-sources.jar)
mkdir -p chicory-patch && cp -r chicory-src/com chicory-patch/ && (cd chicory-patch && patch -p1 < ../chicory-cross-instance-call-indirect.patch)
javac -d chicory-patch/classes -cp "$CP" chicory-patch/com/dylibso/chicory/runtime/InterpreterMachine.java
javac -d build -cp "$CP" Link.java
java -cp "chicory-patch/classes;build;$CP" Link libc.so libc++abi.so libc++.so game-probe/hl.so -- hl.so GetEntityAPI malloc:256 140
```

(`libc.so`, `libc++abi.so` and `libc++.so` come from wasi-sdk's sysroot, `lib/wasm32-wasip1/` and
`lib/wasm32-wasip1/noeh/`; use absolute paths in the class path on Windows.)
