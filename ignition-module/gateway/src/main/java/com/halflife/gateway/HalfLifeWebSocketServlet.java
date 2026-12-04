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

import com.halflife.server.GameServer;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServlet;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServletFactory;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketClose;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketError;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketMessage;
import org.eclipse.jetty.websocket.api.annotations.OnWebSocketOpen;
import org.eclipse.jetty.websocket.api.annotations.WebSocket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.Duration;

/**
 * /system/halflife-ws?ticket=T: one WebSocket per play page in a match, each binary message one
 * game packet, both ways. The ticket comes from /system/halflife/mp/ticket (that servlet's path
 * has the browser's cookies, this one's doesn't): it names the match and the browser, once, for a
 * minute. Text messages "ping:T" are answered "pong:T", for the page's round trip.
 */
public class HalfLifeWebSocketServlet extends JettyWebSocketServlet {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.WebSocket");

    /**
     * Ignition's addServlet() wraps requests in HttpServletRequestWrapper; Jetty 12's WebSocket
     * upgrade needs the raw request to reach the HTTP channel.
     */
    @Override
    protected void service(HttpServletRequest req, HttpServletResponse resp) throws IOException, ServletException {
        HttpServletRequest unwrapped = req;
        while (unwrapped instanceof HttpServletRequestWrapper) {
            unwrapped = (HttpServletRequest) ((HttpServletRequestWrapper) unwrapped).getRequest();
        }
        super.service(unwrapped, resp);
    }

    @Override
    protected void configure(JettyWebSocketServletFactory factory) {
        // A page pings every 2 s while it's open (and sends its moves when in the game), so 2
        // minutes without anything means it's gone: its link (and its name in the matches list)
        // goes then, not after a long wait; a page hidden while it loads opens a new one
        factory.setIdleTimeout(Duration.ofMinutes(2));
        // A game packet from a browser is a few KB at most; the engine stops reading packets for
        // the frame at one of 64 KB or more (every player's wait): far below that
        factory.setMaxBinaryMessageSize(16 * 1024);
        factory.setCreator((req, resp) -> {
            HalfLifeModule m = GatewayHook.getModule();
            HalfLifeModule.Ticket t = m == null ? null : m.useTicket(req.getHttpServletRequest().getParameter("ticket"));
            return new Handler(t);
        });
    }

    @WebSocket
    public static class Handler implements GameServer.Sink {
        private final HalfLifeModule.Ticket ticket;
        private volatile Session ws;
        private volatile GameServer.Link link;
        /** The socket has closed: a link made as it closed is undone */
        private volatile boolean gone;
        /** Counted among its address's browsers in matches (HalfLifeModule.linkOpened): released once */
        private volatile boolean counted;
        private final java.util.concurrent.atomic.AtomicBoolean released = new java.util.concurrent.atomic.AtomicBoolean();

        Handler(HalfLifeModule.Ticket ticket) {
            this.ticket = ticket;
        }

        @OnWebSocketOpen
        public void onOpen(Session session) {
            ws = session;
            HalfLifeModule m = GatewayHook.getModule();
            GameServer g = m == null || ticket == null ? null : m.games().find(ticket.match);
            if (ticket == null) {
                close("Open the match from the start page.");
            } else if (g == null || g.ended()) {
                close("This match has ended. Start or join another from the start page.");
            } else if (!(counted = m.linkOpened(ticket.address, ticket.browser))) {
                close("Too many players from your network are in matches on this gateway ("
                        + HalfLifeModule.PLAYERS_PER_ADDRESS + "). Try again when someone leaves.");
            } else {
                try {
                    link = g.attach(this, ticket.browser, ticket.name);
                } catch (IllegalStateException e) {
                    close(e.getMessage());
                    return;
                }
                if (gone) {   // closed while it attached: onClose found no link to undo
                    unlink();
                } else if (link == null) {
                    close("This match has ended.");
                } else {
                    // whose stats this address's player counts for (null: anonymous)
                    m.events.linked(g.id(), link.address(), ticket.player, ticket.playerName);
                    Extension x = GatewayHook.extension();
                    if (x != null) {   // a build with an extension (the demo build's featured player)
                        x.linked(g.id(), ticket.browser, link.address());
                    }
                    logger.debug("Half-Life: {} joined match {} as {}", ticket.name, g.id(), link.address());
                }
            }
            if (gone) {   // closed before it was counted: onClose released nothing
                release();
            }
        }

        /** Packets handed to Jetty and not yet written to the page's connection */
        private final java.util.concurrent.atomic.AtomicInteger unsent = new java.util.concurrent.atomic.AtomicInteger();
        private final Callback sent = Callback.from(unsent::decrementAndGet, e -> unsent.decrementAndGet());
        /** About 8 s of the match's packets: a page that reads nothing for that long is gone */
        static final int MAX_UNSENT = 512;

        /** A packet from the match to this page. Called on the match's thread: never waits. */
        @Override
        public void send(byte[] packet) {
            Session s = ws;
            if (s != null && s.isOpen() && room(s)) {
                s.sendBinary(ByteBuffer.wrap(packet), sent);
            }
        }

        /**
         * Counts one more frame for the page (the match's packets and the replies to its pings
         * alike); past {@link #MAX_UNSENT}, the page reads nothing: Jetty would queue them without
         * end (the gateway's memory), so the socket is dropped and the link with it at once. A
         * page still there opens a new one (its slot is kept).
         */
        private boolean room(Session s) {
            if (unsent.incrementAndGet() <= MAX_UNSENT) {
                return true;
            }
            unsent.decrementAndGet();
            s.close(1013, "The connection is too slow for the match.", Callback.NOOP);
            unlink();
            return false;
        }

        /** The match ended, or another tab took this browser's place: the page shows why. */
        @Override
        public void close(String reason) {
            Session s = ws;
            if (s != null && s.isOpen()) {
                s.close(4000, reason, Callback.NOOP);
            }
        }

        /** When the last ping was answered: the page pings every 2 s; faster ones aren't answered */
        private long lastPong;

        @OnWebSocketMessage
        public void onText(String message) {
            Session s = ws;
            long now = System.nanoTime();
            if (s != null && message != null && message.startsWith("ping:") && message.length() < 40
                    && now - lastPong > 500_000_000L && room(s)) {
                lastPong = now;
                s.sendText("pong:" + message.substring(5), sent);
            }
        }

        @OnWebSocketMessage
        public void onBinary(ByteBuffer payload, Callback callback) {
            GameServer.Link l = link;
            if (l != null) {
                byte[] data = new byte[payload.remaining()];
                payload.get(data);
                l.fromClient(data);
            }
            callback.succeed();
        }

        @OnWebSocketClose
        public void onClose(int status, String reason) {
            gone = true;
            unlink();
            release();
        }

        @OnWebSocketError
        public void onError(Throwable cause) {
            logger.debug("Half-Life WebSocket error: {}", cause.getMessage());
            gone = true;
            unlink();
            release();
        }

        /** The socket is gone: its browser no longer counts against its address. */
        private void release() {
            HalfLifeModule m = GatewayHook.getModule();
            if (counted && m != null && released.compareAndSet(false, true)) {
                m.linkClosed(ticket.address, ticket.browser);
            }
        }

        private void unlink() {
            GameServer.Link l = link;
            link = null;
            if (l != null) {
                l.close();
            }
        }
    }
}
