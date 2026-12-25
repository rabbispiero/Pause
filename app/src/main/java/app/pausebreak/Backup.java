package app.pausebreak;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;

/** Save a backup file with the phone's own save screen, and read one back. No internet. */
final class Backup {
    static final int SAVE = 7301, LOAD = 7302;
    private static String pendingData;
    private static WeakReference<WebView> web = new WeakReference<>(null);

    private Backup() { }

    static void bind(WebView w) { web = new WeakReference<>(w); }

    static void save(final Activity a, final String name, String data) {
        pendingData = data;
        a.runOnUiThread(() -> {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            i.putExtra(Intent.EXTRA_TITLE, name);
            try { a.startActivityForResult(i, SAVE); } catch (Exception e) { pendingData = null; js("window.__backupSaved&&window.__backupSaved(false)"); }
        });
    }

    static void load(final Activity a) {
        a.runOnUiThread(() -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            try { a.startActivityForResult(i, LOAD); } catch (Exception ignored) { }
        });
    }

    /** From the activity's onActivityResult. True when it was ours. */
    static boolean result(Activity a, int req, int res, Intent data) {
        if (req != SAVE && req != LOAD) return false;
        Uri u = (res == Activity.RESULT_OK && data != null) ? data.getData() : null;
        if (req == SAVE) {
            String d = pendingData;
            pendingData = null;
            if (u == null || d == null) return true;
            boolean ok = false;
            try (OutputStream o = a.getContentResolver().openOutputStream(u, "wt")) {
                if (o != null) { o.write(d.getBytes(StandardCharsets.UTF_8)); ok = true; }
            } catch (Exception ignored) { }
            js("window.__backupSaved&&window.__backupSaved(" + ok + ")");
            return true;
        }
        if (u == null) return true;
        String text = null;
        try (InputStream in = a.getContentResolver().openInputStream(u)) {
            if (in != null) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 8 * 1024 * 1024) { b = null; break; }
                    b.write(buf, 0, n);
                }
                if (b != null) text = new String(b.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) { }
        js("window.__backupLoaded&&window.__backupLoaded(" + JSONObject.quote(text == null ? "" : text) + ")");
        return true;
    }

    /** Put back the time per app per day from a backup, keeping the larger number for a day. */
    static void putWeek(Context c, String json) {
        try {
            JSONObject w = new JSONObject(json);
            SharedPreferences p = Store.local(c);
            SharedPreferences.Editor e = p.edit();
            for (Iterator<String> di = w.keys(); di.hasNext(); ) {
                String dk = di.next();
                if (!dk.matches("\\d{4}-\\d{1,2}-\\d{1,2}")) continue;
                JSONObject day = w.optJSONObject(dk);
                if (day == null) continue;
                for (Iterator<String> pi = day.keys(); pi.hasNext(); ) {
                    String pkg = pi.next();
                    long ms = day.optLong(pkg, 0);
                    if (pkg.isEmpty() || ms <= 0 || ms > 24 * 3600_000L) continue;
                    String k = "spent:" + dk + ":" + pkg;
                    if (ms > p.getLong(k, 0)) e.putLong(k, ms);
                }
            }
            e.apply();
        } catch (Exception ignored) { }
    }

    /** Runs a line in the settings page, if it's open. */
    static void js(final String code) {
        final WebView w = web.get();
        if (w != null) w.post(() -> w.evaluateJavascript(code, null));
    }
}
