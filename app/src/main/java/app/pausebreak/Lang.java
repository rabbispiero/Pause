package app.pausebreak;

import android.content.Context;
import android.content.res.Configuration;

import java.util.Locale;

/** The language you picked in Settings, or the phone's language when you didn't pick one. */
final class Lang {
    private Lang() { }

    /** "", or a code like "es" or "he". */
    static String picked(Context c) {
        try { return Store.prefs(c).getString("lang", ""); } catch (Exception e) { return ""; }
    }

    static void set(Context c, String code) {
        Store.prefs(c).edit().putString("lang", code == null ? "" : code).apply();
    }

    /** A context whose words come in the picked language. */
    static Context of(Context c) {
        String l = picked(c);
        if (l.isEmpty()) return c;
        try {
            Configuration cf = new Configuration(c.getResources().getConfiguration());
            cf.setLocale(new Locale(l));
            return c.createConfigurationContext(cf);
        } catch (Exception e) { return c; }
    }
}
