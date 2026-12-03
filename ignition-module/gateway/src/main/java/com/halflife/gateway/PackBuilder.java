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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds the browsers' game data packs from the gateway's Half-Life data: deflated .pk3 files
 * (zip archives the engine reads natively) following the pack manifest shipped with the module
 * (pack-manifest.txt: a core pack, the big texture WADs, one pack per map in campaign order, the
 * music and the rest). Files the manifest doesn't list go into the rest pack, so other versions
 * of the data and extra content still work. The High Definition models (valve_hd/, when the
 * gateway has them) go into an optional pack of their own, "hd", which only browsers set to HD
 * models fetch. Packs are rebuilt only when a fingerprint of the original files changes.
 */
final class PackBuilder {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.Packs");

    /** Bump when the pack format or contents rule changes, so existing packs are rebuilt. */
    static final int FORMAT = 8;

    /** The optional pack of the High Definition models (valve_hd/): fetched only by browsers set to HD. */
    static final String HD = "hd";
    private static final String HD_DIR = "valve_hd/";

    /** The game's own programs and libraries: never served (the browser runs its own builds). */
    private static final Set<String> SKIP_EXT = Set.of(".dll", ".so", ".dylib", ".exe", ".icns", ".pdb");
    /**
     * The install owner's own settings and server files (Steam and the game write them there; the
     * server ones can hold rcon and server passwords): never sent to players.
     */
    private static final Set<String> PERSONAL = Set.of("valve/config.cfg", "valve/config.cfg.bak", "valve/userconfig.cfg",
            "valve/server.cfg", "valve/listenserver.cfg", "valve/gameserverconfig.vdf",
            "valve/banned.cfg", "valve/listip.cfg", "valve/tempdecal.wad", "valve/custom.hpk");
    /** Folders a played install fills (saves, logs, downloads from servers): not game data. */
    private static final List<String> PERSONAL_DIRS = List.of("valve/save/", "valve/logs/", "valve/downloads/");

    /**
     * The manifest: packs in download order with their files, the pack of each map, and the packs
     * each map needs before it starts (for a new game or a level change; more for a saved game).
     */
    static final class Manifest {
        final String source;
        final List<String> start = new ArrayList<>(), late = new ArrayList<>();
        final LinkedHashMap<String, List<String>> packs = new LinkedHashMap<>();
        final TreeMap<String, String> maps = new TreeMap<>();
        final TreeMap<String, List<String>> needs = new TreeMap<>(), saveNeeds = new TreeMap<>();
        final String hash;

        Manifest(String text) throws Exception {
            String src = "", current = null;
            for (String line : text.split("\n")) {
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("source ")) {
                    src = line.substring(7);
                } else if (line.startsWith("start ")) {
                    start.addAll(List.of(line.substring(6).trim().split("\\s+")));
                } else if (line.startsWith("late ")) {
                    late.addAll(List.of(line.substring(5).trim().split("\\s+")));
                } else if (line.startsWith("pack ")) {
                    current = line.substring(5).trim();
                    packs.put(current, new ArrayList<>());
                } else if (line.startsWith("map ")) {
                    String[] p = line.split("\\s+");
                    maps.put(p[1], p[2]);
                } else if (line.startsWith("needs ") || line.startsWith("saveneeds ")) {
                    String[] p = line.split("\\s+");
                    (p[0].equals("needs") ? needs : saveNeeds).put(p[1], List.of(p).subList(2, p.length));
                } else if (current != null) {
                    packs.get(current).add(line.toLowerCase(Locale.ROOT));
                }
            }
            source = src;
            hash = hex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
        }

        static Manifest load() throws Exception {
            try (InputStream in = PackBuilder.class.getResourceAsStream("/pack-manifest.txt")) {
                if (in == null) {
                    throw new IOException("pack-manifest.txt missing from the module");
                }
                return new Manifest(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }

    /** One built pack. */
    static final class Pack {
        final String name;
        final int files;
        final long raw, size;

        Pack(String name, int files, long raw, long size) {
            this.name = name;
            this.files = files;
            this.raw = raw;
            this.size = size;
        }
    }

    private final File dataDir, packDir;
    private final Manifest manifest;
    final AtomicInteger built = new AtomicInteger();
    volatile int total;

    PackBuilder(File dataDir, File packDir, Manifest manifest) {
        this.dataDir = dataDir;
        this.packDir = packDir;
        this.manifest = manifest;
    }

    /**
     * The game data folder (valve/), and valve_hd/ when it's there, indexed by lower-case path
     * relative to the data folder.
     */
    Map<String, File> index() throws IOException {
        Map<String, File> files = new TreeMap<>();
        File valve = findChild(dataDir, "valve");
        if (valve == null) {
            return files;
        }
        File hd = findChild(dataDir, "valve_hd");
        for (File dir : hd == null ? List.of(valve) : List.of(valve, hd)) {
            String top = dir == valve ? "valve/" : HD_DIR;
            try (var walk = Files.walk(dir.toPath())) {
                walk.filter(Files::isRegularFile).forEach(p -> {
                    // the folder's own name in any case (lower-cased by import-game-data, but copied by hand maybe not)
                    String low = top + dir.toPath().relativize(p).toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                    int dot = low.lastIndexOf('.');
                    if (low.startsWith("valve/overviews/") || PERSONAL.contains(low) || PERSONAL_DIRS.stream().anyMatch(low::startsWith)
                            || low.endsWith(".hpk") || (dot > 0 && SKIP_EXT.contains(low.substring(dot)))) {
                        return;
                    }
                    files.put(low, p.toFile());
                });
            }
        }
        return files;
    }

    /** A fingerprint of the original files (names, sizes, times), the manifest and the format. */
    String fingerprint(Map<String, File> files) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(("format " + FORMAT + " manifest " + manifest.hash + "\n").getBytes(StandardCharsets.UTF_8));
        for (Map.Entry<String, File> e : files.entrySet()) {
            File f = e.getValue();
            md.update((e.getKey() + " " + f.length() + " " + f.lastModified() + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return hex(md.digest()).substring(0, 16);
    }

    /**
     * Builds the packs for these files into packDir/FINGERPRINT/ (written as *.tmp, then renamed),
     * plus index.json and files.json there. Returns the packs in download order, then the optional
     * hd pack when the data has valve_hd/.
     */
    List<Pack> build(Map<String, File> files, String fingerprint, int threads) throws Exception {
        File out = new File(packDir, fingerprint);
        Files.createDirectories(out.toPath());
        // valve_hd/: a pack of its own, outside the download order and every map's needs
        List<String> hdFiles = new ArrayList<>();
        for (String f : files.keySet()) {
            if (f.startsWith(HD_DIR)) {
                hdFiles.add(f);
            }
        }
        // The manifest's packs with the files this gateway has; everything unlisted goes to "rest"
        LinkedHashMap<String, List<String>> plan = new LinkedHashMap<>();
        Set<String> listed = new LinkedHashSet<>();
        int missing = 0;
        for (Map.Entry<String, List<String>> e : manifest.packs.entrySet()) {
            List<String> have = new ArrayList<>();
            for (String f : e.getValue()) {
                if (files.containsKey(f)) {
                    have.add(f);
                    listed.add(f);
                } else {
                    missing++;
                }
            }
            plan.put(e.getKey(), have);
        }
        List<String> extra = new ArrayList<>();
        for (String f : files.keySet()) {
            if (!listed.contains(f) && !f.startsWith(HD_DIR)) {
                extra.add(f);
            }
        }
        plan.computeIfAbsent("rest", k -> new ArrayList<>()).addAll(extra);
        logger.info("Half-Life: packing {} files into {} packs ({} listed files not in this data, {} unlisted files in the rest pack{})",
                files.size(), plan.size(), missing, extra.size(),
                hdFiles.isEmpty() ? "; no valve_hd, so no HD models" : "; " + hdFiles.size() + " HD model files in the hd pack");

        total = plan.size() + (hdFiles.isEmpty() ? 0 : 1);
        built.set(0);
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads));
        try {
            List<Future<Pack>> jobs = new ArrayList<>();
            LinkedHashMap<String, List<String>> all = new LinkedHashMap<>(plan);
            if (!hdFiles.isEmpty()) {
                all.put(HD, hdFiles);
            }
            for (Map.Entry<String, List<String>> e : all.entrySet()) {
                jobs.add(pool.submit(() -> {
                    Pack p = writePack(out, e.getKey(), e.getValue(), files);
                    built.incrementAndGet();
                    return p;
                }));
            }
            List<Pack> packs = new ArrayList<>();
            for (Future<Pack> j : jobs) {
                packs.add(j.get());
            }
            Pack hd = hdFiles.isEmpty() ? null : packs.remove(packs.size() - 1);
            writeFiles(out, plan);
            writeIndex(out, fingerprint, packs, hd, extra);
            if (hd != null) {
                packs.add(hd);
            }
            return packs;
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * files.json: each pack's files (paths inside the pack). A match's page reads it when the
     * match's server names files its packs so far don't have (patch 13), to fetch each out of the
     * pack holding it (NAME.pk3?entry=PATH) before it joins, rather than have the server send it.
     */
    private static void writeFiles(File out, Map<String, List<String>> plan) throws IOException {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, List<String>> e : plan.entrySet()) {
            List<String> inPack = new ArrayList<>();
            for (String f : e.getValue()) {
                inPack.add(f.substring(f.indexOf('/') + 1));
            }
            sb.append(first ? "" : ",").append(Json.string(e.getKey())).append(':').append(list(inPack));
            first = false;
        }
        sb.append('}');
        byte[] json = sb.toString().getBytes(StandardCharsets.UTF_8);
        // about 120 KB of names: sent gzipped (files.json.gz, as the packs with stored entries)
        File gz = new File(out, "files.json.gz"), gzTmp = new File(out, "files.json.gz.tmp");
        try (OutputStream gout = new GZIPOutputStream(Files.newOutputStream(gzTmp.toPath()))) {
            gout.write(json);
        }
        Files.move(gzTmp.toPath(), gz.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        Path tmp = new File(out, "files.json.tmp").toPath();
        Files.write(tmp, json);
        Files.move(tmp, new File(out, "files.json").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * One pack. Texture WADs are stored uncompressed: the engine opens them as archives and seeks
     * back and forth in them, and seeking backwards in a deflated entry decompresses it again from
     * the start (a late map took 20 s to load). A pack holding stored entries gets a gzipped copy
     * (NAME.pk3.gz) for the transfer.
     */
    private Pack writePack(File out, String name, List<String> list, Map<String, File> files) throws IOException {
        File target = new File(out, name + ".pk3");
        File tmp = new File(out, name + ".pk3.tmp");
        long raw = 0;
        boolean stored = false;
        try (OutputStream os = Files.newOutputStream(tmp.toPath()); ZipOutputStream zip = new ZipOutputStream(os)) {
            zip.setLevel(Deflater.BEST_COMPRESSION);   // built once per data version: core 6% smaller than level 6
            byte[] buf = new byte[1 << 16];
            for (String f : list) {
                File src = files.get(f);
                // inside a pack, paths are relative to the game folder (valve/), as the engine wants
                ZipEntry ze = new ZipEntry(f.substring(f.indexOf('/') + 1));
                ze.setTime(src.lastModified());
                if (f.endsWith(".wad")) {
                    CRC32 crc = new CRC32();
                    try (InputStream in = Files.newInputStream(src.toPath())) {
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            crc.update(buf, 0, n);
                        }
                    }
                    ze.setMethod(ZipEntry.STORED);
                    ze.setSize(src.length());
                    ze.setCompressedSize(src.length());
                    ze.setCrc(crc.getValue());
                    stored = true;
                }
                zip.putNextEntry(ze);
                try (InputStream in = Files.newInputStream(src.toPath())) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        zip.write(buf, 0, n);
                        raw += n;
                    }
                }
                zip.closeEntry();
            }
        }
        if (stored) {
            File gz = new File(out, name + ".pk3.gz"), gzTmp = new File(out, name + ".pk3.gz.tmp");
            try (InputStream in = Files.newInputStream(tmp.toPath());
                    OutputStream gout = new GZIPOutputStream(Files.newOutputStream(gzTmp.toPath()), 1 << 16)) {
                in.transferTo(gout);
            }
            Files.move(gzTmp.toPath(), gz.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return new Pack(name, list.size(), raw, target.length());
    }

    /**
     * index.json: the packs in download order with their sizes, the pack of each map (maps the
     * manifest doesn't know are in the rest pack) and the packs each map needs before it starts.
     * The play page waits for those; for a map without a list, for every pack but voices and music.
     * The hd pack, when there is one, is listed apart ("optional"): only a page set to HD fetches it.
     */
    private void writeIndex(File out, String fingerprint, List<Pack> packs, Pack hd, List<String> unlisted) throws IOException {
        TreeMap<String, String> maps = new TreeMap<>(manifest.maps);
        for (String f : unlisted) {
            if (f.startsWith("valve/maps/") && f.endsWith(".bsp") && f.indexOf('/', 11) < 0) {
                maps.putIfAbsent(f.substring(11, f.length() - 4), "rest");
            }
        }
        StringBuilder sb = new StringBuilder("{\"fingerprint\":").append(Json.string(fingerprint))
                .append(",\"source\":").append(Json.string(manifest.source))
                .append(",\"start\":").append(list(manifest.start))
                .append(",\"late\":").append(list(manifest.late))
                .append(",\"maps\":{");
        boolean first = true;
        for (Map.Entry<String, String> m : maps.entrySet()) {
            sb.append(first ? "" : ",").append(Json.string(m.getKey())).append(':').append(Json.string(m.getValue()));
            first = false;
        }
        sb.append("},\"needs\":").append(listMap(manifest.needs))
                .append(",\"saveNeeds\":").append(listMap(manifest.saveNeeds))
                .append(",\"packs\":[");
        first = true;
        for (Pack p : packs) {
            sb.append(first ? "" : ",").append(packJson(p));
            first = false;
        }
        sb.append("],\"optional\":[").append(hd == null ? "" : packJson(hd)).append("]}");
        Path tmp = new File(out, "index.json.tmp").toPath();
        Files.writeString(tmp, sb, StandardCharsets.UTF_8);
        Files.move(tmp, new File(out, "index.json").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** A pack in index.json (HalfLifeModule reads these back when the packs exist already). */
    private static String packJson(Pack p) {
        return "{\"name\":" + Json.string(p.name) + ",\"files\":" + p.files + ",\"raw\":" + p.raw + ",\"size\":" + p.size + "}";
    }

    private static String listMap(Map<String, List<String>> m) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, List<String>> e : m.entrySet()) {
            sb.append(first ? "" : ",").append(Json.string(e.getKey())).append(':').append(list(e.getValue()));
            first = false;
        }
        return sb.append('}').toString();
    }

    private static String list(List<String> items) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            sb.append(i > 0 ? "," : "").append(Json.string(items.get(i)));
        }
        return sb.append(']').toString();
    }

    /** A child folder in any case, or null. */
    static File findChild(File dir, String name) {
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (k.isDirectory() && k.getName().equalsIgnoreCase(name)) {
                    return k;
                }
            }
        }
        return null;
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        }
        return sb.toString();
    }
}
