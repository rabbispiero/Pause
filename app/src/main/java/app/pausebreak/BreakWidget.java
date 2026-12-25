package app.pausebreak;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.util.TypedValue;
import android.widget.RemoteViews;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Home screen card: how often you said no today, time on your apps today, and Take a break. */
public class BreakWidget extends AppWidgetProvider {
    private static final String BREAK = "app.pausebreak.BREAK", REFRESH = "app.pausebreak.REFRESH";

    @Override
    public void onUpdate(Context c, AppWidgetManager wm, int[] ids) { draw(c, wm, ids); }

    /** Made bigger or smaller on the home screen: lay it out again for the new size. */
    @Override
    public void onAppWidgetOptionsChanged(Context c, AppWidgetManager wm, int id, Bundle o) { draw(c, wm, new int[]{id}); }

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
            try { wm.updateAppWidget(id, fit(c, wm.getAppWidgetOptions(id), day, no, spent, u)); } catch (Exception ignored) { }
        }
    }

    /** The card for the size the home screen gives it, upright and sideways. */
    private static RemoteViews fit(Context c, Bundle o, boolean day, int no, String spent, long u) {
        if (o == null) return card(c, 0, 0, day, no, spent, u);
        if (Build.VERSION.SDK_INT >= 31) {
            ArrayList<SizeF> sizes = o.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
            if (sizes != null && !sizes.isEmpty()) {
                Map<SizeF, RemoteViews> m = new HashMap<>();
                for (SizeF z : sizes) if (m.size() < 16) m.put(z, card(c, z.getWidth(), z.getHeight(), day, no, spent, u));
                return new RemoteViews(m);
            }
        }
        int w1 = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), h1 = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT);
        int w2 = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH), h2 = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT);
        RemoteViews up = card(c, w1, h1, day, no, spent, u);
        return w2 > 0 && h2 > 0 && (w2 != w1 || h2 != h1) ? new RemoteViews(card(c, w2, h2, day, no, spent, u), up) : up;
    }

    /** Which layout fits in this many dp (0 when the home screen didn't say). Bigger phone text needs more room. */
    static int layoutFor(float w, float h, float font) {
        if (w <= 0 || h <= 0) return R.layout.widget_small;
        float two = w < 250 ? 17 * font : 0; // the time line wraps when it's narrow
        if (w >= 160 && h >= 88 + 63 * font + two) return R.layout.widget;
        if (w >= 250) return R.layout.widget_wide;
        return h >= 52 + 31 * font ? R.layout.widget_small : R.layout.widget_line;
    }

    static RemoteViews card(Context c, float w, float h, boolean day, int no, String spent, long u) {
        Context l = Lang.of(c);
        float font = Math.max(1f, c.getResources().getConfiguration().fontScale);
        int lay = layoutFor(w, h, font);
        boolean full = lay == R.layout.widget, small = lay == R.layout.widget_small;
        int ink = day ? 0xFF1B1D33 : 0xFFF2F2F7, sub = day ? 0xFF5A5F75 : 0xFFA9AEC0;
        RemoteViews v = new RemoteViews(c.getPackageName(), lay);
        v.setInt(R.id.wRoot, "setBackgroundResource", day ? R.drawable.w_day : R.drawable.w_night);
        v.setOnClickPendingIntent(R.id.wRoot, Quick.openAppPi(c));
        v.setTextViewText(R.id.wNum, String.valueOf(no));
        v.setTextColor(R.id.wNum, day ? 0xFF0B7F6B : 0xFF6EE7D2);
        v.setTextViewText(R.id.wNo, l.getString(full && w >= 200 * font ? (no == 1 ? R.string.w_said_no_1 : R.string.w_said_no) : R.string.w_no_short));
        v.setTextColor(R.id.wNo, ink);
        if (full) {
            v.setTextViewText(R.id.wSpent, l.getString(R.string.w_min_today, spent));
            v.setTextColor(R.id.wSpent, sub);
            // the line fits without being cut: a little smaller on a narrow card, or on a wide one with no room for a second line
            boolean narrow = w > 0 && w < 185 * font, tight = w >= 250 && w < 335 * font && h < 88 + 80 * font;
            v.setTextViewTextSize(R.id.wSpent, TypedValue.COMPLEX_UNIT_SP, narrow || tight ? 12 : 14);
        }
        if (lay == R.layout.widget_line) return v;
        v.setTextViewText(R.id.wBtn, u > 0 ? l.getString(full ? R.string.break_on_until : R.string.until_x, Quick.time(c, u)) : l.getString(R.string.tile_label));
        v.setInt(R.id.wBtn, "setBackgroundResource", u > 0 ? (day ? R.drawable.w_btn_on_day : R.drawable.w_btn_on_night) : R.drawable.w_btn);
        v.setTextColor(R.id.wBtn, u > 0 ? ink : 0xFF0D1226);
        // a taller row gives the button more to tap
        if (small && Build.VERSION.SDK_INT >= 31 && h > 0) {
            float room = h - (20 + 31 * font);
            v.setViewLayoutHeight(R.id.wBtn, Math.max(32, Math.min(44, room)), TypedValue.COMPLEX_UNIT_DIP);
        }
        // while a break is on, the button opens Pause It, where you can see or end it
        v.setOnClickPendingIntent(R.id.wBtn, u > 0 ? Quick.openAppPi(c) : PendingIntent.getBroadcast(c, 2,
                new Intent(c, BreakWidget.class).setAction(BREAK),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        return v;
    }
}
