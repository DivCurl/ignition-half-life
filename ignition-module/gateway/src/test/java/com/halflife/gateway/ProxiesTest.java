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
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ProxiesTest {

    private static final String PROXY = "172.31.250.10", CLIENT = "198.51.100.4";

    /** A request from this address with these headers ("Name: value" each; a name may repeat). */
    private static HttpServletRequest request(String remote, String... headers) {
        return (HttpServletRequest) java.lang.reflect.Proxy.newProxyInstance(ProxiesTest.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (proxy, method, args) -> {
                    List<String> values = new ArrayList<>();
                    if (args != null && args.length == 1 && args[0] instanceof String) {
                        for (String h : headers) {
                            int colon = h.indexOf(':');
                            if (h.substring(0, colon).equalsIgnoreCase((String) args[0])) {
                                values.add(h.substring(colon + 1).trim());
                            }
                        }
                    }
                    switch (method.getName()) {
                        case "getRemoteAddr":
                            return remote;
                        case "getHeader":
                            return values.isEmpty() ? null : values.get(0);
                        case "getHeaders":
                            return Collections.enumeration(values);
                        default:
                            return null;
                    }
                });
    }

    @Test
    public void parsesAddressesAndRanges() {
        assertEquals("", Proxies.parse("  ").text());
        assertEquals("10.0.0.5, 10.20.0.0/24, 2001:db8::/64", Proxies.parse("10.0.0.5,10.20.0.0/24 2001:db8::/64").text());
        assertThrows(IllegalArgumentException.class, () -> Proxies.parse("proxy.example"));
        assertThrows(IllegalArgumentException.class, () -> Proxies.parse("10.0.0.0/33"));
        assertThrows(IllegalArgumentException.class, () -> Proxies.parse("10.0.0.256"));
        // Every address: anyone could pick their own
        assertThrows(IllegalArgumentException.class, () -> Proxies.parse("0.0.0.0/0"));
        assertThrows(IllegalArgumentException.class, () -> Proxies.parse("10.0.0.5, ::/0"));
        assertEquals("0.0.0.0/1", Proxies.parse("0.0.0.0/1").text());
        Proxies p = Proxies.parse("10.20.0.0/24, 2001:db8::/64");
        assertTrue(p.trusted("10.20.0.77"));
        assertFalse(p.trusted("10.20.1.77"));
        assertTrue(p.trusted("2001:db8::9"));
        assertFalse(p.trusted("2001:db9::9"));
        assertFalse(p.trusted("not-an-address"));
    }

    @Test
    public void theAddressIsForwardedOnlyByTrustedProxies() {
        Proxies none = Proxies.NONE, p = Proxies.parse(PROXY);
        // Not listed: everyone behind the proxy is the proxy
        assertEquals(PROXY, none.address(request(PROXY, "X-Forwarded-For: " + CLIENT)));
        // Listed: the client the proxy names, read from the right past a forged entry
        assertEquals(CLIENT, p.address(request(PROXY, "X-Forwarded-For: 203.0.113.9, " + CLIENT)));
        assertEquals(PROXY, p.via(request(PROXY, "X-Forwarded-For: " + CLIENT)));
        // A line the client sent, then the proxy's own line: the proxy's is last
        assertEquals(CLIENT, p.address(request(PROXY, "X-Forwarded-For: 203.0.113.9", "X-Forwarded-For: " + CLIENT)));
        // Straight to the gateway, a forged header is ignored
        assertEquals(CLIENT, p.address(request(CLIENT, "X-Forwarded-For: 203.0.113.9")));
        assertEquals("", p.via(request(CLIENT, "X-Forwarded-For: 203.0.113.9")));
        // Not an address: the chain stops there
        assertEquals(PROXY, p.address(request(PROXY, "X-Forwarded-For: unknown")));
        // Two proxies, both listed: the first address that isn't one of them
        Proxies two = Proxies.parse(PROXY + ", 172.31.250.11");
        assertEquals(CLIENT, two.address(request(PROXY, "X-Forwarded-For: " + CLIENT + ", 172.31.250.11")));
    }

    @Test
    public void theSameOriginCheckBelievesOnlyTrustedProxies() {
        Proxies p = Proxies.parse(PROXY);
        // Straight to the gateway: the Host header, port and all
        assertTrue(p.sameHost(request(CLIENT, "Host: gw.example:8088"), "http", "gw.example:8088"));
        assertFalse(p.sameHost(request(CLIENT, "Host: gw.example"), "http", "gw.example:8088"));
        assertFalse(p.sameHost(request(CLIENT, "Host: gw.example:8088"), "http", "evil.example"));
        assertFalse(p.sameHost(request(CLIENT, "Host: gw.example:8088"), "http", null));
        // nginx's default rewrites Host to its upstream: X-Forwarded-Host, from the trusted proxy only
        assertTrue(p.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: gw.example:18123"), "http", "gw.example:18123"));
        assertFalse(p.sameHost(request(CLIENT, "Host: gateway:8088", "X-Forwarded-Host: gw.example:18123"), "http", "gw.example:18123"));
        assertFalse(Proxies.NONE.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: gw.example:18123"), "http", "gw.example:18123"));
        // The nearest proxy's X-Forwarded-Host (the last) counts, not one a client sent along
        assertFalse(p.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: evil.example, gw.example:18123"), "http", "evil.example"));
        // On the default port the origin has no port: an exact match, listed or not
        assertTrue(Proxies.NONE.sameHost(request(PROXY, "Host: gw.example"), "https", "gw.example"));
        assertTrue(p.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: gw.example"), "https", "gw.example"));
        assertFalse(p.sameHost(request(CLIENT, "Host: gw.example"), "http", "gw.example:18123"));
        assertFalse(p.sameHost(request(PROXY, "Host: gw.example"), "http", "evil.example:18123"));
        assertFalse(p.sameHost(request(PROXY, "Host: gw.example:8088"), "http", "gw.example:18123"));
    }

    @Test
    public void aProxyThatDropsThePortMeansOnlyItsOwnPort() {
        Proxies p = Proxies.parse(PROXY);
        // nginx's $host drops the port: another port on the same host is another site's page
        assertFalse(p.sameHost(request(PROXY, "Host: gw.example"), "https", "gw.example:8443"));
        assertFalse(p.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: gw.example"), "https", "gw.example:8443"));
        assertFalse(p.sameHost(request(PROXY, "Host: [2001:db8::5]"), "http", "[2001:db8::5]:18123"));
        // ... unless the proxy says which port it means (X-Forwarded-Port), or it's the scheme's default
        assertTrue(p.sameHost(request(PROXY, "Host: gw.example", "X-Forwarded-Port: 18123"), "http", "gw.example:18123"));
        assertTrue(p.sameHost(request(PROXY, "Host: [2001:db8::5]", "X-Forwarded-Port: 18123"), "http", "[2001:db8::5]:18123"));
        assertTrue(p.sameHost(request(PROXY, "Host: gateway:8088", "X-Forwarded-Host: gw.example", "X-Forwarded-Port: 8443"),
                "https", "gw.example:8443"));
        assertFalse(p.sameHost(request(PROXY, "Host: gw.example", "X-Forwarded-Port: 18123"), "http", "gw.example:18124"));
        assertTrue(p.sameHost(request(PROXY, "Host: gw.example"), "https", "gw.example:443"));
        assertTrue(p.sameHost(request(PROXY, "Host: gw.example", "X-Forwarded-Proto: https"), "https", "gw.example:443"));
        assertFalse(p.sameHost(request(PROXY, "Host: gw.example", "X-Forwarded-Proto: https"), "http", "gw.example:80"));
        // A port-less Host doesn't count once the proxy sent X-Forwarded-Host
        assertFalse(p.sameHost(request(PROXY, "Host: gw.example", "X-Forwarded-Host: other.example"), "https", "gw.example:8443"));
        // Junk ports mean no port
        assertFalse(p.sameHost(request(PROXY, "Host: gw.example", "X-Forwarded-Port: 99999"), "http", "gw.example:99999"));
        assertFalse(p.sameHost(request(PROXY, "Host: gw.example", "X-Forwarded-Port: x"), "http", "gw.example:18123"));
    }

    @Test
    public void limitsCountAnIPv6AddressByItsSlash64() {
        assertEquals(CLIENT, Proxies.limitKey(CLIENT));
        assertEquals("2001:db8:1:2::/64", Proxies.limitKey("2001:db8:1:2:aaaa:bbbb:cccc:dddd"));
        assertEquals(Proxies.limitKey("2001:db8:1:2::1"), Proxies.limitKey("[2001:db8:1:2:ffff::9]"));
        assertFalse(Proxies.limitKey("2001:db8:1:2::1").equals(Proxies.limitKey("2001:db8:1:3::1")));
        assertEquals("198.51.100.4", Proxies.limitKey("::ffff:198.51.100.4"));   // IPv4-mapped: the IPv4 address
        assertEquals("", Proxies.limitKey(""));
        assertEquals("unknown", Proxies.limitKey("unknown"));
    }
}
