# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""Count embedded vs external textures in BSP30 maps (lump 2 = textures)."""
import os, struct, sys
mapdir = os.path.join(sys.argv[1], "valve", "maps")
for name in sys.argv[2:]:
    data = open(os.path.join(mapdir, name + ".bsp"), "rb").read()
    off, ln = struct.unpack_from("<ii", data, 4 + 2 * 8)
    n = struct.unpack_from("<i", data, off)[0]
    emb = ext = 0
    for i in range(n):
        mo = struct.unpack_from("<i", data, off + 4 + 4 * i)[0]
        if mo < 0: continue
        o = off + mo
        offs = struct.unpack_from("<4I", data, o + 24)
        if offs[0]: emb += 1
        else: ext += 1
    print(f"{name}: {n} textures, {emb} embedded, {ext} external")
