package app.pausebreak;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Pause It Plus: who has it, and buying it through Google Play.
 * Pause It itself never goes online. The Google Play app on the phone handles the payment and tells Pause It
 * only whether this person has Plus.
 *
 * Free for everyone: 5 paused apps, websites, the adult and gambling blocks, limits, closed hours, Focus mode, one mode.
 * Nothing is ever deleted when Plus ends: trim() below only leaves the paid parts out of what the service sees.
 */
final class Plus {
    static final int FREE_APPS = 5, FREE_MODES = 1, TRY_DAYS = 14;
    /** Set these up in Play Console with the same names. */
    static final String SUB = "pause_it_plus", MONTH = "monthly", YEAR = "yearly", LIFE = "pause_it_plus_life";

    private static final long DAY = 86400_000L;
    private static volatile boolean ensured;
    private static BillingClient client;
    private static boolean connecting;
    private static ProductDetails subD, lifeD;
    private static volatile boolean pending;
    private static long lastRefresh;

    private Plus() { }

    /** The test copy is its own app next to the real one: buying is pretend there. */
    static boolean test(Context c) { return c.getPackageName().endsWith(".test"); }

    /**
     * Once per phone, before anything is saved: people who had Pause It before Plus came out keep everything free.
     * Google's backup carries this to a new phone.
     */
    static void ensure(Context c) {
        // Store's own lock: Store.state asks here while it holds it
        if (!ensured) synchronized (Store.class) { first(c); }
    }

    private static void first(Context c) {
        if (ensured) return;
        SharedPreferences p = Store.prefs(c);
        if (!p.getBoolean("plusSeen", false)) {
            boolean had = p.contains("state") || Store.local(c).contains("state");
            p.edit().putBoolean("plusSeen", true).putBoolean("plusWasEarly", had).putBoolean("plusEarly", had).commit();
        }
        ensured = true;
    }

    static boolean on(Context c) {
        ensure(c);
        SharedPreferences p = Store.prefs(c);
        return p.getBoolean("plusEarly", false) || !p.getString("plusKind", "").isEmpty()
                || System.currentTimeMillis() < p.getLong("plusTrial", 0);
    }

    /** What the page needs to know. */
    static String json(Context c) {
        ensure(c);
        SharedPreferences p = Store.prefs(c);
        long trial = p.getLong("plusTrial", 0);
        try {
            JSONObject o = new JSONObject().put("early", p.getBoolean("plusEarly", false)).put("wasEarly", p.getBoolean("plusWasEarly", false))
                    .put("kind", p.getString("plusKind", "")).put("trial", trial).put("ended", p.getLong("plusEnded", 0))
                    .put("pending", pending).put("test", test(c));
            if (test(c)) o.put("m", "$1.99").put("y", "$8.99").put("l", "$19.99");
            else {
                ProductDetails.SubscriptionOfferDetails m = offer(MONTH), y = offer(YEAR);
                if (m != null) o.put("m", price(m));
                if (y != null) o.put("y", price(y));
                ProductDetails.OneTimePurchaseOfferDetails l = life();
                if (l != null) o.put("l", l.getFormattedPrice());
            }
            return o.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 14 days of everything, once, with no card. It ends by itself. */
    static void startTry(Context c) {
        ensure(c);
        if (Store.prefs(c).getLong("plusTrial", 0) > 0) return;
        Store.prefs(c).edit().putLong("plusTrial", System.currentTimeMillis() + TRY_DAYS * DAY).commit();
        changed(c, "try");
    }

    private static void setKind(Context c, String kind) {
        ensure(c);
        SharedPreferences p = Store.prefs(c);
        String was = p.getString("plusKind", "");
        if (was.equals(kind)) return;
        SharedPreferences.Editor e = p.edit().putString("plusKind", kind);
        if (kind.isEmpty()) e.putLong("plusEnded", System.currentTimeMillis());
        e.commit();
    }

    /** The page, the widget and held-back notifications follow the new status. */
    private static void changed(Context c, String what) {
        NoteService.refresh();
        Quick.refresh(c);
        Backup.js("window.__plus&&window.__plus(" + JSONObject.quote(what) + ")");
    }

    /** Someone from before Plus can look at Pause It the way a new person sees it, and back again. */
    static void flipEarly(Context c) {
        ensure(c);
        SharedPreferences p = Store.prefs(c);
        if (!p.getBoolean("plusWasEarly", false)) return;
        p.edit().putBoolean("plusEarly", !p.getBoolean("plusEarly", false)).commit();
        changed(c, "");
    }

    /** Only in the test copy: jump to any moment in the life of Plus. */
    static void testSet(Context c, String what) {
        if (!test(c)) return;
        ensure(c);
        long now = System.currentTimeMillis();
        SharedPreferences.Editor e = Store.prefs(c).edit();
        if ("new".equals(what)) e.putBoolean("plusEarly", false).putString("plusKind", "").putLong("plusTrial", 0).putLong("plusEnded", 0);
        else if ("tryover".equals(what)) e.putBoolean("plusEarly", false).putString("plusKind", "").putLong("plusTrial", now - 1000);
        else if ("over".equals(what)) e.putBoolean("plusEarly", false).putString("plusKind", "").putLong("plusEnded", now);
        else if ("early".equals(what)) e.putBoolean("plusEarly", true);
        e.commit();
        changed(c, "");
    }

    // ---------- what's left without Plus

    /** Leaves the paid parts out of the settings the service works from. The saved settings stay whole. Keep in step with liveApps() in index.html. */
    static void trim(JSONObject s) {
        try {
            JSONArray apps = s.optJSONArray("apps");
            if (apps != null && apps.length() > FREE_APPS) {
                // apps set to Hard or Locked keep their place first, then the order of the list
                JSONObject lv = s.optJSONObject("level");
                Set<Integer> keep = new HashSet<>();
                for (int round = 0; round < 2; round++) for (int i = 0; i < apps.length() && keep.size() < FREE_APPS; i++) {
                    String l = lv == null ? "" : lv.optString("app:" + Store.slug(apps.optString(i)), "");
                    boolean hard = !l.isEmpty() && !"normal".equals(l);
                    if (round == 1 || hard) keep.add(i);
                }
                JSONArray out = new JSONArray();
                for (int i = 0; i < apps.length(); i++) if (keep.contains(i)) out.put(apps.optString(i));
                s.put("apps", out);
            }
            JSONArray ms = s.optJSONArray("modes");
            if (ms != null && ms.length() > FREE_MODES) {
                JSONArray out = new JSONArray();
                for (int i = 0; i < FREE_MODES; i++) out.put(ms.opt(i));
                s.put("modes", out);
            }
            JSONObject per = s.optJSONObject("per");
            if (per != null) for (Iterator<String> it = per.keys(); it.hasNext(); ) {
                JSONObject p = per.optJSONObject(it.next());
                if (p == null) continue;
                p.remove("delay");
                p.remove("muteNotes");
            }
            s.put("closePip", false);
            JSONObject f = s.optJSONObject("first"), sm = s.optJSONObject("smart");
            if (f != null) f.put("on", false);
            if (sm != null) sm.put("on", false);
        } catch (Exception ignored) { }
    }

    // ---------- Google Play

    private static BillingClient client(final Context c) {
        if (client == null) {
            final Context app = c.getApplicationContext();
            client = BillingClient.newBuilder(app)
                    .setListener((r, list) -> bought(app, r, list))
                    .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                    .enableAutoServiceReconnection()
                    .build();
        }
        return client;
    }

    /** About once a day while Pause It runs, so a plan that ended or came back is noticed without opening the app. */
    static void daily(Context c) {
        if (System.currentTimeMillis() - lastRefresh > DAY) refresh(c);
    }

    /** Ask Google Play on this phone what's for sale and what this person has. Offline, the last answer stays. */
    static synchronized void refresh(final Context c) {
        lastRefresh = System.currentTimeMillis();
        if (test(c)) return;
        try {
            final BillingClient b = client(c);
            if (b.isReady()) { load(c.getApplicationContext()); return; }
            if (connecting) return;
            connecting = true;
            b.startConnection(new BillingClientStateListener() {
                @Override
                public void onBillingSetupFinished(BillingResult r) {
                    connecting = false;
                    if (r.getResponseCode() == BillingClient.BillingResponseCode.OK) load(c.getApplicationContext());
                    else changed(c.getApplicationContext(), "");
                }

                @Override
                public void onBillingServiceDisconnected() { connecting = false; }
            });
        } catch (Exception e) { connecting = false; }
    }

    private static void load(final Context c) {
        details(c, SUB, BillingClient.ProductType.SUBS);
        details(c, LIFE, BillingClient.ProductType.INAPP);
        client(c).queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build(), (r1, life) ->
                client(c).queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build(), (r2, subs) -> {
                    if (r1.getResponseCode() != BillingClient.BillingResponseCode.OK || r2.getResponseCode() != BillingClient.BillingResponseCode.OK) return;
                    boolean wait = false;
                    for (Purchase p : life) wait |= p.getPurchaseState() == Purchase.PurchaseState.PENDING;
                    for (Purchase p : subs) wait |= p.getPurchaseState() == Purchase.PurchaseState.PENDING;
                    pending = wait;
                    setKind(c, own(c, life, LIFE) ? "life" : own(c, subs, SUB) ? "sub" : "");
                    changed(c, "");
                }));
    }

    private static void details(final Context c, final String id, String type) {
        QueryProductDetailsParams q = QueryProductDetailsParams.newBuilder().setProductList(Collections.singletonList(
                QueryProductDetailsParams.Product.newBuilder().setProductId(id).setProductType(type).build())).build();
        client(c).queryProductDetailsAsync(q, (r, res) -> {
            if (r.getResponseCode() != BillingClient.BillingResponseCode.OK || res == null) return;
            for (ProductDetails d : res.getProductDetailsList()) {
                if (SUB.equals(d.getProductId())) subD = d;
                else if (LIFE.equals(d.getProductId())) lifeD = d;
            }
            changed(c, "");
        });
    }

    /** One of these purchases is paid for this product. Tells Google we've handed it over; without that Google refunds it after 3 days. */
    private static boolean own(Context c, List<Purchase> list, String id) {
        boolean yes = false;
        if (list != null) for (Purchase p : list) {
            if (!p.getProducts().contains(id) || p.getPurchaseState() != Purchase.PurchaseState.PURCHASED) continue;
            yes = true;
            if (!p.isAcknowledged()) client(c).acknowledgePurchase(
                    AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.getPurchaseToken()).build(), r -> { });
        }
        return yes;
    }

    private static void bought(Context c, BillingResult r, List<Purchase> list) {
        int code = r.getResponseCode();
        if (code == BillingClient.BillingResponseCode.OK) {
            if (own(c, list, LIFE)) { setKind(c, "life"); changed(c, "ok"); }
            else if (own(c, list, SUB)) { setKind(c, "sub"); changed(c, "ok"); }
            else { pending = true; changed(c, "wait"); }
        } else if (code == BillingClient.BillingResponseCode.USER_CANCELED) changed(c, "no");
        else if (code == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) refresh(c);
        else changed(c, "err");
    }

    private static ProductDetails.SubscriptionOfferDetails offer(String plan) {
        ProductDetails d = subD;
        if (d == null || d.getSubscriptionOfferDetails() == null) return null;
        for (ProductDetails.SubscriptionOfferDetails o : d.getSubscriptionOfferDetails())
            if (plan.equals(o.getBasePlanId()) && o.getOfferId() == null) return o;
        return null;
    }

    private static String price(ProductDetails.SubscriptionOfferDetails o) {
        List<ProductDetails.PricingPhase> l = o.getPricingPhases().getPricingPhaseList();
        return l.get(l.size() - 1).getFormattedPrice();
    }

    private static ProductDetails.OneTimePurchaseOfferDetails life() {
        ProductDetails d = lifeD;
        if (d == null) return null;
        List<ProductDetails.OneTimePurchaseOfferDetails> l = d.getOneTimePurchaseOfferDetailsList();
        return l == null || l.isEmpty() ? d.getOneTimePurchaseOfferDetails() : l.get(0);
    }

    /** Opens Google Play's own payment sheet. "m", "y" or "l". */
    static void buy(final Activity a, final String which) {
        if (test(a)) {
            setKind(a, "l".equals(which) ? "life" : "sub");
            changed(a, "ok");
            return;
        }
        a.runOnUiThread(() -> {
            try {
                BillingFlowParams.ProductDetailsParams.Builder b = BillingFlowParams.ProductDetailsParams.newBuilder();
                if ("l".equals(which)) {
                    ProductDetails.OneTimePurchaseOfferDetails l = life();
                    if (l == null) { fail(a); return; }
                    b.setProductDetails(lifeD);
                    if (l.getOfferToken() != null && !l.getOfferToken().isEmpty()) b.setOfferToken(l.getOfferToken());
                } else {
                    ProductDetails.SubscriptionOfferDetails o = offer("m".equals(which) ? MONTH : YEAR);
                    if (o == null) { fail(a); return; }
                    b.setProductDetails(subD).setOfferToken(o.getOfferToken());
                }
                BillingResult r = client(a).launchBillingFlow(a, BillingFlowParams.newBuilder()
                        .setProductDetailsParamsList(Collections.singletonList(b.build())).build());
                if (r.getResponseCode() == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) refresh(a);
                else if (r.getResponseCode() != BillingClient.BillingResponseCode.OK) fail(a);
            } catch (Exception e) { fail(a); }
        });
    }

    private static void fail(Context c) {
        refresh(c);
        changed(c, "err");
    }

    /** Google Play's page for this plan: change it, or cancel it. */
    static void manage(Activity a) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/account/subscriptions?sku=" + SUB + "&package=" + a.getPackageName()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) { }
    }
}
