package app.pausebreak;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.PowerManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Watches which app is in front and shows the pause screen before a paused app or site. */
public class GuardService extends AccessibilityService {
    private static final String[][] BROWSERS = {
            {"com.android.chrome", "com.android.chrome:id/url_bar"},
            {"com.chrome.beta", "com.chrome.beta:id/url_bar"},
            {"com.brave.browser", "com.brave.browser:id/url_bar"},
            {"com.microsoft.emmx", "com.microsoft.emmx:id/url_bar"},
            {"com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser:id/location_bar_edit_text"},
            {"org.mozilla.firefox", "org.mozilla.firefox:id/mozac_browser_toolbar_url_view"},
    };

    private final Handler h = new Handler(Looper.getMainLooper());
    private final Set<String> skip = new HashSet<>();
    private String fg = "";
    private long fgSince = 0;
    /** When the visit to the app in front began (fgSince moves forward each time the time is saved). */
    private long visitSince = 0;
    private View cover;
    static volatile GuardService me;
    private int nudged = 0;
    private View note;
    private String lastShownKey = "";
    private long lastShownAt = 0;
    private long lastUrlCheck = 0;
    private long lastFrontCheck = 0;
    private long lastPartCheck = 0;

    /** Parts of apps you can close on their own, and how Pause spots each one on screen:
     *  bits of the screen's view names, and a bottom tab name that counts when that tab is selected. */
    private static final String[][] PARTS = {
            // package, part, view name bits (comma separated), tab name
            {"com.instagram.android", "reels", "clips_viewer,clips_video,root_clips_layout", "Reels"},
            {"com.instagram.android", "stories", "reel_viewer", ""},
            {"com.whatsapp", "status", "status_playback,status_viewer", "Updates"},
            {"com.whatsapp.w4b", "status", "status_playback,status_viewer", "Updates"},
            // Facebook names few of its views, so its Reels are spotted by the selected Reels tab
            {"com.facebook.katana", "reels", "", "Reels"},
            {"com.google.android.youtube", "shorts", "reel_recycler,reel_player,reel_watch,shorts_player", "Shorts"},
    };

    private int ticks = 0;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            saveTime();
            checkTimeUp();
            samplePart();
            Smart.check(GuardService.this);
            Plus.daily(GuardService.this);
            if (++ticks % 12 == 0) Quick.refresh(GuardService.this);
            h.postDelayed(this, 5000);
        }
    };

    @Override
    protected void onServiceConnected() {
        skip.add(getPackageName());
        skip.add("com.android.systemui");
        skip.add("android");
        try {
            InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            List<InputMethodInfo> list = im.getInputMethodList();
            for (InputMethodInfo i : list) skip.add(i.getPackageName());
        } catch (Exception ignored) { }
        Plus.ensure(this);
        me = this;
        h.postDelayed(tick, 5000);
        // Android can restart Pause It while a paused app is already open: look right away
        h.postDelayed(new Runnable() { public void run() {
            String front = frontPkg();
            if (front != null) onFront(front);
        } }, 1500);
    }

    /** Save time as it goes, about once a minute, so long visits and ones past midnight aren't lost. */
    private void saveTime() {
        if (fg.isEmpty() || !screenOn()) return;
        long now = System.currentTimeMillis();
        if (now - fgSince < 60_000L) return;
        Store.addSpent(this, fg, now - fgSince);
        Store.addHour(this, fg, fgSince, now);
        Store.addDayHours(this, fg, fgSince, now);
        fgSince = now;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        int type = e.getEventType();
        String pkg = e.getPackageName() == null ? null : e.getPackageName().toString();

        // Some apps open without a clear "new window" event (splash screens, coming back from
        // recents). So also look at which app is in front when the screen or its windows change.
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED || pkg == null) {
            String front = frontPkg();
            if (front != null) onFront(front);
            return;
        }

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (skip.contains(pkg) && !pkg.equals(getPackageName())) return;
            winPkg = pkg;
            winClass = e.getClassName() == null ? "" : e.getClassName().toString().toLowerCase();
            onFront(pkg);
        } else if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && !pkg.equals(fg)
                && !skip.contains(pkg) && (Store.guardedApps(this).containsKey(pkg) || Store.firstOnly(this).containsKey(pkg))) {
            // a paused app drew on screen before we heard it opened: check it's really in front
            long now = System.currentTimeMillis();
            if (now - lastFrontCheck > 250) {
                lastFrontCheck = now;
                String front = frontPkg();
                if (pkg.equals(front)) onFront(pkg);
            }
        }

        if ((type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                && hasParts(pkg)) {
            long now = System.currentTimeMillis();
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || now - lastPartCheck > 400) {
                lastPartCheck = now;
                checkParts(pkg);
            }
        }

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            String bar = urlBarId(pkg);
            if (bar != null) {
                long now = System.currentTimeMillis();
                if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && now - lastUrlCheck < 700) return;
                lastUrlCheck = now;
                checkSite(pkg, bar);
            }
        }
    }

    /** An app came to the front: count its time and pause it if it's one you picked. */
    private void onFront(String pkg) {
        if (skip.contains(pkg) && !pkg.equals(getPackageName())) return;
        boolean changed = !pkg.equals(fg);
        if (changed) {
            final long now = System.currentTimeMillis();
            // Saving the times waits a moment: the pause comes up first, so the app has less time to show.
            // (The saves run before the next screen change is looked at, so nothing reads old numbers.)
            final String was = fg;
            final long wasSince = fgSince;
            if (!was.isEmpty()) h.post(() -> {
                Store.addSpent(this, was, now - wasSince);
                Store.addHour(this, was, wasSince, now);
                Store.addDayHours(this, was, wasSince, now);
            });
            if (!fg.isEmpty()) leftAt.put(fg, now);
            // Smart help counts opens of paused apps (coming back within 30 seconds is the same visit)
            Long left = leftAt.get(pkg);
            if ((left == null || now - left > 30_000L) && Store.guardedApps(this).containsKey(pkg)) {
                final String opened = pkg;
                h.post(() -> Store.addOpen(this, opened, now));
            }
            fg = pkg;
            fgSince = now;
            visitSince = now;
            nudged = 0;
        }
        // a mode started from an app: leaving that app starts its last 30 seconds, coming back keeps it on.
        // A web app runs inside Chrome, so "which app" here looks past Chrome to the web app.
        String who = modeApp(pkg);
        boolean whoChanged = !who.equals(modeFg);
        if (whoChanged) {
            modeFg = who;
            Store.openRunFront(this, who);
            // While an app opens, Android can name the home screen or another window in front for a split second.
            // The card went away and came back each time, so it flickered. Now it waits a moment before going away.
            h.removeCallbacks(hideLater);
            if (ask != null && !who.equals(askPkg)) h.postDelayed(hideLater, 800);
            if (!who.equals(declined)) declined = "";
        }
        if (pkg.equals(getPackageName())) return;
        if (onCall()) return;
        if (jumpedOver(pkg)) { backOnTop(); return; }
        if (changed && otherBrowser(pkg) && (Store.blockAdult(this) || Store.blockGamble(this))) { closeBrowser(pkg); return; }
        String sl = Store.guardedApps(this).get(pkg);
        if (sl != null ? guardApp(pkg, sl, OPENED) : askFirst(pkg)) return;
        if (whoChanged) maybeAsk(who);
    }

    /** "First things first" for an app you don't pause: the list once a day, then it simply opens. */
    private boolean askFirst(String pkg) {
        String id = Store.firstOnly(this).get(pkg);
        // never before the home screen: Not yet goes there
        if (id == null || pkg.equals(Store.homeApp(this))) return false;
        return show("first:" + id, "?app=" + Uri.encode(id) + "&then=open&only=1");
    }

    // ---------- web apps added to the home screen from Chrome (like Daily Seder)
    // They have their own icon, but once open they run inside Chrome, so Android says Chrome is in front.
    // The card asked for the web app, then Chrome came up a moment later and the card went away: it only flashed.
    private String modeFg = "";
    private final java.util.Map<String, String> hostOf = new java.util.HashMap<>();

    /** The browser a web app runs in, like "com.android.chrome", or null for a normal app. */
    private String webHost(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        if (hostOf.containsKey(pkg)) return hostOf.get(pkg);
        String host = null;
        try {
            android.content.pm.ApplicationInfo ai = getPackageManager()
                    .getApplicationInfo(pkg, android.content.pm.PackageManager.GET_META_DATA);
            if (ai.metaData != null) host = ai.metaData.getString("org.chromium.webapk.shell_apk.runtimeHost");
        } catch (Exception ignored) { }
        if (host == null && pkg.startsWith("org.chromium.webapk")) host = "com.android.chrome";
        hostOf.put(pkg, host);
        return host;
    }

    /** The app that counts for modes: pkg, or the web app showing inside it when pkg is its browser. */
    private String modeApp(String pkg) {
        java.util.Map<String, String> apps = new java.util.LinkedHashMap<>(); // web app -> its name
        org.json.JSONObject run = Store.openRun(this);
        if (run != null) apps.put(run.optString("app"), run.optString("appName"));
        org.json.JSONArray ms = Store.state(this).optJSONArray("modes");
        if (ms != null) for (int i = 0; i < ms.length(); i++) {
            org.json.JSONObject m = ms.optJSONObject(i), w = m == null ? null : m.optJSONObject("open");
            org.json.JSONArray as = w == null || !w.optBoolean("on", false) ? null : w.optJSONArray("apps");
            if (as != null) for (int k = 0; k < as.length(); k++) {
                org.json.JSONObject a = as.optJSONObject(k);
                if (a != null && !apps.containsKey(a.optString("p"))) apps.put(a.optString("p"), a.optString("n"));
            }
        }
        java.util.List<String> mine = new java.util.ArrayList<>();
        for (String a : apps.keySet()) if (pkg.equals(webHost(a))) mine.add(a);
        if (mine.isEmpty()) return pkg;
        AccessibilityNodeInfo root = null;
        try { root = getRootInActiveWindow(); } catch (Exception ignored) { }
        // an address bar means the browser itself, not a web app
        String bar = urlBarId(pkg);
        if (root != null && pkg.equals(String.valueOf(root.getPackageName())) && bar != null) {
            try {
                for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByViewId(bar)) if (n.isVisibleToUser()) return pkg;
            } catch (Exception ignored) { }
        }
        // the web app's own name on its window or page
        java.util.List<String> names = frontNames(root);
        for (String a : mine) {
            String n = apps.get(a).trim().toLowerCase();
            if (n.isEmpty()) continue;
            for (String t : names) if (t.startsWith(n) || t.endsWith(n)) return a;
        }
        // just opened from its own icon: it was in front a moment ago, now Chrome shows it
        if (mine.contains(modeFg)) return modeFg;
        return pkg;
    }

    /** The front window's title and the page title, lower case. */
    private java.util.List<String> frontNames(AccessibilityNodeInfo root) {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (AccessibilityWindowInfo w : ws) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION && (w.isActive() || w.isFocused())
                        && w.getTitle() != null) out.add(w.getTitle().toString().trim().toLowerCase());
            }
        } catch (Exception ignored) { }
        // the page title sits on the web view near the top of the screen
        java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        java.util.ArrayDeque<Integer> d = new java.util.ArrayDeque<>();
        if (root != null) { q.add(root); d.add(0); }
        int seen = 0;
        while (!q.isEmpty() && seen < 40) {
            AccessibilityNodeInfo n = q.poll();
            int depth = d.poll();
            seen++;
            if (n == null) continue;
            CharSequence c = n.getClassName();
            if (c != null && c.toString().endsWith("WebView")) {
                if (n.getText() != null) out.add(n.getText().toString().trim().toLowerCase());
                if (n.getContentDescription() != null) out.add(n.getContentDescription().toString().trim().toLowerCase());
            }
            if (depth < 6) for (int i = 0; i < n.getChildCount(); i++) { q.add(n.getChild(i)); d.add(depth + 1); }
        }
        return out;
    }

    // ---------- open an app, start a mode: a small card asks first
    private View ask;
    private String askPkg = "";
    /** You tapped Not now for this app: don't ask again until you've gone to another app. */
    private String declined = "";

    private void maybeAsk(String pkg) {
        if (ask != null && !pkg.equals(askPkg)) hideAsk(); // the last app's card, still waiting its moment to go
        if (ask != null || PauseActivity.showing || pkg.equals(declined) || onCall()) return;
        org.json.JSONObject m = Store.openTrigger(this, pkg);
        if (m == null) return;
        for (org.json.JSONObject r : Store.runs(this)) if (m.optString("id").equals(r.optString("id"))) return;
        showAsk(m, pkg);
    }

    private void showAsk(final org.json.JSONObject m, final String pkg) {
        try {
            final WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm == null) return;
            float dp = getResources().getDisplayMetrics().density;
            boolean day = !"night".equals(Store.state(this).optString("look", "day"));
            int card = day ? 0xFFFFFFFF : 0xFF161D38, ink = day ? 0xFF1B1D33 : 0xFFF2F2F7, sub = day ? 0xFF5A5F75 : 0xFFA9AEC0;
            int line = day ? 0xFFE8E2D8 : 0xFF26304F, teal = day ? 0xFF0B7F6B : 0xFF3FCFB7, onTeal = day ? 0xFFFFFFFF : 0xFF0D1226;
            final String name = m.optString("name"), appName = m.optString("appName");
            android.widget.LinearLayout box = new android.widget.LinearLayout(this);
            box.setOrientation(android.widget.LinearLayout.VERTICAL);
            int pad = (int) (20 * dp);
            box.setPadding(pad, (int) (18 * dp), pad, pad);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(card);
            bg.setCornerRadius(26 * dp);
            bg.setStroke((int) Math.max(1, dp), line);
            box.setBackground(bg);
            if (android.os.Build.VERSION.SDK_INT >= 21) box.setElevation(10 * dp);

            TextView t = new TextView(this);
            t.setText(Lang.of(this).getString(R.string.start_q, modeTag(this, name)));
            t.setTextColor(ink);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            box.addView(t);

            TextView st = new TextView(this);
            st.setText(Lang.of(this).getString(R.string.close_while, whatLine(this, m), appName));
            st.setTextColor(sub);
            st.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            st.setPadding(0, (int) (4 * dp), 0, (int) (16 * dp));
            box.addView(st);

            android.widget.LinearLayout row = new android.widget.LinearLayout(this);
            row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            TextView go = button(Lang.of(this).getString(R.string.start), teal, onTeal, teal, dp);
            TextView no = button(Lang.of(this).getString(R.string.not_now), card, ink, line, dp);
            android.widget.LinearLayout.LayoutParams lp1 = new android.widget.LinearLayout.LayoutParams(0, (int) (50 * dp), 1f);
            android.widget.LinearLayout.LayoutParams lp2 = new android.widget.LinearLayout.LayoutParams(0, (int) (50 * dp), 1f);
            lp2.leftMargin = (int) (10 * dp);
            row.addView(go, lp1);
            row.addView(no, lp2);
            box.addView(row);

            go.setOnClickListener(v -> {
                hideAsk();
                Store.startOpenRun(this, m, pkg, appName);
                showNote(Lang.of(this).getString(R.string.x_is_on, modeTag(this, name)));
            });
            no.setOnClickListener(v -> { declined = pkg; hideAsk(); });

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.BOTTOM;
            int side = (int) (14 * dp);
            android.widget.FrameLayout wrap = new android.widget.FrameLayout(this);
            wrap.setPadding(side, 0, side, (int) (28 * dp));
            wrap.setClipToPadding(false);
            wrap.addView(box);
            wrap.setAlpha(0f);
            wm.addView(wrap, lp);
            ask = wrap;
            askPkg = pkg;
            wrap.animate().alpha(1f).setDuration(200).start();
            // left alone, it goes away by itself after 30 sec, like Not now
            final View mine = wrap;
            h.postDelayed(() -> { if (ask == mine) { declined = pkg; hideAsk(); } }, 30000);
        } catch (Exception ignored) { }
    }

    private TextView button(String label, int fill, int fgc, int edge, float dp) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setGravity(Gravity.CENTER);
        b.setTextColor(fgc);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(16 * dp);
        d.setStroke((int) Math.max(1, dp), edge);
        b.setBackground(d);
        b.setClickable(true);
        return b;
    }

    private final Runnable hideLater = new Runnable() { public void run() { hideAsk(); } };

    /** A Pause It page (the pause, or the app itself) is on screen, not just one of its small cards. */
    private boolean ownPageUp() {
        if (PauseActivity.showing) return true;
        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (AccessibilityWindowInfo w : ws) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r != null && getPackageName().equals(String.valueOf(r.getPackageName()))) return true;
            }
        } catch (Exception ignored) { }
        return false;
    }

    private void hideAsk() {
        h.removeCallbacks(hideLater);
        if (ask == null) return;
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm != null) wm.removeView(ask);
        } catch (Exception ignored) { }
        ask = null;
        askPkg = "";
    }

    /** "Davening" -> "Davening mode", "Work mode" stays. Keep in step with modeTag in index.html. */
    static String modeTag(android.content.Context c, String n) {
        if (n.toLowerCase().endsWith("mode")) return n;
        return Lang.of(c).getString(R.string.x_mode, n);
    }

    /** "WhatsApp, Instagram and YouTube" from a mode's apps and websites. */
    private static String whatLine(android.content.Context c, org.json.JSONObject m) {
        java.util.List<String> n = new java.util.ArrayList<>();
        org.json.JSONArray a = m.optJSONArray("apps"), w = m.optJSONArray("sites");
        if (a != null) for (int i = 0; i < a.length(); i++) { org.json.JSONObject x = a.optJSONObject(i); if (x != null) n.add(x.optString("n")); }
        if (w != null) for (int i = 0; i < w.length(); i++) n.add(w.optString(i));
        if (n.isEmpty()) return Lang.of(c).getString(R.string.its_apps);
        if (n.size() == 1) return n.get(0);
        if (n.size() <= 3) return Lang.of(c).getString(R.string.x_and_y, android.text.TextUtils.join(", ", n.subList(0, n.size() - 1)), n.get(n.size() - 1));
        return Lang.of(c).getString(R.string.x_y_more, n.get(0), n.get(1), n.size() - 2);
    }

    // ---------- phone calls are never paused
    // While a call rings or is going on (a phone call, or a WhatsApp, Messenger or other app call),
    // no pause, no closed-app page and no Start card shows. Needs no permission: the phone's sound mode
    // says when a call is on, and the call screen itself is let through even before that.
    private String winPkg = "", winClass = "";
    private static final String[] CALL_APPS = {
            "com.android.server.telecom", "com.android.incallui", "com.samsung.android.incallui",
            "com.google.android.dialer", "com.android.dialer", "com.samsung.android.dialer",
    };
    private static final String[] CALL_SCREENS = {"voip", "incall", "callactivity", "callscreen", "incomingcall", "ongoingcall", ".rtc.", ".calling."};

    private boolean onCall() {
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            int m = am == null ? 0 : am.getMode();
            // ringing, a phone call, an app call (WhatsApp and the like), call screening
            if (m >= android.media.AudioManager.MODE_RINGTONE && m <= 6) return true;
        } catch (Exception ignored) { }
        String front = fg;
        if (isCallApp(front)) return true;
        // a call screen inside an app, like WhatsApp's incoming call
        if (!winPkg.isEmpty() && winPkg.equals(front)) {
            for (String c : CALL_SCREENS) if (winClass.contains(c)) return true;
        }
        return false;
    }

    private String dialer;

    private boolean isCallApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        for (String c : CALL_APPS) if (c.equals(pkg)) return true;
        if (dialer == null) {
            dialer = "";
            try {
                android.telecom.TelecomManager tm = (android.telecom.TelecomManager) getSystemService(TELECOM_SERVICE);
                if (tm != null && tm.getDefaultDialerPackage() != null) dialer = tm.getDefaultDialerPackage();
            } catch (Exception ignored) { }
        }
        return pkg.equals(dialer);
    }

    /** The app that owns the window you're using now. */
    private String frontPkg() {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null && root.getPackageName() != null) {
                String p = root.getPackageName().toString();
                // Pause It's own small cards float over the app. Touching one made Android call it the window in front,
                // so the Start card thought you'd left the app and went away under your finger. Only Pause It's real pages count.
                if (!skip.contains(p) || (p.equals(getPackageName()) && ownPageUp())) return p;
            }
            List<AccessibilityWindowInfo> ws = getWindows();
            if (ws != null) for (AccessibilityWindowInfo w : ws) {
                if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || !(w.isActive() || w.isFocused())) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r != null && r.getPackageName() != null) return r.getPackageName().toString();
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static final int OPENED = 0, TIME_UP = 1, FREE_USED = 2;
    private String warned = "";

    /** Pause an app: when it opens, when the time you picked runs out, or when its free minutes are used. */
    private boolean guardApp(String pkg, String sl, int why) {
        long now = System.currentTimeMillis();
        long cap = Store.capMs(this, sl);
        boolean capHit = cap > 0 && spentNow(pkg) >= cap;
        boolean closed = capHit || Store.appClosed(this, sl);
        if (!closed && now < Store.allowed(this, "app:" + sl)) return false;
        boolean askOnly = false;
        if (!closed && why == OPENED) {
            int d = Store.delay(this, sl);
            // no pause right now: it's off for this app, or there are free minutes left this hour
            boolean off = Store.pauseOff(this, sl);
            long free = off ? 0 : d * 60000L - hourUsed(pkg);
            if (off || free > 0) {
                // A time you picked earlier that's long over doesn't count for this visit. It stayed written down,
                // and a few seconds after the app opened it looked like your time had just run out.
                if (Store.allowed(this, "app:" + sl) > 0) Store.allow(this, "app:" + sl, 0);
                if (!Store.firstDue(this, sl)) return false;
                // "First things first" still asks, then the app opens as it would have
                // (with under a minute of free time left it asks How long? next, so no pause comes up right after)
                askOnly = off || free >= 60000L;
            }
        }
        String q = "?app=" + Uri.encode(sl) + "&spent=" + spentNow(pkg) / 60000;
        if (capHit) q += "&cap=1";
        if (askOnly) q += "&then=open";
        if (!closed && why == TIME_UP) q += "&up=1";
        if (!closed && why == FREE_USED) q += "&free=" + Store.delay(this, sl);
        return show("app:" + sl, q);
    }

    /** Time in this app today, counting the visit going on now. */
    private long spentNow(String pkg) {
        long ms = Store.spentMs(this, pkg);
        if (pkg.equals(fg)) ms += System.currentTimeMillis() - fgSince;
        return ms;
    }

    /** Time in this app this hour, counting the visit going on now. */
    private long hourUsed(String pkg) {
        long ms = Store.hourMs(this, pkg);
        if (pkg.equals(fg)) {
            long now = System.currentTimeMillis();
            ms += now - Math.max(fgSince, Store.hourStart(now));
        }
        return ms;
    }

    private static boolean hasParts(String pkg) {
        for (String[] p : PARTS) if (p[0].equals(pkg)) return true;
        return false;
    }

    /** A closed part (like Reels) is on screen: go back out of it and say until when. */
    private long partHoldUntil = 0;

    private void checkParts(String pkg) {
        if (PauseActivity.showing || System.currentTimeMillis() < partHoldUntil) return;
        String sl = Store.guardedApps(this).get(pkg);
        if (sl == null) return;
        AccessibilityNodeInfo root = null;
        for (String[] p : PARTS) {
            if (!p[0].equals(pkg) || !Store.closedNow(Store.partTimes(this, sl, p[1]))) continue;
            if (root == null) {
                root = getRootInActiveWindow();
                if (root == null || root.getPackageName() == null || !pkg.equals(root.getPackageName().toString())) return;
            }
            if (onScreen(root, p[2].split(","), p[3])) {
                // Leave the part first, then show the page once the back has landed in the app.
                // Showing at once let the back press hit the page (or a second back fire) and the page got lost.
                partHoldUntil = System.currentTimeMillis() + 1500;
                performGlobalAction(GLOBAL_ACTION_BACK);
                final String key = "part:" + sl + ":" + p[1], q = "?app=" + Uri.encode(sl) + "&part=" + p[1];
                h.postDelayed(new Runnable() { public void run() { lastShownKey = ""; show(key, q); } }, 350);
                return;
            }
        }
    }

    private int seen;
    private final Map<String, Long> leftAt = new java.util.HashMap<>();
    private long lastSample = 0;

    /** Smart help: about every 15 seconds, note which part (like Reels) is on screen in a paused app. */
    private void samplePart() {
        long now = System.currentTimeMillis();
        if (now - lastSample < 15_000L) return;
        long gap = lastSample == 0 ? 15_000L : Math.min(30_000L, now - lastSample);
        lastSample = now;
        if (fg.isEmpty() || PauseActivity.showing || !hasParts(fg) || !screenOn() || !Store.guardedApps(this).containsKey(fg)) return;
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null || root.getPackageName() == null || !fg.equals(root.getPackageName().toString())) return;
            for (String[] p : PARTS) {
                if (!p[0].equals(fg)) continue;
                if (onScreen(root, p[2].split(","), p[3])) { Store.addPart(this, fg, p[1], now, gap / 1000); return; }
            }
        } catch (Exception ignored) { }
    }

    private boolean onScreen(AccessibilityNodeInfo root, String[] bits, String tab) {
        seen = 0;
        return look(root, bits, tab, 0);
    }

    private boolean look(AccessibilityNodeInfo n, String[] bits, String tab, int depth) {
        if (n == null || depth > 45 || ++seen > 2500) return false;
        String id = n.getViewIdResourceName();
        if (id != null && n.isVisibleToUser()) {
            int k = id.indexOf(":id/");
            String nm = k >= 0 ? id.substring(k + 4) : id;
            for (String b : bits) if (!b.isEmpty() && nm.contains(b)) return true;
        }
        if (!tab.isEmpty() && n.isVisibleToUser()) {
            CharSequence d = n.getContentDescription(), t = n.getText();
            boolean named = (d != null && startsWord(d.toString(), tab)) || (t != null && t.toString().trim().equalsIgnoreCase(tab));
            if (named) {
                AccessibilityNodeInfo up = n.getParent();
                if (n.isSelected() || (up != null && up.isSelected())) return true;
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) {
            if (look(n.getChild(i), bits, tab, depth + 1)) return true;
        }
        return false;
    }

    /** "Reels" or "Reels, tab 4 of 5", but not "Reels you might like". */
    private static boolean startsWord(String s, String w) {
        s = s.trim();
        if (!s.regionMatches(true, 0, w, 0, w.length())) return false;
        if (s.length() == w.length()) return true;
        char c = s.charAt(w.length());
        return c == ',' || c == '.' || c == ';';
    }

    private long siteHoldUntil = 0;

    private void checkSite(String pkg, String barId) {
        if (PauseActivity.showing || System.currentTimeMillis() < siteHoldUntil) return;
        String[] sites = Store.sites(this);
        Map<String, String> linked = Store.linkedSites(this);
        java.util.List<String> runSites = Store.runSites(this);
        boolean ba = Store.blockAdult(this), bg = Store.blockGamble(this);
        if (!ba && !bg) Block.drop();
        if (sites.length == 0 && linked.isEmpty() && runSites.isEmpty() && !ba && !bg) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByViewId(barId);
        if (nodes == null || nodes.isEmpty()) return;
        AccessibilityNodeInfo bar = nodes.get(0);
        if (bar.isFocused()) return; // still typing
        CharSequence t = bar.getText();
        if (t == null) return;
        String host = host(t.toString());
        // Block adult sites (and gambling, if on): move off the page, then the calm "Let's skip this one"
        String why = Block.hit(this, t.toString(), ba, bg);
        if (why != null) { leaveSite(pkg, "block:" + why, "?skip=" + why); return; }
        for (String s : sites) {
            if (s.isEmpty()) continue;
            if (host.equals(s) || host.endsWith("." + s)) {
                if (Store.siteClosed(this, s)) { leaveSite(pkg, "site:" + s, "?site=" + Uri.encode(s)); return; }
                if (System.currentTimeMillis() < Store.allowed(this, "site:" + s)) return;
                show("site:" + s, "?site=" + Uri.encode(s));
                return;
            }
        }
        // websites closed by a running mode, even ones that aren't on the pause list
        for (String s : runSites) {
            if (host.equals(s) || host.endsWith("." + s)) { leaveSite(pkg, "site:" + s, "?site=" + Uri.encode(s)); return; }
        }
        // the website of a paused app closes while the app is closed (closed hours or a break)
        for (Map.Entry<String, String> e : linked.entrySet()) {
            String s = e.getKey();
            if (host.equals(s) || host.endsWith("." + s)) {
                if (Store.appClosed(this, e.getValue())) leaveSite(pkg, "site:" + s, "?app=" + Uri.encode(e.getValue()) + "&via=" + Uri.encode(s));
                return;
            }
        }
    }

    /**
     * A closed website is on screen. Move the browser off it first (to a plain Google page in its own tab),
     * then say until when. Otherwise the browser stays on the closed site and can't be used for anything else.
     */
    private void leaveSite(String pkg, final String key, final String q) {
        siteHoldUntil = System.currentTimeMillis() + 2500;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/"))
                    .setPackage(pkg)
                    .putExtra(android.provider.Browser.EXTRA_APPLICATION_ID, getPackageName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            performGlobalAction(GLOBAL_ACTION_BACK);
        }
        h.postDelayed(new Runnable() { public void run() { lastShownKey = ""; show(key, q); } }, 600);
    }

    // ---------- while a block is on, browsers Pause It can't read close
    private Set<String> browsers;
    private long browsersAt = 0;

    /** A web browser that isn't one Pause It can read (any app that opens every web link). */
    private boolean otherBrowser(String pkg) {
        if (urlBarId(pkg) != null) return false;
        long now = System.currentTimeMillis();
        if (browsers == null || now - browsersAt > 10 * 60_000L) {
            Set<String> b = new HashSet<>();
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/"))
                        .addCategory(Intent.CATEGORY_BROWSABLE);
                for (android.content.pm.ResolveInfo r : getPackageManager().queryIntentActivities(i, android.content.pm.PackageManager.MATCH_ALL)) {
                    if (r.activityInfo != null) b.add(r.activityInfo.packageName);
                }
            } catch (Exception ignored) { }
            b.remove(getPackageName());
            b.remove("android");
            for (String[] x : BROWSERS) b.remove(x[0]);
            browsers = b;
            browsersAt = now;
        }
        return browsers.contains(pkg);
    }

    private void closeBrowser(String pkg) {
        if (PauseActivity.showing) return;
        String name;
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            name = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) { name = ""; }
        performGlobalAction(GLOBAL_ACTION_HOME);
        final String q = "?skip=browser&n=" + Uri.encode(name);
        h.postDelayed(new Runnable() { public void run() { lastShownKey = ""; show("block:browser", q); } }, 400);
    }

    /** While an app is open: pause again when the time you picked runs out, or when its free minutes are used. */
    private void checkTimeUp() {
        if (!fg.isEmpty() && !screenOn()) {
            // the phone is locked: stop counting until an app is in front again
            long now = System.currentTimeMillis();
            Store.addSpent(this, fg, now - fgSince);
            Store.addHour(this, fg, fgSince, now);
            Store.addDayHours(this, fg, fgSince, now);
            fg = "";
            nudged = 0;
            return;
        }
        if (fg.isEmpty() || PauseActivity.showing) return;
        String sl = Store.guardedApps(this).get(fg);
        if (sl == null) return;
        long now = System.currentTimeMillis();
        if (Store.appClosed(this, sl)) { guardApp(fg, sl, OPENED); return; }
        headsUp(sl, now);
        long cap = Store.capMs(this, sl);
        if (cap > 0) {
            long sp = spentNow(fg);
            if (sp >= cap) { guardApp(fg, sl, OPENED); return; }
            // a heads-up 5 min before the daily limit closes it
            String wk = sl + Store.day() + cap;
            if (cap >= 15 * 60000L && cap - sp <= 5 * 60000L && !wk.equals(warned)) {
                warned = wk;
                showNote(Lang.of(this).getString(R.string.five_left, Store.appName(this, sl)));
            }
        }
        if (Store.pauseOff(this, sl)) { longStay(sl, now); return; }
        long until = Store.allowed(this, "app:" + sl);
        int d = Store.delay(this, sl);
        if (until > 0 && now >= until) {
            // it ran out before this visit began, and there are free minutes now (like after a call): nothing to end
            if (until < visitSince && d > 0 && hourUsed(fg) < d * 60000L) { Store.allow(this, "app:" + sl, 0); return; }
            // the picked time is used up: it counts once, so free minutes work again next hour
            if (guardApp(fg, sl, TIME_UP)) Store.allow(this, "app:" + sl, 0);
            return;
        }
        if (d > 0 && now >= until && hourUsed(fg) >= d * 60000L) guardApp(fg, sl, FREE_USED);
    }

    private String soonWarned = "";

    /** "Pause It starting soon" about a minute before the time runs out, for apps where you turned it on. */
    private void headsUp(String sl, long now) {
        if (!Store.soonOn(this, sl)) return;
        long left = Long.MAX_VALUE;
        long until = Store.allowed(this, "app:" + sl);
        if (until > now) left = until - now; // the time you picked
        else if (!Store.pauseOff(this, sl)) {
            int d = Store.delay(this, sl);
            if (d > 0) { long l = d * 60000L - hourUsed(fg); if (l > 0) left = l; } // free minutes this hour
        }
        long cap = Store.capMs(this, sl);
        if (cap > 0) { long l = cap - spentNow(fg); if (l > 0) left = Math.min(left, l); } // the daily limit
        if (left > 65_000L) return;
        String k = sl + ":" + (now + left) / 60000L;
        if (k.equals(soonWarned)) return;
        soonWarned = k;
        showSoon();
    }

    /** A tiny see-through pill at the top for 3 seconds, then it fades. Nothing to tap. */
    private void showSoon() {
        try {
            final WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm == null) return;
            float dp = getResources().getDisplayMetrics().density;
            TextView t = new TextView(this);
            t.setText(Lang.of(this).getString(R.string.starting_soon));
            t.setTextColor(0xFFFFFFFF);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            int px = (int) (14 * dp), py = (int) (6 * dp);
            t.setPadding(px, py, px, py);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0x99000000);
            bg.setCornerRadius(16 * dp);
            t.setBackground(bg);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = (int) (40 * dp);
            t.setAlpha(0f);
            wm.addView(t, lp);
            t.animate().alpha(1f).setDuration(200).start();
            final View v = t;
            h.postDelayed(() -> v.animate().alpha(0f).setDuration(300).withEndAction(() -> {
                try { wm.removeView(v); } catch (Exception ignored) { }
            }).start(), 3000);
        } catch (Exception ignored) { }
    }

    /** No pause for this app: a small note after every so many minutes in a row instead. */
    private void longStay(String sl, long now) {
        int every = Store.nudge(this);
        if (every <= 0) return;
        long mins = (now - visitSince) / 60000;
        if (mins >= (long) every * (nudged + 1)) {
            nudged++;
            showNote(Lang.of(this).getString(R.string.min_on, (int) mins, Store.appName(this, sl)));
        }
    }

    /** A short note at the top of the screen, from the tile or the widget. */
    static void note(final String text) {
        final GuardService g = me;
        if (g != null) g.h.post(() -> g.showNote(text));
    }

    private boolean screenOn() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Exception e) {
            return true;
        }
    }

    private void showNote(String text) {
        try {
            final WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm == null) return;
            if (note != null) { try { wm.removeView(note); } catch (Exception ignored) { } note = null; }
            float dp = getResources().getDisplayMetrics().density;
            TextView t = new TextView(this);
            t.setText(text);
            t.setTextColor(0xFFFFFFFF);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            int px = (int) (18 * dp), py = (int) (10 * dp);
            t.setPadding(px, py, px, py);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xEB141A2E);
            bg.setCornerRadius(22 * dp);
            t.setBackground(bg);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = (int) (48 * dp);
            t.setAlpha(0f);
            wm.addView(t, lp);
            note = t;
            t.animate().alpha(1f).setDuration(250).start();
            final View v = t;
            h.postDelayed(() -> v.animate().alpha(0f).setDuration(400).withEndAction(() -> {
                try { wm.removeView(v); } catch (Exception ignored) { }
                if (note == v) note = null;
            }).start(), 4000);
        } catch (Exception ignored) { }
    }

    private boolean show(String key, String q) {
        long now = System.currentTimeMillis();
        if (PauseActivity.showing || onCall()) return false;
        if (key.equals(lastShownKey) && now - lastShownAt < 1200 && PauseActivity.closedAt < lastShownAt) return false;
        lastShownKey = key;
        lastShownAt = now;
        pauseFor = fg;
        pauseQ = q;
        pauseAt = now;
        coverOn();
        closePip();
        Intent i = new Intent(this, PauseActivity.class)
                .putExtra("q", q)
                .putExtra("over", fg) // the app under the pause, to go back to it as it was
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        startActivity(i);
        // look again in a moment too, in case the app comes up over the pause without telling us
        h.removeCallbacks(lookAgain);
        h.postDelayed(lookAgain, 900);
        h.postDelayed(lookAgain, 2000);
        return true;
    }

    /** "Close floating videos" (off unless turned on in Settings): a video in a small window closes when the pause shows. */
    private void closePip() {
        if (!Store.state(this).optBoolean("closePip", false)) return;
        try {
            List<AccessibilityWindowInfo> ws = getWindows();
            if (ws == null) return;
            for (AccessibilityWindowInfo w : ws) {
                if (!w.isInPictureInPictureMode()) continue;
                AccessibilityNodeInfo n = w.getRoot();
                if (n == null) continue;
                // Android's own small video window takes "dismiss", the same as its close button
                n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS.getId());
            }
        } catch (Exception ignored) { }
    }

    private final Runnable lookAgain = new Runnable() {
        @Override
        public void run() {
            String f = frontPkg();
            if (f != null && jumpedOver(f)) backOnTop();
        }
    };

    // ---------- the paused app jumping over its own pause
    // Apps like Instagram and Facebook open a first screen, then their real one a moment later.
    // The pause shows over the first screen, then the real one came up over the pause: the screen
    // went white, the app showed, then the pause started over. Now the same pause comes straight back on top.
    private String pauseFor = "", pauseQ = "";
    private long pauseAt = 0, lastBack = 0;

    /** The pause for this app opened a moment ago, you haven't chosen yet, and the app is in front of it. */
    private boolean jumpedOver(String pkg) {
        long now = System.currentTimeMillis();
        if (!pkg.equals(pauseFor) || now - pauseAt > 6000 || PauseActivity.letGoAt >= pauseAt) return false;
        if (PauseActivity.showing || now - lastBack < 600) return false;
        // the page came up and then went behind the app, or it still isn't up after a moment
        if (PauseActivity.resumedAt < pauseAt && now - pauseAt < 700) return false;
        return pkg.equals(frontPkg());
    }

    /** Put the same pause back on top (it keeps its breath going), with the cover hiding the app meanwhile. */
    private void backOnTop() {
        if (onCall()) return;
        lastBack = System.currentTimeMillis();
        coverOn();
        try {
            startActivity(new Intent(this, PauseActivity.class)
                    .putExtra("q", pauseQ)
                    .putExtra("over", pauseFor)
                    .putExtra("again", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION
                            | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
        } catch (Exception ignored) { }
    }

    private static String urlBarId(String pkg) {
        for (String[] b : BROWSERS) if (b[0].equals(pkg)) return b[1];
        return null;
    }

    static String host(String v) {
        String s = v.trim().toLowerCase();
        s = s.replaceFirst("^[a-z]+://", "").replaceFirst("^www\\.", "");
        int cut = s.length();
        for (char c : new char[]{'/', '?', '#', ' '}) {
            int k = s.indexOf(c);
            if (k >= 0 && k < cut) cut = k;
        }
        return s.substring(0, cut);
    }

    /** Cover the screen at once, so the paused app doesn't show while the pause page opens. */
    private void coverOn() {
        try {
            final WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm == null) return;
            coverOff();
            boolean day = !"night".equals(Store.state(this).optString("look", "day"));
            View v = new View(this);
            v.setBackgroundColor(android.graphics.Color.parseColor(day ? Web.DAY : Web.NIGHT));
            // Touches pass through, so even if it ever stayed up, the phone keeps working
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.OPAQUE);
            // Reach every edge: under the status bar, the navigation bar and the camera cutout too.
            // Without this, newer Android keeps the cover clear of the bars and the app showed at the top and bottom.
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                lp.setFitInsetsTypes(0);
                lp.setFitInsetsSides(0);
                lp.setFitInsetsIgnoringVisibility(true);
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            } else if (android.os.Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            wm.addView(v, lp);
            cover = v;
            final View mine = v;
            // never longer than 2.5 sec
            h.postDelayed(new Runnable() { public void run() { if (cover == mine) coverOff(); } }, 2500);
        } catch (Exception ignored) { }
    }

    private void coverOff() {
        if (cover == null) return;
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm != null) wm.removeView(cover);
        } catch (Exception ignored) { }
        cover = null;
    }

    /** The pause page is showing: take the cover away. */
    static void pageShown() {
        final GuardService g = me;
        if (g == null) return;
        // only the cover that was up now: a new one (the app jumped over again) stays until its own page shows
        final View c = g.cover;
        if (c == null) return;
        g.h.postDelayed(new Runnable() { public void run() { if (g.cover == c) g.coverOff(); } }, 80);
    }

    /**
     * The pause page closed so the app under it comes back exactly where you were.
     * If that app doesn't come back by itself (Android closed it meanwhile), open it.
     */
    static void cameBack(final String pkg, final Intent launch) {
        final GuardService g = me;
        if (g == null) return;
        g.h.postDelayed(new Runnable() { public void run() {
            if (pkg.equals(g.fg) || launch == null) return;
            try { g.startActivity(launch); } catch (Exception ignored) { }
        } }, 900);
    }

    @Override
    public void onInterrupt() { }

    @Override
    public void onDestroy() {
        h.removeCallbacks(tick);
        h.removeCallbacks(lookAgain);
        coverOff();
        hideAsk();
        if (me == this) me = null;
        super.onDestroy();
    }
}
