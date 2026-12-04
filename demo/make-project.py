# Copyright (C) 2026 Mike Dillmann (DivCurl)
# GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
#
# Writes the demo's Perspective project, HalfLifeShowcase, as Ignition 8.3 file-based project resources in
# demo/project/HalfLifeShowcase/ (setup-ignition-container --demo copies it to the gateway's data/projects/).
# Everything in the project is stock Perspective: views of flex and coordinate containers, labels,
# gauges, sparklines, a time series chart, symbols, drawings, alarm status tables, buttons, a text
# field, a table; two gateway tag change scripts (the frag and Man Down toasts) and one popup view.
#
# The look: a dark industrial theme, gray by default, color only where it means something. Red and
# amber belong to the plant's alarms; the titles, the header's rule, the primary buttons and anything
# from the game wear the module's orange accent, lightly, as the module's own pages do.
#
# The plant follows the featured player's game (the module's DemoDrive has every binding), and each
# device is named for what it follows (the Blood Bank is health, the Ammo Vat the magazine), so a
# card's title and its values explain themselves; each part's tooltip shows its tag's documentation,
# a short line on what drives it. The Lead Smelter is a temperature loop, TIC-101, with the player
# as its final control element: its faceplate sits in the smelter's box, its trend and scores (the
# player's against a PID's) beside it.
#
# Tag bindings are indirect through the session's custom property gameProvider ("GameHalfLife").
#
#   python demo/make-project.py            (writes demo/project/HalfLifeShowcase, replacing what's there)
import json
import os
import shutil

ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(ROOT, "project", "HalfLifeShowcase")
PROVIDER = "GameHalfLife"

# ---------------------------------------------------------------- the palette
BG = "#15171b"
CARD = "#1d2025"
CARD2 = "#23272d"
LINE = "#2e333a"
TEXT = "#d7dbe0"
MUTED = "#8b939c"
FAINT = "#5d646d"
K1 = "#56b6c2"     # TIC-101's PV (cyan: apart from the accent)
WARN_FG, WARN_BG, WARN_B = "#f0c36a", "#2b2310", "#8a6a1f"   # a value outside its band, a lit lamp
# The furnaces as drawn, top to bottom: folder, name, the valve on its branch and the valve's caption
FURNACES = [("LeadSmelter", "Lead Smelter", "TriggerValve", "TV-101"), ("WindupFurnace", "Windup Furnace", "PainValve", "Pain")]
# TIC-101's folder
TIC = "DemoPlant/LeadSmelter/TIC101/"
# The module's accent (Half-Life's orange) and the colors that go with it, used lightly: card
# titles, the header's rule, primary buttons, and anything from the game
GAME = "#d9541e"        # accent: titles' rule, primary buttons' border, anything from the game
GAME_SOFT = "#eba585"   # card titles, game text on dark
GAME_DIM = "#4a2617"    # quiet rules and borders
GAME_BG = "#2a160e"     # primary buttons, lit indicators
GAME_TEXT = "#f6dccf"   # text on GAME_BG
OTHER = "#c9ced6"       # the other players on the radar (deathmatch has no teams)
ALARM = "#e5484d"
LOWBLUE = "#4f8fd9"
FONT = "'Segoe UI', 'Noto Sans', Arial, sans-serif"
MONO = "Consolas, 'Courier New', monospace"


STYLESHEET = "/* Ignition Half-Life demo: the fans' spin (the process mimic's fans; their period comes from each fan's speed) */\n@keyframes fanspin {\n  from { transform: rotate(0deg); }\n  to { transform: rotate(360deg); }\n}\n"


# ---------------------------------------------------------------- builders
def tagb(path, transforms=None):
    """An indirect tag binding through session.custom.gameProvider."""
    b = {"type": "tag", "config": {"mode": "indirect", "tagPath": "[{p}]" + path,
                                    "references": {"p": "{session.custom.gameProvider}"}, "fallbackDelay": 2.5}}
    if transforms:
        b["transforms"] = transforms
    return {"binding": b}


def exprb(expression, transforms=None):
    b = {"type": "expr", "config": {"expression": expression}}
    if transforms:
        b["transforms"] = transforms
    return {"binding": b}


def script(code):
    """A script transform: code is the body, value in scope."""
    return {"type": "script", "code": "\n".join("\t" + line for line in code.strip("\n").split("\n"))}


def fmt(pattern):
    return {"type": "format", "formatType": "numeric", "formatValue": pattern}


_names = {}


def nm(base):
    n = _names.get(base, 0) + 1
    _names[base] = n
    return base if n == 1 else "%s_%d" % (base, n)


def comp(ctype, name, props=None, position=None, propConfig=None, children=None, events=None, custom=None, scripts=None):
    c = {"type": ctype, "meta": {"name": nm(name)}, "props": props or {}}
    if position is not None:
        c["position"] = position
    if propConfig:
        c["propConfig"] = propConfig
    if children is not None:
        c["children"] = children
    if events:
        c["events"] = events
    if custom:
        c["custom"] = custom
    if scripts:
        c["scripts"] = scripts
    return c


def flex(name, direction, children, basis=None, grow=0, shrink=1, style=None, extra=None):
    # Never a scrollbar: a container whose content doesn't fit clips it (and the layout is sized so
    # nothing has to be clipped)
    props = {"direction": direction, "style": dict({"overflow": "hidden"}, **(style or {}))}
    if extra:
        props.update(extra)
    pos = {"basis": basis or "auto", "grow": grow, "shrink": shrink}
    return comp("ia.container.flex", name, props, pos, children=children)


def label(name, text="", basis=None, grow=0, style=None, bind=None, shrink=0, props=None):
    # One line, cut with an ellipsis when it's too long: a label never wraps onto the one below it
    p = {"text": text, "style": dict({"color": TEXT, "fontFamily": FONT, "fontSize": "13px", "whiteSpace": "nowrap",
                                      "overflow": "hidden", "textOverflow": "ellipsis"}, **(style or {}))}
    if props:
        p.update(props)
    pc = {"props.text": bind} if bind else None
    return comp("ia.display.label", name, p, {"basis": basis or "auto", "grow": grow, "shrink": shrink}, pc)


def onclick(code):
    return {"component": {"onActionPerformed": {"type": "script", "scope": "G",
                                                "config": {"script": "\n".join("\t" + l for l in code.strip("\n").split("\n"))}}}}


def card(name, title, subtitle, badge, body, basis=None, grow=0, shrink=1, badge_game=False, extra_style=None, dense=False):
    # dense: the compact layout's cards, with a lower title bar and less padding
    head = [
        label(name + "Title", title, style={"color": GAME_SOFT, "fontWeight": "700", "fontSize": "13px", "letterSpacing": "1.5px",
                                             "textTransform": "uppercase", "marginRight": "10px"}),
        label(name + "Sub", subtitle, grow=1, shrink=1, basis="0px", style={"color": MUTED, "fontSize": "12px"}),
    ]
    if badge:
        head.append(label(name + "Badge", badge, style={
            "color": GAME_SOFT if badge_game else MUTED, "fontSize": "11px", "border": "1px solid " + (GAME if badge_game else LINE),
            "borderRadius": "10px", "padding": "1px 9px", "backgroundColor": GAME_BG if badge_game else "transparent"}))
    style = {"backgroundColor": CARD, "border": "1px solid " + LINE, "borderRadius": "4px", "overflow": "hidden", "margin": "5px"}
    if extra_style:
        style.update(extra_style)
    return flex(name, "column", [
        flex(name + "Head", "row", head, basis="30px" if dense else "38px", shrink=0,
             style={"alignItems": "center", "padding": "0 12px" if dense else "0 14px", "borderBottom": "1px solid " + GAME_DIM}),
        flex(name + "Body", "column", body, grow=1, style={"padding": "6px 12px" if dense else "8px 14px", "overflow": "hidden"}),
    ], basis=basis, grow=grow, shrink=shrink, style=style)


def view(root, custom=None, propConfig=None, size=(1920, 1080), params=None):
    v = {"custom": custom or {}, "params": params or {}, "props": {"defaultSize": {"width": size[0], "height": size[1]}}, "root": root}
    if propConfig:
        v["propConfig"] = propConfig
    return v


def custom_tags(mapping):
    """View custom properties bound to tags: {name: path}."""
    custom = {k: None for k in mapping}
    pc = {"custom." + k: tagb(p) for k, p in mapping.items()}
    return custom, pc


# ---------------------------------------------------------------- the header
def header(compact):
    alarm_count = exprb("now(2000)", [script("""
rows = system.alarm.queryStatus(source=["*DemoPlant*"], state=["ActiveUnacked", "ActiveAcked"])
return len(rows)""")])
    chip_alarm = flex("AlarmChip", "row", [
        label("AlarmDot", "●", style={"fontSize": "14px", "marginRight": "6px"},
              bind=None),
        label("AlarmText", "No plant alarms", bind=None),
    ], basis="auto", shrink=0, style={"alignItems": "center", "border": "1px solid " + LINE, "borderRadius": "4px",
                                      "padding": "3px 10px", "marginRight": "14px"})
    # The chip's count, color: from the alarm count in the view's custom property
    chip_alarm["children"][0]["propConfig"] = {"props.style.color": exprb(
        "if({view.custom.plantAlarms} > 0, '" + ALARM + "', '" + FAINT + "')")}
    chip_alarm["children"][1]["propConfig"] = {"props.text": exprb(
        "if({view.custom.plantAlarms} = 0, 'No plant alarms', {view.custom.plantAlarms} + if({view.custom.plantAlarms} = 1, ' plant alarm', ' plant alarms'))")}
    chip_alarm["propConfig"] = {"props.style.borderColor": exprb("if({view.custom.plantAlarms} > 0, '" + ALARM + "', '" + LINE + "')"),
                                "props.style.backgroundColor": exprb("if({view.custom.plantAlarms} > 0, '#3a1416', 'transparent')")}
    left = [
        comp("ia.display.icon", "Logo", {"path": "material/insert_chart", "color": GAME, "style": {"marginRight": "10px"}},
             {"basis": "30px", "shrink": 0}),
        flex("Titles", "column", [
            label("Line", "Frag Line A", style={"fontSize": "17px", "fontWeight": "600", "lineHeight": "20px"}),
            label("Page", "Plant Overview", style={"fontSize": "12px", "color": MUTED, "lineHeight": "15px"}),
        ], basis="160px", shrink=0, style={"justifyContent": "center"}),
    ]
    if compact:
        left.append(comp("ia.display.icon", "Menu", {"path": "material/menu", "color": MUTED}, {"basis": "26px", "shrink": 0}))
    else:
        for i, t in enumerate(["Overview", "Furnaces", "Utilities", "Game Link"]):
            left.append(label("Nav", t, style={"color": TEXT if i == 0 else MUTED, "padding": "0 14px", "fontSize": "14px",
                                                "borderBottom": ("2px solid " + GAME) if i == 0 else "2px solid transparent",
                                                "height": "56px", "lineHeight": "54px"}))
    right = [
        chip_alarm,
        label("Clock", "", style={"fontSize": "15px", "marginRight": "14px"}, bind=exprb("dateFormat(now(1000), 'HH:mm:ss')")),
    ]
    if not compact:
        right.append(comp("ia.display.icon", "User", {"path": "material/account_circle", "color": MUTED}, {"basis": "26px", "shrink": 0}))
        right.append(label("UserName", "demo", style={"color": MUTED, "marginLeft": "4px"}))
    root = flex("root", "row", left + [label("Spacer", "", grow=1)] + right, style={
        "backgroundColor": BG, "alignItems": "center", "padding": "0 18px", "borderBottom": "1px solid " + GAME})
    custom = {"plantAlarms": 0}
    pc = {"custom.plantAlarms": alarm_count}
    return view(root, custom, pc, size=(1920, 56))


# ---------------------------------------------------------------- the process graphic
def process_view(compact):
    # The mimic: the Ammo Vat, the Stride Pump, the Blood Bank and Footwork Flow, then the furnaces
    # with their valves and Cardio Fans, all following the featured player's game: the Lead Smelter
    # (TIC-101's process: its box is the loop's one-row faceplate) and the Windup Furnace's four zones.
    # One reading per part: its name above it and its reading below it (or inside it, for the furnace
    # zones); each part's tooltip is its tag's documentation, a short line on what drives it.
    # Drawn on a canvas the size the card gives it (1920x1080 wide; half of that compact), so the text
    # sits at its own size there; on a smaller screen the text shrinks with the drawing (container
    # query units), so nothing runs into anything.
    if compact:
        W, H, dx = 900.0, 128.0, 4
        F = {"cap": 10, "small": 10, "tank": 14, "flow": 12, "zone": 17, "zlabel": 9, "kiln": 10}
        tank, tank_cap, tank_val = (40, 18, 50, 80), (10, 2, 110, 14), (20, 100, 90, 20)
        pump, pump_cap, pump_state = (118, 70, 24), (92, 54, 76, 14), (92, 96, 76, 14)
        pipe_y = 82
        bank, bank_cap, bank_val = (180, 18, 50, 80), (150, 2, 110, 14), (160, 100, 90, 20)
        steam_y, ft, ft_cap, ft_val = 56, (300, 8), (256, 28, 88, 14), (254, 68, 92, 18)
        riser_x, kiln_x, zone_w = 334, 384, 104
        kilns = [(0, 12, 56), (70, 82, 40)]        # caption y, box y, box height
        zlabel, ztemp = (5, 3, 24, 12), (2, 9, 100, 30)
        valve_s, fan_x, fan_s = 14, 832, 24
        fan_cap, fan_state = (-28, 64, 12), (12, 76, 12)   # y from the fan's middle, width, height
        kiln_cap, vcap = (180, 12), (9, 10)
        # The faceplate's cells (x from the box's left, widths) and its rows (y from the box's top)
        FP = {"cells": (0, 84, 236, 322, 416), "pad": 7, "tag": (5, 13, 11), "tt": (20, 11, 9), "chip": (36, 16, 9, 76),
              "pv": (3, 20, 9, 16), "bar": (30, 140, 10, 11, 8), "spl": (5, 12, 9), "step": (22, 22, 20, 38, 13),
              "out": (4, 13, 10), "obar": (20, 4), "pid": (27, 12, 9), "lamp": (40, 15, 9, 58)}
    else:
        W, H, dx = 1300.0, 230.0, 22
        F = {"cap": 11, "small": 11, "tank": 18, "flow": 15, "zone": 22, "zlabel": 10, "kiln": 12}
        tank, tank_cap, tank_val = (55, 30, 84, 128), (10, 8, 174, 16), (40, 164, 114, 26)
        pump, pump_cap, pump_state = (196, 124, 32), (166, 104, 92, 16), (164, 160, 96, 16)
        pipe_y = 140
        bank, bank_cap, bank_val = (290, 30, 84, 128), (245, 8, 174, 16), (275, 164, 114, 26)
        steam_y, ft, ft_cap, ft_val = 100, (435, 10), (391, 64, 88, 16), (388, 116, 94, 22)
        riser_x, kiln_x, zone_w = 474, 544, 150
        kilns = [(14, 32, 82), (132, 150, 70)]
        zlabel, ztemp = (8, 5, 30, 14), (4, 18, 142, 46)
        valve_s, fan_x, fan_s = 16, 1180, 34
        fan_cap, fan_state = (-36, 80, 16), (20, 96, 16)
        kiln_cap, vcap = (240, 16), (11, 14)
        FP = {"cells": (0, 118, 362, 472, 600), "pad": 10, "tag": (8, 16, 13), "tt": (26, 14, 11), "chip": (50, 20, 10.5, 96),
              "pv": (6, 26, 11, 21), "bar": (44, 218, 12, 13, 9), "spl": (8, 14, 11), "step": (30, 26, 24, 50, 15),
              "out": (6, 16, 11), "obar": (28, 5), "pid": (38, 15, 11), "lamp": (58, 18, 10.5, 70)}

    def at(x, y, w, h):
        return {"x": (x + dx) / W, "y": y / H, "width": w / W, "height": h / H}

    def fs(px):
        # px on the canvas it was drawn for, smaller with a smaller drawing
        return "min(%gpx, %.2fcqh, %.2fcqw)" % (px, px * 100.0 / H, px * 100.0 / W)

    PIPE_W = 2
    pipe = {"paint": "#59606a", "width": PIPE_W}
    els = []

    def line(x1, y1, x2, y2, stroke=pipe):
        els.append({"type": "line", "x1": x1 + dx, "y1": y1, "x2": x2 + dx, "y2": y2, "stroke": stroke})

    def rect(x, y, w, h, fill="none", stroke=None):
        els.append({"type": "rect", "x": x + dx, "y": y, "width": w, "height": h, "rx": 2, "fill": {"paint": fill},
                    "stroke": stroke or {"paint": "#454b54", "width": 1}})

    kiln_w = 4 * zone_w
    kiln_mid = [by + bh / 2.0 for _, by, bh in kilns]
    # vat -> pump -> blood bank, then the flow line with its transmitter to the furnaces' header. The
    # riser runs half a pipe's width past both of its elbows, so each corner is filled where the
    # branch meets it (two butt-ended lines leave a notch at the outer corner)
    half = PIPE_W / 2.0
    line(tank[0] + tank[2], pipe_y, pump[0], pipe_y)
    line(pump[0] + pump[2], pipe_y, bank[0], pipe_y)
    line(bank[0] + bank[2], steam_y, riser_x, steam_y)
    line(riser_x, kiln_mid[0] - half, riser_x, kiln_mid[1] + half)
    for m in kiln_mid:
        line(riser_x, m, kiln_x, m)
        line(kiln_x + kiln_w, m, fan_x, m)
    for i, (_, by, bh) in enumerate(kilns):
        rect(kiln_x, by, kiln_w, bh, fill=CARD2)
        if i == 1:
            for z in range(1, 4):
                line(kiln_x + zone_w * z, by, kiln_x + zone_w * z, by + bh, {"paint": "#33383f", "width": 1})
    # The faceplate's cells
    fby, fbh = kilns[0][1], kilns[0][2]
    for cx in FP["cells"][1:-1]:
        line(kiln_x + cx, fby, kiln_x + cx, fby + fbh, {"paint": "#33383f", "width": 1})
    els.append({"type": "circle", "cx": ft[0] + dx, "cy": steam_y, "r": ft[1], "fill": {"paint": CARD}, "stroke": {"paint": "#8b939c", "width": 1.2}})
    els.append({"type": "text", "x": ft[0] + dx, "y": steam_y + ft[1] * 0.36, "text": "FT", "textAnchor": "middle", "fill": {"paint": "#c0c6cd"},
                "style": {"fontSize": "%dpx" % round(ft[1] * 0.9), "fontFamily": FONT}})
    kids = [comp("ia.shapes.svg", "Pipes", {"viewBox": "0 0 %d %d" % (W, H), "preserveAspectRatio": "none", "elements": els},
                 {"x": 0, "y": 0, "width": 1, "height": 1})]

    def tip(c, bind):
        c["meta"]["tooltip"] = {"enabled": True, "text": "", "location": "top", "style": {"fontFamily": FONT, "fontSize": "12px"}}
        c.setdefault("propConfig", {})["meta.tooltip.text"] = bind
        return c

    def val(name, path, box, digits, unit, size, color=TEXT, extra_pc=None):
        p = {"text": "", "style": {"color": color, "fontFamily": FONT, "fontSize": fs(size), "textAlign": "center", "whiteSpace": "nowrap"},
             "textStyle": {}}
        pc = {"props.text": tagb(path, [fmt(digits)] + ([{"type": "expression", "expression": "{value} + ' " + unit + "'"}] if unit else []))}
        if extra_pc:
            pc.update(extra_pc)
        c = comp("ia.display.label", name, p, at(*box), pc)
        kids.append(c)
        return c

    def text(name, t, box, size, color=MUTED, align="center", bind=None, weight="400", spacing="0"):
        c = comp("ia.display.label", name, {"text": t, "style": {"color": color, "fontFamily": FONT, "fontSize": fs(size), "textAlign": align,
                                                              "fontWeight": weight, "letterSpacing": spacing, "whiteSpace": "nowrap"}},
                 at(*box), {"props.text": bind} if bind else None)
        kids.append(c)
        return c

    def driven(c, path):
        # The part's tooltip: what drives it, from its tag's documentation
        return tip(c, tagb(path + ".Documentation"))

    def running(path):
        return tagb(path, [{"type": "expression", "expression": "if({value}, 'Running', 'Stopped')"}])

    def symbol(ctype, name, box, path, extra=None):
        props = {"appearance": "p&id", "state": "running", "orientation": "right",
                 "label": {"text": "", "location": "bottom", "justify": "center"},
                 "value": {"text": "", "location": "bottom", "justify": "center"}, "style": {"color": "#c0c6cd"}}
        if extra:
            props.update(extra)
        pc = {"props.state": tagb(path, [{"type": "expression", "expression": "if({value}, 'running', 'stopped')"}])} if path else None
        c = comp(ctype, name, props, at(*box), pc)
        kids.append(c)
        return c

    def vessel(name, path, box, color):
        # A cylindrical tank whose level is the tag's value (the tank draws no number of its own). Its
        # capacity is a little over 100 %: at exactly its capacity the component draws the liquid red,
        # as if overfilled, and a full magazine is a full vat, not an overfill
        kids.append(comp("ia.display.cylindrical-tank", name, {
            "value": 65, "capacity": 110, "liquidColor": color, "tankColor": "#4a5059", "liquidOpacity": 0.85, "strokeWidth": 1.5,
            "valueDisplay": {"enabled": False, "format": "0.0", "unit": {"enabled": True, "value": "%", "fix": "post"}},
            "style": {"color": TEXT, "fontFamily": FONT}}, at(*box), {"props.value": tagb(path)}))

    # Ammo Vat: the magazine in hand
    vessel("AmmoVat", "DemoPlant/AmmoVat/Level", tank, "#2f6aa3")
    text("AmmoVatL", "Ammo Vat", tank_cap, F["cap"])
    driven(val("AmmoVatV", "DemoPlant/AmmoVat/Level", tank_val, "0", "%", F["tank"]), "DemoPlant/AmmoVat/Level")
    # Stride Pump
    driven(symbol("ia.symbol.pump", "StridePump", (pump[0], pump[1], pump[2], pump[2]), "DemoPlant/StridePump/Running"),
           "DemoPlant/StridePump/Running")
    text("StridePumpL", "Stride Pump", pump_cap, F["cap"])
    text("StridePumpS", "", pump_state, F["small"], color=TEXT, bind=running("DemoPlant/StridePump/Running"))
    # Blood Bank: health, its reading red below 25 (Blood Bank Low)
    vessel("BloodBank", "DemoPlant/BloodBank/Level", bank, "#7a2630")
    text("BloodBankL", "Blood Bank", bank_cap, F["cap"])
    driven(val("BloodBankV", "DemoPlant/BloodBank/Level", bank_val, "0", "%", F["tank"], extra_pc={
        "props.style.color": exprb("if({view.custom.blood} < 25, '#ffb3ae', '" + TEXT + "')"),
        "props.style.backgroundColor": exprb("if({view.custom.blood} < 25, '#3a1416', 'transparent')")}), "DemoPlant/BloodBank/Level")
    # Footwork Flow: the player's speed
    text("FootworkL", "Footwork Flow", ft_cap, F["cap"])
    driven(val("FootworkV", "DemoPlant/FootworkFlow/Rate", ft_val, "0", "u/s", F["flow"]), "DemoPlant/FootworkFlow/Rate")
    # The valves on the furnaces' branches: the Trigger Valve TV-101 open while the player fires
    # (TIC-101's final control element), the Pain Valve while they take damage
    for (folder, _, valve, vname), m in zip(FURNACES, kiln_mid):
        path = "DemoPlant/%s/%s/Open" % (folder, valve)
        v = symbol("ia.symbol.valve", valve, ((riser_x + kiln_x) / 2.0 - valve_s / 2.0, m - valve_s / 2.0, valve_s, valve_s), None,
                   {"state": "default", "valve": "top"})
        driven(v, path)
        v["propConfig"] = dict(v.get("propConfig") or {}, **{"props.state": tagb(path, [{"type": "expression", "expression": "if({value} > 0, 'running', 'stopped')"}])})
        text(valve + "L", vname, (riser_x + 1, m - valve_s / 2.0 - vcap[1] - 1, kiln_x - riser_x - 2, vcap[1]), vcap[0])
    # The furnaces' captions; each one's tooltip says what heats it
    for (folder, name, _, _), (cap_y, _, _), doc in zip(FURNACES, kilns, (TIC + "PV", "DemoPlant/WindupFurnace/Zone3/Temp")):
        driven(text(folder + "T", name.upper(), (kiln_x, cap_y, kiln_cap[0], kiln_cap[1]), F["kiln"], color=TEXT, align="left",
                    weight="600", spacing="1px"), doc)
    faceplate(kids, at, fs, kiln_x, kilns[0][1], FP, text, driven)
    # The Windup Furnace: zone temperatures, Zone 3 lit when above its limit
    by = kilns[1][1]
    for z in range(1, 5):
        x = kiln_x + zone_w * (z - 1)
        text("WZ%dL" % z, "Z%d" % z, (x + zlabel[0], by + zlabel[1], zlabel[2], zlabel[3]), F["zlabel"], color=FAINT, align="left")
        hi = None
        if z == 3:
            hi = {"props.style.backgroundColor": exprb("if({view.custom.wz3} > 76, '#5a1a1c', 'transparent')"),
                  "props.style.border": exprb("if({view.custom.wz3} > 76, '2px solid " + ALARM + "', '2px solid transparent')"),
                  "props.style.color": exprb("if({view.custom.wz3} > 76, '#ffb3ae', '" + TEXT + "')")}
        val("WZ%d" % z, "DemoPlant/WindupFurnace/Zone%d/Temp" % z, (x + ztemp[0], by + ztemp[1], ztemp[2], ztemp[3]), "0.0", "°C",
            F["zone"], extra_pc=hi)
    for (folder, _, _, _), m, k in zip(FURNACES, kiln_mid, (1, 2)):
        # Cardio Fan: running state below it
        fy = m - fan_s / 2.0
        fan = comp("ia.shapes.svg", "CardioFan%d" % k, {"viewBox": "0 0 100 100", "elements": [
            {"type": "circle", "cx": 50, "cy": 50, "r": 46, "fill": {"paint": CARD2}, "stroke": {"paint": "#8b939c", "width": 4}},
            {"type": "path", "d": "M50 50 C44 34 46 16 58 10 C64 22 60 38 50 50 Z", "fill": {"paint": "#c0c6cd"}},
            {"type": "path", "d": "M50 50 C66 44 82 52 84 66 C70 70 58 62 50 50 Z", "fill": {"paint": "#c0c6cd"}},
            {"type": "path", "d": "M50 50 C40 64 24 70 14 60 C22 48 38 46 50 50 Z", "fill": {"paint": "#c0c6cd"}},
            {"type": "circle", "cx": 50, "cy": 50, "r": 7, "fill": {"paint": "#5d646d"}}],
            "style": {"transformOrigin": "50% 50%", "animation": "none"}},
            at(fan_x, fy, fan_s, fan_s),
            {"props.style.animation": tagb("DemoPlant/%s/CardioFan/Speed" % folder, [{"type": "expression", "expression":
                "if({value} >= 1, 'fanspin ' + numberFormat(35 / {value}, '0.00') + 's linear infinite', 'none')"}])})
        kids.append(fan)
        driven(fan, "DemoPlant/%s/CardioFan/Running" % folder)
        cx = fan_x + fan_s / 2.0
        text("CardioFan%dL" % k, "Cardio Fan", (cx - fan_cap[1] / 2.0, m + fan_cap[0], fan_cap[1], fan_cap[2]), F["cap"])
        text("CardioFan%dA" % k, "", (cx - fan_state[1] / 2.0, m + fan_state[0], fan_state[1], fan_state[2]), F["small"], color=TEXT,
             bind=running("DemoPlant/%s/CardioFan/Running" % folder))
    root = comp("ia.container.coord", "root", {"mode": "percent", "style": {"backgroundColor": CARD, "containerType": "size", "overflow": "hidden"}},
                None, children=kids)
    custom, pc = custom_tags(dict({"wz3": "DemoPlant/WindupFurnace/Zone3/Temp", "blood": "DemoPlant/BloodBank/Level"}, **LOOP_TAGS))
    return view(root, custom, pc, size=(int(W), int(H)))


# TIC-101's tags, as the faceplate reads them
LOOP_TAGS = {"pv": TIC + "PV", "sp": TIC + "SP", "band": TIC + "Band", "hi": TIC + "HiLimit", "out": TIC + "Out", "pid": TIC + "PidOut",
             "pidRate": TIC + "PidRate", "mode": TIC + "Mode", "windup": TIC + "Windup", "next": TIC + "NextStepIn"}
BAR_LO, BAR_HI = 64, 80
INBAND = "abs({view.custom.pv} - {view.custom.sp}) <= {view.custom.band}"


def faceplate(kids, at, fs, x0, y0, FP, text, driven):
    """TIC-101's one-row faceplate in the Lead Smelter's box: the loop and its mode, PV over the SP/PV
    bar (the band shaded, SP a line, the High limit dashed), the SP stepper with its countdown to the
    next automatic step, OUT, the PID's figure and the WINDUP lamp. Tooltips: the tags' documentation."""
    c = FP["cells"]
    pad = FP["pad"]

    def box(cell, y, h, w=None, dxx=0):
        x = x0 + c[cell] + pad + dxx
        return (x, y0 + y, w if w is not None else c[cell + 1] - c[cell] - 2 * pad, h)

    # The loop: its tag, its transmitter, its mode
    text("TicTag", "TIC-101", box(0, FP["tag"][0], FP["tag"][1]), FP["tag"][2], color=TEXT, align="left", weight="700", spacing="1px")
    text("TicTT", "TT-101 · Z3", box(0, FP["tt"][0], FP["tt"][1]), FP["tt"][2], align="left")
    chip = text("TicMode", "", box(0, FP["chip"][0], FP["chip"][1], FP["chip"][3]), FP["chip"][2], color=GAME_SOFT, weight="600",
                spacing="0.8px", bind=exprb("{view.custom.mode}"))
    chip["props"]["style"].update({"backgroundColor": GAME_BG, "border": "1px solid " + GAME, "borderRadius": "3px",
                                   "display": "flex", "alignItems": "center", "justifyContent": "center"})
    driven(chip, TIC + "Mode")
    # PV, colored when outside the band
    pv = FP["pv"]
    text("TicPvL", "PV", box(1, pv[0] + (pv[1] - pv[2]) * 0.55, pv[2] + 2, 22), pv[2], align="left")
    pvv = text("TicPv", "", box(1, pv[0], pv[1], dxx=pv[2] * 2.2), pv[3], color=K1, align="left",
               bind=exprb("numberFormat({view.custom.pv}, '0.0') + ' °C'"))
    pvv["propConfig"]["props.style.color"] = exprb("if(" + INBAND + ", '" + TEXT + "', '" + WARN_FG + "')")
    driven(pvv, TIC + "PV")
    # The SP/PV bar, its scale under it
    by, bw, bh, sh, sf = FP["bar"]
    x = lambda v: "max(0, min(%d, (%s - %d) / %d.0 * %d))" % (bw, v, BAR_LO, BAR_HI - BAR_LO, bw)
    xs = lambda v: max(0, min(bw, (v - BAR_LO) / float(BAR_HI - BAR_LO) * bw))
    els = [{"type": "rect", "x": 0, "y": 0, "width": bw, "height": bh, "fill": {"paint": BG}, "stroke": {"paint": LINE, "width": 1}},
           {"type": "rect", "x": 0, "y": 0, "width": 0, "height": bh, "fill": {"paint": "#8b939c", "opacity": 0.22}},
           {"type": "rect", "x": 0, "y": bh * 0.3, "width": 0, "height": bh * 0.4, "fill": {"paint": K1}},
           {"type": "line", "x1": xs(76), "y1": 0, "x2": xs(76), "y2": bh, "stroke": {"paint": ALARM, "width": 1.2, "dashArray": "2 2"}},
           {"type": "line", "x1": 0, "y1": -3, "x2": 0, "y2": bh + 3, "stroke": {"paint": TEXT, "width": 2}}]
    for v in range(BAR_LO, BAR_HI + 1, 4):
        els.append({"type": "line", "x1": xs(v), "y1": bh, "x2": xs(v), "y2": bh + 3, "stroke": {"paint": FAINT, "width": 1}})
        els.append({"type": "text", "x": min(bw - 5, max(5, xs(v))), "y": bh + sh - 1, "text": str(v), "textAnchor": "middle",
                    "fill": {"paint": MUTED}, "style": {"fontSize": "%gpx" % sf, "fontFamily": FONT}})
    bar = comp("ia.shapes.svg", "TicBar", {"viewBox": "0 -3 %d %d" % (bw, bh + sh + 3), "elements": els, "style": {"overflow": "visible"}},
               at(*box(1, by - 3, bh + sh + 3, bw)), {
                   "props.elements[1].x": exprb(x("({view.custom.sp} - {view.custom.band})")),
                   "props.elements[1].width": exprb(x("({view.custom.sp} + {view.custom.band})") + " - " + x("({view.custom.sp} - {view.custom.band})")),
                   "props.elements[2].width": exprb(x("{view.custom.pv}")),
                   "props.elements[2].fill.paint": exprb("if(" + INBAND + ", '" + K1 + "', '" + WARN_FG + "')"),
                   "props.elements[4].x1": exprb(x("{view.custom.sp}")),
                   "props.elements[4].x2": exprb(x("{view.custom.sp}"))})
    bar["meta"]["tooltip"] = {"enabled": True, "text": "", "location": "top", "style": {"fontFamily": FONT, "fontSize": "12px"}}
    bar["propConfig"]["meta.tooltip.text"] = exprb(
        "'PV ' + numberFormat({view.custom.pv}, '0.0') + ' · SP ' + numberFormat({view.custom.sp}, '0.0') + ' ± ' + numberFormat({view.custom.band}, '0.0') + ' °C · High ' + numberFormat({view.custom.hi}, '0.0')")
    kids.append(bar)
    # SP: the countdown to the next automatic step, and the stepper (each click a DemoLink write)
    spl = text("TicSpL", "", box(2, FP["spl"][0], FP["spl"][1]), FP["spl"][2], align="left", bind=exprb(
        "'SP · ' + numberFormat(floor({view.custom.next} / 60), '0') + ':' + numberFormat({view.custom.next} % 60, '00')"))
    driven(spl, TIC + "SP")
    sy, sh2, bwid, vw_, sfs = FP["step"]
    for name, label_, dx_, delta in (("TicSpDown", "−", 0, -1), ("TicSpUp", "+", bwid + vw_, 1)):
        b = comp("ia.input.button", name, {"text": label_, "primary": False, "style": {
            "fontFamily": FONT, "fontSize": fs(sfs), "padding": "0", "minWidth": "0", "minHeight": "0", "lineHeight": "1",
            "backgroundColor": CARD2, "color": TEXT, "border": "1px solid " + LINE,
            "borderRadius": "3px 0 0 3px" if delta < 0 else "0 3px 3px 0"}}, at(*box(2, sy, sh2, bwid, dx_)),
            events=onclick("system.tag.writeBlocking(['[%%s]DemoLink/TIC101SP' %% self.session.custom.gameProvider], [self.view.custom.sp %s 1])"
                           % ("-" if delta < 0 else "+")))
        b["meta"]["tooltip"] = {"enabled": True, "text": "SP %s 1 °C (64 to 74)" % ("−" if delta < 0 else "+"), "location": "top",
                                "style": {"fontFamily": FONT, "fontSize": "12px"}}
        kids.append(b)
    spv = text("TicSp", "", box(2, sy, sh2, vw_, bwid), sfs - 1, color=TEXT, bind=exprb("numberFormat({view.custom.sp}, '0.0')"))
    spv["props"]["style"].update({"backgroundColor": BG, "borderTop": "1px solid " + LINE, "borderBottom": "1px solid " + LINE,
                                  "display": "flex", "alignItems": "center", "justifyContent": "center"})
    # OUT, the PID's figure, WINDUP
    oy, oh, ofs = FP["out"]
    text("TicOutL", "OUT", box(3, oy, oh), ofs, align="left")
    driven(text("TicOut", "", box(3, oy, oh), ofs + 2, color=TEXT, align="right", bind=exprb("numberFormat({view.custom.out}, '0') + ' %'")),
           TIC + "Out")
    kids.append(comp("ia.display.progress", "TicOutBar", {"min": 0, "max": 100, "value": 0, "bar": {"color": GAME}, "track": {"color": "#3a4048"},
                                                         "valueDisplay": {"enabled": False}, "style": {"borderRadius": "1px"}},
                     at(*box(3, FP["obar"][0], FP["obar"][1])), {"props.value": exprb("min(100, {view.custom.out})")}))
    pid = text("TicPid", "", box(3, FP["pid"][0], FP["pid"][1]), FP["pid"][2], align="left", bind=exprb(
        "'PID ' + numberFormat({view.custom.pid}, '0') + ' % · ' + numberFormat({view.custom.pidRate}, '0') + '/min'"))
    driven(pid, TIC + "PidOut")
    ly, lh, lfs, lw = FP["lamp"]
    lamp = text("TicWindup", "WINDUP", box(3, ly, lh, lw), lfs, color=FAINT, weight="600", spacing="0.8px")
    lamp["props"]["style"].update({"border": "1px solid " + LINE, "borderRadius": "3px", "display": "flex", "alignItems": "center",
                                   "justifyContent": "center"})
    lamp["propConfig"] = {"props.style.color": exprb("if({view.custom.windup}, '" + WARN_FG + "', '" + FAINT + "')"),
                          "props.style.backgroundColor": exprb("if({view.custom.windup}, '" + WARN_BG + "', 'transparent')"),
                          "props.style.borderColor": exprb("if({view.custom.windup}, '" + WARN_B + "', '" + LINE + "')")}
    driven(lamp, TIC + "Windup")


# ---------------------------------------------------------------- the trend and the plant KPIs
def styled(key, color, width=None, dash=None, fill="", fill_opacity=None, stroke_opacity=None):
    """A chart column with its look in every state (normal, highlighted, selected, muted)."""
    s = {"stroke": {"color": color, "width": width, "dashArray": dash, "opacity": stroke_opacity}, "fill": {"color": fill, "opacity": fill_opacity}}
    return {"key": key, "color": color, "styles": {"normal": s, "highlighted": s, "selected": s, "muted": s}}


def trend_view():
    # TIC-101 over the last two minutes (DemoPlant/LeadSmelter/TIC101/History, a row a second): PV
    # against SP and its ±2 °C band (a stacked area: the band's bottom unseen, its width shaded), the
    # High limit dashed; OUT in its own strip below, one axis per plot.
    def trend(kind, cols, axis, interp="curveLinear", stack=False):
        return {"visible": True, "type": kind, "series": "loop", "interpolation": interp, "breakLine": True, "stack": stack,
                "radius": 0, "axis": axis, "columns": cols, "baselines": []}

    def axis(name, lo, hi, count):
        return {"name": name, "min": lo, "max": hi, "alignment": "left", "width": 40,
                "label": {"visible": False, "text": "", "offset": 0, "font": {"color": MUTED, "size": 10}},
                "tick": {"color": LINE, "count": count, "label": {"font": {"color": MUTED, "size": 10}, "format": "0"}},
                "grid": {"visible": True, "color": "#2a2e34", "opacity": 1, "dashArray": 0}}
    chart = comp("ia.chart.timeseries", "Loop", {
        "series": [{"name": "loop", "data": []}],
        "plots": [{
            "relativeWeight": 8,
            "trends": [
                trend("area", [styled("BandLo", "transparent", 0, fill="transparent", fill_opacity=0, stroke_opacity=0),
                               styled("BandW", "#8b939c", 0, fill="#8b939c", fill_opacity=0.18, stroke_opacity=0)], "temp", "curveStepAfter", True),
                trend("line", [styled("SP", "#c0c6cd", 1.2, "5 3")], "temp", "curveStepAfter"),
                trend("line", [styled("PV", K1, 2)], "temp")],
            "axes": [axis("temp", 56, 80, 4)],
            "markers": [
                {"visible": True, "type": "line", "axis": "temp", "value": 76,
                 "line": {"color": ALARM, "width": 1, "opacity": 0.9, "dashArray": 4},
                 "label": {"text": "HI 76.0", "position": "start", "font": {"color": ALARM, "size": 10}}}]
        }, {
            "relativeWeight": 1,
            "trends": [trend("line", [styled("OUT", GAME, 1.5)], "out")],
            "axes": [axis("out", 0, 100, 2)],
            "markers": []
        }],
        "title": {"visible": False},
        "timeAxis": {"visible": True, "tickCount": 5, "height": 28, "color": LINE,
                     "tick": {"color": LINE, "label": {"angled": False, "format": "HH:mm:ss", "font": {"color": MUTED, "size": 10}}},
                     "grid": {"visible": False}},
        "timeRange": {"visible": False},
        "enablePanZoom": False,
        "xTrace": {"visible": False},
        "legend": {"visible": False},
        "style": {"backgroundColor": CARD}
    }, {"basis": "200px", "grow": 1}, {"props.series[0].data": tagb(TIC + "History")})
    legend = flex("Legend", "row", [
        label("L1", "— PV", style={"color": K1, "fontSize": "12px", "marginRight": "14px"}),
        label("L2", "- - SP", style={"color": "#c0c6cd", "fontSize": "12px", "marginRight": "14px"}),
        label("L3", "▮ ±2.0 °C", style={"color": MUTED, "fontSize": "12px", "marginRight": "14px"}),
        label("L4", "- - High limit", style={"color": ALARM, "fontSize": "12px", "marginRight": "14px"}),
        label("L5", "— OUT %", style={"color": GAME, "fontSize": "12px"}),
    ], basis="auto", shrink=0, style={"alignItems": "center"})
    root = card("Trend", "TIC-101", "TT-101 · 2 min · °C", None, [chart])
    root["children"][0]["children"].append(legend)
    root["meta"]["name"] = "root"
    return view(root, size=(800, 260))


def spark_markers(last):
    # Only the newest point is marked (the theme's colored first, low and high markers are off)
    off = {"shape": "circle", "size": 0, "stroke": {"color": "transparent", "width": 0, "opacity": 0, "dashArray": ""},
           "fill": {"color": "transparent", "opacity": 0}, "style": {"classes": ""}}
    return {"first": off, "low": dict(off, shape="square"), "high": dict(off, shape="square"),
            "last": {"shape": "circle", "size": 4, "stroke": {"color": last, "width": 0.5, "opacity": 1, "dashArray": ""},
                     "fill": {"color": last, "opacity": 1}, "style": {"classes": ""}}}


def spark_tile(name, title, path, hist, digits, unit, color=TEXT, sub=None, gauge=False, basis="170px"):
    big = label(name + "V", "", style={"fontSize": "24px", "color": color}, bind=tagb(path, [fmt(digits)]))
    unitl = label(name + "U", unit, style={"fontSize": "12px", "color": MUTED, "marginLeft": "4px", "marginTop": "8px"})
    kids = [label(name + "T", title, style={"fontSize": "12px", "color": MUTED}), flex(name + "Row", "row", [big, unitl], basis="34px", shrink=0)]
    if gauge:
        kids = [label(name + "T", title, style={"fontSize": "12px", "color": MUTED}),
                flex(name + "GRow", "row", [
                    comp("ia.chart.simple-gauge", name + "G", {"value": 0, "minValue": 0, "maxValue": 100, "startAngle": 180, "endAngle": 360,
                                                              "arc": {"width": 9, "color": "#7d8590", "cornerRadius": 0},
                                                              "arcBackground": {"color": "#3a4048", "opacity": 1},
                                                              "label": {"visible": False, "size": 12, "units": "", "color": MUTED, "offsetX": 0, "offsetY": 0},
                                                              "animate": True}, {"basis": "70px", "shrink": 0}, {"props.value": tagb(path)}),
                    flex(name + "Col", "column", [flex(name + "Row", "row", [big, unitl], basis="34px", shrink=0),
                                                  label(name + "S", sub or "", style={"fontSize": "11px", "color": MUTED})], grow=1,
                         style={"justifyContent": "flex-end", "marginLeft": "6px", "overflow": "hidden"})], grow=1, style={"overflow": "hidden"})]
    else:
        kids.append(comp("ia.display.sparkline", name + "Spark", {"points": [], "stroke": "", "color": "#9aa3ad", "width": 1.25,
                                                                   "marker": spark_markers(TEXT), "style": {}},
                         {"basis": "40px", "grow": 1}, {"props.points": tagb(hist, [script("return [r['value'] for r in system.dataset.toPyDataSet(value)][-60:]")])}))
    return flex(name, "column", kids, basis=basis, grow=1, style={
        "backgroundColor": CARD, "border": "1px solid " + LINE, "borderRadius": "4px", "padding": "8px 12px", "margin": "5px", "overflow": "hidden"})


def score_tile(name, title, unit, mine, pid, full, tip_text, basis="170px"):
    # TIC-101's score: the player's over the last two minutes, and below it "You" against "PID" as
    # two bars on one scale (full: the scale's top, an expression)
    def num(v):
        return "if(%s < 0, '--', numberFormat(%s, '0'))" % (v, v)
    big = label(name + "V", "", style={"fontSize": "24px", "color": TEXT}, bind=exprb(num(mine)))
    unitl = label(name + "U", unit, style={"fontSize": "12px", "color": MUTED, "marginLeft": "4px", "marginTop": "8px"})
    kids = [label(name + "T", title, style={"fontSize": "12px", "color": MUTED}),
            flex(name + "Row", "row", [big, unitl], basis="32px", shrink=0)]
    for who, v, color in (("You", mine, GAME), ("PID", pid, "#9aa3ad")):
        kids.append(flex(name + who, "row", [
            label(name + who + "L", who, basis="28px", style={"fontSize": "11px", "color": MUTED}),
            comp("ia.display.progress", name + who + "B", {"min": 0, "max": 100, "value": 0, "bar": {"color": color}, "track": {"color": "#3a4048"},
                                                           "valueDisplay": {"enabled": False}, "style": {"borderRadius": "1px", "alignSelf": "center", "height": "5px"}},
                 {"basis": "40px", "grow": 1}, {"props.value": exprb("max(0, %s)" % v), "props.max": exprb(full)}),
            label(name + who + "V", "", basis="34px", style={"fontSize": "11px", "color": TEXT, "textAlign": "right"}, bind=exprb(num(v))),
        ], basis="15px", shrink=0, style={"alignItems": "center"}))
    t = flex(name, "column", kids, basis=basis, grow=1, style={
        "backgroundColor": CARD, "border": "1px solid " + LINE, "borderRadius": "4px", "padding": "8px 12px", "margin": "5px", "overflow": "hidden"})
    t["meta"]["tooltip"] = {"enabled": True, "text": tip_text, "location": "top", "style": {"fontFamily": FONT, "fontSize": "12px"}}
    return t


def plant_kpis_view():
    # TIC-101's scores (the player's against the PID's), then the plant's rates, which are the
    # game's under plant names; each rate's tooltip is a short line on the game value (the tag's
    # documentation, which the module writes from its bindings)
    def tipped(tile, path):
        tile["meta"]["tooltip"] = {"enabled": True, "text": "", "location": "top", "style": {"fontFamily": FONT, "fontSize": "12px"}}
        tile["propConfig"] = {"meta.tooltip.text": tagb(path + ".Documentation")}
        return tile

    root = flex("root", "column", [
        flex("Row1", "row", [
            score_tile("Iae", "IAE · 2 min", "°C·s", "{view.custom.iae}", "{view.custom.iaePid}",
                       "max(1, max({view.custom.iae}, {view.custom.iaePid}) * 1.1)",
                       "Integral of the absolute error, |SP − PV| over the last 2 minutes: yours against the PID's on its own furnace (lower wins)"),
            score_tile("InTol", "In Tolerance · 2 min", "%", "{view.custom.inTol}", "{view.custom.inTolPid}", "100",
                       "Time within ±2 °C of SP over the last 2 minutes: yours against the PID's"),
        ], grow=1),
        flex("Row2", "row", [
            tipped(spark_tile("FragsShipped", "Frags Shipped", "DemoPlant/Kpi/FragsShipped", "DemoPlant/Kpi/FragsShippedHistory", "0", ""),
                   "DemoPlant/Kpi/FragsShipped"),
            tipped(spark_tile("ManDowns", "Man Downs", "DemoPlant/Kpi/ManDowns", "DemoPlant/Kpi/ManDownsHistory", "0", ""),
                   "DemoPlant/Kpi/ManDowns"),
        ], grow=1),
    ], style={"backgroundColor": BG})
    custom, pc = custom_tags({"iae": TIC + "Iae", "iaePid": TIC + "IaePid", "inTol": TIC + "InTol", "inTolPid": TIC + "InTolPid"})
    return view(root, custom, pc, size=(360, 230))


# ---------------------------------------------------------------- the featured player
def featured_view(compact):
    def tile(name, title, kids, basis="150px"):
        return flex(name, "column", [label(name + "T", title, style={"fontSize": "12px", "color": MUTED})] + kids,
                    basis=basis, grow=1, style={"backgroundColor": CARD2, "border": "1px solid " + LINE, "borderRadius": "4px",
                                                "padding": "7px 11px", "margin": "4px", "minWidth": "120px", "overflow": "hidden",
                                                **({"height": "80px", "maxHeight": "80px"} if compact else {})})

    def gauge_tile(name, title, path, unit, sub_bind):
        g = comp("ia.chart.simple-gauge", name + "G", {"value": 0, "minValue": 0, "maxValue": 100, "startAngle": 180, "endAngle": 360,
                                                      "arc": {"width": 7, "color": "#9aa3ad", "cornerRadius": 0},
                                                      "arcBackground": {"color": "#3a4048", "opacity": 1},
                                                      "label": {"visible": False, "size": 12, "units": "", "color": MUTED, "offsetX": 0, "offsetY": 0},
                                                      "animate": True}, {"basis": "48px", "shrink": 0}, {"props.value": tagb(path)})
        v = flex(name + "VR", "row", [label(name + "V", "", style={"fontSize": "20px"}, bind=tagb(path)),
                                      label(name + "U", unit, style={"fontSize": "11px", "color": MUTED, "marginLeft": "3px", "marginTop": "8px"})],
                 basis="30px", shrink=0)
        return tile(name, title, [flex(name + "Row", "row", [g, flex(name + "Col", "column", [v, label(name + "S", "", style={"fontSize": "11px", "color": MUTED, "whiteSpace": "nowrap"}, bind=sub_bind)],
                                                                    grow=1, style={"justifyContent": "flex-end", "marginLeft": "6px", "overflow": "hidden"})], grow=1, style={"overflow": "hidden"})])

    # The joke: the player's health on the very gauge a plant's fan load would use, and frags on a
    # flow meter's sparkline tile
    health = gauge_tile("Health", "Health", "Featured/Health", "HP", exprb("if({view.custom.alive}, 'alive', if({view.custom.label} = 'Player 1', 'dead', '--'))"))
    armor = gauge_tile("Armor", "HEV suit", "Featured/Armor", "%", exprb("if({view.custom.armor} > 0, 'charged', if({view.custom.label} = 'Player 1', 'empty', '--'))"))
    weapon = tile("Weapon", "Weapon · ammo", [
        flex("WRow", "row", [label("WName", "", style={"fontSize": "20px"}, bind=tagb("Featured/Weapon")),
                             label("WAmmo", "", style={"fontSize": "12px", "color": MUTED, "marginLeft": "6px", "marginTop": "6px"},
                                   bind=exprb("if({view.custom.clip} > 0 || {view.custom.reserve} > 0, {view.custom.clip} + ' / ' + {view.custom.reserve}, '')"))],
             basis="30px", shrink=0),
        comp("ia.display.progress", "WBar", {"min": 0, "max": 17, "value": 0, "bar": {"color": "#9aa3ad"}, "track": {"color": "#3a4048"},
                                             "valueDisplay": {"enabled": False}, "style": {"marginTop": "8px"}},
             {"basis": "6px", "shrink": 0}, {"props.value": exprb("{view.custom.clip}"),
                                             "props.max": exprb("max({view.custom.clip}, 17)")})])
    frags = tile("Frags", "Frags", [
        label("FragsV", "", style={"fontSize": "22px"}, bind=tagb("Featured/Frags")),
        comp("ia.display.sparkline", "FragsSpark", {"points": [], "color": "#9aa3ad", "width": 1.25, "marker": spark_markers(GAME_SOFT), "style": {}},
             {"basis": "30px", "grow": 1}, {"props.points": exprb("{view.custom.fragHistory}")})])
    kd = tile("KD", "Deaths · rank", [
        label("KDV", "", style={"fontSize": "22px"}, bind=exprb("{view.custom.deaths}")),
        label("KDS", "", style={"fontSize": "11px", "color": MUTED}, bind=exprb(
            "'K/D ' + numberFormat({view.custom.kd}, '0.00') + if({view.custom.rank} > 0, ' · ' + {view.custom.rank} + ' of ' + {view.custom.players}, '')"))])
    level = tile("Level", "Map · time", [
        label("LevelV", "", style={"fontSize": "20px"}, bind=exprb("if(len({view.custom.levelName}) > 0, {view.custom.levelName}, '--')")),
        label("LevelS", "", style={"fontSize": "11px", "color": MUTED}, bind=exprb(
            "numberFormat(floor({view.custom.levelTime} / 60), '0') + ':' + numberFormat({view.custom.levelTime} % 60, '00') + ' in'"
            " + if({view.custom.timeLeft} >= 0, ' · ' + numberFormat(floor({view.custom.timeLeft} / 60), '0') + ':' + numberFormat({view.custom.timeLeft} % 60, '00') + ' left', '')"))],
        basis="170px")
    # The compass: a dial drawn once, a needle turned by the player's heading (CSS transition: it turns smoothly between the 5 updates a second)
    dial = []
    for i in range(0, 360, 30):
        import math
        a = math.radians(i)
        r1, r2 = (40, 46) if i % 90 else (36, 46)
        dial.append({"type": "line", "x1": 50 + r1 * math.sin(a), "y1": 50 - r1 * math.cos(a), "x2": 50 + r2 * math.sin(a), "y2": 50 - r2 * math.cos(a),
                     "stroke": {"paint": "#6b737d" if i % 90 else "#aab2bb", "width": 1.5}})
    dial.insert(0, {"type": "circle", "cx": 50, "cy": 50, "r": 46, "fill": {"paint": "#1a1d22"}, "stroke": {"paint": "#3a4048", "width": 1.5}})
    for t, x, y in (("N", 50, 26), ("E", 76, 54), ("S", 50, 82), ("W", 24, 54)):
        dial.append({"type": "text", "x": x, "y": y, "text": t, "textAnchor": "middle", "fill": {"paint": "#aab2bb" if t != "N" else GAME},
                     "style": {"fontSize": "10px", "fontFamily": FONT, "fontWeight": "600"}})
    needle = [{"type": "polygon", "points": "50,10 55,50 50,56 45,50", "fill": {"paint": GAME}, "stroke": {"paint": GAME, "width": 0.5}},
              {"type": "circle", "cx": 50, "cy": 50, "r": 3.5, "fill": {"paint": "#d7dbe0"}}]
    compass = comp("ia.container.coord", "Compass", {"mode": "percent", "aspectRatio": "1:1", "style": {"overflow": "hidden"}}, {"basis": "76px", "shrink": 0}, children=[
        comp("ia.shapes.svg", "Dial", {"viewBox": "0 0 100 100", "elements": dial}, {"x": 0, "y": 0, "width": 1, "height": 1}),
        comp("ia.shapes.svg", "Needle", {"viewBox": "0 0 100 100", "elements": needle,
                                         "style": {"transition": "transform 0.22s linear", "transformOrigin": "50% 50%"}},
             {"x": 0, "y": 0, "width": 1, "height": 1},
             {"props.style.transform": exprb("'rotate(' + {view.custom.yawSmooth} + 'deg)'")}),
    ])
    heading = tile("Heading", "Heading · view", [
        flex("HRow", "row", [compass, flex("HCol", "column", [
            label("HV", "", style={"fontSize": "20px"}, bind=exprb("numberFormat({view.custom.yaw}, '000') + '°'")),
            label("HP", "", style={"fontSize": "11px", "color": MUTED}, bind=exprb("'pitch ' + numberFormat({view.custom.pitch}, '0') + '°'"
                                                                           + (" + ' · ' + numberFormat({view.custom.speed}, '0') + ' u/s'" if compact else ""))),
        ] + ([] if compact else [
            label("HS", "", style={"fontSize": "11px", "color": MUTED}, bind=exprb("numberFormat({view.custom.speed}, '0') + ' u/s'"))]), grow=1, style={"justifyContent": "center", "marginLeft": "8px", "overflow": "hidden"})], grow=1, style={"overflow": "hidden"})], basis="190px")
    # The radar: the other players around the featured one, north up, 1500 map units to the edge; no names
    radar = tile("Radar", "Radar · 1500 u", [
        comp("ia.shapes.svg", "RadarSvg", {"viewBox": "0 0 100 100", "elements": [], "style": {}}, {"basis": "84px", "grow": 1},
             {"props.elements": {"binding": {"type": "expr-struct", "config": {"struct": {
                 "r": "{view.custom.radar}", "h": "{view.custom.yaw}"}, "waitOnAll": False},
                 "transforms": [script("""
import math
els = [{"type": "circle", "cx": 50, "cy": 50, "r": 46, "fill": {"paint": "#1a1d22"}, "stroke": {"paint": "#3a4048", "width": 1}},
       {"type": "circle", "cx": 50, "cy": 50, "r": 23, "fill": {"paint": "none"}, "stroke": {"paint": "#2e333a", "width": 1}},
       {"type": "line", "x1": 50, "y1": 4, "x2": 50, "y2": 96, "stroke": {"paint": "#2e333a", "width": 0.6}},
       {"type": "line", "x1": 4, "y1": 50, "x2": 96, "y2": 50, "stroke": {"paint": "#2e333a", "width": 0.6}}]
h = value.get("h")
if h is not None:
    a = math.radians(float(h))
    els.append({"type": "line", "x1": 50, "y1": 50, "x2": 50 + 40 * math.sin(a), "y2": 50 - 40 * math.cos(a), "stroke": {"paint": "%s", "width": 1.5}})
r = value.get("r")
if r is not None:
    for row in system.dataset.toPyDataSet(r):
        dx, dy = float(row["DX"]), float(row["DY"])
        d = math.hypot(dx, dy)
        if d > 1500:
            dx, dy = dx * 1500 / d, dy * 1500 / d
        els.append({"type": "circle", "cx": 50 + dx / 1500.0 * 44, "cy": 50 - dy / 1500.0 * 44, "r": 3 if row["Alive"] else 2,
                    "fill": {"paint": "%s" if row["Alive"] else "#4a5059"}})
els.append({"type": "circle", "cx": 50, "cy": 50, "r": 3.2, "fill": {"paint": "%s"}})
return els""" % (GAME, OTHER, GAME))]}}})], basis="130px")
    tiles = [health, armor, weapon, frags, kd, level, heading, radar]
    body = flex("Tiles", "row", tiles, grow=1, extra={"wrap": "wrap"} if compact else None, style={"marginLeft": "-4px", "marginRight": "-4px", "overflow": "hidden", "alignContent": "flex-start"})
    root = card("root", "Featured player", "Player 1", "[GameHalfLife]Featured", [body], badge_game=True,
                extra_style={"margin": "0", "height": "100%"}, dense=compact)
    root["children"][0]["children"][1]["propConfig"] = {"props.text": exprb("{view.custom.label}")}
    custom, pc = custom_tags({
        "alive": "Featured/Alive", "armor": "Featured/Armor", "clip": "Featured/AmmoClip", "reserve": "Featured/AmmoReserve",
        "frags": "Featured/Frags", "deaths": "Featured/Deaths", "kd": "Featured/KD", "rank": "Featured/Rank", "players": "Featured/Players",
        "levelName": "Featured/LevelName", "levelTime": "Featured/LevelTime", "timeLeft": "Featured/TimeLeft", "yaw": "Featured/Yaw",
        "yawSmooth": "Featured/YawSmooth", "pitch": "Featured/Pitch", "speed": "Featured/Speed", "radar": "Featured/Radar",
        "label": "Featured/Label"})
    custom["fragHistory"] = []
    pc["custom.frags"]["onChange"] = {"enabled": None, "script": "\th = list(self.custom.fragHistory or [])\n\tif currentValue is not None and currentValue.value is not None:\n\t\th.append(currentValue.value)\n\tself.custom.fragHistory = h[-40:]"}
    return view(root, custom, pc, size=(1340, 160))


# ---------------------------------------------------------------- alarms
def alarm_table(name, source, priorities, compact, toolbar=True):
    return comp("ia.display.alarmstatustable", name, {
        "refreshRate": 1000,
        "enableShelve": False,
        "enableDetails": False,
        "toolbar": {"enabled": toolbar, "enableActiveTab": True, "enableShelvedTab": True, "enableFilter": True, "toggleableFilter": False,
                    "enableFilterResults": False, "enablePreFilters": False, "enableConfiguration": False},
        "filters": {"active": {"text": "", "states": {"activeUnacked": True, "activeAcked": True, "clearUnacked": True, "clearAcked": False},
                               "priorities": priorities, "conditions": {"source": source, "displayPath": "", "provider": ""},
                               "results": {"enabled": False, "data": []}},
                    "shelved": {"text": "", "results": {"enabled": False, "data": []}}},
        "dateFormat": "HH:mm:ss",
        "pager": {"enabled": False},
        "columns": {"active": {
            "activeTime": {"enabled": True, "sort": "none", "width": 110, "strictWidth": True, "order": 0},
            "displayPath": {"enabled": True, "sort": "none", "width": 360, "strictWidth": False, "order": 1},
            "priority": {"enabled": True, "sort": "descending", "width": 110, "strictWidth": True, "order": 2},
            "state": {"enabled": True, "sort": "descending", "width": 190, "strictWidth": False, "order": 3},
            "source": {"enabled": False, "sort": "none", "width": 200, "strictWidth": False, "order": 4},
            "name": {"enabled": False, "sort": "none", "width": "", "strictWidth": False, "order": 6},
            "eventValue": {"enabled": True, "sort": "none", "width": 90, "strictWidth": True, "order": 5}}},
        "style": {"backgroundColor": CARD, "fontFamily": FONT, "fontSize": "13px"}
    }, {"basis": "100px", "grow": 1})


def plant_alarms_view(compact):
    pri = {"diagnostic": False, "low": True, "medium": True, "high": True, "critical": True}
    root = card("root", "Plant alarms", "", None,
                [alarm_table("PlantAlarms", "*DemoPlant*", pri, compact)], extra_style={"margin": "0", "height": "100%"}, dense=compact)
    return view(root, size=(1340, 180))


# ---------------------------------------------------------------- game events
def game_events_view(compact):
    def stat(name, title, bind):
        return flex(name, "column", [label(name + "T", title, style={"fontSize": "11px", "color": MUTED}),
                                     label(name + "V", "", style={"fontSize": "20px"}, bind=bind)], basis="33%", grow=1)

    def led(name, title, on_expr):
        dot = label(name + "D", "●", style={"fontSize": "13px", "marginRight": "7px"})
        dot["propConfig"] = {"props.style.color": exprb("if(" + on_expr + ", '" + GAME + "', '" + FAINT + "')")}
        box = flex(name, "row", [dot, label(name + "T", title, style={"fontSize": "13px"})], basis="auto", shrink=0,
                   style={"alignItems": "center", "border": "1px solid " + LINE, "borderRadius": "3px", "padding": "3px 10px", "marginRight": "8px"})
        box["propConfig"] = {"props.style.borderColor": exprb("if(" + on_expr + ", '" + GAME + "', '" + LINE + "')"),
                             "props.style.backgroundColor": exprb("if(" + on_expr + ", '" + GAME_BG + "', 'transparent')")}
        return box

    big, big_lh = ("30px", "34px") if compact else ("34px", "38px")
    # The race to the frag limit: the leader's frags against the limit, and the map's time left
    score = flex("Score", "row", [
        flex("Lead", "column", [label("LeadT", "Leader", style={"fontSize": "11px", "color": MUTED}),
                                label("LeadV", "", style={"fontSize": big, "lineHeight": big_lh}, bind=exprb("{view.custom.leader}"))], basis="56px", shrink=0),
        label("Slash", "/", style={"fontSize": "26px", "color": FAINT, "margin": "14px 10px 0 4px"}),
        flex("Limit", "column", [label("LimitT", "Frag limit", style={"fontSize": "11px", "color": MUTED}),
                                 label("LimitV", "", style={"fontSize": big, "lineHeight": big_lh},
                                       bind=exprb("if({view.custom.limit} > 0, toStr({view.custom.limit}), '--')"))], basis="70px", shrink=0),
        flex("TimeCol", "column", [
            label("Time", "", style={"fontSize": "13px", "fontWeight": "600", "textAlign": "right"},
                  bind=exprb("if({view.custom.timeLeft} >= 0, numberFormat(floor({view.custom.timeLeft} / 60), '0') + ':' + numberFormat({view.custom.timeLeft} % 60, '00') + ' left', 'No time limit')")),
            label("Map", "", style={"fontSize": "12px", "color": MUTED, "textAlign": "right"}, bind=exprb(
                "if(len({view.custom.map}) > 0, 'on ' + {view.custom.map}, '')"))],
             grow=1, style={"justifyContent": "center", "alignItems": "flex-end"}),
    ], basis="50px" if compact else "58px", shrink=0)
    leds = flex("Leds", "row", [led("FragLimit", "Frag Limit", "{view.custom.fragLimit}"),
                                led("Streak", "Kill Streak", "{view.custom.kills10} > 5"),
                                led("Running", "Match Running", "{view.custom.running} > 0")], basis="30px" if compact else "34px", shrink=0,
                style={"alignItems": "center", "margin": "4px 0"})
    stats = flex("Stats", "row", [
        stat("Kills", "Kills", exprb("{view.custom.kills}")),
        stat("Deaths", "Deaths", exprb("{view.custom.deaths}")),
        stat("Suicides", "Suicides", exprb("{view.custom.suicides}")),
        stat("People", "Players", exprb("{view.custom.people}")),
        stat("Matches", "Matches", exprb("{view.custom.running}")),
        stat("Started", "Started", exprb("{view.custom.started}")),
    ], basis="84px", shrink=0, extra={"wrap": "wrap"})
    bar = flex("K10", "row", [
        label("K10T", "Kills, last 10 s", style={"fontSize": "12px", "color": MUTED}, basis="110px", shrink=0),
        comp("ia.display.progress", "K10Bar", {"min": 0, "max": 10, "value": 0, "bar": {"color": GAME}, "track": {"color": "#3a4048"},
                                               "valueDisplay": {"enabled": False}, "style": {"height": "8px", "borderRadius": "4px", "alignSelf": "center"}},
             {"basis": "60px", "grow": 1}, {"props.value": exprb("{view.custom.kills10}")}),
        label("K10V", "", style={"fontSize": "12px", "color": MUTED, "marginLeft": "10px"}, bind=exprb("{view.custom.kills10} + ' / 10'")),
    ], basis="22px" if compact else "24px", shrink=0, style={"alignItems": "center"})
    last = flex("Last", "column", [
        label("LastT", "", style={"fontSize": "11px", "color": MUTED}, bind=exprb("'Last event · ' + if(isNull({view.custom.lastTime}), '--', dateFormat({view.custom.lastTime}, 'HH:mm:ss'))")),
        label("LastV", "", style={"fontSize": "13px"}, bind=exprb("{view.custom.last}")),
    ], basis="36px", shrink=0, style={"marginTop": "4px"})
    table = comp("ia.display.table", "Recent", {
        "data": [], "enableHeader": True, "virtualized": False, "selection": {"enableRowSelection": False},
        "columns": [
            {"field": "Time", "visible": True, "render": "date", "dateFormat": "HH:mm:ss", "width": 70, "strictWidth": True, "header": {"title": "Time"},
             "justify": "left", "style": {"classes": ""}},
            {"field": "Type", "visible": True, "width": 110, "strictWidth": True, "header": {"title": "Type"}, "justify": "left",
             "style": {"color": GAME_SOFT}},
            {"field": "Text", "visible": True, "header": {"title": "Event"}, "justify": "left"},
            {"field": "Match", "visible": False}],
        "pager": {"top": False, "bottom": False},
        "style": {"backgroundColor": CARD, "fontFamily": FONT, "fontSize": "12px", "border": "1px solid " + LINE}
    }, {"basis": "120px", "grow": 1}, {"props.data": tagb("Totals/RecentEvents", [script("""
# The newest three (newest first), so the table never needs a scrollbar
if value is None or value.getRowCount() <= 3:
    return value
return system.dataset.deleteRows(value, range(3, value.getRowCount()))""")])})
    game_alarms = comp("ia.display.alarmstatustable", "GameAlarms", {
        "refreshRate": 1000, "enableShelve": False, "enableDetails": False, "enableAcknowledge": False, "enableHeader": False,
        "toolbar": {"enabled": False},
        "filters": {"active": {"text": "", "states": {"activeUnacked": True, "activeAcked": True, "clearUnacked": False, "clearAcked": False},
                               "priorities": {"diagnostic": True, "low": False, "medium": False, "high": False, "critical": False},
                               "conditions": {"source": "*Totals*", "displayPath": "", "provider": ""}, "results": {"enabled": False, "data": []}},
                    "shelved": {"text": "", "results": {"enabled": False, "data": []}}},
        "pager": {"enabled": False}, "dateFormat": "HH:mm:ss",
        "columns": {"active": {"activeTime": {"enabled": False, "sort": "none", "width": 90, "strictWidth": False, "order": 0},
                               "displayPath": {"enabled": True, "sort": "none", "width": 200, "strictWidth": False, "order": 1},
                               "priority": {"enabled": True, "sort": "none", "width": 80, "strictWidth": True, "order": 2},
                               "state": {"enabled": True, "sort": "none", "width": 150, "strictWidth": True, "order": 3},
                               "source": {"enabled": False, "sort": "none", "width": 200, "strictWidth": False, "order": 4},
                               "name": {"enabled": False, "sort": "none", "width": "", "strictWidth": False, "order": 6}}},
        "rowStyles": {"activeUnacked": {"base": {"backgroundColor": GAME_BG, "color": GAME_TEXT, "classes": ""},
                                        "priorities": {"diagnostic": {"backgroundColor": GAME_BG, "color": GAME_TEXT}}},
                      "activeAcked": {"base": {"backgroundColor": GAME_BG, "color": GAME_TEXT, "classes": ""},
                                      "priorities": {"diagnostic": {"backgroundColor": GAME_BG, "color": GAME_TEXT}}}},
        "style": {"backgroundColor": CARD, "fontFamily": FONT, "fontSize": "12px"}
    }, {"basis": "56px", "shrink": 0})
    # Wide, the table of recent events (its first row is the last event) and the game's alarms below
    # it; compact, the last event alone, and the game's alarms keep to their Frag Limit light: the card
    # has room for no more
    if not compact:
        game_alarms["props"]["style"]["marginTop"] = "6px"
    body = [score, leds, stats, bar] + ([last] if compact else [table, game_alarms])
    root = card("root", "Game events", "Half-Life · crossfire", "[GameHalfLife]", body, badge_game=True,
                extra_style={"margin": "0", "height": "100%"}, dense=compact)
    root["children"][0]["children"][1]["propConfig"] = {"props.text": exprb(
        "'Half-Life · ' + if(len({view.custom.map}) > 0, {view.custom.map}, 'no match')")}
    custom, pc = custom_tags({
        "leader": "Featured/FragLeader", "limit": "Featured/FragLimit", "timeLeft": "Featured/TimeLeft", "map": "Featured/Map",
        "fragLimit": "Totals/FragLimitReached", "kills10": "Totals/KillsLast10s", "running": "Totals/MatchesRunning",
        "kills": "Totals/Kills", "deaths": "Totals/Deaths", "suicides": "Totals/Suicides", "people": "Totals/PlayersOnline",
        "started": "Totals/MatchesStarted", "last": "Totals/LastEvent", "lastTime": "Totals/LastEventTime"})
    return view(root, custom, pc, size=(540, 560))


# ---------------------------------------------------------------- game link
def game_link_view(compact):
    def write(path, value):
        return onclick("system.tag.writeBlocking(['[%%s]DemoLink/%s' %% self.session.custom.gameProvider], [%s])" % (path, value))

    def button(name, text, path, value, primary=False, danger=False, basis="auto"):
        style = {"fontFamily": FONT, "fontSize": "13px", "fontWeight": "600", "margin": "4px", "borderRadius": "3px",
                 "backgroundColor": GAME_BG if primary else CARD2, "color": GAME_TEXT if primary else TEXT,
                 "border": "1px solid " + (GAME if primary else LINE)}
        if danger:
            style.update({"backgroundColor": "#3a1416", "border": "1px solid #8a2a2a", "color": "#ffb3ae"})
        return comp("ia.input.button", name, {"text": text, "primary": False, "style": style}, {"basis": basis, "grow": 1},
                    events=write(path, value))

    def section(t):
        return label("Sec", t, style={"fontSize": "11px", "color": MUTED, "letterSpacing": "1px", "textTransform": "uppercase",
                                      "marginTop": "4px" if compact else "8px"})

    trip = button("Trip", "Trip: Integral Windup", "TripFurnace", "True", danger=True)
    trip["propConfig"] = {
        "props.text": exprb("if({view.custom.trip}, 'Tripped · clears in ' + numberFormat(floor(max(0, secondsBetween(now(1000), {view.custom.tripEnds})) / 60), '0') + ':' + numberFormat(max(0, secondsBetween(now(1000), {view.custom.tripEnds})) % 60, '00'), 'Trip: Integral Windup')"),
        "props.style.backgroundColor": exprb("if({view.custom.trip}, '" + ALARM + "', '#3a1416')"),
        "props.style.color": exprb("if({view.custom.trip}, '#ffffff', '#ffb3ae')")}
    chat_field = comp("ia.input.text-field", "ChatText", {"text": "Shift change in 5 minutes. Finish the map.", "placeholder": "A line for everyone in the match",
                                                          "deferUpdates": False,
                                                          "style": {"backgroundColor": BG, "color": TEXT, "border": "1px solid " + LINE,
                                                                    "fontFamily": FONT, "fontSize": "13px", "margin": "4px", "padding": "0 10px"}},
                      {"basis": "200px", "grow": 1})
    send = comp("ia.input.button", "Send", {"text": "Send", "primary": False, "style": {
        "fontFamily": FONT, "fontSize": "13px", "fontWeight": "600", "margin": "4px", "backgroundColor": GAME_BG, "color": GAME_TEXT,
        "border": "1px solid " + GAME, "borderRadius": "3px"}}, {"basis": "110px", "shrink": 0},
        events=onclick("system.tag.writeBlocking(['[%s]DemoLink/Chat' % self.session.custom.gameProvider], [self.getSibling('ChatText').props.text])"))
    row_h = "40px" if compact else "44px"
    restart = button("Restart", "Restart Map", "RestartLevel", "True", primary=True)
    # The last command and its result on one line: the result first, the tag written after it (the
    # whole line in the tooltip when it's cut short)
    log_text = ("if(len({view.custom.lastCommand}) = 0, 'No command yet', if(left({view.custom.lastResult}, 2) = 'OK', 'OK ', 'NO ')"
                " + if(isNull({view.custom.lastTime}), '', dateFormat({view.custom.lastTime}, 'HH:mm:ss'))"
                " + '  ' + replace(replace({view.custom.lastResult}, 'OK: ', ''), 'Refused: ', 'refused: ')"
                " + '  · DemoLink/' + {view.custom.lastCommand})")
    log = label("Log", "", basis="18px", style={"fontFamily": MONO, "fontSize": "12px", "color": "#9fbf5a", "marginTop": "6px"},
                bind=exprb(log_text))
    log["propConfig"]["props.style.color"] = exprb(
        "if(left({view.custom.lastResult}, 2) = 'OK' || len({view.custom.lastCommand}) = 0, '#9fbf5a', '" + ALARM + "')")
    log["meta"]["tooltip"] = {"enabled": True, "text": "", "location": "top", "style": {"fontFamily": MONO, "fontSize": "12px"}}
    log["propConfig"]["meta.tooltip.text"] = exprb(log_text)
    body = [
        section("Plant"),
        flex("PlantRow", "row", [trip, button("Clear", "Clear", "ClearTrip", "True", basis="120px")], basis=row_h, shrink=0),
        section("Chat to the match"), flex("ChatRow", "row", [chat_field, send], basis=row_h, shrink=0),
        section("Match"), flex("MatchRow", "row", [restart], basis=row_h, shrink=0),
    ]
    log["props"]["style"]["marginTop"] = "6px" if compact else "14px"
    body.append(log)
    root = card("root", "Game link", "", "[GameHalfLife]DemoLink", body, badge_game=True,
                extra_style={"margin": "0", "height": "100%"}, dense=compact)
    custom, pc = custom_tags({"trip": "DemoPlant/Trip/Active", "tripEnds": "DemoPlant/Trip/Ends", "lastCommand": "DemoLink/LastCommand",
                              "lastResult": "DemoLink/LastResult", "lastTime": "DemoLink/LastTime"})
    return view(root, custom, pc, size=(540, 400))


# ---------------------------------------------------------------- the pages
def embed(name, path, basis=None, grow=0, shrink=1, style=None):
    return comp("ia.display.view", name, {"path": path, "useDefaultViewWidth": False, "useDefaultViewHeight": False,
                                          "style": dict({"margin": "5px", "overflow": "hidden"}, **(style or {}))},
                {"basis": basis or "auto", "grow": grow, "shrink": shrink})


def process_card(compact, style=None):
    # The badge: the line's state, which follows the featured player's life
    c = card("Process", "Process overview", "", "Line --",
             [embed("ProcessView", "Demo/ProcessCompact" if compact else "Demo/Process", grow=1, style={"margin": "0"})],
             basis="172px" if compact else "290px", shrink=0, extra_style=style, dense=compact, badge_game=True)
    badge = c["children"][0]["children"][2]
    badge["propConfig"] = {"props.text": tagb("DemoPlant/Line/State", [{"type": "expression", "expression": "'Line: ' + {value}"}]),
                           "props.style.color": tagb("DemoPlant/Line/ManDown", [{"type": "expression",
                                                     "expression": "if({value}, '#f0c36a', '" + GAME_SOFT + "')"}]),
                           "props.style.borderColor": tagb("DemoPlant/Line/ManDown", [{"type": "expression",
                                                           "expression": "if({value}, '#8a6a1f', '" + GAME + "')"}])}
    return c


def wide_view():
    left = flex("Left", "column", [
        process_card(False),
        flex("Mid", "row", [embed("TrendView", "Demo/Trend", grow=1, style={"margin": "0"}),
                            embed("KpiView", "Demo/PlantKpis", basis="360px", shrink=0, style={"margin": "0"})], basis="230px", shrink=0),
        embed("FeaturedView", "Demo/Player/HalfLife", basis="152px", shrink=0),
        embed("AlarmsView", "Demo/PlantAlarms", grow=1),
    ], grow=1)
    right = flex("Right", "column", [embed("GameEventsView", "Demo/Game/HalfLife", grow=1),
                                     embed("GameLinkView", "Demo/GameLink/HalfLife", basis="400px", shrink=0)], basis="540px", shrink=0)
    return view(flex("root", "row", [left, right], style={"backgroundColor": BG, "padding": "4px", "overflow": "hidden"}), size=(1920, 990))


def compact_view():
    # Half a 1920x1080 screen: every card sized so its content fits, and the plant alarm table keeps
    # room for its toolbar (Acknowledge), its header and two alarms
    m = {"margin": "3px"}
    root = flex("root", "column", [
        process_card(True, m),
        embed("FeaturedView", "Demo/Player/HalfLifeCompact", basis="220px", shrink=0, style=m),
        flex("Row", "row", [embed("GameEventsView", "Demo/Game/HalfLifeCompact", grow=1, basis="50%", style=m),
                            embed("GameLinkView", "Demo/GameLink/HalfLifeCompact", grow=1, basis="50%", style=m)], basis="282px", shrink=0),
        embed("AlarmsView", "Demo/PlantAlarmsCompact", grow=1, basis="140px", style=m),
    ], style={"backgroundColor": BG, "padding": "4px", "overflow": "hidden"})
    return view(root, size=(960, 1000))


def overview_view():
    bp = comp("ia.container.breakpt", "Layout", {"breakpoint": 1200, "determinant": "width", "style": {}}, {"basis": "100px", "grow": 1},
              children=[
                  comp("ia.display.view", "Compact", {"path": "Demo/Compact", "style": {"overflow": "hidden"}}, {"size": "small"}),
                  comp("ia.display.view", "Wide", {"path": "Demo/Wide", "style": {"overflow": "hidden"}}, {"size": "large"}),
              ])
    bp_header = comp("ia.container.breakpt", "HeaderLayout", {"breakpoint": 1200, "determinant": "width", "style": {}},
                     {"basis": "56px", "shrink": 0}, children=[
                         comp("ia.display.view", "HeaderCompact", {"path": "Demo/HeaderCompact", "style": {"overflow": "hidden"}}, {"size": "small"}),
                         comp("ia.display.view", "HeaderWide", {"path": "Demo/Header", "style": {"overflow": "hidden"}}, {"size": "large"})])
    root = flex("root", "column", [bp_header, bp], style={"backgroundColor": BG, "fontFamily": FONT, "overflow": "hidden"})
    # The toasts: session messages from the gateway tag change scripts (a frag, the featured player down)
    root["scripts"] = {"messageHandlers": [{
        "messageType": "gameToast", "pageScope": False, "sessionScope": True, "viewScope": False,
        "script": "\tpid = payload.get('id', 'gameToast')\n\tsystem.perspective.openPopup(pid, 'Demo/Toast', params={'title': payload.get('title', ''), 'text': payload.get('text', ''), 'id': pid}, position={'right': 18, 'bottom': payload.get('bottom', 18), 'width': 420, 'height': 86}, showCloseIcon=False, draggable=False, resizable=False, modal=False, overlayDismiss=False)"}],
        "customMethods": [], "extensionFunctions": None}
    return view(root, size=(1920, 1080))


def toast_view():
    root = flex("root", "column", [
        label("Title", "", style={"fontSize": "11px", "color": GAME_SOFT, "letterSpacing": "1.5px", "fontWeight": "700"}, bind=exprb("{view.params.title}")),
        label("Text", "", style={"fontSize": "15px", "color": TEXT, "marginTop": "2px", "whiteSpace": "normal", "lineHeight": "19px"},
              grow=1, shrink=1, bind=exprb("{view.params.text}")),
    ], style={"backgroundColor": "#18222e", "border": "1px solid " + GAME_DIM, "borderLeft": "3px solid " + GAME, "padding": "10px 14px",
              "fontFamily": FONT, "boxShadow": "0 4px 18px rgba(0, 0, 0, 0.55)"})
    v = view(root, custom={"opened": None, "expired": False}, size=(420, 86), params={"title": "", "text": "", "id": "gameToast"})
    v["propConfig"] = {
        "params.title": {"paramDirection": "input", "persistent": True},
        "params.text": {"paramDirection": "input", "persistent": True},
        "params.id": {"paramDirection": "input", "persistent": True},
        "custom.opened": exprb("now(0)"),
        # Closes itself 6 s after it opened
        "custom.expired": dict(exprb("secondsBetween({view.custom.opened}, now(1000)) >= 6"), onChange={
            "enabled": None, "script": "\tif currentValue is not None and currentValue.value:\n\t\ttry:\n\t\t\tsystem.perspective.closePopup(self.view.params.id)\n"
                                    "\t\texcept Exception:\n\t\t\tpass   # the page has gone meanwhile"}),
    }
    return v


# ---------------------------------------------------------------- write it
RESOURCE = {"scope": "G", "version": 1, "restricted": False, "overridable": True, "files": [], "attributes": {}}


def write(rel, files):
    d = os.path.join(OUT, *rel.split("/"))
    os.makedirs(d, exist_ok=True)
    r = dict(RESOURCE, files=sorted(files))
    for name, content in files.items():
        with open(os.path.join(d, name), "w", encoding="utf-8", newline="\n") as f:
            f.write(content if isinstance(content, str) else json.dumps(content, indent=2, ensure_ascii=False) + "\n")
    with open(os.path.join(d, "resource.json"), "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(r, indent=2) + "\n")


def vw(path, v):
    _names.clear()
    write("com.inductiveautomation.perspective/views/" + path, {"view.json": v})


def main():
    if os.path.isdir(OUT):
        shutil.rmtree(OUT)
    os.makedirs(OUT)
    with open(os.path.join(OUT, "project.json"), "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps({"title": "HalfLifeShowcase", "description": "Ignition Half-Life demo: a plant run by a deathmatch, and the game run from Perspective.",
                            "parent": "", "enabled": True, "inheritable": False}, indent=2) + "\n")
    _names.clear()
    vw("Demo/Overview", overview_view())
    vw("Demo/Header", header(False))
    vw("Demo/HeaderCompact", header(True))
    vw("Demo/Wide", wide_view())
    vw("Demo/Compact", compact_view())
    vw("Demo/Process", process_view(False))
    vw("Demo/ProcessCompact", process_view(True))
    vw("Demo/Trend", trend_view())
    vw("Demo/PlantKpis", plant_kpis_view())
    vw("Demo/Player/HalfLife", featured_view(False))
    vw("Demo/Player/HalfLifeCompact", featured_view(True))
    vw("Demo/PlantAlarms", plant_alarms_view(False))
    vw("Demo/PlantAlarmsCompact", plant_alarms_view(True))
    vw("Demo/Game/HalfLife", game_events_view(False))
    vw("Demo/Game/HalfLifeCompact", game_events_view(True))
    vw("Demo/GameLink/HalfLife", game_link_view(False))
    vw("Demo/GameLink/HalfLifeCompact", game_link_view(True))
    vw("Demo/Toast", toast_view())
    write("com.inductiveautomation.perspective/page-config", {"config.json": {"pages": {
        "/": {"viewPath": "Demo/Overview", "title": "Frag Line A - Overview"},
        "/overview": {"viewPath": "Demo/Overview", "title": "Frag Line A - Overview"}}}})
    write("com.inductiveautomation.perspective/stylesheet", {"stylesheet.css": STYLESHEET})
    write("com.inductiveautomation.perspective/session-props", {"props.json": {
        "custom": {"gameProvider": PROVIDER, "game": "HalfLife"},
        "props": {"theme": "dark"}}})
    # The gateway tag change scripts: a toast in every session of the project at each frag, and when
    # the featured player goes down (the line's Man Down: a death the game counted, never a map's
    # restart)
    tag_change("fragToast", "Totals/Kills", (
        "def onTagChange(initialChange, newValue, previousValue, event, executionCount):\n"
        "\t# A kill in a match on the gateway: an ordinary Ignition script reacting to the game\n"
        "\tif initialChange or newValue.value is None:\n"
        "\t\treturn\n"
        "\tlast = system.tag.readBlocking([\"[" + PROVIDER + "]Totals/LastEvent\"])[0].value\n"
        "\tpayload = {\"title\": \"FRAG\", \"text\": u\"Kill %s: %s\" % (newValue.value, last)}\n"
        "\tfor s in system.perspective.getSessionInfo(projectFilter=\"HalfLifeShowcase\"):\n"
        "\t\tsystem.perspective.sendMessage(\"gameToast\", payload, scope=\"session\", sessionId=s.id)\n"))
    tag_change("manDownToast", "DemoPlant/Line/ManDown", (
        "def onTagChange(initialChange, newValue, previousValue, event, executionCount):\n"
        "\t# The featured player down: the line trips (Man Down), and how they went down, never by whom\n"
        "\tif initialChange or not newValue.value or (previousValue is not None and previousValue.value):\n"
        "\t\treturn\n"
        "\tcause = system.tag.readBlocking([\"[" + PROVIDER + "]DemoPlant/Line/DownCause\"])[0].value or \"Man down\"\n"
        "\tpayload = {\"id\": \"manDownToast\", \"bottom\": 112, \"title\": \"MAN DOWN\", \"text\": u\"Line tripped: %s\" % cause}\n"
        "\tfor s in system.perspective.getSessionInfo(projectFilter=\"HalfLifeShowcase\"):\n"
        "\t\tsystem.perspective.sendMessage(\"gameToast\", payload, scope=\"session\", sessionId=s.id)\n"))
    n = sum(len(fs) for _, _, fs in os.walk(OUT))
    print("wrote %s (%d files)" % (OUT, n))


def tag_change(name, path, code):
    """A gateway tag change script on one of the provider's tags (its resource.json carries the settings)."""
    write("ignition/tag-change/" + name, {"onTagChange.py": code})
    p = os.path.join(OUT, "ignition", "tag-change", name, "resource.json")
    r = json.load(open(p, encoding="utf-8"))
    r["attributes"] = {"enabled": True, "paths": ["[" + PROVIDER + "]" + path], "changeTypes": ["ValueChange"]}
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(r, indent=2) + "\n")

if __name__ == "__main__":
    main()
