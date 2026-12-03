# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""Compare entity classnames used by Half-Life maps with the spawn functions in Rad-Therapy's progs.

Usage: python -I entity-coverage.py <Half-Life dir> <package_valve.pk3>
Read-only. Prints per-classname coverage for the campaign (c*, t0a0*) and the other maps.
"""
import collections, os, re, struct, sys, zipfile, zlib

HL, PK3 = sys.argv[1], sys.argv[2]
MAPS = os.path.join(HL, "valve", "maps")

def map_classnames(path):
    data = open(path, "rb").read()
    off, ln = struct.unpack_from("<ii", data, 4)
    txt = data[off:off + ln].decode("latin-1", "replace")
    return re.findall(r'"classname"\s*"([^"]*)"', txt)

def progs_functions(blob):
    """Function names from a QuakeC progs (version 6, or FTE version 7, lumps possibly compressed)."""
    ver = struct.unpack_from("<i", blob, 0)[0]
    h = struct.unpack_from("<15i", blob, 0)
    ofs_funcs, nfuncs, ofs_strings, nstrings = h[8], h[9], h[10], h[11]
    funcs, strings = None, None
    if ver == 7:
        # FTE extension header follows the 15 ints: ofsfiles, ofslinenums, ofsbodylessfuncs, numbodylessfuncs,
        # ofs_types, numtypes, blockscompressed, secondaryversion
        ext = struct.unpack_from("<8i", blob, 60)
        compressed = ext[6]
        def lump(idx, ofs, size):
            if compressed & (1 << idx):
                clen = struct.unpack_from("<i", blob, ofs)[0]
                return zlib.decompress(blob[ofs + 4: ofs + 4 + clen])
            return blob[ofs:ofs + size]
        funcs = lump(3, ofs_funcs, nfuncs * 36)
        strings = lump(4, ofs_strings, nstrings)
    else:
        funcs = blob[ofs_funcs:ofs_funcs + nfuncs * 36]
        strings = blob[ofs_strings:ofs_strings + nstrings]
    names = set()
    for i in range(nfuncs):
        s_name = struct.unpack_from("<i", funcs, i * 36 + 16)[0]
        end = strings.find(b"\0", s_name)
        names.add(strings[s_name:end].decode("latin-1"))
    return ver, names

z = zipfile.ZipFile(PK3)
progs = {}
for name in ("progs.dat", "csprogs.dat"):
    ver, fn = progs_functions(z.read(name))
    progs[name] = fn
    print(f"{name}: progs version {ver}, {len(fn)} functions")

# Nuclide spawns an entity three ways: a QuakeC class of that name (methods named "class::method"),
# a "spawnfunc_<name>" function, or a data-driven "entityDef <name>" in a .def file (spawnclass = the
# QuakeC class it instantiates).
fns = progs["progs.dat"]
qc_classes = {n.split("::")[0] for n in fns if "::" in n}
spawnfuncs = {n[len("spawnfunc_"):] for n in fns if n.startswith("spawnfunc_")}
entitydefs = {}
import io
for inner in z.namelist():
    if not inner.endswith(".pk3"):
        continue
    zi = zipfile.ZipFile(io.BytesIO(z.read(inner)))
    for n in zi.namelist():
        if n.endswith(".def"):
            txt = zi.read(n).decode("latin-1")
            for m in re.finditer(r'entityDef\s+(\S+)\s*\{(.*?)\n\}', txt, re.S):
                sc = re.search(r'"spawnclass"\s*"([^"]*)"', m.group(2))
                inh = re.search(r'"inherit"\s*"([^"]*)"', m.group(2))
                entitydefs[m.group(1)] = (sc.group(1) if sc else ("inherit " + inh.group(1) if inh else "?"), n)
print(f"QuakeC classes: {len(qc_classes)}, spawnfunc_ names: {len(spawnfuncs)}, entityDefs: {len(entitydefs)}")
server_fns = qc_classes | spawnfuncs | set(entitydefs)

def how(c):
    if c in entitydefs: return f"entityDef -> {entitydefs[c][0]}"
    if c in qc_classes: return "QuakeC class"
    if c in spawnfuncs: return "spawnfunc"
    return ""

use = collections.defaultdict(set)   # classname -> maps
counts = collections.Counter()
for f in sorted(os.listdir(MAPS)):
    if f.lower().endswith(".bsp"):
        m = f[:-4].lower()
        for c in map_classnames(os.path.join(MAPS, f)):
            use[c].add(m); counts[c] += 1

def is_campaign(m): return re.match(r"^(c\d|t0a0)", m) is not None

missing_c, missing_o, have = [], [], []
for c in sorted(use):
    camp = sorted(m for m in use[c] if is_campaign(m))
    other = sorted(m for m in use[c] if not is_campaign(m))
    if c in server_fns:
        have.append((c, counts[c], len(camp), how(c)))
    elif camp:
        missing_c.append((c, counts[c], camp))
    else:
        missing_o.append((c, counts[c], other))

print(f"\nclassnames used by the 125 maps: {len(use)}; with a spawn function in progs.dat: {len(have)}")
print(f"\nMISSING, used in campaign/training maps ({len(missing_c)}):")
for c, n, ms in sorted(missing_c, key=lambda x: -len(x[2])):
    print(f"  {c:28} {n:5} uses in {len(ms):3} maps  e.g. {' '.join(ms[:6])}")
print(f"\nMISSING, used only in other maps ({len(missing_o)}):")
for c, n, ms in missing_o:
    print(f"  {c:28} {n:5} uses  {' '.join(ms[:6])}")
print(f"\nPRESENT ({len(have)}): classname, uses, campaign maps, how spawned")
for c, n, nc, h in sorted(have, key=lambda x: (x[3], x[0])):
    print(f"  {c:28} {n:5} {nc:4}  {h}")
