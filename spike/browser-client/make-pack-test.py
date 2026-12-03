# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later; see LICENSE.
"""M0.4 test: write one planned pack (runs/packs.json from plan-packs.py) as a deflated .pk3, plus
the list of its files, so the test page can leave those files out and mount the pack later.

Usage: python -I make-pack-test.py <Half-Life dir> <runs dir> <pack name> <out dir>
Output: OUT/pak_NAME.pk3 (paths inside relative to valve/) and OUT/pak_NAME.json (the files)
"""
import json, os, sys, zipfile

hl, runs, name, out = sys.argv[1:5]
files = json.load(open(os.path.join(runs, "packs.json")))[name]
pk3 = os.path.join(out, f"pak_{name}.pk3")
with zipfile.ZipFile(pk3, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
    for f in files:
        z.write(os.path.join(hl, f), f[len("valve/"):])
json.dump(files, open(os.path.join(out, f"pak_{name}.json"), "w"))
print(f"{pk3}: {len(files)} files, {os.path.getsize(pk3) / 1e6:.1f} MB")
