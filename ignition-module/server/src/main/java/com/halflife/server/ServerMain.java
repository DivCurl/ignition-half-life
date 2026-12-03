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

package com.halflife.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

/**
 * Runs a server from the command line, without a gateway: for testing and measuring.
 *
 * <pre>
 * java -cp ... com.halflife.server.ServerMain MODULES GAMEDATA WORKDIR SECONDS [engine args...]
 *   e.g. server/build assets/halflife-data /tmp/hlserver 30 +maxplayers 8 +map crossfire
 * </pre>
 *
 * Frames run every 1000/HL_FPS ms (HL_FPS, default 60); at the end it prints how long frames took.
 * HL_COMMANDS: console commands to run after start, separated by ';'. HL_COMPILE=0: Chicory's
 * interpreter instead of its compiler.
 */
public final class ServerMain {

    public static void main(String[] a) throws Exception {
        HalfLifeServer.Config c = new HalfLifeServer.Config();
        c.modules = Path.of(a[0]);
        c.gameData = Path.of(a[1]).toAbsolutePath();
        c.workDir = Path.of(a[2]).toAbsolutePath();
        Files.createDirectories(c.workDir);
        double seconds = Double.parseDouble(a[3]);
        c.args = Arrays.asList(a).subList(4, a.length);
        long t0 = System.nanoTime();
        c.console = line -> System.out.printf("[%7.2f] %s%n", (System.nanoTime() - t0) / 1e9, line);
        // HL_PROBE: once the map is up, a server info query from a client address; replies printed
        java.util.concurrent.ConcurrentLinkedQueue<ServerNet.Packet> in = new java.util.concurrent.ConcurrentLinkedQueue<>();
        int probeIp = (10 << 24) | (1 << 8) | 2;
        if (System.getenv("HL_PROBE") != null) {
            c.net = new ServerNet() {
                @Override
                public int bind(int port) {
                    System.out.println("[probe] server bound port " + port);
                    return port == 0 ? 27015 : port;
                }

                @Override
                public void send(int ip, int port, byte[] data) {
                    System.out.printf("[probe] reply to %s, %d bytes: %s%n", ServerNet.format(ip, port), data.length, printable(data));
                }

                @Override
                public Packet receive() {
                    return in.poll();
                }
            };
        }

        boolean compile = !"0".equals(System.getenv("HL_COMPILE"));
        long p = System.nanoTime();
        Map<String, Linker.Library> programs = HalfLifeServer.programs(c.modules, compile, c.console);
        System.out.printf("modules ready in %.0f ms (%s)%n", (System.nanoTime() - p) / 1e6, compile ? "compiled" : "interpreted");
        HalfLifeServer server = new HalfLifeServer(c, programs);
        long s = System.nanoTime();
        server.start();
        System.out.printf("started in %.0f ms, memory %d MB%n", (System.nanoTime() - s) / 1e6, server.memoryBytes() >> 20);
        String cmds = System.getenv("HL_COMMANDS");
        if (cmds != null) {
            for (String cmd : cmds.split(";")) {
                server.command(cmd.trim());
            }
        }

        if (System.getenv("HL_PROBE") != null) {
            byte[] q = "\u00ff\u00ff\u00ff\u00ffTSource Engine Query\u0000".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            new java.util.Timer(true).schedule(new java.util.TimerTask() {
                @Override
                public void run() {
                    System.out.println("[probe] query from " + ServerNet.format(probeIp, 27005));
                    in.add(new ServerNet.Packet(probeIp, 27005, q));
                }
            }, 3000);
        }
        int fps = Integer.parseInt(System.getenv().getOrDefault("HL_FPS", "60"));
        long period = 1_000_000_000L / fps, end = System.nanoTime() + (long) (seconds * 1e9), next = System.nanoTime();
        long[] times = new long[(int) (seconds * fps) + 16];
        int n = 0;
        while (System.nanoTime() < end && server.running()) {
            long f = System.nanoTime();
            server.frame();
            if (n < times.length) {
                times[n++] = System.nanoTime() - f;
            }
            next += period;
            long wait = next - System.nanoTime();
            if (wait > 0) {
                Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
            } else {
                next = System.nanoTime();
            }
        }
        long[] sorted = Arrays.copyOf(times, n);
        Arrays.sort(sorted);
        if (n > 0) {
            double sum = 0;
            for (long t : sorted) {
                sum += t;
            }
            System.out.printf("frames %d (aborted %d): mean %.2f ms, median %.2f, p95 %.2f, max %.2f; memory %d MB; %s%n",
                    n, server.aborts(), sum / n / 1e6, sorted[n / 2] / 1e6, sorted[(int) (n * 0.95)] / 1e6, sorted[n - 1] / 1e6,
                    server.memoryBytes() >> 20, server.running() ? "running" : "stopped (" + server.exitCode() + ")");
        }
        server.close();
    }

    static String printable(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) {
            int c = b & 255;
            sb.append(c >= 32 && c < 127 ? String.valueOf((char) c) : c == 0 ? "|" : String.format("\\x%02x", c));
        }
        return sb.toString();
    }
}
