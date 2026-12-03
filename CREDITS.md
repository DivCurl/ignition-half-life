# Credits

[← Back to the README](README.md)

Every component built into the module or into its game code, with its license. The module's
license texts are served at `/system/halflife/licenses`; the game code's are in its `licenses/`
folder (`gamecode/licenses/` here), and that page lists them too once the game code is installed.

- [This project](#this-project)
- [In the module](#in-the-module)
- [In the game code](#in-the-game-code)
- [Tools](#tools)
- [Artwork](#artwork)
- [Game data](#game-data)

---

## This project

Ignition Half-Life, by Mike Dillmann (DivCurl): GNU General Public License, version 3 or later
([LICENSE](LICENSE)), with an additional permission (GPLv3 section 7,
[LICENSE-EXCEPTION](LICENSE-EXCEPTION)) to link or combine it with the Half-Life game libraries
built from the Half-Life 1 SDK (hlsdk-portable), as in AMX Mod X's and FWGS cs16-client's
exceptions; the GPL applies in all respects to everything else. The permission covers the gateway
module (but the Chicory classes it carries changed, which keep Chicory's license), the pages and
their scripts, the multiplayer server's platform layer (`server/wasi/`), the scripts in
`scripts/`, and the author's own changes in the engine patches (`engine/patches/`). The
third-party code the patches change keeps its own license (below).

---

## In the module

The browser client's engine and menu, and the multiplayer server's engine, which the gateway runs.
The game code isn't in the module (see the next section):

| Component | What | License |
|---|---|---|
| [Xash3D FWGS](https://github.com/FWGS/xash3d-fwgs) | The engine: the browser client's, and the multiplayer server's dedicated server (pinned commit, our patches) | GPL v3 or later. 33 of its headers (in `common/`, `engine/` and `pm_shared/`, declarations only) come from Valve's Half-Life SDK and carry Valve's notice, and its studio model code (`ref/gl/gl_studio.c`, `ref/soft/r_studio.c`, `engine/common/mod_studio.c`, parts of `ref/gl/gl_alias.c`) is adapted from the SDK's `StudioModelRenderer.cpp` |
| [mainui_cpp](https://github.com/FWGS/mainui_cpp) | The game's menu (parts are id Software's code) | GPL v3 or later (its files are GPL v2 or v3, or later). 11 headers in its `sdk_includes/` come from Valve's SDK and carry Valve's notice |
| [MiniUTL](https://github.com/FWGS/MiniUTL) | Utility templates (containers, strings) in the menu | BSD 3-Clause |
| [Opus](https://opus-codec.org), [Ogg](https://xiph.org/ogg/), [Vorbis](https://xiph.org/vorbis/), [opusfile](https://github.com/xiph/opusfile) | Audio codecs in the engine | BSD 3-Clause |
| [mpg123](https://mpg123.org) | MP3 decoding (the music) | GNU LGPL 2.1 |
| [bzip2](https://sourceware.org/bzip2/) | Compression in the engine | bzip2 license (BSD-style) |
| [Mbed TLS](https://www.trustedfirmware.org/projects/mbed-tls/) | TLS in the engine | Apache License 2.0 |
| [stb_truetype](https://github.com/nothings/stb) | Font rendering in the menu | MIT or public domain |
| [miniz](https://github.com/richgel999/miniz) | Zip reading (both builds) | MIT; its original parts also public domain |
| library_suffix | A build helper (both builds) | Public domain (Unlicense) |
| [MultiEmulator](https://github.com/FWGS/MultiEmulator) | In the engine's protocol code | MIT |
| ipv6text, from Valve's [GameNetworkingSockets](https://github.com/ValveSoftware/GameNetworkingSockets) | IPv6 address text in the engine (both builds) | BSD 3-Clause |
| [whereami](https://github.com/gpakosz/whereami) | The engine's own path | MIT or WTFPL v2 |
| [SDL 2](https://libsdl.org) | Emscripten's port: window, input, sound | zlib |
| [Emscripten](https://emscripten.org) | Toolchain and the JavaScript runtime | MIT / University of Illinois |
| [musl](https://musl.libc.org) | Emscripten's C library | MIT |
| [LLVM libc++, libc++abi, compiler-rt](https://llvm.org) | The C++ and compiler runtime in the client's modules and the multiplayer server's | Apache License 2.0 with LLVM Exceptions |
| [Chicory](https://github.com/dylibso/chicory) | The WebAssembly runtime the multiplayer server runs on in the gateway (three classes changed, see the files) | Apache License 2.0 |
| [ASM](https://asm.ow2.io) 9.9.1 | The bytecode library Chicory's compiler uses, inside gateway.jar (relocated to `com.halflife.shaded.asm`) | BSD 3-Clause |
| [wasi-libc](https://github.com/WebAssembly/wasi-libc) (wasi-sdk 34) | The multiplayer server's C library | MIT (one of three); parts BSD 2-/3-Clause, CC0 |

Valve's notice limits those SDK parts to non-commercial enhancements to Valve's products, so this
project is for personal, non-commercial use only. The notice and the list of files are in the
module's `xash3d-fwgs.txt` and `mainui.txt`.

The versions are the ones `scripts/get-toolchain.sh` pins (Xash3D FWGS `5d406526`,
hlsdk-portable `b5624906`, Emscripten 7.0.1) with the submodules those commits name.

---

## In the game code

Half-Life's game code, built from this source (`build/gamecode/`) and installed in
`user-lib/halflife/gamecode/`. It isn't released. It's kept out of the module because Valve's Half Life 1 SDK License isn't compatible with the GPL
(the README's [License](README.md#license) section):

| Component | What | License |
|---|---|---|
| [hlsdk-portable](https://github.com/FWGS/hlsdk-portable) | Half-Life's game code: the browser's server and client libraries (`hl_emscripten_wasm32.wasm`, `client_emscripten_wasm32.wasm`) and the multiplayer server's `hl.so` | Valve's Half Life 1 SDK License (not the GPL): free use and sharing only, non-commercial |
| [freevgui](https://github.com/FWGS/freevgui) | The game's GUI library, inside the client library | BSD 3-Clause |
| strlcpy and strlcat, from [OpenBSD](https://www.openbsd.org) (hlsdk-portable's `external/openbsd/`) | String functions in the multiplayer server's game code | ISC |
| [LLVM libc++ and compiler-rt](https://llvm.org) | Compiled into the libraries | Apache License 2.0 with LLVM Exceptions |

Valve's SDK license asks every distribution to include its LICENSE file, with Valve's copyright
notice and its disclaimers. It goes with the game code, as `licenses/hlsdk-portable.txt`.

---

## Tools

Built with Emscripten (above), [wasi-sdk](https://github.com/WebAssembly/wasi-sdk) 34 (the multiplayer
server's modules), Maven and the Ignition SDK; tested with Docker images of Ignition, and Chrome,
Edge and Firefox. None of these tools are shipped.

---

## Artwork

The emblem on the pages (`ignition-module/gateway/src/main/resources/static/halflife-emblem.png`
and `halflife-icon.png`) is a crowbar drawn for this project (its source is `media/emblem.svg`),
GNU GPL v3 or later like the rest of it. No Valve artwork is used on the pages.

---

## Game data

None is included. Each gateway uses its owner's copy of Half-Life; the module turns it into packs
for that gateway's browsers.
