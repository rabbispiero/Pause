package app.pausebreak;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.window.OnBackInvokedDispatcher;
import android.view.View;
import android.view.ViewTreeObserver;
import android.webkit.WebView;

/** The breath, the picture and Open it. Shown over a paused app. */
public class PauseActivity extends Activity {
    static volatile boolean showing;
    static volatile long closedAt;
    private WebView web;
    private long shownAt;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // the color reaches every edge: no gray band over the navigation buttons on newer phones
        if (Build.VERSION.SDK_INT >= 29) {
            getWindow().setNavigationBarContrastEnforced(false);
            getWindow().setStatusBarContrastEnforced(false);
        }
        show(getIntent());
        // Android 13 and newer send Back here instead of onBackPressed
        if (Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        // The paused app jumped over this page on its own (apps like Instagram and Facebook do while
        // they start): just come back on top, with the breath going on where it was.
        if (i.getBooleanExtra("again", false) && web != null) return;
        show(i);
    }

    /** When this page last came on screen. */
    static volatile long resumedAt;
    /** When you last chose something on the page (a time, Never mind, back, home). */
    static volatile long letGoAt;

    /** You chose: the app may come to the front now without the pause coming back over it. */
    static void letGo() { letGoAt = System.currentTimeMillis(); }

    /** The app this pause is over, or "". */
    volatile String over = "";

    private void show(Intent i) {
        leaving = false;
        String o = i.getStringExtra("over");
        over = o == null ? "" : o;
        shownAt = System.currentTimeMillis();
        String q = i.getStringExtra("q");
        if (web != null) web.destroy();
        web = Web.make(this, q == null ? "" : q);
        setContentView(Web.fit(this, web, true));
    }

    private int resumes;

    @Override
    protected void onResume() { super.onResume(); showing = true; resumedAt = System.currentTimeMillis(); coverOffWhenDrawn(); }

    /**
     * The cover over the paused app comes off only once this page is really on screen.
     * It came off a fixed moment after the page started, and on a busy phone the app showed for a split second.
     */
    private void coverOffWhenDrawn() {
        final View d = getWindow().getDecorView();
        final boolean[] done = {false};
        final int mine = ++resumes;
        // only for this showing of the page: if it went behind the app and came back, the newer one decides
        final Runnable off = () -> { if (!done[0] && mine == resumes && showing) { done[0] = true; GuardService.pageShown(); } };
        final ViewTreeObserver.OnDrawListener drawn = new ViewTreeObserver.OnDrawListener() {
            @Override public void onDraw() {
                final ViewTreeObserver.OnDrawListener me = this;
                // one more frame, so the drawn page has reached the screen
                d.post(() -> { try { d.getViewTreeObserver().removeOnDrawListener(me); } catch (Exception ignored) { } d.postOnAnimation(off); });
            }
        };
        try { d.getViewTreeObserver().addOnDrawListener(drawn); d.invalidate(); } catch (Exception e) { off.run(); }
        // never wait long: the cover is the same color as the page, but it hides the breath
        d.postDelayed(off, 700);
    }

    @Override
    protected void onPause() {
        super.onPause();
        showing = false;
        closedAt = System.currentTimeMillis();
        // left without opening (home, recents): the page counts it as saying no.
        // The screen turning off doesn't count: you didn't decide anything.
        boolean awake = true;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
            awake = pm == null || pm.isInteractive();
        } catch (Exception ignored) { }
        if (web != null && !isFinishing() && awake) web.evaluateJavascript("window.__left&&window.__left()", null);
    }

    private boolean leaving;

    private void goHome() {
        if (leaving) return;
        leaving = true;
        letGo();
        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() { back(); }

    private void back() {
        // A back press that lands right as the page opens came from leaving the app, not from you
        if (System.currentTimeMillis() - shownAt < 800) return;
        // Back means never mind: count it first, then go home
        if (web == null) { goHome(); return; }
        web.evaluateJavascript("window.__left&&window.__left()", v -> goHome());
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::goHome, 400);
    }
}
