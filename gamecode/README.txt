Ignition Half-Life @VERSION@: the game code
===========================================

This folder is Half-Life's game code for the Ignition Half-Life module, version @VERSION@, built
from the project's source: the game's server and client libraries (hlsdk-portable) that run in
each player's browser, and the server library that runs the multiplayer matches on the gateway.

Why it's separate
-----------------

The module is free software under the GNU GPL. The game code is built from Valve's Half-Life 1
SDK, under Valve's Half Life 1 SDK License, which isn't compatible with the GPL, so the two aren't
shipped together, and the game code isn't released at all: you build it from the source yourself.
The two are combined only where they run: on your gateway, and in your players' browsers, which
get the engine from the module and the game code from this folder.

Installing
----------

1. Install the module and copy your game data first (docs/install.md).
2. Copy this folder to the gateway's user-lib/halflife/gamecode/ (on Linux, chown it to the
   gateway's user).
3. The start page shows "Game Data: Ready" within a minute. Until the files are in place it says
   "No game code".

Build the game code from the same version as the module. The module accepts the files it was
built with, or files built from the same source (gamecode.properties here records which), and
won't use another version's. After upgrading the module, build the new version's game code and
copy it over the old one.

Terms
-----

Personal, non-commercial use only. Valve's license lets this code be used and shared only for free
("restricted to non-commercial enhancements to products from Valve LLC"): don't sell it, charge for
installing it, or bundle it into paid work. Don't pass it on: whoever wants it builds their own.
You need your own copy of Half-Life: the game's data isn't included, and each gateway uses its
owner's copy.

Personal use means: your own gateway, not your employer's or a customer's; on a private network,
not open to the internet; no demos to clients. The gateway sends the engine and this code to each
player's browser, so whoever runs it is passing both on to their players: do that only among your
own players, and at your own responsibility.

This project isn't affiliated with or endorsed by Valve. "Half-Life" is a trademark of Valve
Corporation.

Licenses and source
-------------------

licenses/ holds the license of each part: hlsdk-portable (Valve's Half Life 1 SDK License, not the
GPL), freevgui (BSD 3-Clause, inside the client library) and the libraries built into them. The
source is hlsdk-portable's tree at the commit scripts/get-toolchain.sh pins, with the project's
changes in engine/patches/.
