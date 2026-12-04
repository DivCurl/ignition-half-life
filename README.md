# Half-Life for Ignition Perspective

Half-Life, served from an Inductive Automation Ignition gateway. The game runs in each player's
browser, on their own GPU. The gateway serves the game and its data, keeps everyone's saves, and
runs the servers for multiplayer matches.

The engine is [Xash3D FWGS](https://github.com/FWGS/xash3d-fwgs), an open-source rebuild of the
GoldSrc engine, with Half-Life's game code from
[hlsdk-portable](https://github.com/FWGS/hlsdk-portable). Both are compiled to WebAssembly with
Emscripten. The game code is under Valve's Half Life 1 SDK License, not the GPL, so it isn't in
the module and isn't released: you build it from the source, and the two only meet on your
gateway (see [License](#license)). For multiplayer, the
same engine's dedicated server runs inside the gateway's JVM on
[Chicory](https://github.com/dylibso/chicory), a pure-Java WebAssembly runtime, so there's no
native code on the gateway.

After [DOOM](https://github.com/DivCurl/ignition-doom), [Quake](https://github.com/DivCurl/ignition-quake)
and [Quake II](https://github.com/DivCurl/ignition-quake2), Half-Life was next in line. The whole
thing, from the tram ride into Black Mesa to the Lambda Complex and beyond, in a browser tab next to
the plant's screens. A resonance cascade in the control room, minus the incident report. Here's to
Valve's 1998 team, and to Uncle Mike and the FWGS developers who rebuilt the engine and keep it
running.

Provided as-is. Please read the [Disclaimer](#disclaimer) before installing.

---

## Contents

- [Features](#features) · [Roadmap](#roadmap) · [Quick Start](#quick-start) ·
  [Compatibility](#compatibility)
- [Documentation](#documentation): [Install](docs/install.md) · [Building](docs/building.md) ·
  [Deployment](docs/deployment.md) · [Architecture](docs/architecture.md) ·
  [Roadmap](docs/roadmap.md)
- [References](#references) · [Disclaimer](#disclaimer) · [License](#license) · [Credits](#credits)

---

## Features

- **Half-Life in your browser.** The whole campaign and the Hazard Course, with the game's own
  menus, sound and music, drawn with WebGL at the window's full size.
- **Quick first start.** The first visit downloads about 22 MB and you're playing in about 11
  seconds on a 20 Mbit/s link. The rest arrives in the background, and the browser keeps it for
  next time.
- **Chapter select.** Start any chapter. Tick Start with Full Health, Armor and Weapons for the
  HEV suit charged up and every weapon with full ammo, as the chapter begins.
- **HD models, or the originals.** Gearbox's High Definition pack from Blue Shift, the one a Steam
  install comes with: new scientists, guards, monsters and weapons. HD by default, Original if
  you prefer, and HD and Original players share matches just fine.
- **Never stuck on missing data.** If a level change needs data that hasn't arrived yet, the game
  pauses, shows the download, and carries on.
- **Your saves, kept on the gateway.** Play anonymously, or sign in with a name and password to
  keep your saves and pick them up from any browser. The Saves card shows each one with a
  screenshot.
- **Multiplayer.** Deathmatch on the game's deathmatch maps. Host from the start page; friends join
  from the Matches list or a shared link. Everything goes through the gateway's own web port, so
  there's nothing else to open.
- **Stats and tags.** Signed-in players keep their match stats, and the admin can turn match events
  into Ignition tags for alarms and break-room screens.
- **A demo build.** A separate module where a deathmatch runs a make-believe plant on a Perspective
  dashboard, alarms and all ([The demo](docs/deployment.md#the-demo)). Not published.
- **Light on the gateway.** Single player runs entirely in the browser; the gateway just serves
  files and keeps saves. A match with six players takes about a seventh of a core.
- **The dashboard stays put.** Each game opens in a tab of its own, and the start page stays open.
- **Admin controls.** A master password, an optional play password, storage limits and how long
  saves are kept. The start page shows who's playing and how smoothly.
- **Bring your own data.** The `valve` folder of your Half-Life install, and `valve_hd` for the HD
  models. `scripts/import-game-data` puts them where they go. No game data is included, and you
  build the game code yourself, from the source.

## Roadmap

Everything up to multiplayer was 1.0.0. 1.1.0 adds HD models, match stats and tags. 1.1.1 moves
the game code out of the module: you build it from the source (see [License](#license)). What's left
is a list of ideas. Details in [docs/roadmap.md](docs/roadmap.md).

---

## Quick Start

Installing a release download? Follow [docs/install.md](docs/install.md); you'll still build the
game code from the source, as it isn't released. To build everything from source:

1. **Get the toolchain**: `scripts/get-toolchain.sh`, plus `--wasi` for the multiplayer server. See
   [Toolchain](docs/building.md#toolchain).
2. **Import your game data**: `scripts\import-game-data.ps1` (or `.sh`) with your Half-Life folder.
3. **Build**: `scripts/build-client.sh`, `scripts/build-server.sh`, `mvn clean package` in
   `ignition-module/`, then the packaging script. See [The module](docs/building.md#the-module).
4. **Install and play**: install the `.modl` (the `-ign2027` one for Ignition 2027), copy
   `assets/halflife-data/valve` to `<gateway>/user-lib/halflife/valve` and the build's
   `build/gamecode` to `<gateway>/user-lib/halflife/gamecode`, and open
   `http://<gateway>:8088/system/halflife`. See [Installing](docs/deployment.md#installing).

Rather not touch a real gateway? `scripts/setup-ignition-container.sh halflife-test` builds a
throwaway one in Docker with the module, the game code and your data. See
[Test gateway in Docker](docs/deployment.md#test-gateway-in-docker).

On Windows, the build scripts run in Git Bash (it comes with Git for Windows); the rest have
PowerShell versions.

---

## Compatibility

### Ignition versions

| Gateway | Status | Notes |
|---|---|---|
| Ignition 8.3.0 (Docker, Java 17) | Tested | 1.1.1 (unsigned build): a new game and a deathmatch |
| Ignition 8.3.1 (Docker, Java 17) | Tested | The development gateway: also played and load-tested |
| Ignition 8.3.10 (Docker, Java 17) | Tested | 1.1.1 (unsigned build): a new game and a deathmatch |
| Ignition 8.3.11-rc1 (Docker, Java 17) | Tested | 1.1.1 (unsigned build): a new game and a deathmatch |
| Ignition 2027.2.0-beta2 (Docker, Java 25) | Tested | The `-ign2027` build |

`scripts/test-ignition-versions` runs the version test on any version; see
[Testing Ignition versions](docs/deployment.md#testing-ignition-versions). Windows and macOS
gateways are untested.

### Browsers

| Browser | Status | Notes |
|---|---|---|
| Chrome | Tested | Single player and multiplayer, with a GPU and without |
| Edge | Tested | Single player and multiplayer |
| Firefox | Tested | Single player and multiplayer |
| Safari | Untested | No Mac here |

The game needs WebGL and WebAssembly.

**Windows HDR displays:** with HDR on, Windows shows browser content with brighter dark tones, so
the game looks washed out. Turn HDR off while playing (Win+Alt+B), or install a
[profile](https://github.com/ledoge/win11hdr-srgb-to-gamma2.2-icm) that keeps the usual gamma 2.2 for SDR content.

### Game data

| Data | Status | Notes |
|---|---|---|
| Half-Life, 25th anniversary release (Steam) | Tested | With its `valve_hd` (the HD models) |
| Older releases, mods | Untested | |

---

## Documentation

| Document | What's in it |
|---|---|
| [Install](docs/install.md) | Installing a release download |
| [Deployment](docs/deployment.md) | Running it on a gateway: game data, settings, multiplayer, files, testing |
| [Building](docs/building.md) | Building from source, and what's changed in the upstream code |
| [Architecture](docs/architecture.md) | How the pieces fit, and why the game runs in the browser |
| [Roadmap](docs/roadmap.md) | What's done, what's next |

---

## References

- [Xash3D FWGS](https://github.com/FWGS/xash3d-fwgs) · [hlsdk-portable](https://github.com/FWGS/hlsdk-portable) ·
  [mainui_cpp](https://github.com/FWGS/mainui_cpp): the engine, the game code and the menu
- [Emscripten](https://emscripten.org): the browser build's compiler
- [wasi-sdk](https://github.com/WebAssembly/wasi-sdk) and [Chicory](https://github.com/dylibso/chicory):
  the multiplayer server's toolchain and runtime
- [Ignition SDK documentation](https://www.sdk-docs.inductiveautomation.com/)

---

## Disclaimer

Ignition Half-Life is a hobby project, provided "as is", without warranty of any kind, as set out
in sections 15 and 16 of the GNU GPL. Its match servers run inside the gateway's own Java process
and share its CPU and memory with everything else the gateway does. Use it at your own risk, and
not on a gateway that runs production processes or safety systems. The author isn't liable for
downtime, data loss or any other damage arising from its use.

---

## License

GNU General Public License, version 3 or later ([LICENSE](LICENSE)), with an additional permission
to combine this project's code with the Half-Life game libraries built from the Half-Life 1 SDK
([LICENSE-EXCEPTION](LICENSE-EXCEPTION)). Each component's license: [CREDITS.md](CREDITS.md), and
the module's `/system/halflife/licenses` page.

**You build the game code yourself.** Half-Life's game code (hlsdk-portable) is under Valve's
Half Life 1 SDK License, not the GPL. Valve has stated that the Half-Life 1 SDK and the GPL'd Quake
source release, which the engine descends from, aren't compatible in terms of licensing
([Valve's notice](https://github.com/github/dmca/blob/master/2025/10/2025-10-17-valve.md)). So the
game code isn't released: each gateway's admin builds it from this source
([Install](docs/install.md#3-build-the-game-code)), and it carries its own license texts. The two
only meet where they run: on the gateway of the person who builds and installs both, and in its
players' browsers.

The module carries the engine and the menu (GPL), this project's own code, and the permissively
licensed libraries they're built with. The engine and the menu aren't all their authors' own,
though: some of their headers, and the engine's studio model code, come from Valve's Half-Life SDK
and carry Valve's non-commercial notice. CREDITS has the details.

**Personal, non-commercial use only.** This project is for personal use, and it won't be released
for commercial use. Valve's license lets the game code be used and shared only for free, as a
non-commercial enhancement to Valve's products, and the SDK parts in the engine and menu carry the
same terms. Don't sell it, charge for installing it, or bundle
it into paid work, and don't pass the game code on: whoever wants it builds their own. You need
your own copy of Half-Life: its game data isn't included, and each gateway uses its owner's copy.
If Valve asks, this project comes down.

Personal use means your own gateway, not your employer's or a customer's, on a private network,
not open to the internet, and no demos to clients. The gateway sends the engine and the game code
to each player's browser, so its admin is passing both on to their players. Do that only among your
own players, and at your own responsibility.

Half-Life's game data isn't covered by the GPL and isn't included: each gateway uses its owner's
copy. This project isn't affiliated with or endorsed by Inductive Automation, Valve or the FWGS
project. "Ignition" is a trademark of Inductive Automation, Inc. "Half-Life" is a trademark of
Valve Corporation. The emblem on the pages is a crowbar drawn for this project, not Valve's artwork.

**Rights holders:** if something here concerns you, contact DivCurl through GitHub
([github.com/DivCurl](https://github.com/DivCurl)) and it'll be dealt with promptly, taken down
first and discussed after.

---

## Credits

See [CREDITS.md](CREDITS.md) for third-party licenses and attribution.

**Development**: Mike Dillmann ([DivCurl](https://github.com/DivCurl))
