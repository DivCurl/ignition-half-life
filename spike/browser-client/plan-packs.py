# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""M0.4: plan the data packs from the files the engine opened (analyze-maps.sh) and report sizes.

Usage: python -I plan-packs.py <Half-Life dir> <runs dir> [--late-wads]

Scheme (playbook section 5): a core pack (files opened before the menu, plus files used by at least
half of the campaign maps), one pack per map in campaign order (what that map opens that no earlier
pack has; the order follows the maps' level exits from c0a0, then the Hazard Course t0a0, then the
rest), a music pack (valve/media, fetched when first played), and a rest pack (never opened).
With --late-wads the big texture WADs (halflife, xeno, liquids) leave the core pack for a pack of their own, fetched
during the first map (c0a0 embeds its textures) and added with fs_rescan; untested here.
Sizes: raw and deflated (zlib level 6, as in a .pk3).
Writes runs/packs.json (the packs' files) and runs/needs.json (the packs each map needs to start).
"""
import json, os, re, struct, sys, zlib

HL, RUNS = sys.argv[1], sys.argv[2]
LATE_WADS = "--late-wads" in sys.argv
VALVE = os.path.join(HL, "valve")
SKIP_EXT = {".dll", ".so", ".dylib", ".exe", ".avi", ".icns"}

all_files = {}
for dp, _, fs in os.walk(VALVE):
    for f in fs:
        p = os.path.join(dp, f)
        rel = "valve/" + os.path.relpath(p, VALVE).replace(os.sep, "/")
        if os.path.splitext(f)[1].lower() not in SKIP_EXT and not rel.startswith("valve/overviews/"):
            all_files[rel] = p
lower = {k.lower(): k for k in all_files}


def norm(paths):
    out = set()
    for p in paths:
        k = lower.get(p.lower())
        if k:
            out.add(k)
    return out


def exits(bsp):
    data = open(bsp, "rb").read()
    off, ln = struct.unpack_from("<ii", data, 4)
    txt = data[off:off + ln].decode("latin-1", "replace")
    out = []
    for m in re.finditer(r"\{(.*?)\}", txt, re.S):
        e = dict(re.findall(r'"([^"]*)"\s*"([^"]*)"', m.group(1)))
        if e.get("classname") == "trigger_changelevel" and e.get("map"):
            out.append(e["map"].lower())
    return out


maps_dir = os.path.join(VALVE, "maps")
maps = sorted(f[:-4].lower() for f in os.listdir(maps_dir) if f.lower().endswith(".bsp"))
order, seen = [], set()
for start in ["c0a0", "t0a0"]:
    q = [start]
    while q:
        m = q.pop(0)
        if m in seen or m not in maps:
            continue
        seen.add(m)
        order.append(m)
        q.extend(exits(os.path.join(maps_dir, m + ".bsp")))
order += [m for m in maps if m not in seen]

core_open = norm(json.load(open(os.path.join(RUNS, "44-core", "opened.json"))))
needs = {}
for m in order:
    p = os.path.join(RUNS, "maps", m, "opened.json")
    if os.path.exists(p):
        needs[m] = norm(json.load(open(p))) - {f"valve/maps/{m}.bsp"} | {f"valve/maps/{m}.bsp"}
missing = [m for m in order if m not in needs]

campaign = [m for m in order if re.match(r"^(c\d|t0a0)", m) and m in needs]
count = {}
for m in campaign:
    for f in needs[m]:
        count[f] = count.get(f, 0) + 1
common = {f for f, n in count.items() if n >= len(campaign) / 2 and not f.startswith("valve/maps/")}
# default.cfg holds the default key bindings: the play page runs it before the player's own config
# (the engine doesn't; on Steam, an existing config.cfg has them). config.cfg is the install
# owner's own settings: never packed.
# Files chosen by screen size (the HUD's sprite sets, the GUI's text schemes and pictures): the
# analysis ran at one size, so the others go into core too, or a larger window's HUD has no sprites
by_size = re.compile(r"^valve/(sprites/(1280|2560)/|sprites/\d+[a-z_]|\d+_textscheme\.txt$|gfx/vgui/)", re.I)
core = core_open | common | {f for f in all_files if f.lower() == "valve/default.cfg" or by_size.match(f)}
all_files = {k: v for k, v in all_files.items() if k.lower() != "valve/config.cfg"}
wads = {f for f in core if f.lower() in ("valve/halflife.wad", "valve/xeno.wad", "valve/liquids.wad")}
if LATE_WADS:
    core -= wads
music = {f for f in all_files if f.startswith("valve/media/") and f not in core}

csize = {}


def sizes(files):
    raw = comp = 0
    for f in files:
        if f not in csize:
            d = open(all_files[f], "rb").read()
            csize[f] = (len(d), len(zlib.compress(d, 6)))
        raw += csize[f][0]
        comp += csize[f][1]
    return raw, comp


packs = [("core", core)]
if LATE_WADS:
    packs.append(("wads", wads))
have = set(core) | (wads if LATE_WADS else set())
for m in order:
    if m not in needs:
        continue
    new = needs[m] - have - music
    have |= new
    packs.append((m, new))
packs.append(("music", music - have))

have |= music
packs.append(("rest", set(all_files) - have))

# Files the engine loads only when first used, which a map's few seconds of analysis can miss:
# (1) a studio model's companion files, NAMEnn.mdl (sequence groups, loaded when one of their
# animations first plays; missing is fatal: Host_Error) and NAMEt.mdl (textures), travel with the
# model; (2) the spoken lines' sounds (sound/sentences.txt, loaded when a line is first spoken;
# missing is silent) get a "voices" pack, fetched right after the start packs.
def companions(model):
    base = model[:-4]
    return {f for f in all_files if f.startswith(base) and re.match(r"^" + re.escape(base) + r"(t|\d\d)\.mdl$", f)}

def sentence_sounds():
    out = set()
    path = lower.get("valve/sound/sentences.txt")
    if not path:
        return out
    for line in open(all_files[path], encoding="latin-1"):
        line = line.split("//")[0].strip()
        if not line:
            continue
        folder = "vox"
        for w in line.split()[1:]:
            w = re.sub(r"\(.*?\)", "", w).strip(",.")
            if not w:
                continue
            if "/" in w:
                folder, w = w.rsplit("/", 1)
            k = lower.get(f"valve/sound/{folder}/{w}.wav".lower())
            if k:
                out.add(k)
    return out

owner = {}
for i, (name, files) in enumerate(packs):
    for f in files:
        owner.setdefault(f, i)
moved = 0
for i, (name, files) in enumerate(packs):
    for f in sorted(files):
        if f.endswith(".mdl"):
            for c in companions(f):
                j = owner.get(c)
                if j is not None and j > i:
                    packs[j][1].discard(c)
                    files.add(c)
                    owner[c] = i
                    moved += 1
voices = set()
for f in sentence_sounds():
    j = owner.get(f)
    if j is None or packs[j][0] != "core":
        if j is not None:
            packs[j][1].discard(f)
        voices.add(f)
        owner[f] = -1
core_at = [n for n, _ in packs].index("core")
packs.insert(core_at + 1, ("voices", voices))
print(f"lazy loads: {moved} companion model files moved next to their models; voices pack: {len(voices)} sentence sounds")

MB = 1e6
print(f"maps analyzed: {len(needs)} of {len(order)}; missing: {missing}")
print(f"core: {len(core_open)} files opened to the menu + {len(common - core_open)} used by half the campaign")
print(f"{'pack':16} {'files':>6} {'raw MB':>8} {'deflated MB':>12}")
tot = [0, 0, 0]
rows = []
for name, files in packs:
    r, c = sizes(files)
    rows.append((name, len(files), r, c))
    tot[0] += len(files); tot[1] += r; tot[2] += c
for name, n, r, c in rows:
    if name in ("core", "voices", "wads", "music", "rest") or name in ("c0a0", "c0a0a", "c1a0", "t0a0") or r > 8 * MB:
        print(f"{name:16} {n:6} {r / MB:8.1f} {c / MB:12.1f}")
print(f"{'(all ' + str(len(rows)) + ' packs)':16} {tot[0]:6} {tot[1] / MB:8.1f} {tot[2] / MB:12.1f}")
per_map = [c for name, n, r, c in rows if name not in ("core", "voices", "wads", "music", "rest")]
print(f"per-map packs: median {sorted(per_map)[len(per_map) // 2] / MB:.1f} MB, max {max(per_map) / MB:.1f} MB (deflated)")
first = {n: c for n, _, _, c in rows}
print(f"first play, new game (core + c0a0): {(first['core'] + first['c0a0']) / MB:.1f} MB deflated")
print(f"first play, Hazard Course (core + t0a0 chain start): {(first['core'] + first.get('t0a0', 0)) / MB:.1f} MB deflated")
json.dump({name: sorted(files) for name, files in packs}, open(os.path.join(RUNS, "packs.json"), "w"), indent=0)

# Packs each map needs before it starts (M2's data gate on the play page): the packs holding the
# files it opened (and those files' companion models); for a saved game also those of the maps it
# connects to, since entities that travel with the player through a level change are in a save made
# after one. The voices, music and rest packs are never waited for (loaded when first used).
links = {m: set() for m in order}
for m in order:
    for e in exits(os.path.join(maps_dir, m + ".bsp")):
        if e in links and e != m:
            links[m].add(e)
            links[e].add(m)
pack_of = {f: name for name, files in packs for f in files}


wad_names = {}


def wad_textures(wad):
    """Texture names in a WAD3 file's directory (lower case)."""
    if wad not in wad_names:
        d = open(all_files[wad], "rb").read()
        n, at = struct.unpack_from("<ii", d, 4)
        wad_names[wad] = {d[at + 32 * i + 16:at + 32 * i + 32].split(b"\0")[0].decode("latin-1").lower()
                          for i in range(n)}
    return wad_names[wad]


def map_wads(m):
    """The WAD files holding the textures a map doesn't embed (c0a0 embeds all of its own)."""
    d = open(os.path.join(maps_dir, m + ".bsp"), "rb").read()
    off, _ = struct.unpack_from("<ii", d, 4 + 8 * 2)   # lump 2: textures
    count = struct.unpack_from("<i", d, off)[0]
    external = set()
    for k in range(count):
        mo = struct.unpack_from("<i", d, off + 4 + 4 * k)[0]
        if mo < 0:
            continue
        name = d[off + mo:off + mo + 16].split(b"\0")[0].decode("latin-1").lower()
        if struct.unpack_from("<I", d, off + mo + 24)[0] == 0:   # no pixel data in the map
            external.add(name)
    return {w for w in all_files if w.endswith(".wad") and w.count("/") == 1 and external & wad_textures(w)}


size_of = {name: c for name, _, _, c in rows}
LAZY = {"voices", "music", "rest"}


def packs_for(m, with_links):
    files = set(needs[m])
    if with_links:
        for n in links[m]:
            files |= needs.get(n, set())
    for f in list(files):
        if f.endswith(".mdl"):
            files |= companions(f)
    # The engine opens every WAD at start; a map uses those holding the textures it doesn't embed
    files = {f for f in files if not f.endswith(".wad")} | map_wads(m)
    want = {pack_of[f] for f in files if f in pack_of} - LAZY
    return [name for name, _ in packs if name in want]


# "map": a new game or a level change (what travels with the player is loaded already);
# "save": a saved game, which may hold entities that came from a linked map
map_needs = {"map": {m: packs_for(m, False) for m in needs}, "save": {}}
for m in needs:
    extra = [p for p in packs_for(m, True) if p not in map_needs["map"][m]]
    if extra:
        map_needs["save"][m] = extra
for kind in ("map", "save"):
    s = sorted(sum(size_of[p] for p in map_needs["map"][m] + map_needs["save"].get(m, [])) for m in needs) \
        if kind == "save" else sorted(sum(size_of[p] for p in map_needs["map"][m]) for m in needs)
    print(f"a map's packs for a {kind}: median {s[len(s) // 2] / MB:.1f} MB, max {s[-1] / MB:.1f} MB")
json.dump(map_needs, open(os.path.join(RUNS, "needs.json"), "w"), indent=0)
