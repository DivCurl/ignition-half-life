/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The per-address limits, as a script would meet them: browser ids made up by the dozen, all from
 * one address. Against a test gateway with no matches running (it starts and ends its own):
 * 1. Hosting: three made-up browsers ask for a match each; the third is refused (409), two per address.
 * 2. Tickets: four browsers ask for 10 tickets each into one match; past 32 waiting, refused (429).
 * 3. Players: 33 browsers open a match's socket; the 33rd is closed with the address's limit.
 * Ends the matches it made.
 *
 * java AddressLimitsCheck.java http://127.0.0.1:18091
 */
public class AddressLimitsCheck {
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static String base;
    static int failures;

    public static void main(String[] a) throws Exception {
        base = a.length > 0 ? a[0] : "http://127.0.0.1:18091";
        String[] host = new String[3];
        for (int i = 0; i < 3; i++) {
            host[i] = browser();
        }
        // 1. hosting
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            HttpResponse<String> r = null;
            for (int t = 0; t < 40; t++) {   // the first match waits for the server's compile
                r = post(host[i], "mp/create", "map=crossfire&timeLimit=5&name=Host" + i);
                if (r.statusCode() != 409 || !r.body().contains("getting ready")) {
                    break;
                }
                Thread.sleep(1000);
            }
            String id = field(r.body(), "id");
            System.out.println("create by browser " + i + ": " + r.statusCode() + " " + (id != null ? "match " + id : r.body()));
            if (id != null) {
                ids.add(id);
            }
        }
        check("two matches per address, the third refused", ids.size() == 2);
        String match = ids.get(0);

        // 2. tickets: 10 per browser, 32 per address
        int got = 0, refused = 0;
        List<String> tickets = new ArrayList<>();
        for (int b = 0; b < 4; b++) {
            String br = browser();
            for (int t = 0; t < 10; t++) {
                HttpResponse<String> r = post(br, "mp/ticket", "id=" + match + "&name=T" + b + "x" + t);
                if (r.statusCode() == 200) {
                    got++;
                    tickets.add(field(r.body(), "ticket"));
                } else if (r.statusCode() == 429) {
                    refused++;
                }
            }
        }
        System.out.println("tickets: " + got + " given, " + refused + " refused");
        check("32 tickets waiting per address", got == 32 && refused == 8);
        // (they expire in a minute: the next test's tickets come after)
        System.out.println("waiting 62 s for those tickets to expire...");
        Thread.sleep(62_000);

        // 3. players: 33 browsers, each with its own ticket and socket
        List<WebSocket> open = new ArrayList<>();
        List<CompletableFuture<String>> closes = new ArrayList<>();
        for (int i = 0; i < 33; i++) {
            String br = browser();
            HttpResponse<String> r = post(br, "mp/ticket", "id=" + match + "&name=P" + i);
            String ticket = field(r.body(), "ticket");
            CompletableFuture<String> closed = new CompletableFuture<>();
            WebSocket ws = HTTP.newWebSocketBuilder()
                    .buildAsync(URI.create(base.replace("http", "ws") + "/system/halflife-ws?ticket=" + ticket), new WebSocket.Listener() {
                        @Override
                        public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
                            closed.complete(code + " " + reason);
                            return null;
                        }
                    }).get(10, TimeUnit.SECONDS);
            open.add(ws);
            closes.add(closed);
            Thread.sleep(100);
        }
        Thread.sleep(1500);
        int closedCount = 0;
        String last = "";
        for (int i = 0; i < closes.size(); i++) {
            if (closes.get(i).isDone()) {
                closedCount++;
                last = "socket " + (i + 1) + ": " + closes.get(i).get();
            }
        }
        System.out.println("sockets: 33 opened, " + closedCount + " closed by the gateway" + (closedCount > 0 ? " (" + last + ")" : ""));
        check("32 browsers per address in matches, the 33rd turned away", closedCount == 1 && closes.get(32).isDone()
                && closes.get(32).get().contains("Too many players from your network"));
        // one leaves: a new browser may come in
        open.get(0).sendClose(1000, "left").get(5, TimeUnit.SECONDS);
        Thread.sleep(1000);
        String br = browser();
        String ticket = field(post(br, "mp/ticket", "id=" + match + "&name=Late").body(), "ticket");
        CompletableFuture<String> lateClosed = new CompletableFuture<>();
        WebSocket late = HTTP.newWebSocketBuilder()
                .buildAsync(URI.create(base.replace("http", "ws") + "/system/halflife-ws?ticket=" + ticket), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
                        lateClosed.complete(code + " " + reason);
                        return null;
                    }
                }).get(10, TimeUnit.SECONDS);
        Thread.sleep(1500);
        System.out.println("after one left, a new browser: " + (lateClosed.isDone() ? "closed " + lateClosed.get() : "in"));
        check("a place freed is taken again", !lateClosed.isDone());
        for (WebSocket w : open) {
            w.abort();
        }
        late.abort();
        for (int i = 0; i < ids.size(); i++) {
            System.out.println("end " + ids.get(i) + ": " + post(host[i], "mp/end", "id=" + ids.get(i)).statusCode());
        }
        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    static String browser() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    static HttpResponse<String> post(String browser, String path, String form) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(base + "/system/halflife/" + path))
                .header("Cookie", "hlplayer=" + browser).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
    }

    static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    static void check(String what, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + what);
        if (!ok) {
            failures++;
        }
    }
}
