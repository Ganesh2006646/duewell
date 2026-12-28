package app.duewell.ledger;

import android.app.Notification;
import android.content.*;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import org.json.*;
import java.util.*;

/**
 * Opt-in NotificationListenerService for Phase Two incoming UPI payment suggestions.
 * Strictly on-device for user-selected payment apps, logs privacy-safe diagnostic counts
 * (zero raw text, zero OTP/PIN content), and never auto-settles loans.
 */
public final class PaymentListener extends NotificationListenerService {
    static final String ACTION_NEW_SUGGESTION = "app.duewell.ledger.PAYMENT_SUGGESTION";

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        ListenerStats.setConnected(this, true);
    }

    @Override public void onListenerDisconnected() {
        ListenerStats.setConnected(this, false);
        super.onListenerDisconnected();
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        String pkg = sbn.getPackageName();
        if (!PaymentParser.isKnownPackage(pkg)) return;

        SharedPreferences prefs = getSharedPreferences("duewell", MODE_PRIVATE);
        boolean demo = prefs.getBoolean("demo", false);
        String scope = resolveScope(prefs, demo);
        if (scope.isEmpty()) return;

        String prefPrefix = scopeKey(prefs, demo) + ":";
        if (!prefs.getBoolean(prefPrefix + "notif_enabled", false)) {
            ListenerStats.record(this, pkg, "Filtered: Detection off");
            return;
        }
        if (!prefs.getBoolean(prefPrefix + "app_" + pkg, true)) {
            ListenerStats.record(this, pkg, "Filtered: App disabled");
            return;
        }

        Notification n = sbn.getNotification();
        if (n == null || n.extras == null) return;
        Bundle extras = n.extras;
        CharSequence titleCs = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence textCs = extras.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence bigCs = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        String title = titleCs == null ? "" : titleCs.toString();
        String text = bigCs != null && bigCs.length() > 0 ? bigCs.toString() : (textCs == null ? "" : textCs.toString());

        PaymentParser.ParseResult parsed = PaymentParser.parseWithReason(pkg, title, text, sbn.getPostTime());
        if (parsed.candidate == null) {
            ListenerStats.record(this, pkg, parsed.reason);
            return;
        }

        Store store = new Store(this, scope);
        try {
            List<PaymentParser.LoanSnapshot> open = toSnapshots(store.openLoans());
            PaymentParser.MatchResult match = PaymentParser.matchLoans(parsed.candidate, open);
            if (store.addSuggestion(parsed.candidate, match)) {
                ListenerStats.record(this, pkg, "Queued");
                Intent refresh = new Intent(ACTION_NEW_SUGGESTION).setPackage(getPackageName());
                sendBroadcast(refresh);
            } else {
                ListenerStats.record(this, pkg, "Duplicate");
            }
        } catch (RuntimeException ignored) {
            ListenerStats.record(this, pkg, "Error: Local store");
        } finally {
            store.close();
        }
    }

    static List<PaymentParser.LoanSnapshot> toSnapshots(List<Store.Loan> loans) {
        List<PaymentParser.LoanSnapshot> out = new ArrayList<>();
        for (Store.Loan l : loans) {
            if (l.left() > 0) out.add(new PaymentParser.LoanSnapshot(l.id, l.name, l.phone, l.left()));
        }
        return out;
    }

    private String scopeKey(SharedPreferences prefs, boolean demo) {
        if (demo) return "demo";
        try {
            String raw = CryptoBox.getSecretPref(this, prefs, "profile", "{}");
            return new JSONObject(raw).optString("sub", "");
        } catch (Exception e) {
            return "";
        }
    }

    private String resolveScope(SharedPreferences prefs, boolean demo) {
        if (demo) return "demo";
        String sub = scopeKey(prefs, false);
        String bearer = CryptoBox.getSecretPref(this, prefs, "session", "");
        if (sub.isEmpty() || bearer.isEmpty()) return "";
        return Account.fingerprint(sub);
    }
}
