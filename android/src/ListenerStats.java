package app.duewell.ledger;

import android.content.Context;
import android.content.SharedPreferences;
import java.time.Instant;

/**
 * Privacy-safe diagnostic counters for PaymentListener.
 * Stores aggregate integer counts and reason labels ONLY — zero raw notification text,
 * zero sender names, zero amounts, and zero OTP/PIN content.
 */
final class ListenerStats {
    private static final String PREF = "duewell_listener_diag";

    private ListenerStats() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static void setConnected(Context ctx, boolean connected) {
        SharedPreferences.Editor ed = prefs(ctx).edit().putBoolean("connected", connected);
        if (connected) ed.putString("last_connected", Instant.now().toString());
        ed.apply();
    }

    static boolean isConnected(Context ctx) {
        return prefs(ctx).getBoolean("connected", false);
    }

    static String lastConnected(Context ctx) {
        return prefs(ctx).getString("last_connected", "");
    }

    static void record(Context ctx, String pkg, String outcome) {
        SharedPreferences p = prefs(ctx);
        SharedPreferences.Editor ed = p.edit();
        ed.putInt("total_seen", p.getInt("total_seen", 0) + 1);
        ed.putString("last_event", Instant.now().toString());
        ed.putString("last_pkg", pkg == null ? "" : pkg);
        ed.putString("last_outcome", outcome);
        if (pkg != null && !pkg.isEmpty()) {
            ed.putInt("seen_" + pkg, p.getInt("seen_" + pkg, 0) + 1);
        }
        if ("Queued".equals(outcome)) {
            ed.putInt("total_parsed", p.getInt("total_parsed", 0) + 1);
            if (pkg != null && !pkg.isEmpty()) ed.putInt("parsed_" + pkg, p.getInt("parsed_" + pkg, 0) + 1);
        } else if ("Duplicate".equals(outcome)) {
            ed.putInt("total_dups", p.getInt("total_dups", 0) + 1);
        } else {
            ed.putInt("total_rejected", p.getInt("total_rejected", 0) + 1);
            if (pkg != null && !pkg.isEmpty()) ed.putInt("rejected_" + pkg, p.getInt("rejected_" + pkg, 0) + 1);
        }
        ed.apply();
    }

    static int totalSeen(Context ctx) { return prefs(ctx).getInt("total_seen", 0); }
    static int totalParsed(Context ctx) { return prefs(ctx).getInt("total_parsed", 0); }
    static int totalDuplicates(Context ctx) { return prefs(ctx).getInt("total_dups", 0); }
    static int totalRejected(Context ctx) { return prefs(ctx).getInt("total_rejected", 0); }
    static String lastEvent(Context ctx) { return prefs(ctx).getString("last_event", ""); }
    static String lastPkg(Context ctx) { return prefs(ctx).getString("last_pkg", ""); }
    static String lastOutcome(Context ctx) { return prefs(ctx).getString("last_outcome", "No events yet"); }
    static int appSeen(Context ctx, String pkg) { return prefs(ctx).getInt("seen_" + pkg, 0); }
    static int appParsed(Context ctx, String pkg) { return prefs(ctx).getInt("parsed_" + pkg, 0); }
    static int appRejected(Context ctx, String pkg) { return prefs(ctx).getInt("rejected_" + pkg, 0); }

    static void reset(Context ctx) {
        boolean conn = isConnected(ctx);
        String lc = lastConnected(ctx);
        prefs(ctx).edit().clear().putBoolean("connected", conn).putString("last_connected", lc).apply();
    }
}
