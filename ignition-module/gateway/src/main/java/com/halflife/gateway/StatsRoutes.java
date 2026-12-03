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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.util.List;

/**
 * The servlet's routes for signed-in players' stats (HalfLifeServlet hands these paths over):
 * <ul>
 *   <li>GET stats/me: the signed-in player's stats ({"signedIn":false} for an anonymous one)</li>
 *   <li>GET stats/leaderboard: the players who chose to be on it</li>
 *   <li>POST stats/leaderboard (on=true|false): the signed-in player on the leaderboard, or off it</li>
 * </ul>
 * The game event tags' settings are part of Admin Settings (admin/state, admin/settings).
 */
final class StatsRoutes {

    private StatsRoutes() {
    }

    static boolean handles(String path) {
        return path.startsWith("stats/");
    }

    static void get(HalfLifeModule m, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (m == null) {
            json(resp, 503, "{\"error\":\"The Half-Life module is not running.\"}");
            return;
        }
        switch (path) {
            case "stats/me": {
                Players.Info me = HalfLifeServlet.signedIn(m, req);
                if (me == null) {
                    json(resp, 200, "{\"signedIn\":false}");
                    return;
                }
                Stats.Record r = m.stats.read(me.folder);
                json(resp, 200, "{\"signedIn\":true,\"name\":" + Json.string(me.name) + ",\"leaderboard\":" + r.leaderboard
                        + "," + r.totals.json() + "}");
                return;
            }
            case "stats/leaderboard": {
                Players.Info me = HalfLifeServlet.signedIn(m, req);
                List<String[]> rows = m.stats.leaderboard();
                StringBuilder sb = new StringBuilder("{\"rows\":[");
                for (int i = 0; i < rows.size(); i++) {
                    String[] r = rows.get(i);
                    sb.append(i > 0 ? "," : "").append("{\"name\":").append(Json.string(r[1]))
                            .append(",\"kills\":").append(r[2]).append(",\"deaths\":").append(r[3])
                            .append(",\"suicides\":").append(r[4]).append(",\"matches\":").append(r[5])
                            .append(",\"you\":").append(me != null && me.folder.equals(r[0])).append('}');
                }
                json(resp, 200, sb.append("]}").toString());
                return;
            }
            default:
                resp.sendError(404);
        }
    }

    /** POST (the servlet has checked the request's origin and the play password). */
    static void post(HalfLifeModule m, String path, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        if (path.equals("stats/leaderboard")) {
            Players.Info me = HalfLifeServlet.signedIn(m, req);
            if (me == null) {
                json(resp, 403, "{\"error\":\"Sign in to keep stats.\"}");
                return;
            }
            boolean on = "true".equals(req.getParameter("on"));
            try {
                m.stats.setLeaderboard(me.folder, on);
            } catch (Exception e) {
                json(resp, 500, "{\"error\":\"Couldn't save that on the gateway; try again.\"}");
                return;
            }
            json(resp, 200, "{\"ok\":true,\"leaderboard\":" + on + "}");
            return;
        }
        resp.sendError(404);
    }

    private static void json(HttpServletResponse resp, int status, String body) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json; charset=UTF-8");
        resp.setHeader("Cache-Control", "no-store");
        resp.getWriter().write(body);
    }
}
