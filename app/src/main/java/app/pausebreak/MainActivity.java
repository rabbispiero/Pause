package app.pausebreak;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.window.OnBackInvokedDispatcher;
import android.webkit.WebView;

/** The settings screen. */
public class MainActivity extends Activity {
    private WebView web;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Plus.ensure(this);
        web = Web.make(this, null);
        Backup.bind(web);
        // keep the page clear of the status bar and the navigation bar
        setContentView(Web.fit(this, web));
        // Android 13 and newer send Back here instead of onBackPressed
        if (Build.VERSION.SDK_INT >= 33)
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::back);
    }

    /** Back goes one page back in Pause It, then leaves it. */
    private void back() {
        if (web != null && web.canGoBack()) web.goBack();
        else if (isTaskRoot()) moveTaskToBack(true);
        else finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Backup.bind(web);
        Plus.refresh(this);
        if (web != null) web.evaluateJavascript("window.__natCheck&&window.__natCheck()", null);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        Web.picked(this, req, res, data);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() { back(); }
}
