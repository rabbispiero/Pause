package app.pausebreak;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.HashMap;
import java.util.Map;

/** Settings saved by the screens, read by the service. */
final class Store {
    private static final String P = "pause";
    private static JSONObject cached;
    private static String cachedRaw;
    private static boolean cachedPlus;

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(P, Context.MODE_PRIVATE);
    }

    /**
     * Notes and numbers: Ask why answers, counts and time per app. Android's Google backup takes this
     * file too (see res/xml/backup_rules.xml and data_rules.xml), so a new phone gets them back.
     */
    private static final String L = "pause_local";
    private static volatile boolean moved;

    static SharedPreferences local(Context c) {
        SharedPreferences l = c.getApplicationContext().getSharedPreferences(L, Context.MODE_PRIVATE);
        if (!moved) migrate(c, l);
        return l;
    }

    /** Keys with time and opens per app: these live only in the local file. */
    private static boolean localKey(String k) {
        return k.startsWith("spent:") || k.startsWith("hour:") || k.startsWith("dh:") || k.startsWith("ot:") || k.startsWith("pt:");
    }

    /** Once: move numbers that older versions kept in pause.xml over to the local file. */
    private static synchronized void migrate(Context c, SharedPreferences l) {
        if (moved) return;
        if (!l.getBoolean("moved", false)) {
            SharedPreferences p = prefs(c);
            SharedPreferences.Editor le = l.edit(), pe = p.edit();
            for (Map.Entry<String, ?> en : p.getAll().entrySet()) {
                String k = en.getKey();
                Object v = en.getValue();
                if (!localKey(k)) continue;
                if (v instanceof Long) le.putLong(k, (Long) v);
                else if (v instanceof String) le.putString(k, (String) v);
                pe.remove(k);
            }
            String st = p.getString("state", null);
            if (st != null) {
                if (!l.contains("state")) le.putString("state", st);
                pe.putString("state", forBackup(st));
            }
            le.putBoolean("moved", true);
            le.commit();
            pe.commit();
        }
        moved = true;
    }

    /** The settings without Ask why notes, counts and time per app, for Android's Google backup. */
    static String forBackup(String json) {
        try {
            JSONObject s = new JSONObject(json);
            for (String k : new String[]{"whys", "hist", "total", "log", "opens", "base"}) s.remove(k);
            JSONObject sm = s.optJSONObject("smart");
            if (sm != null) {
                sm = new JSONObject(sm.toString());
                sm.remove("gd");
                s.put("smart", sm);
            }
            return s.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /** Everything the screens saved, notes and numbers too. */
    static String rawState(Context c) {
        String raw = local(c).getString("state", null);
        return raw != null ? raw : prefs(c).getString("state", "{}");
    }

    static synchronized void saveState(Context c, String json) {
        Plus.ensure(c); // before the first save: a phone that already has settings is from before Plus
        local(c).edit().putString("state", json).apply();
        SharedPreferences.Editor e = prefs(c).edit().putString("state", forBackup(json));
        try {
            JSONObject s = new JSONObject(json);
            JSONObject b = s.optJSONObject("block");
            if (b != null && b.optLong("until") > System.currentTimeMillis()) {
                // a block cancels any time already let in
                for (String k : prefs(c).getAll().keySet()) if (k.startsWith("allow:")) e.remove(k);
            }
        } catch (Exception ignored) { }
        e.apply();
        NoteService.refresh();
        Quick.refresh(c);
    }

    /** The settings the service works from. Without Plus, its parts are left out here; rawState keeps them all. */
    static synchronized JSONObject state(Context c) {
        String raw = rawState(c);
        boolean plus = Plus.on(c);
        if (!raw.equals(cachedRaw) || plus != cachedPlus) {
            try { cached = new JSONObject(raw); } catch (Exception ex) { cached = new JSONObject(); }
            if (!plus) Plus.trim(cached);
            cachedRaw = raw;
            cachedPlus = plus;
        }
        return cached;
    }

    /** Block adult sites is on (turning it off waits an hour: until then it stays on). */
    static boolean blockAdult(Context c) { return blockOn(c, "a", "aOff"); }

    /** Block gambling sites is on. */
    static boolean blockGamble(Context c) { return blockOn(c, "g", "gOff"); }

    private static boolean blockOn(Context c, String k, String off) {
        JSONObject b = state(c).optJSONObject("blk");
        if (b == null || !b.optBoolean(k)) return false;
        long t = b.optLong(off, 0);
        return t <= 0 || System.currentTimeMillis() < t;
    }

    static String slug(String n) {
        return n.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
    }

    /** package name -> slug, for every app on the pause list */
    static Map<String, String> guardedApps(Context c) {
        Map<String, String> out = new HashMap<>();
        JSONObject s = state(c);
        JSONArray apps = s.optJSONArray("apps");
        JSONObject pkgs = s.optJSONObject("pkgs");
        if (apps != null && pkgs != null) for (int i = 0; i < apps.length(); i++) {
            String sl = slug(apps.optString(i));
            String pkg = pkgs.optString(sl, "");
            if (!pkg.isEmpty()) out.put(pkg, sl);
        }
        // apps closed by a running mode, even ones that aren't on the pause list
        for (JSONObject r : runs(c)) {
            JSONArray ra = r.optJSONArray("apps");
            if (ra == null) continue;
            for (int i = 0; i < ra.length(); i++) {
                JSONObject a = ra.optJSONObject(i);
                if (a == null) continue;
                String pkg = a.optString("p", "");
                if (!pkg.isEmpty() && !out.containsKey(pkg)) out.put(pkg, slug(a.optString("n")));
            }
        }
        return out;
    }

    /** Modes running now (each has its own apps and end time). */
    static java.util.List<JSONObject> runs(Context c) {
        java.util.List<JSONObject> out = new java.util.ArrayList<>();
        JSONArray rs = state(c).optJSONArray("runs");
        long now = System.currentTimeMillis();
        if (rs != null) for (int i = 0; i < rs.length(); i++) {
            JSONObject r = rs.optJSONObject(i);
            if (r != null && r.optLong("until") > now) out.add(r);
        }
        // modes on a schedule turn on by itself inside their times (unless you started or ended one yourself this time)
        JSONArray ms = state(c).optJSONArray("modes");
        if (ms != null) {
            Calendar d = Calendar.getInstance();
            for (int i = 0; i < ms.length(); i++) {
                JSONObject m = ms.optJSONObject(i);
                JSONObject w = m == null ? null : m.optJSONObject("sched");
                if (w == null || !w.optBoolean("on", false) || !inWindow(w, d)) continue;
                String id = m.optString("id");
                boolean mine = false;
                for (JSONObject r : out) if (id.equals(r.optString("id"))) mine = true;
                if (mine) continue;
                long u = windowEnd(w, d);
                if (m.optLong("skipUntil", 0) >= u) continue;
                try {
                    out.add(new JSONObject().put("id", id).put("name", m.optString("name"))
                            .put("apps", m.optJSONArray("apps") == null ? new JSONArray() : m.optJSONArray("apps"))
                            .put("sites", m.optJSONArray("sites") == null ? new JSONArray() : m.optJSONArray("sites"))
                            .put("until", u));
                } catch (Exception ignored) { }
            }
        }
        // a mode with "When time together runs out": once its apps together use up the time today, it's on until midnight
        if (ms != null) {
            Calendar mid = Calendar.getInstance();
            mid.set(Calendar.HOUR_OF_DAY, 0); mid.set(Calendar.MINUTE, 0); mid.set(Calendar.SECOND, 0); mid.set(Calendar.MILLISECOND, 0);
            mid.add(Calendar.DAY_OF_MONTH, 1);
            long u = mid.getTimeInMillis();
            for (int i = 0; i < ms.length(); i++) {
                JSONObject m = ms.optJSONObject(i);
                JSONObject b = m == null ? null : m.optJSONObject("budget");
                if (b == null || !b.optBoolean("on", false)) continue;
                String id = m.optString("id");
                boolean have = false;
                for (JSONObject r : out) if (id.equals(r.optString("id"))) have = true;
                if (have || m.optLong("skipUntil", 0) >= u) continue;
                long lim = b.optLong("mins", 60) * 60000L;
                if (lim <= 0 || budgetUsed(c, m) < lim) continue;
                try {
                    out.add(new JSONObject().put("id", id).put("name", m.optString("name"))
                            .put("apps", m.optJSONArray("apps") == null ? new JSONArray() : m.optJSONArray("apps"))
                            .put("sites", m.optJSONArray("sites") == null ? new JSONArray() : m.optJSONArray("sites"))
                            .put("until", u).put("budget", true));
                } catch (Exception ignored) { }
            }
        }
        // a mode you started when you opened one of its apps: on while you're in that app, and a while after you leave
        JSONObject o = openRun(c);
        if (o != null) {
            boolean dup = false;
            for (JSONObject r : out) if (o.optString("id").equals(r.optString("id"))) dup = true;
            if (!dup) out.add(o);
        }
        return out;
    }

    /** Time today in all of a mode's apps together (each app counted once). */
    static long budgetUsed(Context c, JSONObject m) {
        JSONArray as = m.optJSONArray("apps");
        if (as == null) return 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        long used = 0;
        for (int k = 0; k < as.length(); k++) {
            JSONObject a = as.optJSONObject(k);
            String p = a == null ? "" : a.optString("p", "");
            if (p.isEmpty() || p.startsWith("web:") || !seen.add(p)) continue;
            used += spentMs(c, p);
        }
        return used;
    }

    /** How long a mode started from an app stays on after you leave that app. Keep in step with OPEN_AFTER in index.html. */
    static final long OPEN_AFTER = 30000L;

    /** The mode you started by opening one of its apps, with its end time worked out; null if none is on. */
    static synchronized JSONObject openRun(Context c) {
        String raw = prefs(c).getString("openRun", "");
        if (raw.isEmpty()) return null;
        try {
            JSONObject o = new JSONObject(raw);
            long now = System.currentTimeMillis(), left = o.optLong("left", 0);
            long until = left > 0 ? left + OPEN_AFTER : now + OPEN_AFTER;
            if (now >= until) { prefs(c).edit().remove("openRun").apply(); return null; }
            o.put("until", until);
            o.put("open", true);
            return o;
        } catch (Exception e) {
            return null;
        }
    }

    /** Start a mode because you opened one of its apps (you tapped Start). */
    static synchronized void startOpenRun(Context c, JSONObject m, String pkg, String appName) {
        try {
            JSONObject o = new JSONObject()
                    .put("id", m.optString("id")).put("name", m.optString("name"))
                    .put("apps", m.optJSONArray("apps") == null ? new JSONArray() : m.optJSONArray("apps"))
                    .put("sites", m.optJSONArray("sites") == null ? new JSONArray() : m.optJSONArray("sites"))
                    .put("strict", m.optBoolean("strict", true))
                    .put("from", System.currentTimeMillis())
                    .put("app", pkg).put("appName", appName).put("left", 0);
            prefs(c).edit().putString("openRun", o.toString()).apply();
        } catch (Exception ignored) { }
        NoteService.refresh();
    }

    /** Another app came to the front: the mode keeps going a short while, then ends. Back in its app, it goes on. */
    static synchronized void openRunFront(Context c, String pkg) {
        String raw = prefs(c).getString("openRun", "");
        if (raw.isEmpty() || openRun(c) == null) return;
        try {
            JSONObject o = new JSONObject(raw);
            boolean back = pkg.equals(o.optString("app"));
            long left = o.optLong("left", 0);
            if (back && left > 0) o.put("left", 0);
            else if (!back && left == 0) o.put("left", System.currentTimeMillis());
            else return;
            prefs(c).edit().putString("openRun", o.toString()).apply();
        } catch (Exception ignored) { }
    }

    static synchronized void endOpenRun(Context c) {
        prefs(c).edit().remove("openRun").apply();
        NoteService.refresh();
    }

    /** A saved mode that asks to start when this app opens, or null. */
    static JSONObject openTrigger(Context c, String pkg) {
        JSONArray ms = state(c).optJSONArray("modes");
        if (ms == null) return null;
        for (int i = 0; i < ms.length(); i++) {
            JSONObject m = ms.optJSONObject(i);
            JSONObject w = m == null ? null : m.optJSONObject("open");
            JSONArray as = w == null || !w.optBoolean("on", false) ? null : w.optJSONArray("apps");
            if (as == null) continue;
            for (int k = 0; k < as.length(); k++) {
                JSONObject a = as.optJSONObject(k);
                if (a != null && pkg.equals(a.optString("p"))) {
                    try { m = new JSONObject(m.toString()).put("appName", a.optString("n")); } catch (Exception ignored) { }
                    return m;
                }
            }
        }
        return null;
    }

    /** When a time window that's on now ends (today, or tomorrow if it runs past midnight). */
    static long windowEnd(JSONObject w, Calendar d) {
        int t = mins(w.optString("to"));
        Calendar e = (Calendar) d.clone();
        e.set(Calendar.HOUR_OF_DAY, t / 60); e.set(Calendar.MINUTE, t % 60);
        e.set(Calendar.SECOND, 0); e.set(Calendar.MILLISECOND, 0);
        if (e.getTimeInMillis() <= d.getTimeInMillis()) e.add(Calendar.DAY_OF_MONTH, 1);
        return e.getTimeInMillis();
    }

    /** A running mode closes this app. */
    static boolean inRun(Context c, String sl) {
        for (JSONObject r : runs(c)) {
            JSONArray ra = r.optJSONArray("apps");
            if (ra == null) continue;
            for (int i = 0; i < ra.length(); i++) {
                JSONObject a = ra.optJSONObject(i);
                if (a != null && slug(a.optString("n")).equals(sl)) return true;
            }
        }
        return false;
    }

    /** Websites closed by a running mode. */
    static java.util.List<String> runSites(Context c) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (JSONObject r : runs(c)) {
            JSONArray rs = r.optJSONArray("sites");
            if (rs == null) continue;
            for (int i = 0; i < rs.length(); i++) {
                String h = rs.optString(i, "");
                if (!h.isEmpty() && !out.contains(h)) out.add(h);
            }
        }
        return out;
    }

    /** A running mode closes this website (or the site it belongs to). */
    static boolean inRunSite(Context c, String host) {
        for (String s : runSites(c)) if (host.equals(s) || host.endsWith("." + s)) return true;
        return false;
    }

    /** The package of an app in a running mode, or "". */
    private static String runPkg(Context c, String sl) {
        for (JSONObject r : runs(c)) {
            JSONArray ra = r.optJSONArray("apps");
            if (ra == null) continue;
            for (int i = 0; i < ra.length(); i++) {
                JSONObject a = ra.optJSONObject(i);
                if (a != null && slug(a.optString("n")).equals(sl)) return a.optString("p", "");
            }
        }
        return "";
    }

    /** The website of a well-known app, so it can close when the app is closed. Keep in step with SITE_OF in index.html. */
    static final Map<String, String[]> SITE_OF = new HashMap<>();
    static {
        SITE_OF.put("com.amazon.mShop.android.shopping", new String[]{"amazon.com"});
        SITE_OF.put("com.instagram.android", new String[]{"instagram.com"});
        SITE_OF.put("com.facebook.katana", new String[]{"facebook.com"});
        SITE_OF.put("com.google.android.youtube", new String[]{"youtube.com"});
        SITE_OF.put("com.zhiliaoapp.musically", new String[]{"tiktok.com"});
        SITE_OF.put("com.ss.android.ugc.trill", new String[]{"tiktok.com"});
        SITE_OF.put("com.twitter.android", new String[]{"x.com", "twitter.com"});
        SITE_OF.put("com.reddit.frontpage", new String[]{"reddit.com"});
        SITE_OF.put("com.snapchat.android", new String[]{"snapchat.com"});
        SITE_OF.put("com.pinterest", new String[]{"pinterest.com"});
        SITE_OF.put("com.linkedin.android", new String[]{"linkedin.com"});
        SITE_OF.put("com.netflix.mediaclient", new String[]{"netflix.com"});
        SITE_OF.put("com.ebay.mobile", new String[]{"ebay.com"});
        SITE_OF.put("com.walmart.android", new String[]{"walmart.com"});
        SITE_OF.put("com.einnovation.temu", new String[]{"temu.com"});
        SITE_OF.put("com.zzkko", new String[]{"shein.com"});
        SITE_OF.put("tv.twitch.android.app", new String[]{"twitch.tv"});
        SITE_OF.put("com.discord", new String[]{"discord.com"});
    }

    /** Website host -> slug of the paused app it belongs to, unless that app's "close the website too" is off. */
    static Map<String, String> linkedSites(Context c) {
        Map<String, String> out = new HashMap<>();
        JSONObject per = state(c).optJSONObject("per");
        for (Map.Entry<String, String> e : guardedApps(c).entrySet()) {
            String[] hs = SITE_OF.get(e.getKey());
            if (hs == null) continue;
            JSONObject p = per == null ? null : per.optJSONObject("app:" + e.getValue());
            if (p != null && p.optBoolean("siteOff", false)) continue;
            for (String h : hs) out.put(h, e.getValue());
        }
        return out;
    }

    static String[] sites(Context c) {
        JSONArray a = state(c).optJSONArray("sites");
        if (a == null) return new String[0];
        String[] out = new String[a.length()];
        for (int i = 0; i < a.length(); i++) out[i] = a.optString(i);
        return out;
    }

    static String pkgFor(Context c, String slug) {
        JSONObject pkgs = state(c).optJSONObject("pkgs");
        String p = pkgs == null ? "" : pkgs.optString(slug, "");
        if (p.isEmpty()) p = runPkg(c, slug);
        if (p.isEmpty()) for (String x : firstApps(c)) if (slug(x).equals(slug)) return x;
        return p;
    }

    static void allow(Context c, String key, long until) {
        prefs(c).edit().putLong("allow:" + key, until).apply();
    }

    static long allowed(Context c, String key) {
        return prefs(c).getLong("allow:" + key, 0);
    }

    static String day() {
        Calendar d = Calendar.getInstance();
        return d.get(Calendar.YEAR) + "-" + (d.get(Calendar.MONTH) + 1) + "-" + d.get(Calendar.DAY_OF_MONTH);
    }

    static void addSpent(Context c, String pkg, long ms) {
        if (ms <= 0 || ms > 6 * 3600_000L) return;
        String k = "spent:" + day() + ":" + pkg;
        SharedPreferences p = local(c);
        SharedPreferences.Editor e = p.edit().putLong(k, p.getLong(k, 0) + ms);
        // keep about two weeks, for "Your week"
        java.util.Set<String> keep = new java.util.HashSet<>();
        Calendar d = Calendar.getInstance();
        for (int i = 0; i < 16; i++) {
            keep.add(d.get(Calendar.YEAR) + "-" + (d.get(Calendar.MONTH) + 1) + "-" + d.get(Calendar.DAY_OF_MONTH));
            d.add(Calendar.DAY_OF_MONTH, -1);
        }
        for (String old : p.getAll().keySet()) {
            if (!old.startsWith("spent:")) continue;
            int j = old.indexOf(':', 6);
            if (j < 0 || !keep.contains(old.substring(6, j))) e.remove(old);
        }
        e.apply();
    }

    /** Time per app per day, as {"Y-M-D":{"pkg":ms}}. */
    static String week(Context c) {
        JSONObject out = new JSONObject();
        try {
            for (Map.Entry<String, ?> en : local(c).getAll().entrySet()) {
                String k = en.getKey();
                if (!k.startsWith("spent:") || !(en.getValue() instanceof Long)) continue;
                int j = k.indexOf(':', 6);
                if (j < 0) continue;
                String dk = k.substring(6, j), pkg = k.substring(j + 1);
                JSONObject day = out.optJSONObject(dk);
                if (day == null) { day = new JSONObject(); out.put(dk, day); }
                day.put(pkg, (Long) en.getValue());
            }
        } catch (Exception ignored) { }
        return out.toString();
    }

    /** The name you see for an app, from its short name. */
    static String appName(Context c, String sl) {
        JSONArray apps = state(c).optJSONArray("apps");
        if (apps != null) for (int i = 0; i < apps.length(); i++) if (slug(apps.optString(i)).equals(sl)) return apps.optString(i);
        for (JSONObject r : runs(c)) {
            JSONArray ra = r.optJSONArray("apps");
            if (ra != null) for (int i = 0; i < ra.length(); i++) {
                JSONObject a = ra.optJSONObject(i);
                if (a != null && slug(a.optString("n")).equals(sl)) return a.optString("n");
            }
        }
        return sl.isEmpty() ? sl : Character.toUpperCase(sl.charAt(0)) + sl.substring(1);
    }

    /** Minutes in a row before the long-stay note. 0 is off. */
    static int nudge(Context c) {
        return Math.max(0, state(c).optInt("nudge", 20));
    }

    static long spentMs(Context c, String pkg) {
        return local(c).getLong("spent:" + day() + ":" + pkg, 0);
    }

    /** Start of the hour that time t falls in. */
    static long hourStart(long t) {
        Calendar d = Calendar.getInstance();
        d.setTimeInMillis(t);
        d.set(Calendar.MINUTE, 0);
        d.set(Calendar.SECOND, 0);
        d.set(Calendar.MILLISECOND, 0);
        return d.getTimeInMillis();
    }

    /** Time in an app this hour, for "use first, pause later". */
    static void addHour(Context c, String pkg, long start, long end) {
        long hs = hourStart(end);
        long ms = end - Math.max(start, hs);
        if (ms <= 0 || ms > 3600_000L) return;
        String k = "hour:" + hs + ":" + pkg;
        SharedPreferences p = local(c);
        SharedPreferences.Editor e = p.edit().putLong(k, p.getLong(k, 0) + ms);
        String now = "hour:" + hs + ":";
        for (String old : p.getAll().keySet()) if (old.startsWith("hour:") && !old.startsWith(now)) e.remove(old);
        e.apply();
    }

    static long hourMs(Context c, String pkg) {
        return local(c).getLong("hour:" + hourStart(System.currentTimeMillis()) + ":" + pkg, 0);
    }

    private static JSONObject per(Context c, String slug) {
        JSONObject p = state(c).optJSONObject("per");
        return p == null ? null : p.optJSONObject("app:" + slug);
    }

    /** "Pause when it opens" is off for this app. */
    static boolean pauseOff(Context c, String slug) {
        JSONObject p = per(c, slug);
        return p != null && p.optBoolean("pauseOff", false);
    }

    /** "First things first" still has to ask before this app opens today. A new day starts at 4 AM, the same as fDay in the page. */
    static boolean firstDue(Context c, String slug) {
        if (!firstOpen(c)) return false;
        JSONObject p = per(c, slug);
        // on in the app's own settings, or added to the list before you started pausing it
        return (p != null && p.optBoolean("first", false)) || firstApps(c).contains(pkgFor(c, slug));
    }

    /** "First things first" is on, has something on it, and isn't done yet today. */
    private static boolean firstOpen(Context c) {
        JSONObject f = state(c).optJSONObject("first");
        if (f == null || !f.optBoolean("on", false)) return false;
        JSONArray l = f.optJSONArray("list");
        if (l == null || l.length() == 0) return false;
        return !dayOf(System.currentTimeMillis() - 4 * 3600_000L).equals(f.optString("done"));
    }

    /** Apps added to "First things first" without pausing them. */
    private static java.util.List<String> firstApps(Context c) {
        java.util.List<String> out = new java.util.ArrayList<>();
        JSONObject f = state(c).optJSONObject("first");
        JSONArray as = f == null ? null : f.optJSONArray("apps");
        if (as != null) for (int i = 0; i < as.length(); i++) {
            JSONObject a = as.optJSONObject(i);
            String p = a == null ? "" : a.optString("p", "");
            if (!p.isEmpty()) out.add(p);
        }
        return out;
    }

    /**
     * Apps to ask before right now that aren't paused, each with the name its page goes by (made from its package).
     * Kept apart from guardedApps, so they get no pause, no limits and no time counts.
     */
    static Map<String, String> firstOnly(Context c) {
        Map<String, String> out = new HashMap<>();
        if (!firstOpen(c)) return out;
        java.util.List<String> as = firstApps(c);
        if (as.isEmpty()) return out;
        Map<String, String> paused = guardedApps(c);
        for (String p : as) if (!paused.containsKey(p)) out.put(p, slug(p));
        return out;
    }

    /** The phone's home screen app, or "". */
    static String homeApp(Context c) {
        try {
            android.content.pm.ResolveInfo r = c.getPackageManager().resolveActivity(
                    new android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME),
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            return r == null || r.activityInfo == null ? "" : r.activityInfo.packageName;
        } catch (Exception e) {
            return "";
        }
    }

    /** "Pause It starting soon" is on for this app (off unless you turn it on). */
    static boolean soonOn(Context c, String slug) {
        JSONObject p = per(c, slug);
        return p != null && p.optBoolean("soon", false);
    }

    /** Today's daily limit for this app in ms, only when reaching it closes the app (0 = none). */
    static long capMs(Context c, String slug) {
        JSONObject p = per(c, slug);
        if (p == null) return 0;
        int g = p.optInt("goal", 0);
        String m = p.optString("goalMode", "");
        if (g <= 0 || !(m.equals("flex") || m.equals("strict"))) return 0;
        int add = 0;
        JSONObject a = state(c).optJSONObject("capAdd");
        if (a != null && day().equals(a.optString("day"))) {
            JSONObject am = a.optJSONObject("m");
            if (am != null) add = Math.max(0, am.optInt("app:" + slug, 0));
        }
        return (g + add) * 60000L;
    }

    /** Free minutes each hour before the pause shows. 0 means right away. */
    static int delay(Context c, String slug) {
        JSONObject p = per(c, slug);
        return p == null ? 0 : Math.max(0, p.optInt("delay", 0));
    }

    static int mins(String t) {
        try {
            String[] p = t.split(":");
            return Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
        } catch (Exception e) { return -1; }
    }

    /** Same rules as the screens: a window can run past midnight, and its days count from the start day. */
    static boolean inWindow(JSONObject w, Calendar d) {
        int a = mins(w.optString("from")), b = mins(w.optString("to"));
        if (a < 0 || b < 0 || a == b) return false;
        int m = d.get(Calendar.HOUR_OF_DAY) * 60 + d.get(Calendar.MINUTE);
        int dow = d.get(Calendar.DAY_OF_WEEK) - 1;
        JSONArray ds = w.optJSONArray("days");
        boolean today = has(ds, dow), yesterday = has(ds, (dow + 6) % 7);
        return a < b ? (today && m >= a && m < b) : ((m >= a && today) || (m < b && yesterday));
    }

    private static boolean has(JSONArray ds, int v) {
        if (ds == null) return true;
        for (int i = 0; i < ds.length(); i++) if (ds.optInt(i, -1) == v) return true;
        return false;
    }

    static boolean closedNow(JSONArray list) {
        if (list == null) return false;
        Calendar now = Calendar.getInstance();
        for (int i = 0; i < list.length(); i++) {
            JSONObject w = list.optJSONObject(i);
            if (w != null && inWindow(w, now)) return true;
        }
        return false;
    }

    /** On a break, in a running mode that closes it, or in this website's closed hours. */
    static boolean siteClosed(Context c, String host) {
        JSONObject s = state(c);
        JSONObject b = s.optJSONObject("block");
        if (b != null && b.optLong("until") > System.currentTimeMillis()) return true;
        if (inRunSite(c, host)) return true;
        JSONObject cl = s.optJSONObject("closed");
        return cl != null && closedNow(cl.optJSONArray("site:" + host));
    }

    /** On a break, in a running mode that closes it, or in this app's closed hours. */
    static boolean appClosed(Context c, String slug) {
        JSONObject s = state(c);
        JSONObject b = s.optJSONObject("block");
        if (b != null && b.optLong("until") > System.currentTimeMillis()) return true;
        if (inRun(c, slug)) return true;
        JSONObject cl = s.optJSONObject("closed");
        return cl != null && closedNow(cl.optJSONArray("app:" + slug));
    }

    /** "Hide notifications while it can't open" is on for this app. */
    static boolean muteNotes(Context c, String slug) {
        JSONObject p = per(c, slug);
        return p != null && p.optBoolean("muteNotes", false);
    }

    /** Any app has "Hide notifications while it can't open" on. */
    static boolean anyMute(Context c) {
        JSONObject ps = state(c).optJSONObject("per");
        if (ps == null) return false;
        java.util.Iterator<String> it = ps.keys();
        while (it.hasNext()) {
            JSONObject p = ps.optJSONObject(it.next());
            if (p != null && p.optBoolean("muteNotes", false)) return true;
        }
        return false;
    }

    /** When this app opens again, if it's closed now (break, mode, closed hours, daily limit); 0 if it's open. */
    static long closedUntil(Context c, String slug, String pkg) {
        long now = System.currentTimeMillis(), until = 0;
        JSONObject s = state(c);
        JSONObject b = s.optJSONObject("block");
        if (b != null && b.optLong("until") > now) until = b.optLong("until");
        for (JSONObject r : runs(c)) {
            JSONArray ra = r.optJSONArray("apps");
            if (ra == null) continue;
            for (int i = 0; i < ra.length(); i++) {
                JSONObject a = ra.optJSONObject(i);
                if (a != null && slug(a.optString("n")).equals(slug)) until = Math.max(until, r.optLong("until"));
            }
        }
        JSONObject cl = s.optJSONObject("closed");
        JSONArray ws = cl == null ? null : cl.optJSONArray("app:" + slug);
        Calendar d = Calendar.getInstance();
        if (ws != null) for (int i = 0; i < ws.length(); i++) {
            JSONObject w = ws.optJSONObject(i);
            if (w == null || !inWindow(w, d)) continue;
            until = Math.max(until, windowEnd(w, d));
        }
        long cap = capMs(c, slug);
        if (cap > 0 && spentMs(c, pkg) >= cap) {
            Calendar e = (Calendar) d.clone();
            e.set(Calendar.HOUR_OF_DAY, 0); e.set(Calendar.MINUTE, 0); e.set(Calendar.SECOND, 0); e.set(Calendar.MILLISECOND, 0);
            e.add(Calendar.DAY_OF_MONTH, 1);
            until = Math.max(until, e.getTimeInMillis());
        }
        return until;
    }

    /** Closed times for one part of an app (like Reels), or null. */
    static JSONArray partTimes(Context c, String slug, String part) {
        JSONObject ps = state(c).optJSONObject("parts");
        JSONObject p = ps == null ? null : ps.optJSONObject("app:" + slug);
        return p == null ? null : p.optJSONArray(part);
    }

    // ---------- Smart help: small counts kept on the phone for a little over two weeks, never sent anywhere

    static String dayOf(long t) {
        Calendar d = Calendar.getInstance();
        d.setTimeInMillis(t);
        return d.get(Calendar.YEAR) + "-" + (d.get(Calendar.MONTH) + 1) + "-" + d.get(Calendar.DAY_OF_MONTH);
    }

    private static long[] slots(String v) {
        long[] out = new long[24];
        if (v == null || v.isEmpty()) return out;
        String[] p = v.split(",");
        for (int i = 0; i < 24 && i < p.length; i++) { try { out[i] = Long.parseLong(p[i]); } catch (Exception ignored) { } }
        return out;
    }

    private static String join(long[] a) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.length; i++) { if (i > 0) b.append(','); b.append(a[i]); }
        return b.toString();
    }

    /** Seconds in a paused app for each hour of the day, split across hours. */
    static synchronized void addDayHours(Context c, String pkg, long start, long end) {
        if (end <= start || end - start > 6 * 3600_000L || !guardedApps(c).containsKey(pkg)) return;
        SharedPreferences p = local(c);
        SharedPreferences.Editor e = p.edit();
        long t = start;
        while (t < end) {
            long hs = hourStart(t), he = Math.min(end, hs + 3600_000L);
            Calendar d = Calendar.getInstance();
            d.setTimeInMillis(t);
            String k = "dh:" + dayOf(t) + ":" + pkg;
            long[] a = slots(p.getString(k, null));
            a[d.get(Calendar.HOUR_OF_DAY)] += (he - t) / 1000;
            e.putString(k, join(a));
            t = he;
        }
        e.apply();
        prune(c);
    }

    /** One more open of a paused app, kept as the minute of the day it opened. */
    static synchronized void addOpen(Context c, String pkg, long t) {
        String k = "ot:" + dayOf(t) + ":" + pkg;
        SharedPreferences p = local(c);
        String v = p.getString(k, "");
        if (v.split(",").length >= 400) return;
        Calendar d = Calendar.getInstance();
        d.setTimeInMillis(t);
        int m = d.get(Calendar.HOUR_OF_DAY) * 60 + d.get(Calendar.MINUTE);
        p.edit().putString(k, v.isEmpty() ? String.valueOf(m) : v + "," + m).apply();
        prune(c);
    }

    /** Seconds a part of an app (like Reels) was on screen, for each hour of the day. */
    static synchronized void addPart(Context c, String pkg, String part, long t, long secs) {
        String k = "pt:" + dayOf(t) + ":" + pkg + ":" + part;
        SharedPreferences p = local(c);
        long[] a = slots(p.getString(k, null));
        Calendar d = Calendar.getInstance();
        d.setTimeInMillis(t);
        a[d.get(Calendar.HOUR_OF_DAY)] += secs;
        p.edit().putString(k, join(a)).apply();
    }

    private static String pruned = "";

    private static void prune(Context c) {
        String today = day();
        if (today.equals(pruned)) return;
        pruned = today;
        java.util.Set<String> keep = new java.util.HashSet<>();
        Calendar d = Calendar.getInstance();
        for (int i = 0; i < 16; i++) { keep.add(dayOf(d.getTimeInMillis())); d.add(Calendar.DAY_OF_MONTH, -1); }
        SharedPreferences p = local(c);
        SharedPreferences.Editor e = p.edit();
        for (String k : p.getAll().keySet()) {
            if (!(k.startsWith("dh:") || k.startsWith("ot:") || k.startsWith("pt:"))) continue;
            int j = k.indexOf(':', 3);
            if (j < 0 || !keep.contains(k.substring(3, j))) e.remove(k);
        }
        e.apply();
    }

    /** {"Y-M-D":{"pkg":{"h":[24 secs],"o":[minutes],"p":{"reels":[24 secs]}}}} */
    static String smart(Context c) {
        JSONObject out = new JSONObject();
        try {
            for (Map.Entry<String, ?> en : local(c).getAll().entrySet()) {
                String k = en.getKey();
                if (!(en.getValue() instanceof String) || !(k.startsWith("dh:") || k.startsWith("ot:") || k.startsWith("pt:"))) continue;
                String[] bits = k.substring(3).split(":");
                if (bits.length < 2) continue;
                JSONObject day = out.optJSONObject(bits[0]);
                if (day == null) { day = new JSONObject(); out.put(bits[0], day); }
                JSONObject app = day.optJSONObject(bits[1]);
                if (app == null) { app = new JSONObject(); day.put(bits[1], app); }
                String v = (String) en.getValue();
                if (k.startsWith("dh:")) app.put("h", new JSONArray("[" + join(slots(v)) + "]"));
                else if (k.startsWith("ot:")) app.put("o", new JSONArray(v.isEmpty() ? "[]" : "[" + v + "]"));
                else if (bits.length >= 3) {
                    JSONObject ps = app.optJSONObject("p");
                    if (ps == null) { ps = new JSONObject(); app.put("p", ps); }
                    ps.put(bits[2], new JSONArray("[" + join(slots(v)) + "]"));
                }
            }
        } catch (Exception ignored) { }
        return out.toString();
    }

    /** Opens of an app on a day, and its minutes, for the good-day check. */
    static int opensOn(Context c, String dk, String pkg) {
        String v = local(c).getString("ot:" + dk + ":" + pkg, "");
        return v.isEmpty() ? 0 : v.split(",").length;
    }

    static long spentOn(Context c, String dk, String pkg) {
        return local(c).getLong("spent:" + dk + ":" + pkg, 0);
    }
}
