package app.pausebreak;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.util.Iterator;
import java.util.Map;

/** Home screen card: how often you said no today, time on your apps today, and Take a break. */
public class BreakWidget extends AppWidgetProvider {
    private static final String BREAK = "app.pausebreak.BREAK", REFRESH = "app.pausebreak.REFRESH";

    @Override
    public void onUpdate(Context c, AppWidgetManager wm, int[] ids) { draw(c, wm, ids); }

    @Override
    public void onReceive(Context c, Intent i) {
        super.onReceive(c, i);
        String a = i.getAction();
        if (BREAK.equals(a)) {
            if (Quick.start(c, false)) GuardService.note(Lang.of(c).getString(R.string.break_on_until, Quick.time(c, Quick.onUntil(c, false))));
            Quick.refresh(c);
        } else if (REFRESH.equals(a)) {
            Quick.refresh(c);
        }
    }

    static PendingIntent refreshIntent(Context c) {
        return PendingIntent.getBroadcast(c, 3, new Intent(c, BreakWidget.class).setAction(REFRESH),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    static void draw(Context c, AppWidgetManager wm, int[] ids) {
        JSONObject s = Store.state(c);
        boolean day = !"night".equals(s.optString("look", "day"));
        // times you said no today (closed the pause)
        int no = 0;
        JSONObject h = s.optJSONObject("hist"), today = h == null ? null : h.optJSONObject(Store.day());
        JSONObject nm = today == null ? null : today.optJSONObject("nm");
        if (nm != null) for (Iterator<String> it = nm.keys(); it.hasNext(); ) no += nm.optInt(it.next());
        // time on your paused apps today
        long ms = 0;
        for (Map.Entry<String, String> e : Store.guardedApps(c).entrySet()) ms += Store.spentMs(c, e.getKey());
        long min = ms / 60000;
        String spent = min >= 60 ? (min / 60) + " h " + (min % 60) + " min" : min + " min";
        long u = Quick.onUntil(c, false);

        for (int id : ids) {
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget);
            v.setInt(R.id.wRoot, "setBackgroundResource", day ? R.drawable.w_day : R.drawable.w_night);
            int ink = day ? 0xFF1B1D33 : 0xFFF2F2F7, sub = day ? 0xFF5A5F75 : 0xFFA9AEC0;
            v.setTextViewText(R.id.wNum, String.valueOf(no));
            v.setTextColor(R.id.wNum, day ? 0xFF0B7F6B : 0xFF6EE7D2);
            v.setTextViewText(R.id.wNo, Lang.of(c).getString(no == 1 ? R.string.w_said_no_1 : R.string.w_said_no));
            v.setTextColor(R.id.wNo, ink);
            v.setTextViewText(R.id.wSpent, Lang.of(c).getString(R.string.w_min_today, spent));
            v.setTextColor(R.id.wSpent, sub);
            v.setTextViewText(R.id.wBtn, u > 0 ? Lang.of(c).getString(R.string.break_on_until, Quick.time(c, u)) : Lang.of(c).getString(R.string.tile_label));
            v.setInt(R.id.wBtn, "setBackgroundResource", u > 0 ? (day ? R.drawable.w_btn_on_day : R.drawable.w_btn_on_night) : R.drawable.w_btn);
            v.setTextColor(R.id.wBtn, u > 0 ? ink : 0xFF0D1226);
            v.setOnClickPendingIntent(R.id.wRoot, Quick.openAppPi(c));
            // while a break is on, the button opens Pause It, where you can see or end it
            v.setOnClickPendingIntent(R.id.wBtn, u > 0 ? Quick.openAppPi(c) : PendingIntent.getBroadcast(c, 2,
                    new Intent(c, BreakWidget.class).setAction(BREAK),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            try { wm.updateAppWidget(id, v); } catch (Exception ignored) { }
        }
    }
}
