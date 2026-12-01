package app.pausebreak;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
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
        show(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        show(i);
    }

    private void show(Intent i) {
        leaving = false;
        shownAt = System.currentTimeMillis();
        String q = i.getStringExtra("q");
        if (web != null) web.destroy();
        web = Web.make(this, q == null ? "" : q);
        setContentView(Web.fit(this, web));
    }

    @Override
    protected void onResume() { super.onResume(); showing = true; }

    @Override
    protected void onPause() {
        super.onPause();
        showing = false;
        closedAt = System.currentTimeMillis();
        // left without opening (home, recents, screen off): the page counts it as saying no
        if (web != null && !isFinishing()) web.evaluateJavascript("window.__left&&window.__left()", null);
    }

    private boolean leaving;

    private void goHome() {
        if (leaving) return;
        leaving = true;
        startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    @Override
    protected void onDestroy() {
        if (web != null) web.destroy();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // A back press that lands right as the page opens came from leaving the app, not from you
        if (System.currentTimeMillis() - shownAt < 800) return;
        // Back means never mind: count it first, then go home
        if (web == null) { goHome(); return; }
        web.evaluateJavascript("window.__left&&window.__left()", v -> goHome());
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this::goHome, 400);
    }
}
