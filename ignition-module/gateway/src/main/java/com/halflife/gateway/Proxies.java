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

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The reverse proxies the admin trusts (Admin Settings, Trusted Proxies), and what a request says
 * through them: the player's address, for every lockout and per-address limit, and the host the
 * browser asked for, for the same-origin check. Headers a proxy adds (X-Forwarded-For,
 * X-Forwarded-Host) are believed only from a listed proxy: anyone can send them. Immutable; the
 * settings hold the current list.
 */
final class Proxies {

    static final Proxies NONE = new Proxies(List.of(), List.of());
    static final int MAX = 64;

    /** As typed, one entry each ("10.20.0.5", "10.20.0.0/24") */
    private final List<String> entries;
    /** Each entry as {address bytes, {prefix bits low, high}} */
    private final List<byte[][]> nets;

    private Proxies(List<String> entries, List<byte[][]> nets) {
        this.entries = List.copyOf(entries);
        this.nets = List.copyOf(nets);
    }

    /** Addresses or ranges, by commas or spaces. Throws IllegalArgumentException with the reason for the admin. */
    static Proxies parse(String text) {
        List<String> out = new ArrayList<>();
        List<byte[][]> nets = new ArrayList<>();
        for (String p : (text == null ? "" : text).trim().split("[,\\s]+")) {
            if (p.isEmpty()) {
                continue;
            }
            String addr = p;
            int bits = -1;
            int slash = p.indexOf('/');
            if (slash >= 0) {
                addr = p.substring(0, slash);
                try {
                    bits = Integer.parseInt(p.substring(slash + 1));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Not an address or range: " + p);
                }
            }
            byte[] a = literal(addr);
            if (a == null || bits > a.length * 8 || slash >= 0 && bits < 0) {
                throw new IllegalArgumentException("Not an address or range: " + p);
            }
            if (bits == 0) {   // 0.0.0.0/0 or ::/0: every client could pick its own address
                throw new IllegalArgumentException("A range of every address (" + p + ") can't be trusted: list your proxies.");
            }
            if (out.size() >= MAX) {
                throw new IllegalArgumentException("At most " + MAX + " trusted proxies.");
            }
            int prefix = bits < 0 ? a.length * 8 : bits;
            out.add(p);
            nets.add(new byte[][] {a, {(byte) prefix, (byte) (prefix >> 8)}});
        }
        return out.isEmpty() ? NONE : new Proxies(out, nets);
    }

    /** The list as the settings file and the page show it ("10.20.0.5, 10.20.0.0/24"). */
    String text() {
        return String.join(", ", entries);
    }

    int size() {
        return entries.size();
    }

    boolean trusted(String addr) {
        byte[] a = literal(addr);
        if (a == null) {
            return false;
        }
        for (byte[][] net : nets) {
            if (inNet(a, net)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- the player's address

    /**
     * The player's address: the request's own, or from a trusted proxy the first address in
     * X-Forwarded-For, read from the right, that isn't a trusted proxy (a client's own, perhaps
     * forged, entries sit to the left of what the proxies added). Only address literals are read.
     */
    String address(String remote, String forwardedFor) {
        String addr = remote == null ? "" : remote;
        if (forwardedFor == null || forwardedFor.isBlank() || !trusted(addr)) {
            return addr;
        }
        String[] hops = forwardedFor.split(",");
        String client = null;
        for (int i = hops.length - 1; i >= 0; i--) {
            String h = hops[i].trim();
            if (literal(h) == null) {
                break;   // not an address: the chain can't be read further
            }
            client = h;
            if (!trusted(h)) {
                break;
            }
        }
        return client == null ? addr : client;
    }

    String address(HttpServletRequest req) {
        return address(req.getRemoteAddr(), joined(req, "X-Forwarded-For"));
    }

    /**
     * What the lockouts and per-address limits count by: an IPv4 address as it is, an IPv6 address
     * by its /64 ("2001:db8:1:2::/64"), as one home or machine is commonly given a whole /64.
     */
    static String limitKey(String address) {
        byte[] a = literal(address);
        if (a == null) {
            return address;
        }
        if (a.length == 4) {   // "::ffff:198.51.100.4" too
            return (a[0] & 0xff) + "." + (a[1] & 0xff) + "." + (a[2] & 0xff) + "." + (a[3] & 0xff);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i += 2) {
            sb.append(Integer.toHexString((a[i] & 0xff) << 8 | a[i + 1] & 0xff)).append(':');
        }
        return sb.append(":/64").toString();
    }

    /** The proxy a request came through (the address the gateway saw), or "" when it came straight. */
    String via(HttpServletRequest req) {
        String remote = req.getRemoteAddr();
        return remote == null || remote.equals(address(req)) ? "" : remote;
    }

    /**
     * Every line of a header, joined with commas: a proxy that adds a line of its own rather than
     * appending to the one it got leaves the client's line first, and the list is read from the right.
     */
    static String joined(HttpServletRequest req, String header) {
        java.util.Enumeration<String> e = req.getHeaders(header);
        if (e == null) {
            return req.getHeader(header);
        }
        StringBuilder sb = new StringBuilder();
        while (e.hasMoreElements()) {
            String v = e.nextElement();
            if (v != null && !v.isBlank()) {
                sb.append(sb.length() > 0 ? "," : "").append(v);
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    // ---------------------------------------------------------------- the same-origin check

    /**
     * The page's origin (its Origin header's scheme and "host:port") is where the browser addressed
     * this gateway: the Host header; or, from a trusted proxy (which may rewrite Host), the
     * X-Forwarded-Host it set (the last one, the nearest proxy's), else its Host. A trusted proxy
     * may drop the port (nginx's {@code $host}): then the port it means is its X-Forwarded-Port, or
     * else the default port of its X-Forwarded-Proto (or of the origin's scheme), and the origin's
     * port must be that one. Another port on the same host is another site's page.
     */
    boolean sameHost(HttpServletRequest req, String scheme, String authority) {
        if (authority == null || authority.isEmpty()) {
            return false;
        }
        String host = req.getHeader("Host");
        if (host != null && host.trim().equalsIgnoreCase(authority)) {
            return true;
        }
        if (!trusted(req.getRemoteAddr())) {
            return false;
        }
        String fwd = joined(req, "X-Forwarded-Host");
        String h;
        if (fwd != null) {
            String[] hops = fwd.split(",");
            h = hops[hops.length - 1].trim();
            if (h.equalsIgnoreCase(authority)) {
                return true;
            }
        } else {
            h = host == null ? "" : host.trim();
        }
        return sameWithoutPort(h, scheme, authority, lastOf(req, "X-Forwarded-Port"), lastOf(req, "X-Forwarded-Proto"));
    }

    /**
     * A host without a port ("example.com", "[::1]") is the origin's when the hosts match and the
     * origin's port is the one the proxy means: X-Forwarded-Port, or the scheme's default port.
     */
    private static boolean sameWithoutPort(String h, String scheme, String authority, String fwdPort, String fwdProto) {
        String bare = hostOnly(authority);
        if (h.isEmpty() || !h.equals(hostOnly(h)) || !h.equalsIgnoreCase(bare)) {
            return false;
        }
        int originPort = bare.equals(authority) ? defaultPort(scheme) : port(authority.substring(bare.length() + 1));
        int meant = fwdPort != null ? port(fwdPort) : defaultPort(fwdProto != null ? fwdProto : scheme);
        return originPort > 0 && originPort == meant;
    }

    /** The last value of a header a proxy sets (the nearest proxy's), or null. */
    private static String lastOf(HttpServletRequest req, String header) {
        String v = joined(req, header);
        if (v == null) {
            return null;
        }
        String[] parts = v.split(",");
        return parts.length == 0 ? null : parts[parts.length - 1].trim();
    }

    private static int defaultPort(String scheme) {
        return "https".equalsIgnoreCase(scheme) ? 443 : "http".equalsIgnoreCase(scheme) ? 80 : -1;
    }

    private static int port(String s) {
        if (s == null || !s.matches("\\d{1,5}")) {
            return -1;
        }
        int p = Integer.parseInt(s);
        return p > 0 && p <= 65535 ? p : -1;
    }

    /** An authority's host without its port: "example.com:8088" is "example.com", "[::1]:80" is "[::1]". */
    private static String hostOnly(String authority) {
        if (authority.startsWith("[")) {
            int end = authority.indexOf(']');
            return end < 0 ? authority : authority.substring(0, end + 1);
        }
        int colon = authority.lastIndexOf(':');
        return colon < 0 ? authority : authority.substring(0, colon);
    }

    // ---------------------------------------------------------------- addresses

    private static boolean inNet(byte[] a, byte[][] net) {
        byte[] base = net[0];
        int bits = net[1][0] & 0xff | (net[1][1] & 0xff) << 8;
        if (base.length != a.length) {
            return false;
        }
        for (int i = 0; i < a.length && bits > 0; i++, bits -= 8) {
            int mask = bits >= 8 ? 0xff : (0xff << (8 - bits)) & 0xff;
            if ((a[i] & mask) != (base[i] & mask)) {
                return false;
            }
        }
        return true;
    }

    private static final Pattern V4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern V6 = Pattern.compile("\\[?[0-9A-Fa-f:.]{2,45}]?");

    /** An IP address literal's bytes, or null (never a name lookup). */
    static byte[] literal(String s) {
        if (s == null) {
            return null;
        }
        s = s.trim();
        boolean v4 = V4.matcher(s).matches();
        if (!v4 && !(V6.matcher(s).matches() && s.indexOf(':') >= 0)) {
            return null;
        }
        if (v4) {
            for (String part : s.split("\\.")) {
                if (Integer.parseInt(part) > 255) {
                    return null;
                }
            }
        }
        try {
            return InetAddress.getByName(s.startsWith("[") && s.endsWith("]") ? s.substring(1, s.length() - 1) : s).getAddress();
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }
}
