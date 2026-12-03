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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.Comparator;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Who a game's saves and settings belong to: a signed-in player, or an anonymous game.
 * <p>
 * <b>Signed in:</b> a name and a password, kept on the gateway as nothing but a folder. The
 * player's id is derived from both (a slow salted hash: PBKDF2 with a key of the gateway's own),
 * so the same name and password find the same player from any browser and the password is never
 * stored; the id is the browser's sign-in (cookie), and the folder, players/FOLDER/, is named by a
 * hash of the id, so a folder's name (in a listing, a backup or the log) signs nobody in. Two
 * players may share a name: with different passwords they are different players. Each folder holds
 * the player's saves and settings and {@value #INFO}: the name as first typed, and when the player
 * was created and last played. A player who hasn't played for the admin's number of days loses
 * their saves ({@link #sweep}); the folder and the sign-in stay.
 * <p>
 * <b>Anonymous:</b> each game the start page starts gets an id and a folder of its own,
 * games/GAME/, with the browser that started it ({@value #OWNER}, whose time is the game's last
 * heartbeat). The game's saves and settings live there until it ends: a quit from the game's menu,
 * a new game in that browser, {@link #ANON_IDLE_MS} without a heartbeat, or the module's restart.
 */
final class Players {

    private static final Logger logger = LoggerFactory.getLogger("HalfLife.Players");

    /** The browser's sign-in: the player's id. */
    static final String COOKIE = "hlsignin";
    static final Pattern ID = Pattern.compile("[a-f0-9]{32}");
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9 _.-]{1,15}");
    static final int MIN_PASSWORD = 6;
    static final String INFO = "player.properties", OWNER = "owner";
    /** An anonymous game whose page has been quiet this long has ended (its tab closed). */
    static final long ANON_IDLE_MS = 10 * 60_000L;
    private static final long DAY_MS = 24L * 60 * 60 * 1000;

    /** A signed-in player's folder and what {@value #INFO} says. */
    static final class Info {
        /** The sign-in id; null for a folder read without it (the sweep) */
        final String id;
        final String folder;
        final Path dir;
        String name;
        long created, lastPlayed;
        /** When the saves were last deleted for want of play, and after how many days; 0: never */
        long savesDeleted;
        int savesDeletedDays;

        Info(String id, String folder, Path dir) {
            this.id = id;
            this.folder = folder;
            this.dir = dir;
        }
    }

    private final Path root, games;
    private final AccessControl access;

    Players(Path root, Path games, AccessControl access) throws IOException {
        this.root = root;
        this.games = games;
        this.access = access;
        Files.createDirectories(root);
        Files.createDirectories(games);
    }

    /** Null if the name will do, else why not. */
    static String checkName(String name) {
        return name == null || name.trim().isEmpty() || !NAME.matcher(name.trim()).matches()
                ? "A name is 1 to 15 letters, digits, spaces, dots, dashes or underscores." : null;
    }

    /** Null if the password will do, else why not. */
    static String checkPassword(String pw) {
        if (pw == null || pw.length() < MIN_PASSWORD) {
            return "The password must be at least " + MIN_PASSWORD + " characters.";
        }
        return pw.length() > AccessControl.MAX_PASSWORD_LENGTH ? "The password is too long." : null;
    }

    /**
     * The player's id: PBKDF2 of the password, salted with the gateway's key and the name (case
     * and repeated spaces ignored), 32 hex digits. Slow on purpose (about half a second); may throw
     * AccessControl.Busy.
     */
    String id(String name, String password) {
        String n = name.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        byte[] key = access.playersKey();
        byte[] nb = n.getBytes(StandardCharsets.UTF_8);
        byte[] salt = new byte[key.length + 1 + nb.length];
        System.arraycopy(key, 0, salt, 0, key.length);
        System.arraycopy(nb, 0, salt, key.length + 1, nb.length);
        return hex(access.derivePlayer(password, salt), 16);
    }

    /** The folder of the player with this id: a hash of the id (32 hex digits). */
    static String folderOf(String id) {
        try {
            return hex(java.security.MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.US_ASCII)), 16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static String hex(byte[] b, int n) {
        StringBuilder sb = new StringBuilder(2 * n);
        for (int i = 0; i < n; i++) {
            sb.append(String.format("%02x", b[i]));
        }
        return sb.toString();
    }

    /** The player with this id (a sign-in cookie's), or null. */
    synchronized Info find(String id) {
        if (id == null || !ID.matcher(id).matches()) {
            return null;
        }
        return read(id, folderOf(id));
    }

    private Info read(String id, String folder) {
        if (!ID.matcher(folder).matches()) {
            return null;
        }
        Path dir = root.resolve(folder);
        Path f = dir.resolve(INFO);
        if (!Files.isRegularFile(f)) {
            return null;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(in);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
        Info i = new Info(id, folder, dir);
        i.name = p.getProperty("name", "Player");
        i.created = parseLong(p.getProperty("created"));
        i.lastPlayed = parseLong(p.getProperty("lastPlayed"));
        if (i.lastPlayed <= 0) {
            // missing or damaged: when the file was last written, not "never" (the sweep would
            // delete the saves)
            try {
                i.lastPlayed = Files.getLastModifiedTime(f).toMillis();
            } catch (IOException e) {
                i.lastPlayed = System.currentTimeMillis();
            }
        }
        i.savesDeleted = parseLong(p.getProperty("savesDeleted"));
        i.savesDeletedDays = (int) parseLong(p.getProperty("savesDeletedDays"));
        return i;
    }

    /** A new player's folder (the caller has checked there is none). */
    synchronized Info create(String id, String name) throws IOException {
        String folder = folderOf(id);
        Info i = new Info(id, folder, root.resolve(folder));
        Files.createDirectories(i.dir);
        i.name = name.trim().replaceAll("\\s+", " ");
        i.created = System.currentTimeMillis();
        i.lastPlayed = i.created;
        write(i);
        logger.info("Half-Life: new player {} (folder {})", i.name, folder);
        return i;
    }

    /** The player is playing now: their saves' days start again (at most once a minute). */
    synchronized void touch(Info i) {
        Info now = read(i.id, i.folder);
        if (now != null && System.currentTimeMillis() - now.lastPlayed > 60_000) {
            now.lastPlayed = System.currentTimeMillis();
            try {
                write(now);
            } catch (IOException e) {
                logger.warn("Half-Life: could not update player folder {}: {}", i.folder, e.getMessage());
            }
        }
    }

    /** How many saves a folder holds. */
    static int saveCount(Path dir) {
        Path save = dir.resolve("save");
        if (!Files.isDirectory(save)) {
            return 0;
        }
        try (Stream<Path> s = Files.list(save)) {
            return (int) s.filter(p -> p.getFileName().toString().endsWith(".sav")).count();
        } catch (IOException | java.io.UncheckedIOException e) {
            return 0;
        }
    }

    /**
     * Deletes the saves of players who haven't played for {@code days} (0: kept forever), keeping
     * their folders and settings.
     */
    void sweep(int days) {
        if (days <= 0) {
            return;
        }
        long now = System.currentTimeMillis();
        try (Stream<Path> dirs = Files.list(root)) {
            for (Path dir : (Iterable<Path>) dirs::iterator) {
                Info i;
                synchronized (this) {
                    i = read(null, dir.getFileName().toString());
                }
                if (i != null && now - i.lastPlayed > days * DAY_MS && saveCount(i.dir) > 0) {
                    deleteSaves(i.folder, days);
                }
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            // no players yet, or a folder removed meanwhile: the next sweep
        }
    }

    private synchronized void deleteSaves(String folder, int days) {
        Info i = read(null, folder);
        if (i == null || System.currentTimeMillis() - i.lastPlayed <= days * DAY_MS) {
            return;   // played meanwhile
        }
        try {
            deleteTree(i.dir.resolve("save"));
            i.savesDeleted = System.currentTimeMillis();
            i.savesDeletedDays = days;
            write(i);
            logger.info("Half-Life: deleted the saves of player {} (folder {}): {} days without play", i.name, folder, days);
        } catch (IOException e) {
            logger.warn("Half-Life: could not delete the saves in player folder {}: {}", folder, e.getMessage());
        }
    }

    /**
     * Folders under players/ that aren't a signed-in player's (no {@value #INFO}: from before
     * sign-ins, or copied in by hand): moved aside to {@code aside} at the module's start, as nobody
     * can sign into them. Nothing is deleted: the admin decides.
     */
    int moveUnsignedFolders(Path aside) {
        int n = 0;
        java.util.List<Path> found = new java.util.ArrayList<>();
        try (Stream<Path> dirs = Files.list(root)) {
            dirs.filter(d -> Files.isDirectory(d) && !Files.isRegularFile(d.resolve(INFO))).forEach(found::add);
        } catch (IOException | java.io.UncheckedIOException e) {
            logger.warn("Half-Life: could not list the player folders: {}", e.getMessage());
        }
        for (Path dir : found) {
            try {
                Files.createDirectories(aside);
                Path to = aside.resolve(dir.getFileName().toString());
                if (Files.exists(to)) {
                    to = aside.resolve(dir.getFileName() + "-" + System.currentTimeMillis());
                }
                Files.move(dir, to);
                n++;
            } catch (IOException e) {
                logger.warn("Half-Life: could not move the folder {} aside: {}", dir.getFileName(), e.getMessage());
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- anonymous games

    /** A game id as the start page makes them. */
    static boolean isGameId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    /**
     * An anonymous game's folder, for this browser, its time refreshed (the game is in use); made
     * when missing if {@code create} (a new game ends this browser's other games: one game tab).
     * Null when the game belongs to another browser, or is missing and not to be made.
     */
    synchronized Path game(String game, String browser, boolean create) throws IOException {
        if (!isGameId(game) || browser == null) {
            return null;
        }
        Path dir = games.resolve(game);
        Path owner = dir.resolve(OWNER);
        if (Files.isRegularFile(owner)) {
            String who = Files.readString(owner, StandardCharsets.US_ASCII).trim();
            if (!who.equals(browser)) {
                return null;
            }
            Files.setLastModifiedTime(owner, FileTime.fromMillis(System.currentTimeMillis()));
            return dir;
        }
        if (!create) {
            return null;
        }
        endGamesOf(browser);   // a new game replaces this browser's others
        Files.createDirectories(dir);
        Files.writeString(owner, browser, StandardCharsets.US_ASCII);
        return dir;
    }

    /** Anonymous games running. */
    synchronized int gameCount() {
        return gameDirs().size();
    }

    /** The anonymous game is running (any browser's). */
    synchronized boolean gameExists(String game) {
        return isGameId(game) && Files.isRegularFile(games.resolve(game).resolve(OWNER));
    }

    /** This browser's running anonymous game's folder (the newest), or null. */
    synchronized Path gameOf(String browser) {
        Path found = null;
        long newest = 0;
        for (Path dir : gameDirs()) {
            try {
                Path owner = dir.resolve(OWNER);
                if (Files.isRegularFile(owner) && browser != null
                        && Files.readString(owner, StandardCharsets.US_ASCII).trim().equals(browser)) {
                    long t = Files.getLastModifiedTime(owner).toMillis();
                    if (t >= newest) {
                        newest = t;
                        found = dir;
                    }
                }
            } catch (IOException | java.io.UncheckedIOException e) {
                // ended meanwhile
            }
        }
        return found;
    }

    /** Ends an anonymous game (its saves go): a quit from its menu. True if it was this browser's. */
    synchronized boolean endGame(String game, String browser) throws IOException {
        if (!isGameId(game) || browser == null) {
            return false;
        }
        Path dir = games.resolve(game);
        Path owner = dir.resolve(OWNER);
        if (!Files.isRegularFile(owner) || !Files.readString(owner, StandardCharsets.US_ASCII).trim().equals(browser)) {
            return false;
        }
        deleteTree(dir);
        return true;
    }

    private void endGamesOf(String browser) {
        for (Path dir : gameDirs()) {
            try {
                Path owner = dir.resolve(OWNER);
                if (Files.isRegularFile(owner) && Files.readString(owner, StandardCharsets.US_ASCII).trim().equals(browser)) {
                    deleteTree(dir);
                }
            } catch (IOException | java.io.UncheckedIOException e) {
                logger.warn("Half-Life: could not end game {}: {}", dir.getFileName(), e.getMessage());
            }
        }
    }

    /** The anonymous games' folders (a snapshot: one that can't be read or removed doesn't stop the rest). */
    private java.util.List<Path> gameDirs() {
        try (Stream<Path> dirs = Files.list(games)) {
            return dirs.collect(java.util.stream.Collectors.toList());
        } catch (IOException | java.io.UncheckedIOException e) {
            return java.util.List.of();
        }
    }

    /** Ends the anonymous games whose pages have been quiet this long ({@link #ANON_IDLE_MS}); all at start (-1). */
    synchronized int endIdleGames(long idleMs) {
        long now = System.currentTimeMillis();
        int n = 0;
        for (Path dir : gameDirs()) {
            try {
                Path owner = dir.resolve(OWNER);
                long t = Files.isRegularFile(owner) ? Files.getLastModifiedTime(owner).toMillis() : 0;
                if (now - t > idleMs) {
                    deleteTree(dir);
                    n++;
                }
            } catch (IOException | java.io.UncheckedIOException e) {
                logger.warn("Half-Life: could not end idle game {}: {}", dir.getFileName(), e.getMessage());
            }
        }
        return n;
    }

    /**
     * Copies an anonymous game's saves and settings into a new player's folder (the player kept
     * them). Returns the number of saves.
     */
    static int copySaves(Path game, Path player) throws IOException {
        int n = 0;
        try (Stream<Path> s = Files.walk(game)) {
            for (Path f : (Iterable<Path>) s::iterator) {
                String name = f.getFileName().toString();
                Path rel = game.relativize(f);
                if (!Files.isRegularFile(f) || name.endsWith(".part") || rel.toString().equals(OWNER)) {
                    continue;
                }
                Path to = player.resolve(rel.toString());
                Files.createDirectories(to.getParent());
                Files.copy(f, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                n += name.endsWith(".sav") ? 1 : 0;
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- files

    private void write(Info i) throws IOException {
        Properties p = new Properties();
        p.setProperty("name", i.name);
        p.setProperty("created", Long.toString(i.created));
        p.setProperty("lastPlayed", Long.toString(i.lastPlayed));
        if (i.savesDeleted > 0) {
            p.setProperty("savesDeleted", Long.toString(i.savesDeleted));
            p.setProperty("savesDeletedDays", Integer.toString(i.savesDeletedDays));
        }
        Path f = i.dir.resolve(INFO);
        Path tmp = i.dir.resolve(INFO + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp)) {
            p.store(out, "Ignition Half-Life player (the folder is named by a hash of the player's id)");
        }
        Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static void deleteTree(Path p) throws IOException {
        if (!Files.exists(p)) {
            return;
        }
        try (Stream<Path> s = Files.walk(p)) {
            for (Path x : (Iterable<Path>) s.sorted(Comparator.reverseOrder())::iterator) {
                Files.deleteIfExists(x);
            }
        }
    }

    private static long parseLong(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
