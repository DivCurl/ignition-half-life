# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""Read-only survey of a Half-Life install: formats, versions, campaign chain."""
import os, re, struct, sys, collections, json

ROOT = sys.argv[1]
VALVE = os.path.join(ROOT, "valve")

def ext_hist(base):
    h = collections.Counter(); sz = collections.Counter()
    for dp, _, fs in os.walk(base):
        for f in fs:
            e = os.path.splitext(f)[1].lower() or "(none)"
            h[e] += 1; sz[e] += os.path.getsize(os.path.join(dp, f))
    return h, sz

print("== extensions, valve/ ==")
h, sz = ext_hist(VALVE)
for e, n in sorted(h.items(), key=lambda x: -sz[x[0]]):
    print(f"  {e:8} {n:5}  {sz[e]/1e6:8.1f} MB")

print("== extensions, valve_hd/ ==")
h, sz = ext_hist(os.path.join(ROOT, "valve_hd"))
for e, n in sorted(h.items(), key=lambda x: -sz[x[0]]):
    print(f"  {e:8} {n:5}  {sz[e]/1e6:8.1f} MB")
for dp, ds, fs in os.walk(os.path.join(ROOT, "valve_hd")):
    rel = os.path.relpath(dp, ROOT)
    if fs: print(f"  {rel}: {len(fs)} files, e.g. {sorted(fs)[:4]}")

# --- BSP ---
def parse_entities(txt):
    ents = []
    for m in re.finditer(r"\{(.*?)\}", txt, re.S):
        d = {}
        for k, v in re.findall(r'"([^"]*)"\s*"([^"]*)"', m.group(1)):
            d.setdefault(k, v)
        ents.append(d)
    return ents

maps = {}
vers = collections.Counter()
wadrefs = collections.Counter()
mapdir = os.path.join(VALVE, "maps")
for f in sorted(os.listdir(mapdir)):
    if not f.lower().endswith(".bsp"): continue
    p = os.path.join(mapdir, f)
    with open(p, "rb") as fh:
        data = fh.read()
    ver = struct.unpack_from("<i", data, 0)[0]
    vers[ver] += 1
    off, ln = struct.unpack_from("<ii", data, 4)
    txt = data[off:off+ln].decode("latin-1", "replace")
    ents = parse_entities(txt)
    ws = ents[0] if ents else {}
    exits = sorted({e.get("map","").lower() for e in ents if e.get("classname") == "trigger_changelevel" and e.get("map")})
    for w in ws.get("wad", "").split(";"):
        w = os.path.basename(w.replace("\\", "/")).lower()
        if w: wadrefs[w] += 1
    maps[f[:-4].lower()] = dict(size=len(data), exits=exits, sky=ws.get("skyname",""),
                               msg=ws.get("message",""), ents=len(ents))
print("== BSP versions ==", dict(vers))
print("== WADs referenced by maps (count of maps) ==")
for w, n in wadrefs.most_common(): print(f"  {w:20} {n}")

# campaign chain from c0a0 (and t0a0)
def chain(start):
    order, seen, q = [], set(), [start]
    while q:
        m = q.pop(0)
        if m in seen or m not in maps: continue
        seen.add(m); order.append(m)
        q.extend(maps[m]["exits"])
    return order
camp = chain("c0a0"); train = chain("t0a0")
print(f"== campaign from c0a0: {len(camp)} maps, {sum(maps[m]['size'] for m in camp)/1e6:.1f} MB ==")
print("  " + " ".join(camp))
print(f"== training from t0a0: {len(train)} maps == " + " ".join(train))
rest = sorted(set(maps) - set(camp) - set(train))
print(f"== other maps ({len(rest)}) ==")
for m in rest:
    print(f"  {m:12} {maps[m]['size']/1e6:5.1f} MB  {maps[m]['msg'][:40]!r} exits={maps[m]['exits']}")
big = sorted(maps.items(), key=lambda x: -x[1]["size"])[:5]
print("== largest maps ==", [(m, round(d['size']/1e6,1)) for m, d in big])

# --- WADs ---
print("== WAD files ==")
for f in sorted(os.listdir(VALVE)):
    if not f.lower().endswith(".wad"): continue
    with open(os.path.join(VALVE, f), "rb") as fh:
        hdr = fh.read(12)
        magic, n, diroff = hdr[:4], *struct.unpack_from("<ii", hdr, 4)
        fh.seek(diroff); types = collections.Counter()
        for i in range(n):
            ent = fh.read(32)
            types[ent[12]] += 1
    print(f"  {f:16} {magic.decode()} entries={n} types={dict(types)}")

# --- models / sprites / sounds ---
def magics(sub, exts, n=8):
    c = collections.Counter()
    for dp, _, fs in os.walk(os.path.join(VALVE, sub)):
        for f in fs:
            if os.path.splitext(f)[1].lower() in exts:
                with open(os.path.join(dp, f), "rb") as fh:
                    b = fh.read(n)
                c[(b[:4], struct.unpack_from("<i", b, 4)[0])] += 1
    return dict(c)
print("== MDL magic/version ==", magics("models", {".mdl"}))
print("== SPR magic/version ==", magics("sprites", {".spr"}))

wav = collections.Counter()
for dp, _, fs in os.walk(os.path.join(VALVE, "sound")):
    for f in fs:
        if not f.lower().endswith(".wav"): continue
        with open(os.path.join(dp, f), "rb") as fh:
            b = fh.read(64)
        i = b.find(b"fmt ")
        if i < 0: wav["no-fmt"] += 1; continue
        tag, ch, rate = struct.unpack_from("<HHI", b, i+8)
        bits = struct.unpack_from("<H", b, i+22)[0]
        wav[(tag, ch, rate, bits)] += 1
print("== WAV (format tag, channels, rate, bits) ==")
for k, n in wav.most_common(): print(f"  {k}: {n}")

for name in ["liblist.gam", "default.cfg", "media/StartupVids.txt", "game.cfg", "autoexec.cfg"]:
    p = os.path.join(VALVE, name)
    if os.path.exists(p):
        print(f"== {name} ==")
        print(open(p, encoding="latin-1").read().strip())

print("== dlls / cl_dlls ==")
for sub in ["dlls", "cl_dlls"]:
    for f in sorted(os.listdir(os.path.join(VALVE, sub))):
        print(f"  {sub}/{f}  {os.path.getsize(os.path.join(VALVE, sub, f))}")
print("== resource/ top ==", sorted(os.listdir(os.path.join(VALVE, "resource")))[:40])
