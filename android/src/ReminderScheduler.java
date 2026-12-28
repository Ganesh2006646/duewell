package app.duewell.ledger;

import android.app.*;
import android.app.job.*;
import android.content.*;
import android.os.Build;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Automated daily local reminder digest scheduler using Android JobScheduler.
 * Runs purely on-device, respects quiet hours (20:00-09:00 IST) and pause/opt-out flags,
 * and posts at most one digest notification per IST day. Never auto-sends WhatsApp/SMS.
 */
public final class ReminderScheduler extends JobService {
    static final int JOB_ID = 7021;
    static final String CHANNEL_ID = "duewell_reminders";

    static void schedule(Context ctx, boolean enabled) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        if (!enabled) {
            js.cancel(JOB_ID);
            return;
        }
        ComponentName cn = new ComponentName(ctx, ReminderScheduler.class);
        JobInfo job = new JobInfo.Builder(JOB_ID, cn)
            .setPeriodic(6L * 60L * 60L * 1000L) // Check every 6h; posts at most 1/IST day during 09:00-20:00
            .setPersisted(true)
            .build();
        js.schedule(job);
    }

    static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Duewell reminders", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription("Daily local reminder queue digest (09:00–20:00 IST)");
        nm.createNotificationChannel(ch);
    }

    @Override public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            try { runCheck(getApplicationContext()); }
            catch (RuntimeException ignored) {}
            finally { jobFinished(params, false); }
        }).start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) { return false; }

    static void runCheck(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences("duewell", MODE_PRIVATE);
        boolean demo = prefs.getBoolean("demo", false);
        String sub = "";
        if (!demo) {
            try {
                String pJson = CryptoBox.getSecretPref(ctx, prefs, "profile", "{}");
                sub = new org.json.JSONObject(pJson).optString("sub", "");
                String bearer = CryptoBox.getSecretPref(ctx, prefs, "session", "");
                if (sub.isEmpty() || bearer.isEmpty()) return;
            } catch (Exception e) { return; }
        }
        String keyPrefix = (demo ? "demo" : sub) + ":";
        if (!prefs.getBoolean(keyPrefix + "auto_digest", false)) return;
        if (prefs.getBoolean(keyPrefix + "paused", false)) return;

        int hour = LocalTime.now(Ledger.INDIA).getHour();
        if (hour < 9 || hour >= 20) return;

        String todayStr = Ledger.today().toString();
        if (todayStr.equals(prefs.getString(keyPrefix + "last_digest_day", ""))) return;

        String scope = demo ? "demo" : Account.fingerprint(sub);
        Store store = new Store(ctx, scope);
        int dueCount = 0;
        int suggestions = 0;
        try {
            LocalDate day = Ledger.today();
            for (Store.Loan l : store.loans()) {
                if (l.left() <= 0 || l.paused) continue;
                long days = ChronoUnit.DAYS.between(day, LocalDate.parse(l.due));
                boolean textOk = l.consent && (!store.blocked(l.wa) || (days < 0 && !store.blocked(l.phone)));
                boolean voiceOk = days < 0 && l.voiceConsent && !l.phone.isEmpty() && !store.voiceBlocked(l.phone);
                if ((days == 1 || days < 0) && (textOk || voiceOk)) dueCount++;
            }
            suggestions = store.pendingSuggestionCount();
        } finally {
            store.close();
        }

        if (dueCount == 0 && suggestions == 0) return;
        postDigest(ctx, dueCount, suggestions);
        prefs.edit().putString(keyPrefix + "last_digest_day", todayStr).apply();
    }

    private static void postDigest(Context ctx, int dueCount, int suggestions) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return;
        }
        ensureChannel(ctx);
        String body;
        if (dueCount > 0 && suggestions > 0) {
            body = dueCount + " reminder(s) eligible and " + suggestions + " payment suggestion(s) to confirm.";
        } else if (suggestions > 0) {
            body = suggestions + " incoming payment suggestion(s) waiting for confirmation.";
        } else {
            body = dueCount + " repayment reminder(s) ready in your queue.";
        }
        Intent open = new Intent(ctx, Main.class).putExtra("open", suggestions > 0 ? "suggestions" : "queue");
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notif = new Notification.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bell)
            .setContentTitle("Duewell daily check")
            .setContentText(body)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build();
        NotificationManager nm = (NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(7022, notif);
    }
}
