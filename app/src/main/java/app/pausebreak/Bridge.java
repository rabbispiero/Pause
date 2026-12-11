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
        String last = "";
        for (String[] r : rows) {
            if (r[1].equals(last)) continue;
            last = r[1];
            try { out.put(new JSONObject().put("label", r[0]).put("pkg", r[1])); } catch (Exception ignored) { }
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
        chose();
        Store.allow(a, "app:" + slug, (long) until);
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
    public String state() { return Store.prefs(a).getString("state", ""); }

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
                .putExtra(Intent.EXTRA_SUBJECT, "Pause It feedback")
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
