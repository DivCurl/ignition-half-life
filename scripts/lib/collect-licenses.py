# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
"""Collect the license texts of everything the browser client and the multiplayer server are built
from (vendor/ trees at their pinned versions) into ignition-module/gateway/src/main/resources/licenses/, served by the module at
/system/halflife/licenses. The game code's texts (hlsdk-portable, freevgui and what's built into
them) go to gamecode/licenses/ instead, into the game code (scripts/lib/game-code.py): the
module doesn't carry the game code. Run after scripts/get-toolchain.sh; rerun when a pinned version
changes.

Usage: python -I scripts/lib/collect-licenses.py
"""
import glob, os, re

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
V = os.path.join(ROOT, "vendor")
OUT = os.path.join(ROOT, "ignition-module", "gateway", "src", "main", "resources", "licenses")
GAME_OUT = os.path.join(ROOT, "gamecode", "licenses")
FWGS = os.path.join(V, "xash3d-fwgs-src")
T = os.path.join(FWGS, "3rdparty")
EM = os.path.join(V, "emsdk", "upstream", "emscripten")


def read(*p):
    return open(os.path.join(*p), encoding="utf-8", errors="replace").read().strip() + "\n"


def write(name, text, game=False):
    out = GAME_OUT if game else OUT
    os.makedirs(out, exist_ok=True)
    open(os.path.join(out, name), "w", encoding="utf-8", newline="\n").write(text)
    print(f"{'gamecode/licenses/' if game else ''}{name}: {len(text)} chars")


def gpl2():
    """GPL v2's text, from mbedtls's dual-license file (mainui_cpp ships none)."""
    t = read(T, "mbedtls", "mbedtls", "LICENSE")
    i = t.index("GNU GENERAL PUBLIC LICENSE")
    j = t.find("END OF TERMS AND CONDITIONS", i)
    return t[i:j + len("END OF TERMS AND CONDITIONS")] + "\n"


# Valve's notice, as the Half-Life SDK headers carry it (common/const.h's header, verbatim)
VALVE_NOTICE = re.search(r"Copyright \(c\) 1996-2002, Valve LLC\..*?without written permission from Valve LLC\.",
                         read(FWGS, "common", "const.h"), re.S).group(0)
VALVE_NOTICE = "\n".join(re.sub(r"^\*\s*", "", l).strip() for l in VALVE_NOTICE.split("\n"))


def valve_headers(base):
    """The headers under base that carry Valve's Half-Life SDK notice, as paths relative to base."""
    out = []
    for d, _, fs in os.walk(base):
        for f in fs:
            if f.endswith(".h") and "non-commercial enhancements" in open(os.path.join(d, f), encoding="utf-8", errors="replace").read():
                out.append(os.path.relpath(os.path.join(d, f), base).replace(os.sep, "/"))
    return sorted(out)


engine_valve = sorted(sub + "/" + h for sub in ("common", "engine", "pm_shared") for h in valve_headers(os.path.join(FWGS, sub)))
menu_valve = valve_headers(os.path.join(T, "mainui", "sdk_includes"))


def wrap(items, width=96):
    lines, cur = [], ""
    for it in items:
        add = (", " if cur else "") + it
        if len(cur) + len(add) > width:
            lines.append(cur + ",")
            cur = it
        else:
            cur += add
    return "\n".join(lines + [cur])


write("xash3d-fwgs.txt",
      "Xash3D FWGS (https://github.com/FWGS/xash3d-fwgs): the engine of the browser client, and of the\n"
      "multiplayer server on the gateway (its dedicated server, built for WASI).\n"
      "Copyright (C) 2007-2026 Uncle Mike and Xash3D FWGS contributors.\n\n"
      "Licensed under the GNU General Public License, version 3 or (at your option) any later\n"
      "version: the same text as this project's LICENSE (/system/halflife/licenses/LICENSE).\n"
      "Built from the pinned commit with this project's patches (engine/patches/).\n\n"
      "Valve material inside the engine. Not everything in it is the engine authors' own:\n\n"
      "- " + str(len(engine_valve)) + " of its headers come from Valve's Half-Life SDK and carry Valve's notice (below). They\n"
      "  hold declarations only (structures, types, constants, macros), no function bodies:\n"
      + "\n".join("  " + l for l in wrap(engine_valve).split("\n")) + "\n"
      "- Its studio model code (ref/gl/gl_studio.c, ref/soft/r_studio.c, engine/common/mod_studio.c,\n"
      "  and parts of ref/gl/gl_alias.c) is adapted from the SDK's cl_dll/StudioModelRenderer.cpp, Valve's comments\n"
      "  included. Those files carry the engine's GPL v3 headers.\n\n"
      "Valve's notice, as those headers carry it:\n\n" + VALVE_NOTICE + "\n\n"
      "Those parts are offered only as Valve's notice allows: free, for non-commercial use. This project\n"
      "as a whole is for personal, non-commercial use only.\n")
write("hlsdk-portable.txt",
      "hlsdk-portable (https://github.com/FWGS/hlsdk-portable): Half-Life's game code, built as separately\n"
      "loaded game modules: hl_emscripten_wasm32.wasm and client_emscripten_wasm32.wasm (the browser's)\n"
      "and hl.so (the multiplayer server's). It is not covered by the GPL.\n\n"
      + read(V, "hlsdk-portable-src", "LICENSE"), game=True)
write("freevgui.txt",
      "freevgui (https://github.com/FWGS/freevgui), inside hlsdk-portable's client module.\n\n"
      + read(V, "hlsdk-portable-src", "freevgui", "LICENSE"), game=True)
write("mainui.txt",
      "mainui_cpp (https://github.com/FWGS/mainui_cpp), the game's menu (libmenu.wasm). Its files are\n"
      "licensed under the GNU General Public License, some version 2 or (at your option) any later\n"
      "version, the rest version 3 or later (see the file headers; parts are id Software's code), so\n"
      "the menu as a whole is GPL version 3 or later: the same text as this project's LICENSE\n"
      "(/system/halflife/licenses/LICENSE). Inside it are MiniUTL (BSD 3-Clause) and stb_truetype (MIT\n"
      "or public domain), in third-party.txt, and " + str(len(menu_valve)) + " headers from Valve's Half-Life SDK\n"
      "(declarations only) that carry Valve's notice, quoted in xash3d-fwgs.txt:\n"
      + "\n".join("  " + l for l in wrap(["sdk_includes/" + h for h in menu_valve]).split("\n")) + "\n\n"
      "The text of GPL version 2, for the files under it:\n\n" + gpl2())
write("emscripten.txt", "Emscripten (https://emscripten.org), the browser client's toolchain and runtime.\n\n" + read(EM, "LICENSE"))
sdl = sorted(glob.glob(os.path.join(EM, "cache", "ports", "sdl2", "SDL-*", "LICENSE.txt")))[-1]
write("sdl2.txt", "SDL 2 (Emscripten's port, " + os.path.basename(os.path.dirname(sdl)) + ").\n\n" + read(sdl))
write("musl.txt", "musl libc, Emscripten's C library.\n\n" + read(EM, "system", "lib", "libc", "musl", "COPYRIGHT"))
# chicory.txt, asm.txt and wasi-libc.txt (the multiplayer server's runtime, its compiler's bytecode
# library and its C library) are kept by hand: none is in a vendor tree (Chicory and ASM come from
# Maven; wasi-sdk's release has no license texts)
write("llvm-runtime.txt",
      "LLVM's libc++, libc++abi and compiler-rt: the C++ and compiler runtime Emscripten compiles into the\n"
      "client's modules, and libc++ and libc++abi from wasi-sdk 34 in the multiplayer server's (Apache\n"
      "License 2.0 with LLVM Exceptions). libc++'s text; libc++abi's and compiler-rt's carry the same license.\n\n" + read(EM, "system", "lib", "libcxx", "LICENSE.TXT"))

parts = [
    ("Opus", ("opus", "opus", "COPYING")), ("Ogg", ("libogg", "libogg", "COPYING")),
    ("Vorbis", ("vorbis", "vorbis-src", "COPYING")), ("opusfile", ("opusfile", "opusfile", "COPYING")),
    ("bzip2", ("bzip2", "bzip2", "COPYING")), ("mpg123 (GNU Lesser General Public License 2.1)", ("mpg123", "mpg123", "COPYING")),
    ("Mbed TLS (Apache License 2.0; the file also holds GPL v2 as its alternative)", ("mbedtls", "mbedtls", "LICENSE")),
    ("MultiEmulator", ("MultiEmulator", "LICENSE")),
]
text = ("Libraries compiled into the engine and the menu (Xash3D FWGS's bundled dependencies, at the\n"
        "versions its pinned commit uses): all of them in the browser client's engine; miniz,\n"
        "library_suffix and ipv6text in the multiplayer server's too. MiniUTL and stb_truetype, in the\n"
        "menu.\n")
for title, p in parts:
    text += "\n" + "=" * 78 + "\n" + title + "\n" + "=" * 78 + "\n\n" + read(T, *p)
stb = read(T, "mainui", "font", "stb_truetype.h")
m = re.search(r"This software is available under 2 licenses.*?SOFTWARE\.\s*-{10,}.*?SOFTWARE\.", stb, re.S)
text += "\n" + "=" * 78 + "\nstb_truetype (in the menu; MIT or public domain)\n" + "=" * 78 + "\n\n" + (m.group(0) if m else "MIT License or public domain (unlicense).") + "\n"
text += "\n" + "=" * 78 + "\nMiniUTL (https://github.com/FWGS/MiniUTL, in the menu; BSD 3-Clause)\n" + "=" * 78 + "\n\n" + read(T, "mainui", "miniutl", "LICENSE")
# miniz.c carries two notices: the MIT License over the whole (RAD Game Tools, Valve and Rich
# Geldreich), and the public domain dedication of its original parts
miniz = read(T, "miniz", "miniz.c")
mit = re.search(r"Copyright 2013-2014 RAD Game Tools.*?THE SOFTWARE\.", miniz, re.S)
pd = re.search(r"This is free and unencumbered software.*?<http://unlicense.org/>", miniz, re.S)
if not mit or not pd:
    raise SystemExit("miniz.c: license blocks not found")
text += ("\n" + "=" * 78 + "\nminiz (MIT; its original parts also public domain)\n" + "=" * 78 + "\n\n"
         + re.sub(r"(?m)^ \* ?", "", mit.group(0)) + "\n\n" + re.sub(r"(?m)^  ", "", pd.group(0)) + "\n")
ls = read(T, "library_suffix", "src", "library_suffix.c")
m = re.search(r"This is free and unencumbered software.*?(?:<https?://unlicense.org/?>|\*/)", ls, re.S)
text += "\n" + "=" * 78 + "\nlibrary_suffix (public domain)\n" + "=" * 78 + "\n\n" + (m.group(0).rstrip("*/").strip() if m else "Public domain.") + "\n"
# Two files in the engine's own tree that carry no license file there: the texts as published
# upstream (GameNetworkingSockets' LICENSE; whereami's LICENSE.MIT)
text += "\n" + "=" * 78 + "\nipv6text (engine/common/ipv6text.c, from Valve's GameNetworkingSockets; BSD 3-Clause)\n" + "=" * 78 + "\n\n" + """\
Copyright (c) 2018, Valve Corporation
All rights reserved.

Redistribution and use in source and binary forms, with or without modification,
are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this
list of conditions and the following disclaimer.

2. Redistributions in binary form must reproduce the above copyright notice,
this list of conditions and the following disclaimer in the documentation and/or
other materials provided with the distribution.

3. Neither the name of the copyright holder nor the names of its contributors
may be used to endorse or promote products derived from this software without
specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR
ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
(INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON
ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
"""
text += "\n" + "=" * 78 + "\nwhereami (engine/common/whereami.c; MIT, or WTFPL v2)\n" + "=" * 78 + "\n\n" + """\
Copyright Gregory Pakosz

Permission is hereby granted, free of charge, to any person obtaining a copy of
this software and associated documentation files (the "Software"), to deal in
the Software without restriction, including without limitation the rights to
use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of
the Software, and to permit persons to whom the Software is furnished to do so,
subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER
IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN
CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
"""
# strlcpy and strlcat (hlsdk-portable's external/openbsd/, compiled into the server's hl.so): their
# own notice, from the file
sl = read(V, "hlsdk-portable-src", "external", "openbsd", "strlcpy.c")
m = re.search(r"Copyright \(c\).*?SOFTWARE\.", sl, re.S)
notice = re.sub(r"(?m)^ \* ?", "", m.group(0)) if m else "ISC License (Todd C. Miller)."
write("third-party.txt", text)
# The game code's own: strlcpy and strlcat in hl.so, and the C++ and compiler runtime compiled into
# its modules
write("third-party.txt",
      "Libraries built into the game code.\n"
      + "\n" + "=" * 78 + "\nstrlcpy and strlcat (hlsdk-portable's external/openbsd/, from OpenBSD, in hl.so; ISC)\n" + "=" * 78 + "\n\n" + notice + "\n"
      + "\n" + "=" * 78 + "\nLLVM's libc++ and compiler-rt (compiled into the modules; Apache License 2.0 with LLVM Exceptions)\n" + "=" * 78 + "\n\n"
      + read(EM, "system", "lib", "libcxx", "LICENSE.TXT"), game=True)
# Texts for the game code no longer belong in the module
for name in ("hlsdk-portable.txt", "freevgui.txt"):
    p = os.path.join(OUT, name)
    if os.path.isfile(p):
        os.remove(p)
        print(f"{name}: removed from the module's texts (it's in gamecode/licenses/)")
