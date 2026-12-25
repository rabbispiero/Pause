package app.pausebreak;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** What the screens can ask the phone to do. Named "Android" in the page. */
final class Bridge {
    private final Activity a;

    Bridge(Activity a) { this.a = a; }

    @JavascriptInterface
    public void save(String json) { Store.saveState(a, json); }

    @JavascriptInterface
    public String apps() {
        PackageManager pm = a.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> list = pm.queryIntentActivities(i, 0);
        List<String[]> rows = new ArrayList<>();
        for (ResolveInfo r : list) {
            String pkg = r.activityInfo.packageName;
            if (pkg.equals(a.getPackageName())) continue;
            rows.add(new String[]{String.valueOf(r.loadLabel(pm)), pkg});
        }
        Collections.sort(rows, (x, y) -> x[0].compareToIgnoreCase(y[0]));
        JSONArray out = new JSONArray();
        String last = "", home = Store.homeApp(a), phone = "";
        try { phone = String.valueOf(((android.telecom.TelecomManager) a.getSystemService(android.content.Context.TELECOM_SERVICE)).getDefaultDialerPackage()); } catch (Exception ignored) { }
        for (String[] r : rows) {
            if (r[1].equals(last)) continue;
            last = r[1];
            try { out.put(new JSONObject().put("label", r[0]).put("pkg", r[1]).put("core", r[1].equals(home) || r[1].equals(phone))); } catch (Exception ignored) { }
        }
        return out.toString();
    }

    /** The app's own icon as a small PNG data URL, or "" if it can't be read. */
    @JavascriptInterface
    public String icon(String pkg) {
        try {
            android.graphics.drawable.Drawable d = a.getPackageManager().getApplicationIcon(pkg);
            int px = 96;
            android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(px, px, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(b);
            d.setBounds(0, 0, px, px);
            d.draw(c);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
            b.recycle();
            return "data:image/png;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    /** Let an app in until the given time, then open it. */
    @JavascriptInterface
    public void open(String slug, double until) {
        Store.allow(a, "app:" + slug, (long) until);
        enter(slug);
    }

    /** Open an app from its pause without changing how long it's let in (after "First things first", when it has no pause right now). */
    @JavascriptInterface
    public void enter(String slug) {
        chose();
        String pkg = Store.pkgFor(a, slug);
        Intent i = pkg.isEmpty() ? null : a.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // The pause is over this very app: just close the pause, so the app shows the page you were on.
        // Opening it again (its start screen) made apps like Facebook jump to their home page.
        if (!pkg.isEmpty() && a instanceof PauseActivity && pkg.equals(((PauseActivity) a).over)) {
            done();
            GuardService.cameBack(pkg, i);
            return;
        }
        if (i != null) a.startActivity(i);
        done();
    }

    /** Back to an app without changing how long it's let in (after a closed part like Reels). */
    @JavascriptInterface
    public void launch(String slug) {
        chose();
        String pkg = Store.pkgFor(a, slug);
        Intent i = pkg.isEmpty() ? null : a.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
        }
        done();
    }

    /** Open another app instead (the good app you picked in Settings). */
    @JavascriptInterface
    public void openPkg(String pkg) {
        chose();
        Intent i = pkg == null || pkg.isEmpty() ? null : a.getPackageManager().getLaunchIntentForPackage(pkg);
        if (i != null) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { a.startActivity(i); } catch (Exception ignored) { }
        }
        done();
    }

    @JavascriptInterface
    public void openSite(String host, double until) {
        chose();
        Store.allow(a, "site:" + host, (long) until);
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://" + host)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) { }
        done();
    }

    /** Close this page and go back to what was under it (the browser, after a closed website). */
    @JavascriptInterface
    public void back() {
        chose();
        done();
    }

    @JavascriptInterface
    public void home() {
        chose();
        a.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        done();
    }

    /** Saved settings, for when the page has none (a new phone, restored from backup). */
    @JavascriptInterface
    public String lang() { String l = Lang.picked(a); return l.isEmpty() ? java.util.Locale.getDefault().getLanguage() : l; }

    /** The language picked in Settings ("" for the phone's language). */
    @JavascriptInterface
    public String langPicked() { return Lang.picked(a); }

    @JavascriptInterface
    public void setLang(String code) {
        Lang.set(a, code);
        try { Quick.refresh(a); } catch (Exception ignored) { }
    }

    /** Whether Pause It may read how long each app is used. */
    @JavascriptInterface
    public boolean usageOk() { return usageOn(); }

    /** Pause It's page on Google Play, in the Play app if it's there. */
    @JavascriptInterface
    public void rate() {
        String id = a.getPackageName();
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + id)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + id)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
        }
    }

    /** The privacy policy page, in the phone's browser. */
    @JavascriptInterface
    public void privacy() {
        try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://pause-it-privacy.vercel.app")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
    }

    @JavascriptInterface
    public void backupSave(String name, String data) { Backup.save(a, name, data); }

    @JavascriptInterface
    public void backupLoad() { Backup.load(a); }

    @JavascriptInterface
    public void backupWeek(String json) { Backup.putWeek(a, json); }

    @JavascriptInterface
    public String state() { String s = Store.rawState(a); return "{}".equals(s) ? "" : s; }

    @JavascriptInterface
    public String week() { return Store.week(a); }

    /** The mode started by opening one of its apps, as JSON, or "". */
    @JavascriptInterface
    public String openRun() {
        org.json.JSONObject o = Store.openRun(a);
        return o == null ? "" : o.toString();
    }

    @JavascriptInterface
    public void endOpenRun() { Store.endOpenRun(a); }

    /** Smart help counts kept on the phone: busy hours, opens and time in parts like Reels. */
    @JavascriptInterface
    public String smart() { return Store.smart(a); }

    /** Whether Pause It may show notifications. */
    @JavascriptInterface
    public boolean notifyOk() { return Smart.allowed(a); }

    /** Ask Android to allow notifications (its own question), or open the setting if it was turned off. */
    @JavascriptInterface
    public void askNotify() {
        a.runOnUiThread(new Runnable() { public void run() {
            try {
                if (Smart.allowed(a)) return;
                if (android.os.Build.VERSION.SDK_INT >= 33
                        && a.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED
                        && !Store.prefs(a).getBoolean("notifAsked", false)) {
                    Store.prefs(a).edit().putBoolean("notifAsked", true).apply();
                    a.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 41);
                    return;
                }
                a.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, a.getPackageName()));
            } catch (Exception ignored) { }
        } });
    }

    @JavascriptInterface
    public boolean serviceOn() { return on(a); }

    @JavascriptInterface
    public void look(final String v) {
        a.runOnUiThread(new Runnable() { public void run() { Web.paint(a, !"night".equals(v)); } });
    }

    @JavascriptInterface
    public void openAccessibility() {
        a.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** The phone's notification settings for one app. */
    @JavascriptInterface
    public boolean noteAccess() {
        String on = Settings.Secure.getString(a.getContentResolver(), "enabled_notification_listeners");
        return on != null && on.contains(new ComponentName(a, NoteService.class).flattenToString());
    }

    /** Opens the phone's page for notification access, on Pause It where the phone allows it. */
    @JavascriptInterface
    public void openNoteAccess() {
        try {
            Intent i = android.os.Build.VERSION.SDK_INT >= 30
                    ? new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, new ComponentName(a, NoteService.class).flattenToString())
                    : new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            try { a.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
        }
    }

    @JavascriptInterface
    public void openNotifs(String pkg) {
        try {
            a.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    @JavascriptInterface
    public void openUsage() {
        try {
            a.startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) { }
    }

    private boolean usageOn() {
        try {
            android.app.AppOpsManager ops = (android.app.AppOpsManager) a.getSystemService(android.content.Context.APP_OPS_SERVICE);
            int mode = android.os.Build.VERSION.SDK_INT >= 29
                    ? ops.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), a.getPackageName())
                    : ops.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), a.getPackageName());
            return mode == android.app.AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * How each of these apps was used over the last 7 days, from the phone's own usage log:
     * {"Y-M-D":{"pkg":{"o":opens,"q":quick checks under 30 sec,"l":longest ms,"h":[ms in each hour]}}}.
     * A visit counts once you get past the pause; a visit that ends at the pause is not counted here.
     */
    @JavascriptInterface
    public String habits(String pkgsCsv) {
        JSONObject out = new JSONObject();
        try {
            if (!usageOn() || pkgsCsv == null || pkgsCsv.isEmpty()) return "{}";
            java.util.Set<String> want = new java.util.HashSet<>(java.util.Arrays.asList(pkgsCsv.split(",")));
            android.app.usage.UsageStatsManager um = (android.app.usage.UsageStatsManager) a.getSystemService(android.content.Context.USAGE_STATS_SERVICE);
            java.util.Calendar c0 = java.util.Calendar.getInstance();
            c0.set(java.util.Calendar.HOUR_OF_DAY, 0); c0.set(java.util.Calendar.MINUTE, 0); c0.set(java.util.Calendar.SECOND, 0); c0.set(java.util.Calendar.MILLISECOND, 0);
            c0.add(java.util.Calendar.DAY_OF_MONTH, -6);
            long now = System.currentTimeMillis();
            android.app.usage.UsageEvents ev = um.queryEvents(c0.getTimeInMillis(), now);
            android.app.usage.UsageEvents.Event e = new android.app.usage.UsageEvents.Event();
            String me = a.getPackageName(), cur = null;
            long start = 0, paused = -1;
            boolean held = false;
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                int t = e.getEventType();
                String pkg = e.getPackageName();
                long at = e.getTimeStamp();
                if (t == 1) { // resumed
                    if (me.equals(pkg)) { if (cur != null) held = true; continue; }
                    if (pkg.equals(cur) && (held || paused < 0 || at - paused <= 3000)) {
                        if (held) start = at; // the visit starts after the pause
                        held = false; paused = -1; continue;
                    }
                    if (cur != null && !held) visit(out, want, cur, start, paused >= 0 ? paused : at);
                    cur = pkg; start = at; paused = -1; held = false;
                } else if (t == 2 || t == 23) { // paused, stopped
                    if (pkg.equals(cur) && paused < 0) paused = at;
                } else if (t == 16 || t == 26) { // screen off, shut down
                    if (cur != null && !held) visit(out, want, cur, start, paused >= 0 ? paused : at);
                    cur = null; paused = -1; held = false;
                }
            }
            if (cur != null && !held) visit(out, want, cur, start, paused >= 0 ? paused : now);
        } catch (Exception ignored) { }
        return out.toString();
    }

    private static void visit(JSONObject out, java.util.Set<String> want, String pkg, long s, long e) {
        if (!want.contains(pkg) || e <= s) return;
        long ms = e - s;
        if (ms > 12 * 3600_000L) return;
        try {
            java.util.Calendar d = java.util.Calendar.getInstance();
            d.setTimeInMillis(s);
            String dk = d.get(java.util.Calendar.YEAR) + "-" + (d.get(java.util.Calendar.MONTH) + 1) + "-" + d.get(java.util.Calendar.DAY_OF_MONTH);
            JSONObject day = out.optJSONObject(dk);
            if (day == null) { day = new JSONObject(); out.put(dk, day); }
            JSONObject p = day.optJSONObject(pkg);
            if (p == null) { p = new JSONObject().put("o", 0).put("q", 0).put("l", 0L).put("h", new JSONArray("[0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0]")); day.put(pkg, p); }
            p.put("o", p.optInt("o") + 1);
            if (ms < 30_000L) p.put("q", p.optInt("q") + 1);
            if (ms > p.optLong("l")) p.put("l", ms);
            JSONArray h = p.optJSONArray("h");
            long t = s;
            while (t < e) {
                d.setTimeInMillis(t);
                int hr = d.get(java.util.Calendar.HOUR_OF_DAY);
                d.set(java.util.Calendar.MINUTE, 0); d.set(java.util.Calendar.SECOND, 0); d.set(java.util.Calendar.MILLISECOND, 0);
                long next = Math.min(e, d.getTimeInMillis() + 3600_000L);
                h.put(hr, h.optLong(hr) + (next - t));
                t = next;
            }
        } catch (Exception ignored) { }
    }

    /** Average minutes a day on each app over the last 7 days: {"src":"phone"|"pause"|"none","m":{pkg:min}}. */
    @JavascriptInterface
    public String usage() {
        JSONObject out = new JSONObject();
        JSONObject m = new JSONObject();
        String src = "none";
        try {
            if (usageOn()) {
                android.app.usage.UsageStatsManager um = (android.app.usage.UsageStatsManager) a.getSystemService(android.content.Context.USAGE_STATS_SERVICE);
                long now = System.currentTimeMillis();
                java.util.Map<String, android.app.usage.UsageStats> all = um.queryAndAggregateUsageStats(now - 7L * 86400_000L, now);
                if (all != null && !all.isEmpty()) {
                    for (java.util.Map.Entry<String, android.app.usage.UsageStats> e : all.entrySet()) {
                        long ms = e.getValue().getTotalTimeInForeground();
                        if (ms > 0 && !e.getKey().equals(a.getPackageName())) m.put(e.getKey(), Math.round(ms / 7.0 / 60000.0));
                    }
                    src = "phone";
                }
            }
            if (!"phone".equals(src)) {
                // what Pause It itself saw while it was on
                JSONObject wk = new JSONObject(Store.week(a));
                int days = Math.max(1, wk.length());
                java.util.Map<String, Long> sum = new java.util.HashMap<>();
                java.util.Iterator<String> it = wk.keys();
                while (it.hasNext()) {
                    JSONObject d = wk.optJSONObject(it.next());
                    if (d == null) continue;
                    java.util.Iterator<String> ps = d.keys();
                    while (ps.hasNext()) { String p = ps.next(); Long v = sum.get(p); sum.put(p, (v == null ? 0 : v) + d.optLong(p)); }
                }
                for (java.util.Map.Entry<String, Long> e : sum.entrySet()) {
                    if (!e.getKey().equals(a.getPackageName())) m.put(e.getKey(), Math.round(e.getValue() / (double) days / 60000.0));
                }
                if (!sum.isEmpty()) src = "pause";
            }
            out.put("src", src).put("m", m);
        } catch (Exception ignored) { }
        return out.toString();
    }

    // ---------- Pause It Plus

    /** Who has Plus and today's prices, as JSON. */
    @JavascriptInterface
    public String plus() { return Plus.json(a); }

    @JavascriptInterface
    public void plusTry() { Plus.startTry(a); }

    @JavascriptInterface
    public void plusBuy(String which) { Plus.buy(a, which); }

    @JavascriptInterface
    public void plusRefresh() { Plus.refresh(a); }

    @JavascriptInterface
    public void plusManage() { Plus.manage(a); }

    @JavascriptInterface
    public void plusEarly() { Plus.flipEarly(a); }

    @JavascriptInterface
    public void plusTest(String what) { Plus.testSet(a, what); }

    /** "1.0.123", for the About page. */
    @JavascriptInterface
    public String version() {
        try { return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName; }
        catch (Exception e) { return ""; }
    }

    /** Opens the person's email app with a note to the developer. They see it all before sending. */
    @JavascriptInterface
    public void feedback(String to) {
        String body = "\n\n\n----\nPause It " + version() + "\nAndroid " + android.os.Build.VERSION.RELEASE
                + "\n" + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL;
        Intent i = new Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
                .putExtra(Intent.EXTRA_EMAIL, new String[]{to})
                .putExtra(Intent.EXTRA_SUBJECT, Lang.of(a).getString(R.string.feedback_subject))
                .putExtra(Intent.EXTRA_TEXT, body)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { a.startActivity(i); } catch (Exception e) { }
    }

    /** True when the phone lets Pause It keep running (battery set to Unrestricted). Needs no permission. */
    @JavascriptInterface
    public boolean batteryFree() {
        PowerManager pm = (PowerManager) a.getSystemService(Activity.POWER_SERVICE);
        return pm == null || pm.isIgnoringBatteryOptimizations(a.getPackageName());
    }

    @JavascriptInterface
    public void openAppInfo() {
        a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.getPackageName()))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    static boolean on(Activity a) {
        String list = Settings.Secure.getString(a.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (list == null) return false;
        String me = new ComponentName(a, GuardService.class).flattenToString();
        String shortMe = new ComponentName(a, GuardService.class).flattenToShortString();
        for (String s : list.split(":")) if (s.equalsIgnoreCase(me) || s.equalsIgnoreCase(shortMe)) return true;
        return false;
    }

    /** You chose on the pause page: let the app come to the front. */
    private void chose() {
        if (a instanceof PauseActivity) PauseActivity.letGo();
    }

    private void done() {
        if (a instanceof PauseActivity) a.runOnUiThread(a::finish);
    }
}
