package app.pausebreak;

import android.app.Instrumentation;
import android.appwidget.AppWidgetManager;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/** Test only: draws the widget at many sizes, then places it on the home screen. */
public class WidgetShots extends Instrumentation {
    File dir; String mode;
    @Override public void onCreate(Bundle b) { super.onCreate(b); mode = b.getString("mode", "render"); start(); }
    void out(String s) { Bundle b = new Bundle(); b.putString("stream", s + "\n"); sendStatus(0, b); }
    @Override public void onStart() {
        super.onStart();
        dir = getTargetContext().getExternalFilesDir(null);
        try { if ("pin".equals(mode)) pin(); else render(); } catch (Throwable t) { StringWriter w = new StringWriter(); t.printStackTrace(new PrintWriter(w)); out(w.toString()); }
        finish(0, new Bundle());
    }
    void pin() throws Exception {
        final Context c = getTargetContext();
        android.app.Activity a = startActivitySync(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        SystemClock.sleep(3000);
        AppWidgetManager wm = AppWidgetManager.getInstance(c);
        out("pin supported " + wm.isRequestPinAppWidgetSupported() + " asked " + wm.requestPinAppWidget(new ComponentName(c, BreakWidget.class), null, null));
        SystemClock.sleep(25000);
        for (int id : wm.getAppWidgetIds(new ComponentName(c, BreakWidget.class))) { Bundle o = wm.getAppWidgetOptions(id); o.size(); out("widget " + id + " " + o); }
    }
    void render() throws Exception {
        float[][] sizes = {{110,40},{130,102},{159,75},{160,85},{172,100},{180,118},{203,102},{276,102},{276,60},{349,85},{130,220},{172,240},{203,220},{276,220},{276,152},{360,220},{110,82},{110,84},{250,151},{249,169},{120,100},{150,90}};
        String[][] cfg = {{"en","1"},{"en","1.3"},{"de","1"},{"fr","1"},{"es","1"},{"he","1"},{"nl","1"},{"pt","1"}};
        for (String[] g : cfg) for (int on = 0; on < 2; on++) sheet(sizes, g[0], Float.parseFloat(g[1]), on == 1, on == 0 || !g[0].equals("en"));
    }
    void sheet(final float[][] sizes, final String lang, final float fs, final boolean on, final boolean day) throws Exception {
        Configuration cf = new Configuration(getTargetContext().getResources().getConfiguration());
        cf.fontScale = fs; cf.setLocale(new Locale(lang));
        Lang.set(getTargetContext(), lang);
        final Context c = new ContextThemeWrapper(getTargetContext().createConfigurationContext(cf), android.R.style.Theme_DeviceDefault);
        final Bitmap[] bm = new Bitmap[1];
        final StringBuilder bad = new StringBuilder();
        runOnMainSync(new Runnable() { public void run() {
            float d = c.getResources().getDisplayMetrics().density;
            Bitmap b = Bitmap.createBitmap((int) (780 * d), (int) (1240 * d), Bitmap.Config.ARGB_8888);
            Canvas k = new Canvas(b); k.drawColor(0xFF7C8AA5);
            float x = 10, y = 10, rowH = 0;
            for (float[] z : sizes) {
                RemoteViews v = BreakWidget.card(c, z[0], z[1], day, 12, "1 h 48 min", on ? 1798785000000L : 0);
                FrameLayout p = new FrameLayout(c);
                View w = v.apply(c, p);
                p.addView(w, new FrameLayout.LayoutParams(-1, -1));
                int pw = Math.round(z[0] * d), ph = Math.round(z[1] * d);
                p.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ph, View.MeasureSpec.EXACTLY));
                p.layout(0, 0, pw, ph);
                check(w, w, z, bad, d);
                if (x + z[0] > 770) { x = 10; y += rowH + 10; rowH = 0; }
                k.save(); k.translate(x * d, y * d); k.clipRect(0, 0, pw, ph); p.draw(k); k.restore();
                x += z[0] + 10; rowH = Math.max(rowH, z[1]);
            }
            bm[0] = b;
        } });
        String n = lang + "-" + fs + (on ? "-on" : "-off");
        FileOutputStream f = new FileOutputStream(new File(dir, n + ".png")); bm[0].compress(Bitmap.CompressFormat.PNG, 100, f); f.close();
        out(n + ": " + (bad.length() == 0 ? "ok" : bad.toString()));
    }
    void check(View root, View v, float[] z, StringBuilder bad, float d) {
        String at = " [" + (int) z[0] + "x" + (int) z[1] + "]";
        if (v instanceof TextView) {
            TextView t = (TextView) v; Rect r = new Rect(0, 0, v.getWidth(), v.getHeight());
            ((ViewGroup) root).offsetDescendantRectToMyCoords(v, r);
            if (r.top < 0 || r.bottom > root.getHeight()) bad.append(at).append("'").append(t.getText()).append("' sticks out ").append(r.top / d).append("..").append(r.bottom / d);
            android.text.Layout l = t.getLayout();
            if (l != null) {
                String q = t.getText().toString();
                for (int i = 0; i + 1 < l.getLineCount(); i++) { int e = l.getLineEnd(i); if (e > 0 && e < q.length() && Character.isLetter(q.charAt(e - 1)) && Character.isLetter(q.charAt(e))) bad.append(at).append("'").append(q).append("' breaks a word"); }
                for (int i = 0; i < l.getLineCount(); i++) if (l.getEllipsisCount(i) > 0) bad.append(at).append("'").append(t.getText()).append("' cut");
                if (l.getHeight() > v.getHeight() + 1) bad.append(at).append("'").append(t.getText()).append("' taller than its box");
            }
        }
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) check(root, ((ViewGroup) v).getChildAt(i), z, bad, d);
    }
}
