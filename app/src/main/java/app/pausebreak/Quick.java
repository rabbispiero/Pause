package app.pausebreak;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.service.quicksettings.TileService;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * One-tap starts from outside the app: the top bar tile (your last mode, or a break) and the
 * home screen widget's Take a break button. Both start it flexible, so a tap by mistake can be
 * ended from the app. The page reads the change through "nativeAt" in the saved settings.
 */
final class Quick {
    private Quick() { }

    /** What the tile starts: your last mode, if you last started one and it still exists, otherwise a break. */
    static JSONObject lastMode(Context c) {
        JSONObject s = Store.state(c), q = s.optJSONObject("quick");
        if (q == null || "all".equals(q.optString("t", "all"))) return null;
        JSONArray ms = s.optJSONArray("modes");
        if (ms != null) for (int i = 0; i < ms.length(); i++) {
            JSONObject m = ms.optJSONObject(i);
            if (m != null && q.optString("t").equals(m.optString("id"))) return m;
        }
        return null;
    }

    /** "Work mode", or "Take a break". */
    static String label(Context c) {
        JSONObject m = lastMode(c);
        if (m == null) return "Take a break";
        String n = m.optString("name");
        return n.toLowerCase().endsWith("mode") ? n : n + " mode";
    }

    /** When the break, or that mode, is on until; 0 when it's off. */
    static long onUntil(Context c, boolean useLast) {
        long now = System.currentTimeMillis();
        JSONObject m = useLast ? lastMode(c) : null;
        if (m == null) {
            JSONObject b = Store.state(c).optJSONObject("block");
            return b != null && b.optLong("until") > now ? b.optLong("until") : 0;
        }
        for (JSONObject r : Store.runs(c)) if (m.optString("id").equals(r.optString("id"))) return r.optLong("until");
        return 0;
    }

    /** How many minutes a one-tap start lasts: the length you last picked for it, or 30 min. */
    private static int mins(JSONObject s, boolean mode) {
        JSONObject q = s.optJSONObject(mode ? "quick" : "quickBreak");
        int m = q == null ? 30 : q.optInt("mins", 30);
        return Math.max(5, Math.min(m, 12 * 60));
    }

    /** Start it now. False when it was already on (then nothing changes). */
    static synchronized boolean start(Context c, boolean useLast) {
        if (onUntil(c, useLast) > 0) return false;
        try {
            JSONObject s = new JSONObject(Store.prefs(c).getString("state", "{}"));
            JSONObject m = useLast ? lastMode(c) : null;
            long now = System.currentTimeMillis();
            long until = now + mins(s, m != null) * 60000L;
            if (m == null) {
                s.put("block", new JSONObject().put("from", now).put("until", until).put("strict", false));
            } else {
                JSONArray old = s.optJSONArray("runs"), runs = new JSONArray();
                if (old != null) for (int i = 0; i < old.length(); i++) {
                    JSONObject r = old.optJSONObject(i);
                    if (r != null && r.optLong("until") > now && !m.optString("id").equals(r.optString("id"))) runs.put(r);
                }
                runs.put(new JSONObject().put("id", m.optString("id")).put("name", m.optString("name"))
                        .put("apps", m.optJSONArray("apps") == null ? new JSONArray() : new JSONArray(m.optJSONArray("apps").toString()))
                        .put("sites", m.optJSONArray("sites") == null ? new JSONArray() : new JSONArray(m.optJSONArray("sites").toString()))
                        .put("from", now).put("until", until).put("strict", false));
                s.put("runs", runs);
            }
            s.put("nativeAt", now);
            Store.saveState(c, s.toString());
            // the widget and tile change back when it ends
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.set(AlarmManager.RTC, until + 1000, BreakWidget.refreshIntent(c));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** "4:30 PM" or "16:30", the way the phone shows time. */
    static String time(Context c, long t) {
        return android.text.format.DateFormat.getTimeFormat(c).format(new java.util.Date(t));
    }

    /** Settings changed: redraw the widget and the tile. */
    static void refresh(Context c) {
        try {
            AppWidgetManager wm = AppWidgetManager.getInstance(c);
            int[] ids = wm.getAppWidgetIds(new ComponentName(c, BreakWidget.class));
            if (ids != null && ids.length > 0) BreakWidget.draw(c, wm, ids);
        } catch (Exception ignored) { }
        try { TileService.requestListeningState(c, new ComponentName(c, BreakTile.class)); } catch (Exception ignored) { }
    }

    /** Opens Pause It (from the tile or the widget). */
    static Intent openApp(Context c) {
        return new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static PendingIntent openAppPi(Context c) {
        return PendingIntent.getActivity(c, 1, openApp(c), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
