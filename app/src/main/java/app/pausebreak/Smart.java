package app.pausebreak;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.util.Calendar;
import java.util.Iterator;

/**
 * Smart help notifications, at most a few a week: a new idea (only after 10 days with Pause It, planned by the
 * app page), and a cheer late in the morning after a good day. Everything is worked out on the phone.
 */
final class Smart {
    private static final String CH = "smart";
    private static long last = 0;

    static void check(Context c) {
        long now = System.currentTimeMillis();
        if (now - last < 60_000L) return;
        last = now;
        try {
            JSONObject sm = Store.state(c).optJSONObject("smart");
            if (sm == null || !sm.optBoolean("on") || !sm.optBoolean("notes", true)) return;
            if (!allowed(c)) return;
            Calendar d = Calendar.getInstance();
            int hr = d.get(Calendar.HOUR_OF_DAY);
            if (hr < 9 || hr >= 21) return; // never at night or early morning
            SharedPreferences p = Store.prefs(c);

            // a new idea the app page planned for this week
            JSONObject push = sm.optJSONObject("push");
            if (push != null) {
                String id = push.optString("id");
                long at = push.optLong("at");
                if (!id.isEmpty() && now >= at && now < at + 20 * 3600_000L && !id.equals(p.getString("smartPushed", ""))) {
                    p.edit().putString("smartPushed", id).apply();
                    post(c, 7101, push.optString("title"), push.optString("text"));
                    return;
                }
            }

            // late morning: was yesterday a good day?
            String today = Store.day();
            if (hr >= 11 && hr < 14 && !today.equals(p.getString("smartGood", ""))) {
                p.edit().putString("smartGood", today).apply();
                JSONObject gd = sm.optJSONObject("gd");
                long since = sm.optLong("since");
                if (gd == null || gd.length() == 0) return;
                int row = 0;
                Calendar k = Calendar.getInstance();
                for (int i = 1; i <= 7; i++) {
                    k.setTimeInMillis(now);
                    k.add(Calendar.DAY_OF_MONTH, -i);
                    k.set(Calendar.HOUR_OF_DAY, 0);
                    k.set(Calendar.MINUTE, 0);
                    if (since > 0 && k.getTimeInMillis() < since - 24 * 3600_000L) break;
                    if (!good(c, Store.dayOf(k.getTimeInMillis()), gd)) break;
                    row++;
                }
                if (row == 0) return;
                String text = row >= 2 ? Lang.of(c).getString(R.string.good_row, row) : Lang.of(c).getString(R.string.kept_check);
                post(c, 7102, Lang.of(c).getString(R.string.good_yesterday), text);
            }
        } catch (Exception ignored) { }
    }

    /** A day is good when every paused app kept to its rule: time (under its goal), opens (5 or fewer), or either. */
    static boolean good(Context c, String dk, JSONObject gd) {
        Iterator<String> it = gd.keys();
        while (it.hasNext()) {
            String pkg = it.next();
            JSONObject r = gd.optJSONObject(pkg);
            if (r == null) continue;
            String rule = r.optString("r", "either");
            long mins = Store.spentOn(c, dk, pkg) / 60000L;
            int opens = Store.opensOn(c, dk, pkg);
            boolean timeOk = mins <= r.optInt("g", 15), opensOk = opens <= 5;
            boolean ok = "time".equals(rule) ? timeOk : "opens".equals(rule) ? opensOk : (timeOk || opensOk);
            if (!ok) return false;
        }
        return true;
    }

    static boolean allowed(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.areNotificationsEnabled();
    }

    private static void post(Context c, int id, String title, String text) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || title == null || title.isEmpty()) return;
        if (nm.getNotificationChannel(CH) == null) {
            NotificationChannel ch = new NotificationChannel(CH, Lang.of(c).getString(R.string.ch_smart), NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(Lang.of(c).getString(R.string.ch_smart_desc));
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(c, CH);
        b.setSmallIcon(R.drawable.ic_note).setContentTitle(title).setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text)).setContentIntent(pi).setAutoCancel(true);
        try { nm.notify(id, b.build()); } catch (Exception ignored) { }
    }
}
