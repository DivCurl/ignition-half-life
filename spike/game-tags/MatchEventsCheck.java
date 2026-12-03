// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// Offline check of MatchEvents and Stats: a deathmatch's log lines in the formats hlsdk and the
// engine print (with patch 14), two signed-in players and an anonymous one, then each player's
// stats file compared with what the lines should count. Covers what a scripted match can't
// arrange: a kill each way, a teamplay team kill, a line from a userid that never connected, a
// forged chat line. Run by check-match-events.sh (compiled into the gateway's package).
package com.halflife.gateway;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public class MatchEventsCheck {
    static int failures;

    public static void main(String[] a) throws Exception {
        Path root = Files.createTempDirectory("hl-stats-check");
        String alice = "a".repeat(32), bob = "b".repeat(32);
        for (String f : new String[] {alice, bob}) {
            Files.createDirectories(root.resolve(f));
            Files.writeString(root.resolve(f).resolve(Players.INFO), "name=" + (f.equals(alice) ? "Alice" : "Bob") + "\n");
        }
        Stats stats = new Stats(root, () -> { });
        MatchEvents ev = new MatchEvents(stats, List::of);   // no running matches: the first tick ends this one
        String id = "abc123";
        ev.linked(id, "10.0.1.2:27005", alice, "Alice");
        ev.linked(id, "10.0.1.3:27005", bob, "Bob");
        ev.linked(id, "10.0.1.4:27005", null, "");
        String[] lines = {
            "Started map \"crossfire\" (CRC \"-123456\")",
            "\"Alice<2><1><>\" connected, address \"10.0.1.2:27005\"",
            "\"Bob<3><2><>\" connected, address \"10.0.1.3:27005\"",
            "\"Anon<4><3><>\" connected, address \"10.0.1.4:27005\"",
            "\"Alice<2><ID_LAN><2>\" entered the game",
            "\"Bob<3><ID_LAN><3>\" entered the game",
            "\"Anon<4><ID_LAN><4>\" entered the game",
            "\"Alice<2><ID_LAN><2>\" killed \"Bob<3><ID_LAN><3>\" with \"9mmhandgun\"",
            "\"Alice<2><ID_LAN><2>\" killed \"Anon<4><ID_LAN><4>\" with \"crossbow\"",
            "\"Alice<2><ID_LAN><2>\" killed \"Bob<3><ID_LAN><3>\" with \"crossbow\"",
            "\"Bob<3><ID_LAN><3>\" killed \"Alice<2><ID_LAN><2>\" with \"gluon gun\"",
            "\"Anon<4><ID_LAN><4>\" killed \"Alice<2><ID_LAN><2>\" with \"357\"",
            "\"Bob<3><ID_LAN><3>\" committed suicide with \"grenade\"",
            "\"Alice<2><ID_LAN><2>\" committed suicide with \"world\" (world)",
            // teamplay (a server.cfg may turn it on): the team field is the model, and a teammate's kill isn't a kill
            "\"Alice<2><ID_LAN><scientist>\" killed \"Bob<3><ID_LAN><scientist>\" with \"crowbar\"",
            // a userid that never connected from a linked address counts for nobody (Bob's death still counts)
            "\"Mallory<9><ID_LAN><9>\" killed \"Bob<3><ID_LAN><3>\" with \"shotgun\"",
            // chat that tries to look like a kill (a real one can't: names lose their quotes, patch 14)
            "\"Bob<3><ID_LAN><3>\" say \"x\" killed \"Alice<2><ID_LAN><2>\" with \"crowbar\"",
            // the same map again after a frag limit: the frags start over, the stats don't
            "Started map \"crossfire\" (CRC \"-123456\")",
            "\"Alice<2><ID_LAN><2>\" entered the game",
            "\"Alice<2><ID_LAN><2>\" killed \"Bob<3><ID_LAN><3>\" with \"crossbow\"",
            "\"Bob<3><ID_LAN><3>\" disconnected",
        };
        for (String l : lines) {
            MatchEvents.accept("[match " + id + "] 12/02/2026 - 10:00:00: " + l);
        }
        // a line without the log's timestamp is ignored, and so is the chat's console echo
        MatchEvents.accept("[match " + id + "] \"Alice<2><ID_LAN><2>\" killed \"Bob<3><ID_LAN><3>\" with \"9mmhandgun\"");
        MatchEvents.accept("[match " + id + "] \u0002Bob: 12/02/2026 - 10:00:00: \"Alice<2><ID_LAN><2>\" killed \"Bob<3><ID_LAN><3>\" with \"357\"");
        Thread.sleep(2500);   // the tick ends the match: everyone's counts written
        ev.close();
        stats.close();

        Stats.Record ra = stats.read(alice), rb = stats.read(bob);
        expect("Alice", ra.totals, Map.of("kills", 4L, "deaths", 2L, "suicides", 1L, "teamKills", 1L, "matches", 1L));
        expect("Bob", rb.totals, Map.of("kills", 1L, "deaths", 4L, "suicides", 1L, "teamKills", 0L, "matches", 1L));
        weapon("Alice", ra.totals, "crossbow", 3);
        weapon("Alice", ra.totals, "9mmhandgun", 1);
        weapon("Bob", rb.totals, "gluon_gun", 1);
        check("Alice's top weapon", "crossbow".equals(ra.totals.topWeapon().getKey()));
        check("Alice's recent match", ra.recent.size() == 1 && ra.recent.get(0).map.equals("crossfire"));
        System.out.println(Files.readString(root.resolve(alice).resolve(Stats.FILE)));
        System.out.println(failures == 0 ? "ALL OK" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void expect(String who, Stats.Counts c, Map<String, Long> want) {
        for (Map.Entry<String, Long> e : want.entrySet()) {
            long got = c.get(Stats.Counts.index(e.getKey()));
            check(who + " " + e.getKey() + " = " + got + " (want " + e.getValue() + ")", got == e.getValue());
        }
    }

    static void weapon(String who, Stats.Counts c, String w, long n) {
        long got = c.weapons.getOrDefault(w, 0L);
        check(who + " kills with " + w + " = " + got + " (want " + n + ")", got == n);
    }

    static void check(String what, boolean ok) {
        failures += ok ? 0 : 1;
        System.out.println((ok ? "ok   " : "FAIL ") + what);
    }
}
