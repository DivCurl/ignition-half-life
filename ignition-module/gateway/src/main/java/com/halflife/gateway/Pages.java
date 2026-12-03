/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * With an additional permission for the Half-Life SDK's game libraries (GNU GPL version 3
 * section 7); see LICENSE-EXCEPTION.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.halflife.gateway;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The module's HTML pages: start page, Controls Help and licenses. */
final class Pages {

    private Pages() {
    }

    static final String ACCENT = "#d9541e";
    /** The campaign's chapters and the map each starts on, in order (Black Mesa Inbound is New Game). */
    static final String[][] CHAPTERS = {
        {"c1a0", "Anomalous Materials"}, {"c1a0c", "Unforeseen Consequences"}, {"c1a2", "Office Complex"},
        {"c1a3", "\"We've Got Hostiles\""}, {"c1a4", "Blast Pit"}, {"c2a1", "Power Up"}, {"c2a2", "On A Rail"},
        {"c2a3", "Apprehension"}, {"c2a4", "Residue Processing"}, {"c2a4d", "Questionable Ethics"},
        {"c2a5", "Surface Tension"}, {"c3a1", "\"Forget About Freeman!\""}, {"c3a2e", "Lambda Core"}, {"c4a1", "Xen"},
        {"c4a2", "Gonarch's Lair"}, {"c4a1a", "Interloper"}, {"c4a3", "Nihilanth"}, {"c5a1", "Endgame"}};

    // Each map's chapter (the same rules as the play page's level label)
    private static final String[][] MAP_CHAPTERS = {
        {"c0a0.*", "Black Mesa Inbound"}, {"c1a0c", "Unforeseen Consequences"}, {"c1a0.*", "Anomalous Materials"},
        {"c1a1.*", "Unforeseen Consequences"},
        {"c1a2.*", "Office Complex"}, {"c1a3.*", "\"We've Got Hostiles\""}, {"c1a4.*", "Blast Pit"}, {"c2a1.*", "Power Up"},
        {"c2a2.*", "On A Rail"}, {"c2a3.*", "Apprehension"}, {"c2a4[a-c]?", "Residue Processing"}, {"c2a4[d-g]", "Questionable Ethics"},
        {"c2a5.*", "Surface Tension"}, {"c3a1.*", "\"Forget About Freeman!\""}, {"c3a2.*", "Lambda Core"}, {"c4a1", "Xen"},
        {"c4a1[a-f]", "Interloper"}, {"c4a2.*", "Gonarch's Lair"}, {"c4a3.*", "Nihilanth"}, {"c5a1.*", "Endgame"},
        {"t0a0.*", "Hazard Course"}};

    /** A save's level for the list: "Office Complex (c1a2)", or the map name alone. */
    static String saveLevel(String map) {
        for (String[] c : MAP_CHAPTERS) {
            if (map.matches(c[0])) {
                return c[1] + " (" + map + ")";
            }
        }
        return map;
    }

    /**
     * The deathmatch maps in the game data: every map but the campaign's, the Hazard Course and the
     * demos (Half-Life's own and the 25th anniversary release's are all deathmatch maps).
     */
    static List<String> deathmatchMaps(HalfLifeModule m) {
        List<String> out = new ArrayList<>();
        File maps = m == null ? null : new File(new File(m.dataDir, "valve"), "maps");
        String[] names = maps == null ? null : maps.list();
        if (names != null) {
            for (String f : names) {
                String n = f.toLowerCase(Locale.ROOT);
                if (n.endsWith(".bsp") && !n.matches("(c\\d.*|t0a0.*|hldemo.*)\\.bsp")) {
                    out.add(n.substring(0, n.length() - 4));
                }
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    /** A save's name as players know it. */
    static String saveTitle(String name) {
        return name.equals("quick") ? "Quick save" : name.equals("autosave") ? "Autosave"
                : name.matches("quick\\d\\d") ? "Quick save (older)" : name.matches("autosave\\d\\d") ? "Autosave (older)" : name;
    }

    /**
     * The engine's older automatic saves: it keeps the last three autosaves and quick saves,
     * renaming the previous ones to autosave01, autosave02 (quick01...) before writing a new one.
     */
    static boolean olderAutomatic(String name) {
        return name.matches("(autosave|quick)\\d\\d");
    }

    /** Players shown in the start page's table (the most recent). */
    static final int MAX_ROWS = 30;

    static final String STYLE = ""
            + ":root{--accent:" + ACCENT + ";--accent-btn:#3a1a0c;--accent-btn-text:#f6dccd}"
            + "*{box-sizing:border-box;margin:0;padding:0}"
            + "body{background:#0d0d0d;color:#c8c8c8;font-family:'Courier New',monospace}"
            + ".page{padding:24px}"
            + ".cards{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:18px;align-items:stretch;margin-bottom:18px}"
            + ".cards .card{margin-bottom:0}"
            + "@media (max-width:900px){.cards{grid-template-columns:1fr}}"
            + ".player-bar{display:flex;flex-wrap:wrap;align-items:flex-end;gap:14px 18px}"
            + ".player-bar .field{width:200px}"
            + ".player-bar .field.wide{width:260px}"
            // The player: Anonymous or signed in, with Sign In or Sign Out, and a line on the saves
            + ".acct{display:flex;align-items:center;justify-content:space-between;gap:10px;background:#0d0d0d;border:1px solid #383838;padding:0 3px 0 10px;font-size:13px;height:31px;box-sizing:border-box}"
            + ".acct .who{color:#c8c8c8;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}"
            + ".acct .who.signed{color:#f0a060;font-weight:bold}"
            + ".acct .d-small-btn{padding:3px 10px}"
            + ".bar-note{flex-basis:100%;margin-top:-4px}"
            + ".bar-note b{color:#c8c8c8;font-weight:normal}"
            // A signed-in player's match stats (static/stats.js), one line under the fields
            + ".bar-stats{flex-basis:100%;display:flex;flex-wrap:wrap;align-items:center;gap:6px 18px;font-size:12px;color:#8a8a8a;margin-top:-4px}"
            + ".bar-stats .st-title{color:var(--accent);text-transform:uppercase;letter-spacing:2px}"
            + ".bar-stats b{color:#c8c8c8;font-weight:normal}.bar-stats .d-small-btn{padding:3px 10px}"
            + ".muted.anon-warn{color:#ff8844;margin-top:8px}"
            + ".saves-note{margin-top:12px}"
            + ".saves-note b{color:#c8c8c8;font-weight:normal}"
            + ".bar-title{color:var(--accent);font-size:13px;font-weight:bold;text-transform:uppercase;letter-spacing:3px;align-self:center;margin-right:6px}"
            + ".footer{border-top:1px solid #1a1a1a;padding-top:14px;margin-top:8px}"
            + ".footer-note{color:#808080;font-size:11px;letter-spacing:1px}"
            + ".footer-note a{color:#9a9a9a}"
            + ".btn-row{display:flex;gap:12px}.btn-row .btn{flex:1}"
            + ".header{border-bottom:1px solid #333;padding-bottom:14px;margin-bottom:8px}"
            + ".header-row{display:flex;align-items:center;gap:18px}"
            + ".header-logo{width:110px;height:110px}"
            + ".header-text{display:flex;flex-direction:column;gap:6px}"
            + ".header-title{color:var(--accent);font-size:28px;font-weight:bold;text-transform:uppercase;letter-spacing:6px}"
            + ".header-desc{color:#b4b4b4;font-size:13px;letter-spacing:3px;text-transform:uppercase}"
            + ".header-credit{color:#8c8c8c;font-size:12px;letter-spacing:1px}"
            + ".header-credit a{color:#e8a33d;font-weight:bold;text-decoration:none}"
            + ".stats-bar{display:flex;align-items:center;flex-wrap:wrap;color:#999;font-size:12px;margin:10px 0 22px 0;gap:4px 0}"
            + ".stats-bar .sep{margin:0 10px;color:#444}"
            + ".stat-links{margin-left:auto;display:flex;gap:14px}"
            + ".stat-link{color:#e8a33d;font-size:12px;text-decoration:none;letter-spacing:1px;text-transform:uppercase}"
            + ".stat-link.inert{color:#7a6a4a;cursor:default}"
            + ".card{background:#111;border:1px solid #2a2a2a;padding:20px 22px;margin-bottom:18px}"
            + ".card-title{color:var(--accent);font-size:13px;font-weight:bold;text-transform:uppercase;letter-spacing:3px;margin-bottom:16px;padding-bottom:10px;border-bottom:1px solid #2a2a2a}"
            + ".fields{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:14px}"
            + ".field label{display:block;color:#aaa;font-size:12px;text-transform:uppercase;letter-spacing:2px;margin-bottom:6px}"
            + "select,input[type=text]{background:#0d0d0d;border:1px solid #383838;color:#c8c8c8;font-family:inherit;font-size:13px;padding:7px 10px;width:100%;outline:none}"
            + ".btn{display:block;width:100%;background:var(--accent-btn);color:var(--accent-btn-text);border:1px solid var(--accent);font-family:inherit;font-size:12px;font-weight:bold;text-transform:uppercase;letter-spacing:3px;padding:10px 0;cursor:pointer;margin-top:18px}"
            + ".btn:disabled{opacity:.5;cursor:default}"
            + "table{width:100%;border-collapse:collapse;font-size:12px}"
            + "th,td{text-align:left;padding:6px 8px;border-bottom:1px solid #222}"
            + "th{color:#888;text-transform:uppercase;letter-spacing:1px;font-weight:normal}"
            + "a{color:#e8a33d;text-decoration:none}"
            + ".muted{color:#8a8a8a;font-size:12px;line-height:1.5}"
            + ".ok{color:#9fbf5a}.warn{color:#ffb347}"
            // The play password prompt and Admin Settings (static/admin.js)
            + "input[type=password],input[type=number]{background:#0d0d0d;border:1px solid #383838;color:#c8c8c8;font-family:inherit;font-size:13px;padding:7px 10px;width:100%;outline:none}"
            + "input:focus,select:focus{border-color:var(--accent)}"
            + ".dialog{display:none;position:fixed;inset:0;background:rgba(0,0,0,.92);z-index:100;align-items:center;justify-content:center;overflow-y:auto;padding:24px 0}"
            + ".dialog.visible{display:flex}"
            + ".dialog-box{background:#111;border:1px solid #5a2a12;padding:30px 34px;width:100%;max-width:480px;margin:auto}"
            + ".dialog-box.small{max-width:360px;text-align:center}"
            + ".d-title{color:var(--accent);font-size:14px;font-weight:bold;text-transform:uppercase;letter-spacing:4px;text-align:center;margin-bottom:14px}"
            + ".d-text{color:#b4b4b4;font-size:12px;line-height:1.5;margin-bottom:16px}"
            + ".d-section{color:var(--accent);font-size:12px;font-weight:bold;text-transform:uppercase;letter-spacing:3px;margin:22px 0 10px;padding-bottom:6px;border-bottom:1px solid #2a2a2a}"
            + ".d-field{margin-bottom:12px}"
            + ".d-field label{display:block;color:#aaa;font-size:12px;text-transform:uppercase;letter-spacing:2px;margin-bottom:6px}"
            + ".d-hint{color:#8c8c8c;font-size:11px;line-height:1.5;margin-top:5px}"
            + ".d-msg{color:#ff6b6b;font-size:12px;min-height:16px;margin:10px 0 4px;line-height:1.4}"
            + ".d-msg.ok{color:#9fbf5a}"
            + ".d-row{display:flex;gap:8px}.d-row input{flex:1;letter-spacing:1px}"
            + ".d-actions{display:flex;align-items:center;gap:18px}"
            + ".d-actions .btn{width:auto;padding:10px 22px;margin-top:6px}"
            + ".d-link{background:none;border:none;color:#9a9a9a;font-family:inherit;font-size:12px;letter-spacing:1px;text-transform:uppercase;cursor:pointer;padding:6px 0}"
            + ".d-link:hover{color:#ddd;text-decoration:underline}"
            + ".d-link.block{display:block;margin:14px auto 0}"
            + "tr.picked td{background:#1c0f08}"
            + ".d-small-btn{background:#1a1a1a;color:#ddd;border:1px solid #444;font-family:inherit;font-size:11px;letter-spacing:1px;text-transform:uppercase;padding:6px 12px;cursor:pointer;white-space:nowrap}"
            + ".d-small-btn:hover{border-color:var(--accent);color:#fff}"
            + ".d-check{display:flex;align-items:flex-start;gap:8px;font-size:12px;color:#b4b4b4;line-height:1.5;margin:4px 0 12px}"
            + ".d-check input{margin-top:3px}"
            + ".d-who{color:#f0a060}"
            + ".d-footer{display:flex;justify-content:space-between;margin-top:24px;padding-top:10px;border-top:1px solid #2a2a2a}"
            + ".check{display:flex;align-items:center;gap:8px;font-size:13px}"
            + ".card.future .fields,.card.future .btn-row{opacity:.45}"
            + ".saves{display:grid;grid-template-columns:repeat(auto-fill,minmax(360px,1fr));gap:12px;max-height:520px;overflow-y:auto}"
            + ".save{display:flex;align-items:center;gap:14px;background:#0d0d0d;border:1px solid #2a2a2a;padding:10px}"
            + ".save:first-child{border-color:#5a2a12}"
            + ".error{color:#ff8866;font-size:12px;margin-top:10px}.error:empty{display:none}"
            + ".save.save-older{display:none}.saves.show-older .save.save-older{display:flex}"
            + ".save-shot{width:128px;height:96px;object-fit:cover;background:#1a1a1a;border:1px solid #333;flex:none}"
            + ".save-text{flex:1;min-width:0}"
            + ".save-name{color:#ddd;font-size:13px;font-weight:bold;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}"
            + ".save-level{color:#c8c8c8;font-size:12px;margin-top:4px}"
            + ".save-when{color:#8a8a8a;font-size:11px;margin-top:4px}"
            + ".save-actions{display:flex;flex-direction:column;gap:6px;flex:none}"
            + ".save-actions .btn{width:auto;padding:6px 16px}"
            + ".save-delete.confirm,.mp-end.confirm{border-color:#ff8844;color:#ff8844}"
            + ".future-tag{display:inline-block;margin-left:10px;padding:2px 8px;border:1px solid #6a5a3a;color:#e8a33d;font-size:10px;letter-spacing:2px;vertical-align:middle}"
            + "kbd{display:inline-block;background:#1a1a1a;border:1px solid #444;border-bottom-width:2px;border-radius:3px;padding:1px 6px;margin:1px 2px;font-family:inherit;font-size:12px;color:#ddd}";

    private static String head(String title) {
        return "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<link rel=\"icon\" href=\"" + HalfLifeServlet.BASE + "/static/halflife-icon.png\">"
                + "<title>" + esc(title) + "</title><style>" + STYLE + "</style></head><body><div class=\"page\">";
    }

    private static String header() {
        return "<div class=\"header\"><div class=\"header-row\">"
                + "<img class=\"header-logo\" src=\"" + HalfLifeServlet.BASE + "/static/halflife-emblem.png\" alt=\"Half-Life\">"
                + "<div class=\"header-text\"><div class=\"header-title\">Ignition Half-Life</div>"
                + "<div class=\"header-desc\">Perspective Gateway Module</div>"
                + "<div class=\"header-credit\">by <a href=\"https://github.com/DivCurl\">DivCurl</a></div></div></div></div>";
    }

    /** The footer's and the licenses page's line on who this isn't. */
    static final String NOT_AFFILIATED = "Not affiliated with or endorsed by Valve or Inductive Automation. "
            + "Half-Life is a trademark of Valve Corporation; Ignition is a trademark of Inductive Automation, Inc.";

    private static String footer() {
        return "<div class=\"footer\"><div class=\"footer-note\">IGNITION HALF-LIFE &nbsp;&middot;&nbsp; GNU GPL v3 &nbsp;&middot;&nbsp; "
                + "<a href=\"https://github.com/DivCurl/ignition-half-life\">github.com/DivCurl/ignition-half-life</a>"
                + " &nbsp;&middot;&nbsp; <a href=\"" + HalfLifeServlet.BASE + "/licenses\">Licenses</a></div>"
                + "<div class=\"footer-note\" style=\"margin-top:6px\">" + NOT_AFFILIATED + "</div></div></div></body></html>";
    }

    // ---------------------------------------------------------------- start page

    static String plural(long n, String what) {
        return n + " " + what + (n == 1 ? "" : "s");
    }

    /**
     * The start page for this browser (its id) and its signed-in player (me; null: anonymous).
     * The player is anonymous (saves last as long as the game) or signed in (Players: kept until
     * the admin's days after the player's last game, or forever).
     */
    static String start(HalfLifeModule m, String player, Players.Info me, boolean admin) throws IOException {
        String key = me == null ? null : HalfLifeModule.keyOf(me);
        StringBuilder sb = new StringBuilder(head("Ignition Half-Life")).append(header());
        boolean ready = m != null && "ready".equals(m.status);
        long now = System.currentTimeMillis();

        int playing = 0;
        if (m != null) {
            for (HalfLifeModule.Player p : m.players.values()) {
                if (now - p.last < HalfLifeModule.PLAYING_MS) {
                    playing++;
                }
            }
        }
        sb.append("<div class=\"stats-bar\"><span>Players: ").append(playing).append(" playing</span><span class=\"sep\">|</span>")
                .append("<span>Uptime: ").append(m == null ? "-" : uptime((now - m.started) / 1000)).append("</span><span class=\"sep\">|</span>")
                .append("<span>Ignition Build ").append(esc(GatewayHook.getIgnitionVersion())).append("</span><span class=\"sep\">|</span>")
                .append("<span>Half-Life Module Build ").append(esc(GatewayHook.getModuleVersion())).append("</span><span class=\"sep\">|</span>")
                .append("<span>Game Data: ").append(dataStatus(m)).append("</span>")
                .append("<span class=\"stat-links\"><a class=\"stat-link\" href=\"").append(HalfLifeServlet.BASE).append("/controls\">[Controls Help]</a>")
                .append("<a class=\"stat-link\" href=\"#\" id=\"adminLink\">[Admin Settings]</a>")
                .append("<a class=\"stat-link\" href=\"").append(HalfLifeServlet.BASE).append("/\">[Refresh]</a></span></div>");

        int keptDays = m == null ? 0 : m.access.getSettings().savesKeptDays;
        List<String[]> saves = m == null || key == null ? List.of() : m.saves(key);
        String note;
        if (me == null) {
            note = "Playing anonymously: you can save and load while you play, but <b>your saves are deleted when "
                    + "your game ends</b> (quitting from the game's menu, a new game, or " + plural(Players.ANON_IDLE_MS / 60_000, "minute")
                    + " after you leave it). <b>Sign In</b> with a name and password to keep them, and to play them "
                    + "from any browser.";
        } else {
            note = "Signed in as <b>" + esc(me.name) + "</b> (" + plural(Players.saveCount(me.dir), "save")
                    + "): your saves are kept on the gateway"
                    + (keptDays > 0 ? " until <b>" + plural(keptDays, "day") + "</b> after you last play" : "")
                    + ". Sign in with the same name and password in any browser to play them there. Your match stats are kept too.";
        }
        sb.append("<div class=\"card player-bar\"><div class=\"bar-title\">Player</div>")
                .append("<div class=\"field wide\"><div class=\"acct\" id=\"acct\"")
                .append(me != null ? " data-player=\"" + esc(me.name) + "\"" : "").append(">")
                .append(me != null ? "<span class=\"who signed\">" + esc(me.name) + "</span><button class=\"d-small-btn\" id=\"signOut\">Sign Out</button>"
                        : "<span class=\"who\">Anonymous</span><button class=\"d-small-btn\" id=\"signIn\">Sign In</button>")
                .append("</div></div>")
                .append("<div class=\"field\"><label for=\"hlRenderer\">Renderer</label><select id=\"hlRenderer\">")
                .append("<option value=\"gl\">OpenGL (WebGL)</option><option value=\"soft\" disabled>Software (later release)</option></select></div>")
                .append("<div class=\"field\"><label for=\"hlRes\">Resolution</label><select id=\"hlRes\">")
                .append("<option value=\"native\">Native</option><option value=\"half\">Half (faster)</option></select></div>")
                // the browser's frame rate cap (client/web/hlpace.js): less GPU and CPU on fast displays
                .append("<div class=\"field\"><label for=\"hlFps\">Frame Rate</label><select id=\"hlFps\"")
                .append(" title=\"A display faster than this draws the game on every second (or third...) refresh: less work for the graphics and processor\">")
                .append("<option value=\"120\">Up to 120</option><option value=\"60\">Up to 60</option><option value=\"display\">Display rate</option></select></div>");
        // Models: the High Definition pack (valve_hd/, an optional pack) or the original models; for
        // the next game (the play page mounts it before the engine starts, never during a game). HD
        // is the default where the gateway has it; a browser's own choice (start.js) overrides it,
        // and without valve_hd the HD option is disabled, so Original shows
        PackBuilder.Pack hd = ready ? m.hdPack : null;
        sb.append("<div class=\"field\"><label for=\"hlModels\">Models</label><select id=\"hlModels\" title=\"")
                .append(hd != null ? "Gearbox's High Definition pack from Blue Shift: new models for the people, monsters and weapons. About "
                        + Math.max(1, Math.round(hd.size / 1e6)) + " MB more to download. Applies to the next game"
                        : ready ? "HD: not in this gateway's game data (valve_hd)" : "HD: once the game data is ready")
                .append("\"").append(hd != null ? " data-hd-bytes=\"" + hd.size + "\"" : "").append(">")
                .append("<option value=\"original\">Original</option><option value=\"hd\"").append(hd != null ? " selected" : " disabled")
                .append(">HD</option></select></div>")
                .append("<div class=\"field\"><label for=\"hlDiag\">Diagnostics</label><select id=\"hlDiag\"")
                .append(" title=\"For play testing: freezes are recorded in detail and sent to the gateway's metrics log; F8 in the game marks a moment\">")
                .append("<option value=\"off\">Off</option><option value=\"on\">On (F8: mark)</option></select></div>")
                // the signed-in player's match stats (static/stats.js fills it)
                .append(me != null ? "<div class=\"bar-stats\" id=\"hlStats\" style=\"display:none\"></div>" : "")
                .append("<div class=\"muted bar-note\">").append(note).append("</div></div>");

        // First visit: the client, the core pack and the first map's pack
        long first = 0;
        if (ready) {
            for (PackBuilder.Pack p : m.packs) {
                if (p.name.equals("core") || p.name.equals("c0a0")) {
                    first += p.size;
                }
            }
            first += 2_700_000;   // engine and game code, compressed
        }
        // Continue: the newest save; anonymous, the newest of this browser's running game (in that game)
        List<String[]> cont = saves;
        String contGame = null;
        if (me == null && m != null && player != null) {
            java.nio.file.Path g = m.accounts.gameOf(player);
            if (g != null) {
                contGame = g.getFileName().toString();
                cont = m.saves(HalfLifeModule.gameKey(contGame));
            }
        }
        SimpleDateFormat df = new SimpleDateFormat("MMM d HH:mm", Locale.ROOT);
        sb.append("<div class=\"cards\"><div class=\"card\"><div class=\"card-title\">Single Player</div><div class=\"fields\">")
                .append("<div class=\"field\"><label for=\"hlStart\">Start</label><select id=\"hlStart\">")
                .append("<option value=\"c0a0\">New Game (Black Mesa Inbound)</option><option value=\"t0a0\">Hazard Course</option>")
                .append("<optgroup label=\"Chapter\">");
        for (String[] c : CHAPTERS) {
            sb.append("<option value=\"").append(c[0]).append("\">").append(esc(c[1])).append("</option>");
        }
        sb.append("</optgroup></select></div>")
                .append("<div class=\"field\"><label for=\"hlSkill\">Skill</label><select id=\"hlSkill\">")
                .append("<option value=\"1\">Easy</option><option value=\"2\" selected>Medium</option><option value=\"3\">Hard</option></select></div>")
                .append("</div>")
                .append("<label class=\"check\" style=\"margin:14px 0 0 0\" title=\"The HEV suit charged to 100, every weapon with full ammo, ")
                .append("and 100 health as the chapter begins, and again if you die there. New Game and Anomalous Materials: once you're ")
                .append("through the airlock, as you put the suit on yourself. Not when loading a save. Off: a chapter starts with nothing.\">")
                .append("<input type=\"checkbox\" id=\"hlLoadout\"> Start with Full Health, Armor and Weapons</label>")
                .append("<div class=\"btn-row\" style=\"margin-top:14px\"><button class=\"btn\" id=\"hlPlay\"").append(ready ? "" : " disabled")
                .append(">Start Game</button><button class=\"btn\" id=\"hlContinue\"")
                .append(cont.isEmpty() ? "" : " data-save=\"" + esc(cont.get(0)[0]) + "\" data-map=\"" + esc(cont.get(0)[1]) + "\"")
                .append(contGame == null || cont.isEmpty() ? "" : " data-game=\"" + contGame + "\"")
                .append(ready && !cont.isEmpty() ? "" : " disabled")
                .append(cont.isEmpty() ? " title=\"" + (me != null ? "No saves yet" : contGame != null ? "Your game has no saves yet" : "No game of yours is running") + "\""
                        : " title=\"" + (contGame != null ? "Back to your game: loads its newest save, " : "Load your newest save: ")
                        + esc(saveTitle(cont.get(0)[0])) + "\"")
                .append(">Continue My Game</button></div><div class=\"muted\" style=\"margin-top:12px\">The game runs in your browser; the gateway keeps your saves and settings.")
                // (with the hd pack, as Models defaults to HD; start.js follows this browser's Models)
                .append(ready ? " A new game's first visit downloads about <span id=\"firstMb\" data-bytes=\"" + first + "\">"
                        + Math.round((first + (hd != null ? hd.size : 0)) / 1e6) + "</span> MB before play (a later chapter more) and the rest while you play." : "")
                .append("</div>")
                .append(me == null ? "<div class=\"muted anon-warn\">Anonymous: this game's saves are deleted when it ends.</div>" : "")
                .append("</div>");

        // Multiplayer: host a deathmatch on the gateway (its server runs there; each player's game in
        // their browser). The name in a match: the signed-in player's, else one of the browser's own
        List<String> dmMaps = deathmatchMaps(m);
        String mpOff = ready && !dmMaps.isEmpty() ? "" : " disabled";
        sb.append("<div class=\"card\"><div class=\"card-title\">Multiplayer</div><div class=\"fields\">")
                .append(me != null
                        ? "<div class=\"field\"><label for=\"mpName\">Name in Matches</label><input type=\"text\" id=\"mpName\" value=\"" + esc(me.name)
                                + "\" disabled title=\"Your signed-in name\"></div>"
                        : "<div class=\"field\"><label for=\"mpName\">Name in Matches</label><input type=\"text\" id=\"mpName\" maxlength=\"15\" "
                                + "autocomplete=\"nickname\" placeholder=\"Your name in matches\"></div>")
                .append("<div class=\"field\"><label for=\"mpMode\">Mode</label><select id=\"mpMode\"><option value=\"deathmatch\">Deathmatch</option></select></div>")
                .append("<div class=\"field\"><label for=\"mpMap\">Map</label><select id=\"mpMap\">");
        for (String map : dmMaps) {
            sb.append("<option value=\"").append(esc(map)).append("\"").append(map.equals("crossfire") ? " selected" : "").append('>').append(esc(map)).append("</option>");
        }
        sb.append("</select></div>")
                .append("<div class=\"field\"><label for=\"mpMax\">Max Players</label><select id=\"mpMax\">")
                .append("<option>2</option><option>4</option><option selected>8</option><option>16</option><option>32</option></select></div>")
                .append("<div class=\"field\"><label for=\"mpFrag\">Frag Limit</label><input type=\"number\" id=\"mpFrag\" min=\"0\" max=\"999\" value=\"20\"></div>")
                .append("<div class=\"field\"><label for=\"mpTime\">Time Limit (Minutes)</label><input type=\"number\" id=\"mpTime\" min=\"0\" max=\"999\" value=\"15\"></div>")
                .append("</div>");
        if (admin) {
            sb.append("<label class=\"check\" style=\"margin:14px 0 0 0\" title=\"Admin only: the match keeps running with nobody in it until you end it\">")
                    .append("<input type=\"checkbox\" id=\"mpPersist\"> Keep Running When Empty (Admin)</label>");
        }
        sb.append("<div class=\"btn-row\" style=\"margin-top:14px\"><button class=\"btn\" id=\"mpHost\"").append(mpOff).append(">Host and Play</button>")
                .append("<button class=\"btn\" id=\"mpServer\"").append(mpOff).append(">Start Server Only</button></div>")
                .append("<div class=\"error\" id=\"mpErr\"></div>")
                .append("<div class=\"muted\" style=\"margin-top:12px\">Host and Play starts the match and joins it; Start Server Only starts it for others")
                .append(" (share it with Link under Matches). The match's server runs on the gateway, each player's game in their browser.")
                .append(" Limits of 0 mean none.</div></div></div>");

        // Matches: join (with the signed-in player's name, else the browser's own); the host (or the admin) ends one
        List<com.halflife.server.GameServer> running = m == null ? List.of() : m.games().list();
        sb.append("<div class=\"card\"><div class=\"card-title\">Matches</div>");
        if (running.isEmpty()) {
            sb.append("<div class=\"muted\">No matches running. Host one under Multiplayer.</div>");
        } else {
            sb.append("<table><tr><th>Match</th><th>Map</th><th>Players</th><th title=\"The match's server, percent of one core\">CPU</th>")
                    .append("<th>Memory</th><th title=\"Hitches: more than 100 ms between two of the server's frames\">Stalls</th><th></th></tr>");
            for (com.halflife.server.GameServer g : running) {
                com.halflife.server.GameServer.Options o = g.options();
                List<String> players = g.playerNames();
                boolean host = player != null && player.equals(o.host);
                String limits = (o.fragLimit > 0 ? o.fragLimit + " frags" : "") + (o.fragLimit > 0 && o.timeLimit > 0 ? ", " : "")
                        + (o.timeLimit > 0 ? o.timeLimit + " min" : "");
                sb.append("<tr data-match=\"").append(esc(g.id())).append("\"><td>").append(esc(g.id()))
                        .append(o.hostName.isEmpty() ? "" : "<br><span class=\"muted\">by " + esc(o.hostName) + "</span>")
                        .append("</td><td>").append(esc(o.map)).append("<br><span class=\"muted\">Deathmatch")
                        .append(limits.isEmpty() ? "" : ", " + esc(limits)).append(o.persistent ? ", Always On" : "").append("</span></td><td>")
                        .append(players.size()).append(" / ").append(o.maxPlayers);
                if (!players.isEmpty()) {
                    sb.append("<br><span class=\"muted\">").append(esc(String.join(", ", players))).append("</span>");
                }
                sb.append("</td><td>").append(String.format(Locale.ROOT, "%.0f%%", g.cpuPercent())).append("</td><td>")
                        .append(g.memoryBytes() == 0 ? "" : (g.memoryBytes() >> 20) + " MB").append("</td><td>").append(g.stalls())
                        .append("</td><td style=\"white-space:nowrap\">")
                        .append("<button class=\"d-small-btn mp-join\" data-match=\"").append(esc(g.id())).append("\"")
                        .append(players.size() >= o.maxPlayers ? " disabled title=\"Full\"" : "").append(">Join</button> ")
                        .append("<button class=\"d-small-btn mp-link\" data-match=\"").append(esc(g.id())).append("\" title=\"Copy a link to this match\">Link</button>");
                if (host || admin) {
                    sb.append(" <button class=\"d-small-btn mp-end\" data-match=\"").append(esc(g.id())).append("\">End</button>");
                }
                sb.append("</td></tr>");
            }
            sb.append("</table>");
        }
        sb.append("<div class=\"error\" id=\"mpListErr\"></div></div>");

        // Saves: newest first, each with its screenshot, chapter and age; Load and Delete
        sb.append("<div class=\"card\"><div class=\"card-title\">Saves</div>");
        if (me == null) {
            sb.append("<div class=\"muted\">You're playing anonymously, so your saves aren't kept: each game's saves go with it. ")
                    .append("<a href=\"#\" class=\"stat-link\" id=\"savesSignIn\">[Sign In]</a> with a name and password to keep them, ")
                    .append("and they're listed here to load or delete, from any browser.</div>");
        } else if (saves.isEmpty()) {
            sb.append("<div class=\"muted\">No saves yet. Save in the game (Esc, then Save Game, or [Quick Save] in the play bar);")
                    .append(" each level change also saves one. They're listed here to load or delete, from any browser you sign in from.</div>");
        } else {
            sb.append("<div class=\"saves\" id=\"hlSaves\">");
            int older = 0;
            for (String[] s : saves) {
                String when = df.format(new Date(Long.parseLong(s[2])));
                boolean old = olderAutomatic(s[0]);
                older += old ? 1 : 0;
                sb.append("<div class=\"save").append(old ? " save-older" : "").append("\" data-save=\"").append(esc(s[0])).append("\" data-map=\"").append(esc(s[1])).append("\">")
                        .append("<img class=\"save-shot\" loading=\"lazy\" alt=\"\" src=\"").append(HalfLifeServlet.BASE).append("/thumb/")
                        .append(esc(s[0])).append("?t=").append(s[2]).append("\" onerror=\"this.style.visibility='hidden'\">")
                        .append("<div class=\"save-text\"><div class=\"save-name\">").append(esc(saveTitle(s[0]))).append("</div>")
                        .append("<div class=\"save-level\">").append(s[1].isEmpty() ? "&ndash;" : esc(saveLevel(s[1]))).append("</div>")
                        .append("<div class=\"save-when\" data-time=\"").append(s[2]).append("\" title=\"").append(esc(when)).append("\">")
                        .append(esc(when)).append("</div></div>")
                        .append("<div class=\"save-actions\"><button class=\"btn save-load\"").append(ready ? "" : " disabled").append(">Load</button>")
                        .append("<button class=\"d-small-btn save-delete\">Delete</button></div></div>");
            }
            // The older autosaves and quick saves (the engine keeps two of each): behind a link
            sb.append("</div><div class=\"muted saves-note\">").append(plural(saves.size() - older, "save"))
                    .append(", newest first. <b>Load</b> starts the game from the save (in the game's tab). Your saves are kept on the gateway")
                    .append(keptDays > 0 ? " until " + plural(keptDays, "day") + " after you last play" : "")
                    .append(", for any browser you sign in from.");
            if (older > 0) {
                sb.append(" <a href=\"#\" class=\"stat-link\" id=\"hlOlderSaves\" data-count=\"").append(older).append("\">[Show ")
                        .append(older).append(" older autosaves and quick saves]</a>");
            }
            sb.append("</div>");
        }
        sb.append("</div>");

        sb.append("<div class=\"card\"><div class=\"card-title\">Players</div>");
        if (m == null || m.players.isEmpty()) {
            sb.append("<div class=\"muted\">Nobody has played since the gateway started.</div>");
        } else {
            sb.append("<table><tr><th>Player</th><th>Map</th><th>Status</th><th>Playing For</th><th>Saves</th>")
                    .append("<th title=\"Game data this browser has\">Data</th><th title=\"Reported by the browser\">Frame Rate</th><th title=\"Freezes of 250 ms or more in this page\">Stalls</th></tr>");
            List<HalfLifeModule.Player> all = new ArrayList<>(m.players.values());
            all.sort((a, b) -> Long.compare(b.last, a.last));
            List<HalfLifeModule.Player> list = all.subList(0, Math.min(all.size(), MAX_ROWS));   // the most recent
            PackBuilder.Pack hdp = m.hdPack;
            for (HalfLifeModule.Player p : list) {
                boolean on = now - p.last < HalfLifeModule.PLAYING_MS;
                boolean keyed = HalfLifeModule.STORE_KEY.matcher(p.key).matches();
                List<String[]> ps = keyed ? m.saves(p.key) : List.of();
                long bytes = keyed ? m.storeBytes(p.key) : 0;
                long total = p.dataTotal(m.packBytes(), hdp != null ? hdp.size : 0);
                sb.append("<tr><td>").append(p.name.isEmpty() ? "<span class=\"muted\">Anonymous</span>" : esc(p.name))
                        .append(p.id.equals(player) ? " <span class=\"muted\">(you)</span>" : "")
                        .append("</td><td>").append(esc(p.map.isEmpty() ? "-" : p.map))
                        .append("</td><td>").append(on ? esc(p.status.isEmpty() ? "Playing" : p.status) : "Away (no page)")
                        // away: when the page was last seen, not a time that stopped with it
                        .append("</td><td>").append(on ? uptime((p.last - p.since) / 1000) : lastSeen(now - p.last))
                        .append("</td><td>").append(ps.size()).append(bytes > 0 ? " (" + mb(bytes) + ")" : "")
                        .append("</td><td>").append(mbShort(p.dataShown(total))).append(" / ").append(mbShort(total)).append(" MB")
                        .append("</td><td>").append(on && p.fps > 0 ? Math.round(p.fps) + " fps" : "&ndash;")
                        .append("</td><td>").append(p.stalls).append("</td></tr>");
            }
            sb.append("</table>");
            if (all.size() > list.size()) {
                sb.append("<div class=\"muted\" style=\"margin-top:8px\">And ").append(all.size() - list.size()).append(" more in the last hour.</div>");
            }
        }
        var os = ManagementFactory.getOperatingSystemMXBean();
        Runtime rt = Runtime.getRuntime();
        sb.append("<div class=\"muted\" style=\"margin-top:12px\">Gateway: ").append(rt.availableProcessors()).append(" Cores &middot; Load ")
                .append(String.format(Locale.ROOT, "%.1f", Math.max(0, os.getSystemLoadAverage()))).append(" &middot; Memory ")
                .append(String.format(Locale.ROOT, "%.1f / %.1f GB", (rt.totalMemory() - rt.freeMemory()) / 1e9, rt.maxMemory() / 1e9))
                .append(m != null && ready ? " &middot; Game data " + m.packs.size() + " packs, " + mb(m.packBytes()) : "")
                .append("</div></div>");

        // The play password prompt (shown when a game starts and the password is needed) and Admin Settings
        sb.append("<div class=\"dialog\" id=\"playDialog\"><div class=\"dialog-box small\">")
                .append("<div class=\"d-title\">Password Required</div>")
                .append("<div class=\"d-text\">Enter the play password to play.</div>")
                .append("<input type=\"password\" id=\"playPw\" autocomplete=\"off\" placeholder=\"Play password\">")
                .append("<div class=\"d-actions\" style=\"justify-content:center\"><button class=\"btn\" id=\"playOk\">Enter</button></div>")
                .append("<div class=\"d-msg\" id=\"playMsg\"></div>")
                .append("<button class=\"d-link block\" id=\"playCancel\">Cancel</button>")
                .append("<button class=\"d-link block\" id=\"playAdmin\">Gateway admin? Open Admin Settings</button>")
                .append("</div></div>")
                // A name for a match (static/start.js): asked of an anonymous player joining from a
                // shared link, or joining or hosting with Name in Matches empty
                .append("<div class=\"dialog\" id=\"nameDialog\"><div class=\"dialog-box small\">")
                .append("<div class=\"d-title\" id=\"nameTitle\">Join Match</div>")
                .append("<div class=\"d-text\">Choose the name the other players will see.</div>")
                .append("<input type=\"text\" id=\"nameAsk\" maxlength=\"15\" autocomplete=\"off\" spellcheck=\"false\" placeholder=\"Your name\">")
                .append("<div class=\"d-msg\" id=\"nameMsg\"></div>")
                .append("<div class=\"d-actions\" style=\"justify-content:center\"><button class=\"btn\" id=\"nameOk\">Join</button></div>")
                .append("<button class=\"d-link block\" id=\"nameSignIn\">Sign in instead</button>")
                .append("<button class=\"d-link block\" id=\"nameCancel\">Cancel</button>")
                .append("</div></div>")
                // Sign In: a name and password; a pair not seen before asks before making a new player
                .append("<div class=\"dialog\" id=\"signDialog\"><div class=\"dialog-box\">")
                .append("<div id=\"signForm\"><div class=\"d-title\">Sign In</div>")
                .append("<div class=\"d-text\">Sign in to keep your saves on the gateway and play them from any browser. ")
                .append("A name and password you haven't used before make a new player.</div>")
                .append("<div class=\"d-field\"><label for=\"signName\">Name</label><input type=\"text\" id=\"signName\" maxlength=\"15\" ")
                .append("autocomplete=\"username\" spellcheck=\"false\" placeholder=\"Shown in the game\"></div>")
                .append("<div class=\"d-field\"><label for=\"signPw\">Password</label><input type=\"password\" id=\"signPw\" maxlength=\"128\" ")
                .append("autocomplete=\"current-password\">")
                .append("<div class=\"d-hint\">At least 6 characters. Use one just for this gateway: it guards your saves, ")
                .append("and can't be recovered (a forgotten password means a new player).</div></div>")
                .append("<div class=\"d-msg\" id=\"signMsg\"></div>")
                .append("<div class=\"d-actions\"><button class=\"btn\" id=\"signOk\">Sign In</button>")
                .append("<button class=\"d-link\" id=\"signCancel\">Cancel</button></div></div>")
                .append("<div id=\"signNew\" style=\"display:none\"><div class=\"d-title\">New Player</div>")
                .append("<div class=\"d-text\">No player named <span class=\"d-who\" id=\"signNewName\"></span> has that password on this gateway yet.</div>")
                .append("<div class=\"d-text\">If you've played as <span id=\"signNewName2\"></span> before, go back and check the password: ")
                .append("a different password makes a different player, with no saves.</div>")
                .append("<label class=\"d-check\" id=\"signKeepRow\" style=\"display:none\"><input type=\"checkbox\" id=\"signKeep\" checked> ")
                .append("<span id=\"signKeepText\"></span></label>")
                .append("<div class=\"d-msg\" id=\"signNewMsg\"></div>")
                .append("<div class=\"d-actions\"><button class=\"btn\" id=\"signCreate\">Create Player</button>")
                .append("<button class=\"d-link\" id=\"signBack\">Back</button></div></div>")
                .append("</div></div>")
                .append("<div class=\"dialog\" id=\"adminDialog\"><div class=\"dialog-box\" id=\"adminBox\"></div></div>");
        sb.append("<script src=\"").append(HalfLifeServlet.BASE).append("/static/start.js\"></script>")
                .append("<script src=\"").append(HalfLifeServlet.BASE).append("/static/admin.js\"></script>")
                .append("<script src=\"").append(HalfLifeServlet.BASE).append("/static/stats.js\"></script>");
        return sb.append(footer()).toString();
    }

    private static String dataStatus(HalfLifeModule m) {
        if (m == null) {
            return "<span class=\"warn\">Module not running</span>";
        }
        switch (m.status) {
            case "ready":
                return "<span class=\"ok\">Ready</span> (" + m.packs.size() + " packs, " + mb(m.packBytes())
                        + (m.hdPack != null ? ", HD models " + mb(m.hdPack.size) : "") + ")";
            case "building packs": {
                PackBuilder b = m.builder;
                return "<span class=\"warn\">Preparing</span>" + (b != null ? " (" + b.built.get() + " of " + b.total + " packs)" : "");
            }
            case "no data":
                return "<span class=\"warn\">None</span> (" + esc(m.detail) + ")";
            case "no game code":
                return "<span class=\"warn\">No game code</span> (" + esc(m.detail) + ")";
            case "waiting for data":
                return "<span class=\"warn\">Copying in</span> (" + esc(m.detail) + ")";
            default:   // an error: its message is in the gateway log (and /health for the admin)
                return "<span class=\"warn\">" + esc(m.status) + "</span> (see the gateway log)";
        }
    }

    // ---------------------------------------------------------------- Controls Help

    /** Names for the default binds' commands. */
    private static final Map<String, String> ACTIONS = new LinkedHashMap<>();

    static {
        String[][] a = {
            {"+forward", "Move forward"}, {"+back", "Move back"}, {"+moveleft", "Strafe left"}, {"+moveright", "Strafe right"},
            {"+jump", "Jump"}, {"+duck", "Duck"}, {"+speed", "Walk (hold)"}, {"+use", "Use"}, {"+attack", "Fire"},
            {"+attack2", "Secondary fire"}, {"+reload", "Reload"}, {"impulse 100", "Flashlight"}, {"slot1", "Weapons 1"},
            {"slot2", "Weapons 2"}, {"slot3", "Weapons 3"}, {"slot4", "Weapons 4"}, {"slot5", "Weapons 5"},
            {"invnext", "Next weapon"}, {"invprev", "Previous weapon"}, {"lastinv", "Last weapon"}, {"+moveup", "Swim up"},
            {"+movedown", "Swim down"}, {"+left", "Turn left"}, {"+right", "Turn right"}, {"+lookup", "Look up"},
            {"+lookdown", "Look down"}, {"centerview", "Center view"}, {"+strafe", "Strafe (hold)"}, {"+klook", "Keyboard look"},
            {"save quick", "Quick save"}, {"load quick", "Quick load"}, {"snapshot", "Screenshot"}, {"toggleconsole", "Console"},
            {"messagemode", "Chat"}, {"pause", "Pause"}, {"cancelselect", "Menu / cancel"}, {"zoom_in", "Zoom"},
            {"sizeup", "Screen size up"}, {"sizedown", "Screen size down"}, {"quit", "Quit"},
        };
        for (String[] x : a) {
            ACTIONS.put(x[0], x[1]);
        }
    }

    /**
     * Keys the play page adds for the browser: Duck on C too (in a browser, Ctrl held while
     * pressing W is Ctrl+W, which closes the tab outside full screen). Ducking also sinks in water,
     * so C's swim-down isn't lost.
     */
    static final String[][] BROWSER_BINDS = {{"c", "+duck"}};

    /**
     * The game's default keys as a new player gets them: default.cfg (the engine runs it), then the
     * 25th anniversary release's own defaults (gfx/shell/kb_def.lst: Use on E, scores on Tab), then
     * {@link #BROWSER_BINDS}. Key (lower case) -> command.
     */
    static Map<String, String> defaultBinds(HalfLifeModule m) throws IOException {
        Map<String, String> binds = new LinkedHashMap<>();
        if (m == null) {
            return binds;
        }
        File valve = new File(m.dataDir, "valve");
        File cfg = findFile(valve, "default.cfg");
        if (cfg != null) {
            Pattern bind = Pattern.compile("(?i)^\\s*bind\\s+(\"[^\"]+\"|\\S+)\\s+(\"[^\"]*\"|\\S+)");
            for (String line : Files.readAllLines(cfg.toPath(), java.nio.charset.StandardCharsets.ISO_8859_1)) {
                Matcher mt = bind.matcher(line);
                if (mt.find()) {
                    binds.put(mt.group(1).replace("\"", "").toLowerCase(Locale.ROOT), mt.group(2).replace("\"", ""));
                }
            }
        }
        binds.putAll(kbDefaults(m));
        for (String[] b : BROWSER_BINDS) {
            binds.put(b[0], b[1]);
        }
        return binds;
    }

    /** gfx/shell/kb_def.lst's keys ("KEY" "command" lines), key in lower case. */
    static Map<String, String> kbDefaults(HalfLifeModule m) throws IOException {
        Map<String, String> binds = new LinkedHashMap<>();
        File shell = m == null ? null : new File(new File(new File(m.dataDir, "valve"), "gfx"), "shell");
        File lst = shell == null ? null : findFile(shell, "kb_def.lst");
        if (lst != null) {
            Pattern pair = Pattern.compile("^\\s*\"([^\"]+)\"\\s+\"([^\"]*)\"");
            for (String line : Files.readAllLines(lst.toPath(), java.nio.charset.StandardCharsets.ISO_8859_1)) {
                Matcher mt = pair.matcher(line);
                if (mt.find()) {
                    binds.put(mt.group(1).toLowerCase(Locale.ROOT), mt.group(2));
                }
            }
        }
        return binds;
    }

    static String controls(HalfLifeModule m) throws IOException {
        Map<String, List<String>> keys = new LinkedHashMap<>();
        for (String action : ACTIONS.keySet()) {
            keys.put(action, new ArrayList<>());
        }
        File cfg = m == null ? null : findFile(new File(m.dataDir, "valve"), "default.cfg");
        for (Map.Entry<String, String> b : defaultBinds(m).entrySet()) {
            String cmd = b.getValue().toLowerCase(Locale.ROOT);
            // An exact command first (+attack isn't +attack2); then a compound one
            // ("echo Quicksaving...; wait; save quick"), by its multi-word command
            String hit = ACTIONS.containsKey(cmd) ? cmd : null;
            for (String action : ACTIONS.keySet()) {
                if (hit == null && action.contains(" ") && cmd.contains(action)) {
                    hit = action;
                }
            }
            if (hit != null && !keys.get(hit).contains(keyName(b.getKey()))) {
                keys.get(hit).add(keyName(b.getKey()));
            }
        }
        StringBuilder sb = new StringBuilder(head("Ignition Half-Life - Controls")).append(header());
        sb.append("<div class=\"stats-bar\"><span class=\"stat-links\"><a class=\"stat-link\" href=\"").append(HalfLifeServlet.BASE)
                .append("/\">[Back]</a></span></div>");
        sb.append("<div class=\"card\"><div class=\"card-title\">Controls</div>");
        if (cfg == null) {
            sb.append("<div class=\"muted\">The game data isn't on the gateway yet, so its default keys can't be shown.</div>");
        } else {
            sb.append("<table><tr><th>Action</th><th>Keys</th></tr>");
            for (Map.Entry<String, List<String>> e : keys.entrySet()) {
                if (e.getValue().isEmpty()) {
                    continue;
                }
                sb.append("<tr><td>").append(esc(ACTIONS.get(e.getKey()))).append("</td><td>");
                for (String k : e.getValue()) {
                    sb.append("<kbd>").append(esc(k)).append("</kbd>");
                }
                sb.append("</td></tr>");
            }
            sb.append("</table><div class=\"muted\" style=\"margin-top:12px\">Half-Life's own default keys (the 25th anniversary release's, plus C for Duck in the browser); "
                    + "change them in the game's Options menu, and the gateway keeps them for you.</div>");
        }
        sb.append("</div><div class=\"card\"><div class=\"card-title\">In the Browser</div><div class=\"muted\">"
                + "Click the game to capture the mouse; <kbd>Esc</kbd> releases it and opens the game's menu. "
                + "[Fullscreen] in the bar also keeps keys such as <kbd>Ctrl</kbd>+<kbd>W</kbd> in the game, where the browser allows it. "
                + "[Quick Save] in the bar saves the game, like <kbd>F6</kbd>.</div></div>");
        return sb.append(footer()).toString();
    }

    private static String keyName(String key) {
        switch (key.toUpperCase(Locale.ROOT)) {
            case "MOUSE1": return "Left mouse";
            case "MOUSE2": return "Right mouse";
            case "MOUSE3": return "Middle mouse";
            case "MWHEELUP": return "Wheel up";
            case "MWHEELDOWN": return "Wheel down";
            case "UPARROW": return "Up";
            case "DOWNARROW": return "Down";
            case "LEFTARROW": return "Left";
            case "RIGHTARROW": return "Right";
            default: return key.toUpperCase(Locale.ROOT);
        }
    }

    static File findFile(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isFile() && k.getName().equalsIgnoreCase(name)) {
                    return k;
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- licenses

    /** The license texts served from the jar (licenses/), with what each covers. */
    static final String[][] LICENSES = {
        {"LICENSE", "Ignition Half-Life (GNU GPL v3 or later)"},
        {"LICENSE-EXCEPTION", "Ignition Half-Life: the additional permission for the Half-Life SDK's game libraries"},
        {"CREDITS.md", "Credits: every component and its license"},
        {"xash3d-fwgs.txt", "Xash3D FWGS engine (GNU GPL v3 or later; with headers and code from Valve's Half-Life SDK, under Valve's notice)"},
        {"mainui.txt", "mainui_cpp menu (GNU GPL v3 or later; parts GPL v2 or later)"},
        {"emscripten.txt", "Emscripten runtime (MIT / University of Illinois)"},
        {"sdl2.txt", "SDL 2 (zlib)"},
        {"musl.txt", "musl C library (MIT)"},
        {"llvm-runtime.txt", "LLVM libc++, libc++abi, compiler-rt (Apache 2.0 with LLVM Exceptions)"},
        {"wasi-libc.txt", "wasi-libc, the multiplayer server's C library (MIT; parts BSD and CC0)"},
        {"chicory.txt", "Chicory WebAssembly runtime, for the multiplayer server (Apache 2.0)"},
        {"asm.txt", "ASM bytecode library, in Chicory's compiler (BSD 3-Clause)"},
        {"third-party.txt", "Libraries inside the engine and the menu: Opus, Ogg, Vorbis, opusfile, bzip2, mpg123, Mbed TLS, MultiEmulator, stb_truetype, MiniUTL, miniz, library_suffix, ipv6text, whereami"},
    };

    /** What each of the game code's license texts covers (its licenses/ folder). */
    private static final String[][] GAME_CODE_LICENSES = {
        {"hlsdk-portable.txt", "Half-Life's game code, hlsdk-portable (Valve's Half Life 1 SDK License)"},
        {"freevgui.txt", "freevgui, in the game code's client (BSD 3-Clause)"},
        {"third-party.txt", "Libraries built into the game code: strlcpy and strlcat (ISC), LLVM's libc++ and compiler-rt (Apache 2.0 with LLVM Exceptions)"},
    };

    static String licenses(HalfLifeModule m) {
        StringBuilder sb = new StringBuilder(head("Ignition Half-Life - Licenses")).append(header());
        sb.append("<div class=\"stats-bar\"><span class=\"stat-links\"><a class=\"stat-link\" href=\"").append(HalfLifeServlet.BASE)
                .append("/\">[Back]</a></span></div><div class=\"card\"><div class=\"card-title\">Licenses</div><table>");
        for (String[] l : LICENSES) {
            if (Pages.class.getResource("/licenses/" + l[0]) == null) {
                continue;
            }
            sb.append("<tr><td><a href=\"").append(HalfLifeServlet.BASE).append("/licenses/").append(l[0]).append("\">")
                    .append(esc(l[0])).append("</a></td><td>").append(esc(l[1])).append("</td></tr>");
        }
        sb.append("</table>");
        List<String> gameCode = m == null ? List.of() : m.gameCodeLicenses();
        if (!gameCode.isEmpty()) {
            sb.append("<div class=\"card-title\" style=\"margin-top:16px\">Game Code</div><table>");
            for (String name : gameCode) {
                String what = "The game code's license text";
                for (String[] l : GAME_CODE_LICENSES) {
                    if (l[0].equals(name)) {
                        what = l[1];
                    }
                }
                sb.append("<tr><td><a href=\"").append(HalfLifeServlet.BASE).append("/licenses/gamecode/").append(name).append("\">")
                        .append(esc(name)).append("</a></td><td>").append(esc(what)).append("</td></tr>");
            }
            sb.append("</table>");
        }
        sb.append("<div class=\"muted\" style=\"margin-top:12px\">Half-Life's game code (hlsdk-portable) is not part of the module: "
                + "the gateway's admin builds it from this project's source and installs it in user-lib/halflife/gamecode/, "
                + "with its license texts in its licenses/ folder "
                + "(Valve's Half Life 1 SDK License, and freevgui's BSD 3-Clause)"
                + (gameCode.isEmpty() ? ", listed here once it's installed" : ", listed above") + ". "
                + "Parts of the engine and the menu come from Valve's Half-Life SDK and carry Valve's notice, which allows only "
                + "non-commercial use (see xash3d-fwgs.txt); this project is for personal, non-commercial use only. "
                + "Half-Life's game data is not included: each gateway uses its owner's copy. "
                + "The pages' emblem is a crowbar drawn for this project, under its license; no Valve artwork is used on the pages. "
                + NOT_AFFILIATED + "</div></div>");
        return sb.append(footer()).toString();
    }

    // ---------------------------------------------------------------- helpers

    static String uptime(long s) {
        if (s < 60) {
            return s + "s";
        }
        if (s < 3600) {
            return (s / 60) + "m " + (s % 60) + "s";
        }
        return (s / 3600) + "h " + (s % 3600 / 60) + "m";
    }

    /** "Last seen 4 min ago", for a player whose page has gone (as the Saves card's ages). */
    static String lastSeen(long ms) {
        long min = Math.round(Math.max(0, ms) / 60_000.0);
        return "Last seen " + (min < 1 ? "just now" : min < 60 ? min + " min ago" : Math.round(min / 60.0) + " h ago");
    }

    static String mb(long bytes) {
        return bytes >= 10_000_000 ? Math.round(bytes / 1e6) + " MB" : String.format(Locale.ROOT, "%.1f MB", bytes / 1e6);
    }

    static String mbShort(long bytes) {
        return String.valueOf(Math.round(bytes / 1e6));
    }

    static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }
}
