package app.pausebreak;

import android.app.Notification;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Holds back notifications from an app while it's closed (closed hours, a break, a mode, or its daily limit),
 * only for apps where you turned on "Hide notifications while it can't open". It looks at which app sent each
 * notification and nothing else: it never reads what a notification says, and nothing leaves the phone.
 * Held-back notifications show again when the app opens.
 */
public class NoteService extends NotificationListenerService {
    private static NoteService on;
    private final Handler h = new Handler(Looper.getMainLooper());
    // closed hours can start while notifications are already showing, so look again each minute
    private final Runnable tick = new Runnable() {
        @Override public void run() { sweep(); h.postDelayed(this, 60_000); }
    };

    @Override
    public void onListenerConnected() {
        on = this;
        h.removeCallbacks(tick);
        h.post(tick);
    }

    @Override
    public void onListenerDisconnected() {
        if (on == this) on = null;
        h.removeCallbacks(tick);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification n) { hold(n); }

    /** Settings changed (a break started, a limit was set): look again now. */
    static void refresh() {
        NoteService s = on;
        if (s != null) s.h.post(s::sweep);
    }

    private void sweep() {
        if (!Store.anyMute(this)) return;
        StatusBarNotification[] all;
        try { all = getActiveNotifications(); } catch (Exception e) { return; }
        if (all != null) for (StatusBarNotification n : all) hold(n);
    }

    private void hold(StatusBarNotification n) {
        try {
            if (n == null) return;
            String pkg = n.getPackageName();
            if (pkg == null || pkg.equals(getPackageName())) return;
            Notification x = n.getNotification();
            // calls, music and downloads keep showing
            if (n.isOngoing() || (x != null && Notification.CATEGORY_CALL.equals(x.category))) return;
            String sl = Store.guardedApps(this).get(pkg);
            if (sl == null || !Store.muteNotes(this, sl)) return;
            long now = System.currentTimeMillis(), until = Store.closedUntil(this, sl, pkg);
            if (until <= now) return;
            snoozeNotification(n.getKey(), until - now + 1000);
        } catch (Exception ignored) { }
    }
}
