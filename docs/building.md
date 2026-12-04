# Building

[← Back to the README](../README.md)

How to build the browser client (engine and game code as WebAssembly), the multiplayer server and
the Ignition module from source, and what we change in the upstream code. It's built and tested on
Windows, in Git Bash and PowerShell 7. The shell scripts are meant to run on Linux too, but that's
untested. They need `python` on the path, which some distributions only have as `python3`, and
macOS lacks `nproc`. `build-server.sh` is Windows-only as it stands, since it calls wasi-sdk's
Windows build.

- [Toolchain](#toolchain)
- [The browser client](#the-browser-client)
- [The game server (multiplayer)](#the-game-server-multiplayer)
- [Engine patches](#engine-patches)
- [The pack manifest](#the-pack-manifest)
- [The module](#the-module)
- [Tests and tools](#tests-and-tools)
- [Screenshots and the gameplay clip](#screenshots-and-the-gameplay-clip)
- [Releases](#releases)

---

## Toolchain

`scripts/get-toolchain.sh` fetches everything into `vendor/` (gitignored):

| Item | Version | Used for |
|---|---|---|
| Emscripten SDK | 7.0.1 | The browser client |
| Xash3D FWGS | commit `5d406526` (master, 2026-11-28), with submodules | The engine |
| hlsdk-portable | commit `b5624906` (master, 2026-11-22), with freevgui | Half-Life's game code |
| wasi-sdk | 34 | The multiplayer server (`scripts/build-server.sh`; `get-toolchain.sh --wasi` fetches it) |

Also needed: Python 3 (for Waf), a JDK 17 or newer and Maven (for the module), and Docker for the
test gateway. The first Maven build must run online (`mvn clean package` without `-o`), to fetch
the Ignition 8.3.1 SDK from Inductive Automation's repository. After that, Maven runs offline
(`-o`).

---

## The browser client

`scripts/build-client.sh` applies `engine/patches/` to the vendor trees (once; a patch that's in
already is skipped), then builds with Waf and Emscripten into `client/build/`:

| Output | What |
|---|---|
| `engine/engine/xash.wasm`, `xash.js` | The engine (Emscripten main module), 3.4 MB (1.2 MB gzipped) |
| `engine/ref/gl/libref_gles3compat.wasm` | OpenGL renderer on WebGL (side module) |
| `engine/ref/soft/libref_soft.wasm` | Software renderer (side module; built, not served: it doesn't run in the browser yet) |
| `engine/3rdparty/mainui/libmenu.wasm` | The menu (side module) |
| `engine/filesystem/filesystem_stdio.wasm` | The file system (side module) |
| `hlsdk/dlls/hl_emscripten_wasm32.wasm`, `hlsdk/cl_dll/client_emscripten_wasm32.wasm` | Half-Life's game code (side modules, Valve's license) |
| `web/` | The engine's modules above plus `client/web/play.html`, `play.js` and `build.json`: what the module serves (`client/web/hldiag.js` and `hlpace.js` are inside `xash.js`, linked with `--pre-js`). `build.json` lists the game code's sizes too, for the page's progress total |
| `gamecode/` | The game code's two libraries, kept out of `web/`: they go to `build/gamecode/` ([The game code](#the-game-code)) |

The engine is linked twice. The first pass exports every symbol (`MAIN_MODULE=1`). Then
`scripts/lib/wasm-imports.py` lists what each side module imports from it, less what that module
defines itself, and the second pass exports only those (`MAIN_MODULE=2`): 104 names instead of
5,854. That halves the engine module.

Configure flags: `--emscripten --disable-gl --enable-gles3compat --enable-soft --enable-bundled-deps
--enable-stbtt`. Link flags: `-sMAX_WEBGL_VERSION=2 -sFULL_ES3=1 --profiling-funcs`. `FULL_ES3`
emulates client-side vertex and index arrays, which WebGL lacks. Without it, character models
weren't drawn. A clean build takes about 1.5 minutes.

---

## The game server (multiplayer)

`scripts/build-server.sh` (Git Bash on Windows) builds the server the gateway runs for
multiplayer, with wasi-sdk 34, into `server/build/`. It builds three position-independent
WebAssembly shared modules (`wasm-ld -shared`): Xash3D FWGS's dedicated server (`xash.so`), its
filesystem library (`filesystem_stdio.so`) and hlsdk-portable's game code (`gamecode/hl.so`, kept
apart for the game code). Beside them go the runtime libraries they import from:
wasi-libc's `libc.so` and emulation libraries, `libc++.so` and `libc++abi.so`. The game code stays
a module of its own, loaded at run time as on any system, because hlsdk's license isn't compatible
with the GPL. At the end, `scripts/lib/wasm-link-check.py`
checks that every import is defined by one of the modules or provided by the host.

The game code's C++ is built with `-fvisibility-inlines-hidden`. The build keeps the compiler from
inlining on its own (`-fno-inline-functions`, so no function grows past the 8,000 bytes of
bytecode HotSpot will still compile), and an inline function left as a function is a weak
definition. With default visibility, wasm-ld makes a shared module import those from itself, so
every call to `ENT`, `VARS`, `GET_PRIVATE` or a constructor went out through the server's `Linker`
and back in: 1,065 of `hl.so`'s 1,111 function imports were its own. Hidden, they're plain calls.
242 are left, nearly all `GetClassPtr` templates, which run when an entity spawns. A six-player
deathmatch's server frames went from 1.78 ms to 1.24 on average on a fast desktop, and the match
makes half the garbage. The game's objects are rebuilt when its flags change.

`server/wasi/` is the platform layer, in place of the engine's POSIX one:

| What | Where |
|---|---|
| The clock, and console input from the gateway | `server/wasi/` |
| UDP through the gateway | `net_wasi.c` (the engine's network sources include `net_redirect.h` first) |
| Library loading by the gateway | `include/dlfcn.h` |
| `setjmp` and `longjmp` without WebAssembly's exception handling: a `longjmp` unwinds to the gateway's call into the engine | `include/setjmp.h` |

Patch 05 adds the hosted main loop (`XASH_HOSTED_LOOP`). `Host_Main` returns once the engine is
up, and the gateway calls `Host_HostedFrame` for each frame. The engine's sleeps inside a frame are
gone: WASI's sleep held the thread about 50 ms where 0.1 was asked, for 16 ms average frames.

The module packages `server/build/*.so` into `gateway.jar` (under `server/`), with the server
module, Chicory and ASM shaded in. That leaves out `gamecode/hl.so`, which the gateway reads from
`user-lib/halflife/gamecode/`; the development tools that take a modules folder (`server/build`)
read its `gamecode/` too. ASM is relocated, since Ignition has an older one.

`ignition-module/server` runs the server on Chicory:

| Class | Does |
|---|---|
| `Linker` | A dynamic linker for the modules: one memory, table and stack; each module's own symbols first, then the global ones; library calls between modules resolved on first use |
| `HalfLifeServer` | One server: WASI with the game data read-only at `/ro` and a work folder at `/rw`, the gateway's imports, frames |
| `ServerMain` | The command line |

Three Chicory classes are carried changed. `InterpreterMachine` and the compiler's `Shaded` are for
calls through the shared table into another module. The compiler's `WasmAnalyzer` listed a
module's whole import section again for every function type it looked up, and it looks one up for
each function a `call_indirect` may reach. Now it lists them once, and the server's compile went
from 3.4 s to 1.9 s on a fast desktop (`libc++.so` 1.2 s to 0.3, `hl.so` 1.1 to 0.5). A test
gateway on Java 17 now logs "compiled in 2.5 s" (7.4 before both changes). WASI's file status
calls are replaced too (`PortableStat`), since Chicory's read Unix attributes, which Windows lacks.

```
scripts/build-server.sh
cd ignition-module && mvn -o -q package && cd server && mvn -o -q dependency:build-classpath -Dmdep.outputFile=cp.txt
java -cp "ignition-module/server/target/classes;$(cat ignition-module/server/cp.txt)" com.halflife.server.ServerMain \
  server/build assets/halflife-data server/run/work 15 +maxplayers 8 +map crossfire
```

---

## Engine patches

Upstream's Emscripten support had broken in several places since mid-2025.

| Patch | Upstream | Change |
|---|---|---|
| `01-fwgs-emscripten-build.patch` | Xash3D FWGS | Restores the Emscripten Waf tool and its configure branch, lost by mistake in `4d300e9d` (Oct 2025) and then deleted (`d9221c84`); keeps compiler paths given in the environment (Waf on Windows needs `emcc.exe`); lets `XASH_EM_MAIN_LINKFLAGS` replace the main module's link flags; game data at link time optional; no `-sASYNCIFY` |
| `02-library-suffix-emscripten.patch` | library_suffix (FWGS submodule) | Restores the Emscripten platform (deliberately dropped in Nov 2025; we carry it) |
| `03-mainui-emscripten.patch` | mainui_cpp (FWGS submodule) | The same in the menu's copy of the platform headers |
| `04-hlsdk-emscripten-tools.patch` | hlsdk-portable | Keeps compiler paths given in the environment (as 01) |
| `05-engine-browser-main-loop.patch` | Xash3D FWGS | The browser calls each frame (`emscripten_set_main_loop`) instead of the engine's own loop, and the client doesn't sleep between frames. Without ASYNCIFY, Emscripten's callbacks into the engine work (with it, input crashed) and the engine is twice as fast. Adds `Host_EmscriptenMapName`, `Host_EmscriptenInGame` and `Host_EmscriptenWantsMouse` (the map being played, whether the player is in it, and whether the game wants the mouse captured, for the page). Quitting from the menu stops the frames and exits (the page's `onExit` shows "Game closed"): the engine's own quit jumps back into a `main` that returned long ago. An error exits with the engine's own status, so the page tells a crash from a Quit. The gateway's server build (`XASH_HOSTED_LOOP`) gets the same shape: `Host_HostedFrame` (the gateway calls each frame when it is due) and `Host_HostedServerActive` (whether a map runs), and no sleeping between frames |
| `06-gles3-context-option.patch` | Xash3D FWGS | `-gles3` asks for an OpenGL ES 3 context (WebGL 2). Optional and experimental: no faster than WebGL 1 here, and it stops at start with `FULL_ES3` |
| `07-engine-data-gate.patch` | Xash3D FWGS | The data gate: `map`, `newgame`, `hazardcourse`, `load`, `reload` and level changes ask the page (`Module.hlDataReady`) whether the map's data is in; if not, the game pauses and the page runs the command again when it is. The menu's save list shows saves on maps not yet here as usual (`Module.hlDataKnown`) |
| `08-gles3compat-webgl-polygon-offset.patch` | Xash3D FWGS | Upstream's WebGL stubs (`2234f91c`, Jun 2025) made `glPolygonOffset` a no-op along with the desktop GL calls WebGL lacks, but WebGL has it: without it, decals (bullet holes, scorch marks) z-fight with their wall and flicker, worst up close |
| `09-engine-browser-network.patch` | Xash3D FWGS | Multiplayer in the browser: the engine's UDP socket is the play page's (`Module.hlNet`), whose WebSocket carries each packet as one message to the match's server on the gateway (10.0.0.1:27015) and back |
| `10-engine-server-warmup.patch` | Xash3D FWGS | The gateway's server only (`XASH_HOSTED_LOOP`): `ignition_warmup N` (`engine/server/sv_warmup.c`) plays N players of its own through the same packets and code as a browser's (connect, sign-on, moves, leaving), so the JVM compiles the server's code before real players come |
| `11-engine-net-stats.patch` | Xash3D FWGS | `Host_EmscriptenNetStat` counts the browser client's signs of network trouble for the page's latency checks: prediction corrections (the server put the player elsewhere than predicted) and interpolation clamps (an update came too late to move an entity smoothly). `Host_EmscriptenClientState` tells the page whether the client is connected and in a level, so a match's page notices the game's own Disconnect |
| `12-engine-server-limits.patch` | Xash3D FWGS | The game server only (`XASH_DEDICATED`): what a player's packets can make the server hold is bounded by what they carry. Each incoming fragment's buffer is its own size, not 64 KB (upstream, 16,000 small packets could take 1 GB of the match's memory); at most 64 wait per stream; nothing decompresses past 1 MB; file streams from a client that aren't a customization are refused rather than written to the server's disk; and at most 16 MB of files wait to go to one client (a download is held whole, and a client could ask again and again). The browser client is unchanged |
| `13-engine-client-precache-hold.patch` | Xash3D FWGS | The browser client only (`XASH_EMSCRIPTEN`): before the client checks a match server's resource list, it hands the page the names of the files it doesn't have (`Module.hlResourcesReady`) and holds the list. The page fetches each from the gateway, out of the pack holding it (`NAME.pk3?entry=PATH`), rescans and runs `ignition_resources`, and the client goes on. So a joining page has the files a deathmatch precaches beyond its map's packs, and the server needn't send them. Single player (a local server) is unchanged |
| `14-engine-log-safe-names.patch` | Xash3D FWGS | A player's name goes into the server's log lines (`"NAME<userid><authid><team>"`), which the gateway reads for stats and game events, and a client's userinfo is only checked for its own separators. So `SV_UserinfoChanged` replaces quotes, angle brackets and control characters in names (with `'`, `(`, `)` and `_`), and `SV_ExecuteClientCommand` cuts a client's command at its first line break: the tokenizer stopped there, but the raw arguments that `say` prints went on past it. Neither a name nor a chat message can make a line that reads as the server's own. Both builds carry it; only the match server's log is read |
| `15-hlsdk-player-panel.patch` | hlsdk-portable | Two server console commands for the demo build's player panel ([Architecture](architecture.md#the-demo-build)): `ign_players` prints a line for the match and one per player, by userid (never a name): health, armor, frags, deaths, weapon, clip and reserve, position, view angles, ground speed, whether a reload runs. `ign_say` puts a line in every player's chat area. Only the server's own console can run them; the release build never does |

---

## The pack manifest

`ignition-module/gateway/src/main/resources/pack-manifest.txt` tells the gateway which game files go
into which pack. It holds file names only, no game data. It's generated from what the engine itself
opened for each of the 125 maps of the 25th anniversary data:

1. `spike/browser-client/analyze-maps.sh` starts each map in a fresh headless Chrome page against the
   test site and records the files opened (`loader.js`).
2. `spike/browser-client/plan-packs.py <Half-Life dir> runs --late-wads` plans the packs: core, voices
   (the spoken lines), the big texture WADs, one pack per map in campaign order with each model's
   companion files (`NAMEnn.mdl`, `NAMEt.mdl`), music, rest. It also lists the packs each map
   needs before it starts (`runs/needs.json`): the packs of the files it opened, the WADs holding
   the textures its map file doesn't embed, and for a saved game those of the maps linked to it.
3. `scripts/lib/make-pack-manifest.py runs/packs.json <manifest> "<source>"` writes the manifest
   (`pack`, `map`, `needs` and `saveneeds` lines).

The manifest covers `valve/` only. When the gateway's data also has `valve_hd/` (the HD models),
`PackBuilder` puts all of it into one more pack, `hd`, with paths relative to `valve_hd/`. That
pack is listed apart in `index.json` (`optional`), never in the download order or a map's needs,
and the data's fingerprint covers `valve_hd/` too. `files.json` beside the index lists each pack's
files (about 120 KB, sent gzipped: 21 KB). A match's page reads it, then asks for single files out
of a pack with `NAME.pk3?entry=PATH` (patch 13).

---

## The module

```
bash scripts/build-client.sh                 # client/build/web, client/build/gamecode
bash scripts/build-server.sh                 # server/build (the multiplayer server's modules)
cd ignition-module && mvn -o clean package   # gateway/target/gateway.jar (client inside)
pwsh ignition-module/package-halflife-modl.ps1 -NoSign   # ignition-module/build/*.modl
```

Both packaging scripts refuse a jar whose browser client isn't exactly `client/build/web`, whose
multiplayer server isn't exactly `server/build/*.so`, or whose game code list doesn't match
`build/gamecode/` (`scripts/lib/check-jar-client.py`).
Without `clean`, Maven keeps files a build no longer makes, and a jar built before the server has
none, so its first match would fail. A release is built from a clean checkout (`git status`
empty).

`package-halflife-modl.sh` does the same where `zip` exists (Git Bash has none). Without
`-NoSign`, the package is also signed when `ignition-module/signing/halflife-signing.p12` exists.
That keystore is created once with `new-signing-cert`, and is gitignored. The password comes from
`HALFLIFE_SIGNING_PASSWORD`, else `halflife-signing.password` next to the keystore (also
gitignored), else a prompt. `package-release` puts the certificate's SHA-256 fingerprint in the
release notes.

`-Target 2027` (`--target 2027` in bash) writes the package for Ignition 2027.x, and `-Target all`
writes both in one run, asking for the signing password just once. `-All` / `--all` builds
everything the port makes: both targets, release and demo. `-Demo` / `--demo` writes the demo
modules alone (below). Each run ends with a short list of the files it wrote.

### The demo build

The demo module ([Deployment](deployment.md#the-demo)) is the release plus a few classes and a
script, built by a Maven profile into a folder of its own:

```
cd ignition-module
mvn -o -Pdemo clean package   # gateway/target-demo/gateway.jar
mvn -o clean package          # gateway/target/gateway.jar, the release, untouched by the demo
```

The profile adds `gateway/src/demo/java` (`DemoExtension`, `DemoFeatured`, `DemoDrive`,
`DemoPlant`, `DemoLink`) and `gateway/src/demo/resources` (the play page's demo script) to what the
release compiles. The release finds the demo by class name at start (`Extension.load()`), and a
release jar has no such class, so nothing of the demo runs there. `scripts/lib/check-jar-demo.py`
makes sure of it: the packaging scripts fail when a release jar holds any class or file from
`src/demo`, or a demo jar lacks one. The showcase module keeps the release's module id, so
installing one replaces the other, and is named "Ignition Half-Life Showcase".

The demo's Perspective project is files in `demo/project/HalfLifeShowcase/`, written by
`python demo/make-project.py` (views, page config, session properties, a stylesheet, one gateway
tag change script, in Ignition 8.3's file-based project format). Edit the generator, not its
output, and run it again; `setup-ignition-container --demo` copies the folder onto the gateway.
`spike/demo/walk.sh` walks the demo headless in a two-player deathmatch and captures each step.

`scripts/lib/collect-licenses.py` refreshes the license texts in the module from the vendor trees,
and the game code's in `gamecode/licenses/`; rerun it when a pinned version changes.

### The game code

Half-Life's game code isn't in the module: Valve's Half Life 1 SDK License isn't compatible with the
GPL, so it isn't released at all. Whoever installs the module builds it from this source, with the
steps above, and copies `build/gamecode/` to the gateway. `scripts/lib/game-code.py` assembles it at
the end of both build scripts, once both builds are there:

| Output | What |
|---|---|
| `build/gamecode/` | `hl_emscripten_wasm32.wasm`, `client_emscripten_wasm32.wasm` and `hl.so`, with `gamecode/README.txt` (its version filled in) and `gamecode/licenses/`. What goes in a gateway's `user-lib/halflife/gamecode/`, test gateways' included |
| `build/gamecode.properties` | Each library's size and SHA-256, and `source=`, a SHA-256 over what decides the game code (`engine/patches/`, `server/wasi/`, `get-toolchain.sh`, both build scripts, `engine-patches.sh` and `wasm-imports.py`, with LF line ends). Maven packs it into `gateway.jar`, and `build/gamecode/` gets a copy. The module uses installed game code that matches it, or that carries a copy with the same source hash and matches that (`GameCode`) |

The game code goes with the engine it was built with: the engine's export list is made from what the
game code imports. Rebuild both, then the jar. Two machines' builds of the same source differ in
their bytes, which is why the source hash exists: a release module accepts game code built from its
own version's source.

---

## Tests and tools

| Tool | What |
|---|---|
| `spike/browser-client/tools/HlCheck.java` | Drives headless Chrome through steps: wait, screenshot, type, keys, network and CPU throttling, recordings (WebM with sound), console capture, another page in the same profile, clearing the site's stored data and the HTTP cache, a real click on an element (`clickon:SELECTOR`, a user gesture). `HL_CHROME_ARGS` adds Chrome switches, such as `--use-adapter-luid=0,LOW` for another GPU |
| `spike/browser-client/tools/FfCheck.java` | The same for Firefox over WebDriver BiDi (no network throttling there): wait, page, eval, console command, keys, screenshot, console capture |
| `spike/browser-client/serve.py` | Stand-in gateway: the test site and a store |
| `spike/browser-client/build-asyncify-baseline.sh` | The first browser build (with ASYNCIFY), for comparisons |
| `scripts/lib/ResizeImage.java` | Scales the emblem |
| `spike/players-test.sh` | Sign-ins, anonymous games and the store's refusals, over HTTP against a test gateway |
| `spike/game-tags/check-match-events.sh` | The match log's lines in, each player's stats file out, without a gateway (`MatchEventsCheck.java`, against the built classes): kills both ways, suicides, a teamplay team kill, a userid that never connected, a forged chat line, a second map |
| `spike/game-tags/stats-match.sh` | A real deathmatch with two signed-in headless Chromes: the `[GameHalfLife]` tags and their alarms polled every 2 s, then the players' stats files, the start page's stats line and the leaderboard. Needs the tag check helper (`spike/game-tags/package.sh`, a test-only module that reads the provider through the gateway's tag manager) and the test gateway's entity tools on, since headless players never find each other on a map |
| `spike/game-tags/shots.sh` | Screenshots of the stats line, the leaderboard and Admin Settings' Game Events as Tags, at 1920 and 1280 wide |
| `spike/browser-client/match-items-test.sh` | A match in headless Chrome: the Join card, no Quick Save, a hidden tab's frames and sound, the watchdog's reconnect |
| `spike/browser-client/hd-match-test.sh` | Two fresh browsers in one match, one with the HD models and one without: their models, client state, the files the server named that they lacked and fetched, and the files the server sent (none). `HL_NET` throttles their links |
| `spike/browser-client/hd-perf-test.sh` | The HD models' cost: a crowd of scientists and guards in c1a0 with each setting, frames a second (also with the CPU throttled 4x) and the engine's memory |
| `spike/browser-client/hd-scenes.txt` | A `Showcase` script: the same scenes in c1a0 and c1a1 with each setting, for side-by-side stills |
| `spike/browser-client/tools/AddressLimitsCheck.java` | The per-address limits, as a script would meet them: made-up browser ids from one address host, ask for tickets and join, until each limit turns them away |
| `spike/proxy/proxytest.py` | The module behind a real nginx in Docker (setup in its header): six ways of setting nginx's Host and X-Forwarded-Host, each with the proxy in Trusted Proxies and not. The address the gateway sees per client, forged X-Forwarded-For and X-Forwarded-Host, same-origin POSTs, the WebSocket, then the lockouts and hosted matches per client |
| `spike/proxy/browser-runs.sh` | `game-flows-test.sh` and `hd-match-test.sh` through that nginx, for each of the six |
| `ignition-module/gateway` `ProxiesTest` | Unit test, run by every Maven build: the player's address and the same-origin check, with and without trusted proxies |
| `spike/browser-client/load-test.sh` | N headless browsers in one match, moving, turning and firing; the server's frames, CPU, garbage and the JVM's collections every 10 s; `HL_LAG` (internet-like links, the play page's `lag=`), `HL_DIRECT`, `HL_CMDS` |
| `spike/browser-client/tools/BridgeCheck.java` | A match's WebSocket without a browser: the server answers a query |
| `spike/browser-client/tools/Showcase.java` | The README's screenshots and clip, from a script of steps: see [Screenshots and the gameplay clip](#screenshots-and-the-gameplay-clip) |
| `spike/tools/render-mermaid.py` | Renders the docs' Mermaid diagrams with Mermaid 11 in headless Chrome (a local copy of `mermaid.min.js`): each diagram's result and a screenshot of them all |
| `ignition-module/server` `MatchSoak`, `WarmUp` | Matches without the gateway: a soak of several, and the warm-up on its own (`java ... com.halflife.server.WarmUp MODULES GAMEDATA WORKDIR`) |

---

## Screenshots and the gameplay clip

`spike/browser-client/tools/Showcase.java` makes the README's screenshots and clip, and needs only
the JDK. It drives headless Chrome on the machine's GPU through a script of steps against a
gateway, and records the game's canvas with its sound. For the sound, it taps every audio node the
page connects to the speakers, set up before the page's own scripts run. Then it joins the
recordings into one clip. `spike/browser-client/showcase-scenes.txt` is the script that made the
release's media, against the test gateway, in about 4 minutes:

```bash
java spike/browser-client/tools/Showcase.java "C:/Program Files/Google/Chrome/Application/chrome.exe" \
  spike/browser-client/showcase-scenes.txt media/showcase spike/browser-client/runs/showcase-profile
#  the profile keeps the game data between runs
```

A script is one step a line: `page URL` (the gateway's start page first), `start MAP [SKILL]` (a new
single-player game, as **[Start Game]**), `host MAP [NAME]` (a match; it ends the browser's last
one first, as a host may run one) and `join MATCH [NAME]`,
`waitload`, `cmd TEXT` (console text), `cheats` (`sv_cheats` and the engine's entity tools), `at X Y
Z YAW PITCH` (move the player there and turn the view), `look YAW PITCH`, `ahead CLASS DIST [SIDE]
[UP]` (`ent_create` ahead of the view, facing it), `hold KEY MS`, `down`/`up KEY`, `turn DEG MS`,
`sleep MS`, `shot FILE [page]` (the canvas, or the whole page), `rec start`/`rec stop FILE`, `js
EXPRESSION`, `mark` then `count LABEL REGEX`, and `cut FILE CLIP=CAPTION; ...` (the recordings
joined, each faded in and out with a caption). The class comment has the details.

The release's media are the start page and seven scenes, each as the player sees it (the play bar
above the game, 1920x1115). The scenes are the tram ride's robot over the acid pit, a zombie after
the accident (Unforeseen Consequences), Anomalous Materials, a fight with houndeyes in Questionable
Ethics, Xen, Gonarch's Lair and a deathmatch on crossfire. A 30-second clip (1920x1080 at 8 Mbit/s,
WebM with sound) shows four of them. `spike/tools/bsp-entities.py` lists a map's entities, for
finding camera spots.

What it took:

- The engine's console text reaches the page only with its console enabled, so the play page
  opens with `dev=1` (`-dev`). Once the level is in, `developer 0; con_notifytime 0` keeps
  developer messages and the console's notify lines off the picture, and `viewpos` still prints.
  Matches open without it, since with its console enabled the engine shows the console while it
  connects to a server. `waitload` waits for the engine's own word that it's in the game (patch
  11's client state).
- `ahead` (`ent_create`) makes only monsters the map already has: the others' models aren't
  loaded (grunts in Questionable Ethics came to nothing; its houndeyes did).
- Positions are `viewpos`'s (the eye: 28 units over the player's origin, 64 over the feet); `at`
  moves the player with `ent_fire 1 set origin` (entity 1 is the player in single-player).
- It records WebM (VP9 and Opus) with Chrome's hardware video encoder off
  (`--disable-accelerated-video-encode`). With it on, the GPU process failed as the recorder
  started, and the file was empty.
- `cut` plays the clips in a page of its own, served from the output folder on a local port. Its
  videos must be in the page, since Chrome decodes only the sound of one outside it. Its canvas is
  a software one (`willReadFrequently`). Each clip is seeked to its end first, because a
  recorder's WebM has no duration. The sound is at 75%, as the game's peaks go over full scale.
- The media show Valve's game content, so they stay out of the repository (`media/showcase/` is
  gitignored) and go up as GitHub attachments.

---

## Releases

Releases are GitHub Releases on a version tag (`vX.Y.Z`); binaries never go into Git.

1. Bump the version in `ignition-module/module.xml`, the poms and `GatewayHook`'s fallback.
2. Build the client and the server, then `mvn -o clean package`, and package both targets, signed:
   `package-halflife-modl.ps1` and `package-halflife-modl.ps1 -Target 2027`.
3. Run the version test on every Ignition version (`scripts/test-ignition-versions --signed`) and
   update the README's Compatibility table.
4. Commit, and tag `vX.Y.Z`.
5. `scripts/package-release.sh` (or `.ps1`) gathers `release/vX.Y.Z/` (gitignored), in about a
   minute:
   - the signed modules;
   - the setup zip: `docs/install.md` as `INSTALL.md`, `LICENSE`, `LICENSE-EXCEPTION`,
     `CREDITS.md` and the game-data import scripts;
   - the source zip: this repository at the tag, and Xash3D FWGS and hlsdk-portable with their
     submodules at their pins, with `SOURCES.md` (the game code's source is there too, as source:
     its binaries are never released). Their symbolic links (147, in mbedtls's
     examples) are listed in `SYMLINKS.txt` instead, as tar on Windows can't make them. Xash3D
     FWGS's prebuilt sanitizer libraries, documentation screenshots and PS Vita start screen,
     which no build uses, are left out (`SRC_EXCLUDE`);
   - `SHA256SUMS.txt` and draft release notes.

   Without `--publish` it only warns about what would stop a release: uncommitted changes, no tag
   at HEAD, or unsigned modules.
6. `scripts/package-release.sh --publish` makes a draft release with those files. It needs the
   GitHub CLI, signed in, and the tag pushed. Write What's new on the draft, then publish it.
   Versions below 1.0.0 are marked pre-releases (`--prerelease` marks any). `--repo OWNER/NAME`
   names the repository when there's no `origin` remote.

There's no CI. The build needs the signing key, the game data for its tests, and the Emscripten
and wasi-sdk toolchains, and all of those stay on the build machine.
