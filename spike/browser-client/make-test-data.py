# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""M0.1 test data: the owner's valve/ folder as one uncompressed zip the test page unpacks into
the engine's virtual file system. Not the real data packs (M0.4): only the maps the tests need.

Usage: python -I make-test-data.py <Half-Life dir> <out.zip> [map prefix ...]
Default maps: c0a0* c1a0* t0a0* (new game, first level change, Hazard Course).
"""
import os, re, sys, zipfile

hl, out = sys.argv[1], sys.argv[2]
prefixes = sys.argv[3:] or ["c0a0", "c1a0", "t0a0"]
valve = os.path.join(hl, "valve")
SKIP_EXT = {".dll", ".so", ".dylib", ".exe", ".avi", ".icns"}
SKIP_DIRS = {"overviews"}  # multiplayer overview images

def wanted(rel):
    parts = rel.split("/")
    if parts[0] in SKIP_DIRS or os.path.splitext(rel)[1].lower() in SKIP_EXT:
        return False
    if parts[0] == "maps" and len(parts) == 2:
        name = os.path.splitext(parts[1])[0].lower()
        return any(name.startswith(p) for p in prefixes)
    if parts[0] == "maps" and len(parts) == 3 and parts[1] == "graphs":
        name = os.path.splitext(parts[2])[0].lower()
        return any(name.startswith(p) for p in prefixes)
    return True

n = size = 0
os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
with zipfile.ZipFile(out, "w", zipfile.ZIP_STORED, allowZip64=False) as z:
    for dp, ds, fs in os.walk(valve):
        ds.sort()
        for f in sorted(fs):
            p = os.path.join(dp, f)
            rel = os.path.relpath(p, valve).replace(os.sep, "/")
            if wanted(rel):
                z.write(p, "valve/" + rel)
                n += 1
                size += os.path.getsize(p)
print(f"{out}: {n} files, {size / 1e6:.1f} MB")
