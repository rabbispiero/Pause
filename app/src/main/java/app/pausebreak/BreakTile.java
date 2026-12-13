package app.pausebreak;

import android.annotation.SuppressLint;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** The tile in the phone's top bar: one tap starts your last mode, or a break. */
public class BreakTile extends TileService {
    @Override
    public void onStartListening() { draw(); }

    @Override
    public void onClick() {
        if (isLocked()) { unlockAndRun(this::tap); return; }
        tap();
    }

    private void tap() {
        if (Quick.start(this, true)) {
            draw();
            long u = Quick.onUntil(this, true);
            { String l = Quick.label(this); if (l.equals(Lang.of(this).getString(R.string.tile_label))) l = Lang.of(this).getString(R.string.break_short); GuardService.note(Lang.of(this).getString(R.string.on_until, l, Quick.time(this, u))); }
        } else {
            open(); // already on: open Pause It to see or end it
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    @SuppressWarnings("deprecation")
    private void open() {
        try {
            if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(Quick.openAppPi(this));
            else startActivityAndCollapse(Quick.openApp(this));
        } catch (Exception ignored) { }
    }

    private void draw() {
        Tile t = getQsTile();
        if (t == null) return;
        long u = Quick.onUntil(this, true);
        t.setLabel(Quick.label(this));
        t.setState(u > 0 ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        if (Build.VERSION.SDK_INT >= 29) t.setSubtitle(u > 0 ? Lang.of(this).getString(R.string.until_x, Quick.time(this, u)) : null);
        t.updateTile();
    }
}
