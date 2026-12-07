package app.pausebreak;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Block adult sites (and gambling sites, if turned on) in the browsers Pause It can read.
 * The site lists are hashes made by tools/make_blocklists.py; keep the hash in step with it.
 */
final class Block {
    private Block() { }

    private static long[] adult, gamble;

    // whole words in a web address or search
    private static final Set<String> ADULT_WORDS = set("porn", "porno", "porns", "pornhub", "xxx", "xvideos", "xnxx", "xhamster",
            "hentai", "nsfw", "nudes", "onlyfans", "milf", "blowjob", "camgirl", "camgirls", "redtube", "youporn", "brazzers", "chaturbate");
    private static final String[] ADULT_IN_NAME = {"porn", "xxx", "hentai", "xvideo", "xnxx", "xhamster"};
    private static final Set<String> GAMBLE_WORDS = set("casino", "casinos", "sportsbook", "sportsbooks", "betting", "gambling", "roulette", "blackjack", "poker");
    private static final String[] GAMBLE_IN_NAME = {"casino", "sportsbook", "betting"};
    // a search for help is never blocked: "how to quit porn", "gambling addiction help"
    private static final Set<String> HELP_WORDS = set("addiction", "addicted", "addict", "recovery", "recover", "quit", "quitting", "stop", "stopping",
            "help", "therapy", "therapist", "anonymous", "sober", "sobriety", "block", "blocker", "blocking", "filter", "research", "study", "effects", "harm", "harms");

    private static Set<String> set(String... w) { return new HashSet<>(Arrays.asList(w)); }

    /** "adult", "gamble", or null when the page is fine. */
    static String hit(Context c, String bar, boolean a, boolean g) {
        if (!a && !g) return null;
        String host = GuardService.host(bar);
        if (host.isEmpty()) return null;
        if (host.matches(".*\\.(gov|edu|mil)(\\.[a-z]{2})?$")) return null;
        if (a && (inName(host, ADULT_IN_NAME) || listed(lists(c, true), host))) return "adult";
        if (g && (inName(host, GAMBLE_IN_NAME) || listed(lists(c, false), host))) return "gamble";
        // words anywhere in the address, like a search
        String text = bar.toLowerCase(Locale.ROOT);
        try { text = java.net.URLDecoder.decode(text.replace("+", " "), "UTF-8"); } catch (Exception ignored) { }
        boolean aw = false, gw = false, help = false;
        for (String w : text.split("[^a-z0-9]+")) {
            if (w.isEmpty()) continue;
            if (HELP_WORDS.contains(w)) help = true;
            if (a && ADULT_WORDS.contains(w)) aw = true;
            if (g && GAMBLE_WORDS.contains(w)) gw = true;
        }
        if (help) return null;
        if (aw) return "adult";
        if (gw) return "gamble";
        return null;
    }

    private static boolean inName(String host, String[] bits) {
        for (String b : bits) if (host.contains(b)) return true;
        return false;
    }

    /** The site or any site it's part of: m.example.com, example.com */
    private static boolean listed(long[] list, String host) {
        if (list == null || list.length == 0) return false;
        String h = host;
        while (h.indexOf('.') > 0) {
            if (Arrays.binarySearch(list, h40(h)) >= 0) return true;
            h = h.substring(h.indexOf('.') + 1);
        }
        return false;
    }

    private static synchronized long[] lists(Context c, boolean isAdult) {
        if (isAdult) { if (adult == null) adult = read(c, "blk/adult.bin"); return adult; }
        if (gamble == null) gamble = read(c, "blk/gamble.bin");
        return gamble;
    }

    private static long[] read(Context c, String name) {
        try (InputStream raw = c.getAssets().open(name);
             DataInputStream in = new DataInputStream(new BufferedInputStream(raw, 1 << 16))) {
            byte[] magic = new byte[3];
            in.readFully(magic);
            if (magic[0] != 'P' || magic[1] != 'B' || magic[2] != '1') return new long[0];
            int n = in.readInt();
            long[] out = new long[n];
            long v = 0;
            for (int i = 0; i < n; i++) {
                long g = 0;
                int shift = 0, b;
                do {
                    b = in.readUnsignedByte();
                    g |= (long) (b & 0x7F) << shift;
                    shift += 7;
                } while ((b & 0x80) != 0);
                v += g;
                out[i] = v;
            }
            return out;
        } catch (Exception e) {
            return new long[0];
        }
    }

    /** FNV-1a 64, top 40 bits. */
    static long h40(String d) {
        long x = 0xcbf29ce484222325L;
        for (byte b : d.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            x ^= (b & 0xFF);
            x *= 0x100000001b3L;
        }
        return x >>> 24;
    }

    /** Let go of the lists when both blocks are off, so they don't take memory. */
    static synchronized void drop() { adult = null; gamble = null; }
}
