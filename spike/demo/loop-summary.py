# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# TIC-101 from a loop.sh run's state.jsonl: a line whenever something changes (PV by a degree, SP,
# WINDUP, the mode, the line's state, Man Down, the Windup Furnace by a degree), then the numbers
# that tell whether the tuning plays: each reload's dip and how long PV took back into the band, the
# highest PV, the scores at the end of the hold, and whether Man Down ever came on without a death.
#
#   python -I spike/demo/loop-summary.py media/mockups/built/demo/loop/state.jsonl
import json
import sys

rows = []
for line in open(sys.argv[1], encoding="utf-8"):
    try:
        r = json.loads(line)
    except ValueError:
        continue
    if r.get("s"):
        rows.append(r)
t0 = rows[0]["t"]
prev = None
for r in rows:
    m = r["s"]["mirror"]
    key = (round(m["pv"]), m["windup"], m["sp"], m["mode"], m["line"], m["manDown"], round(m["windupZ3"]))
    if key != prev:
        print("%6.1f %-11s pv %5.1f sp %4.1f out %3.0f pid %3.0f %s iae %4.0f/%4.0f tol %3.0f/%3.0f wz3 %4.1f %s%s"
              % (r["t"] - t0, m["mode"], m["pv"], m["sp"], m["out"], m["pid"], "WU" if m["windup"] else "  ", m["iae"], m["iaePid"],
                 m["inTol"], m["inTolPid"], m["windupZ3"], m["line"], " MAN DOWN" if m["manDown"] else ""))
        prev = key
# Reloads: from WINDUP's start, PV's lowest in the next 8 s against SP, and the time back within the band
print()
for i, r in enumerate(rows):
    m = r["s"]["mirror"]
    if m["windup"] and (i == 0 or not rows[i - 1]["s"]["mirror"]["windup"]):
        start = r["t"]
        after = [x for x in rows[i:] if x["t"] - start <= 15]
        low = min(x["s"]["mirror"]["pv"] - x["s"]["mirror"]["sp"] for x in after if x["t"] - start <= 8)
        wu = max(x["t"] for x in after if x["s"]["mirror"]["windup"]) - start
        back = None
        out = False
        for x in after:
            e = abs(x["s"]["mirror"]["pv"] - x["s"]["mirror"]["sp"])
            if e > x["s"]["mirror"]["band"]:
                out = True
            elif out:
                back = x["t"] - start
                break
        inband = abs(m["pv"] - m["sp"]) <= m["band"]
        print("reload at %6.1f s (WINDUP %.1f s): PV %+.1f from SP at its lowest%s%s" % (
            start - t0, wu, low, "" if inband else " (started outside the band)",
            "" if not out else (", back in the band %.1f s after it began" % back if back else ", not back within 15 s")))
peak = max(rows, key=lambda x: x["s"]["mirror"]["pv"] - x["s"]["mirror"]["sp"])
print("highest: PV %.1f at SP %.1f, %.1f s in" % (peak["s"]["mirror"]["pv"], peak["s"]["mirror"]["sp"], peak["t"] - t0))
# The scores just before the fight (the hold's own), and at the end
before = [r for r in rows if r["s"]["mirror"]["pv"] < 76 and r["s"]["mirror"]["iae"] >= 0]
fight = next((r for r in rows if r["s"]["alarm"].get("displayPath") == "Lead Smelter Overheat"), None)
if fight:
    hold = [r for r in before if r["t"] < fight["t"] - 3]
    if hold:
        m = hold[-1]["s"]["mirror"]
        print("before the fight (%.0f s in): IAE %.0f vs PID %.0f; in tolerance %.0f %% vs %.0f %%" % (hold[-1]["t"] - t0, m["iae"], m["iaePid"], m["inTol"], m["inTolPid"]))
# Man Down: each time it came on, and what the line said just before
for i in range(1, len(rows)):
    a, b = rows[i - 1]["s"]["mirror"], rows[i]["s"]["mirror"]
    if b["manDown"] and not a["manDown"]:
        print("Man Down at %.1f s (the line was: %s)" % (rows[i]["t"] - t0, a["line"]))
    if a["line"] != b["line"] and b["line"].startswith("Idle: new map"):
        print("map restart at %.1f s: Man Down %s" % (rows[i]["t"] - t0, b["manDown"]))
