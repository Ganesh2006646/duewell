package app.duewell.ledger;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

public final class Main extends Ledger {
    String query = "", filter = "All";
    boolean receiverRegistered;
    final BroadcastReceiver suggestionReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (db != null && "Dashboard".equals(tab) && !isFinishing() && !isDestroyed()) render();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) tab = state.getString("tab", "Dashboard");
        restore();
        handleDeepLink(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleDeepLink(intent);
    }

    private void handleDeepLink(Intent intent) {
        if (db == null || intent == null) return;
        String target = intent.getStringExtra("open");
        if ("suggestions".equals(target)) { intent.removeExtra("open"); reviewSuggestions(); }
        else if ("queue".equals(target)) { intent.removeExtra("open"); queue(); }
    }

    @Override protected void onResume() {
        super.onResume();
        if (!receiverRegistered) {
            IntentFilter f = new IntentFilter(PaymentListener.ACTION_NEW_SUGGESTION);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(suggestionReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(suggestionReceiver, f);
            receiverRegistered = true;
        }
        if (db != null && "Dashboard".equals(tab)) render();
    }

    @Override protected void onPause() {
        if (receiverRegistered) {
            try { unregisterReceiver(suggestionReceiver); } catch (IllegalArgumentException ignored) {}
            receiverRegistered = false;
        }
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("tab", tab);
    }

    @Override void landing() {
        scaffold();
        ((View) nav.getParent()).setVisibility(View.GONE);
        gap(body, 40);
        brand();
        gap(body, 48);

        title(body, "Personal ledger for\nmoney you’ve lent", 34);
        gap(body, 12);
        copy(body, "Track repayments, spot PhonePe credits, share UPI QRs, and send WhatsApp reminders directly from your phone");
        gap(body, 32);

        LinearLayout features = col();
        landingLine(features, R.drawable.ic_message, "Instant WhatsApp and SMS reminders");
        landingLine(features, R.drawable.ic_activity, "On-device payment alert detection");
        landingLine(features, R.drawable.ic_lock, "Encrypted local storage with Android Keystore");
        body.addView(features);
        gap(body, 32);

        if (!Config.URL.isEmpty()) {
            body.addView(accentButton("Sign in with Google", R.drawable.ic_shield, this::beginLogin));
            if (!poll.isEmpty()) action(body, "Finish sign-in", false, this::finishLogin);
            action(body, "Open demo", false, this::startDemo);
        } else {
            body.addView(accentButton("Open Duewell", R.drawable.ic_chevron_right, this::startDemo));
        }
    }

    private void landingLine(LinearLayout into, int iconRes, String text) {
        LinearLayout r = row();
        r.addView(icon(iconRes, 18, muted));
        hgap(r, 12);
        spread(r, label(text, 14, secondary, false));
        into.addView(r);
        gap(into, 12);
    }

    void brand() {
        LinearLayout header = row();
        FrameLayout mark = new FrameLayout(this);
        mark.setBackground(shape(dark ? 0xff222428 : NAVY, 10));
        mark.addView(label("D", 16, MINT, true), new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        header.addView(mark, new LinearLayout.LayoutParams(dp(36), dp(36)));
        hgap(header, 12);
        spread(header, label("Duewell", 18, ink, true));
        if (demo) header.addView(tag("Local", muted, surfaceAlt));
        body.addView(header);
    }

    @Override void render() {
        if (db == null) { landing(); return; }
        scaffold();
        brand();
        gap(body, 20);
        if ("Dashboard".equals(tab)) dashboard();
        if ("Ledger".equals(tab)) ledger();
        if ("Settings".equals(tab)) settings();
        navItem("Dashboard", R.drawable.ic_dashboard, "Dashboard".equals(tab), () -> { if (!"Dashboard".equals(tab)) { tab = "Dashboard"; render(); } });
        navItem("Ledger", R.drawable.ic_ledger, "Ledger".equals(tab), () -> { if (!"Ledger".equals(tab)) { tab = "Ledger"; render(); } });
        navItem("Settings", R.drawable.ic_settings, "Settings".equals(tab), () -> { if (!"Settings".equals(tab)) { tab = "Settings"; render(); } });
        animateBody();
    }

    void add() { edit(null); }

    void dashboard() {
        List<Store.Loan> loans = db.loans();
        long total = 0, originalSum = 0, paidSum = 0, now = 0, week = 0, month = 0, overdue = 0;
        int openCount = 0;
        List<Store.Loan> upcoming = new ArrayList<>();
        LocalDate day = today();
        for (Store.Loan l : loans) {
            originalSum += l.amount;
            paidSum += l.paid;
            long left = l.left();
            if (left == 0) continue;
            openCount++;
            long days = ChronoUnit.DAYS.between(day, LocalDate.parse(l.due));
            total += left;
            if (days < 0) overdue += left;
            else if (days == 0) now += left;
            else {
                if (days <= 7) week += left;
                if (days <= 30) month += left;
            }
            if (days >= 0) upcoming.add(l);
        }

        LinearLayout headingRow = row();
        LinearLayout titleCol = col();
        titleCol.addView(label("Dashboard", 28, ink, true));
        gap(titleCol, 2);
        titleCol.addView(label(day.format(FRIENDLY), 13, muted, false));
        spread(headingRow, titleCol);
        FrameLayout diagBtn = iconBox(R.drawable.ic_activity, 40, 18, secondary, surfaceAlt);
        diagBtn.setMinimumWidth(dp(48)); diagBtn.setMinimumHeight(dp(48));
        diagBtn.setContentDescription("Notification diagnostics");
        diagBtn.setBackground(rippleOf(outline(surfaceAlt, edge, 10), dark ? 0x1effffff : 0x10000000));
        diagBtn.setFocusable(true);
        diagBtn.setOnClickListener(v -> diagnosticsDialog());
        headingRow.addView(diagBtn);
        body.addView(headingRow);
        gap(body, 16);

        int pendingCount = db.pendingSuggestionCount();
        if (pendingCount > 0) {
            LinearLayout alert = card(body);
            LinearLayout top = row();
            top.addView(icon(R.drawable.ic_bell, 16, accent));
            hgap(top, 8);
            spread(top, label(pendingCount + (pendingCount == 1 ? " payment suggestion" : " payment suggestions"), 14, ink, true));
            top.addView(tag("Review", dark ? 0xff0d1814 : 0xffffffff, accent), new LinearLayout.LayoutParams(-2, -2));
            alert.addView(top);
            gap(alert, 4);
            meta(alert, "Verify against your UPI app before updating");
            action(alert, "Review suggestions", true, this::reviewSuggestions);
        }

        // Signature Moment: calm graphite balance card with tick-scale portfolio gauge
        LinearLayout hero = col();
        pad(hero, 20, 20);
        hero.setBackground(cardBg(16));
        float collectedRatio = originalSum > 0 ? (float) paidSum / (float) originalSum : 0f;
        float overdueRatio = originalSum > 0 ? (float) overdue / (float) originalSum : 0f;

        LinearLayout heroTop = row();
        LinearLayout amtCol = col();
        amtCol.addView(label("Total outstanding", 12, muted, true));
        gap(amtCol, 6);
        amtCol.addView(monoLabel(money(total), 34, ink, true));
        spread(heroTop, amtCol);
        RingBadgeView ring = new RingBadgeView(this);
        ring.configure(collectedRatio, surfaceAlt, overdue > 0 ? warning : accent);
        heroTop.addView(ring);
        hero.addView(heroTop);
        gap(hero, 12);

        TickGaugeView gauge = new TickGaugeView(this);
        gauge.configure(collectedRatio, overdueRatio, dark ? 0xff2b2e34 : 0xffdfd9ce, accent, warning, ink);
        hero.addView(gauge, new LinearLayout.LayoutParams(-1, -2));
        gap(hero, 6);

        LinearLayout legend = row();
        spread(legend, label(money(paidSum) + " collected", 12, muted, false));
        legend.addView(monoLabel(openCount + " open", 12, muted, false), new LinearLayout.LayoutParams(-2, -2));
        hero.addView(legend);
        gap(hero, 16);

        hero.addView(accentButton("Add loan", R.drawable.ic_plus, this::add));
        body.addView(hero);
        gap(body, 12);

        // Compact 2x2 stat grid — numbers only, unslopped quiet chrome
        pair("Due today", now, false, "Overdue", overdue, true);
        pair("Next 7 days", week, false, "Next 30 days", month, false);
        gap(body, 4);

        // Direct instant WhatsApp reminder shortcut + queue
        LinearLayout actions = row();
        quickAction(actions, R.drawable.ic_message, "Send WhatsApp", "Any open loan", this::quickSendSheet);
        hgap(actions, 8);
        quickAction(actions, R.drawable.ic_bell, "Reminder queue", "Due & overdue", this::queue);
        body.addView(actions);
        gap(body, 24);

        LinearLayout upHead = row();
        spread(upHead, label("Upcoming", 16, ink, true));
        if (upcoming.size() > 8) {
            TextView allBtn = label("View all", 13, accent, true);
            allBtn.setPadding(dp(8), dp(8), dp(0), dp(8));
            allBtn.setOnClickListener(v -> { tab = "Ledger"; filter = "Upcoming"; render(); });
            upHead.addView(allBtn);
        }
        body.addView(upHead);
        gap(body, 8);

        if (upcoming.isEmpty()) {
            LinearLayout empty = card(body);
            copy(empty, "No upcoming repayments");
            if (demo && loans.isEmpty()) action(empty, "Load sample loans", false, this::seed);
        }
        for (int i = 0; i < Math.min(upcoming.size(), 8); i++) loanCard(body, upcoming.get(i));
    }

    /** 2-tap instant WhatsApp/SMS picker directly from Dashboard! */
    void quickSendSheet() {
        List<Store.Loan> open = db.openLoans();
        LinearLayout box = col();
        if (open.isEmpty()) {
            copy(box, "No open loans yet. Add a loan first to send a WhatsApp reminder");
            sheetDialog("Send reminder", box).positive("Add loan", this::add, true).show();
            return;
        }
        meta(box, "Choose a borrower to open a WhatsApp draft immediately");
        GlassSheet[] ref = new GlassSheet[1];
        for (Store.Loan l : open) {
            gap(box, 8);
            boolean hasPhone = !l.wa.isEmpty() || !l.phone.isEmpty();
            LinearLayout item = row();
            pad(item, 12, 12);
            item.setBackground(rippleOf(outline(surfaceAlt, edge, 10), dark ? 0x1effffff : 0x10000000));
            item.setMinimumHeight(dp(52));
            LinearLayout leftCol = col();
            leftCol.addView(label(l.name, 14, hasPhone ? ink : muted, true));
            meta(leftCol, status(l) + " · " + date(l.due));
            spread(item, leftCol);
            item.addView(monoLabel(money(l.left()), 14, "Overdue".equals(status(l)) ? warning : ink, true), new LinearLayout.LayoutParams(-2, -2));
            hgap(item, 8);
            item.addView(icon(hasPhone ? R.drawable.ic_message : R.drawable.ic_chevron_right, 16, hasPhone ? accent : muted));
            item.setOnClickListener(v -> {
                if (ref[0] != null) ref[0].dismiss();
                if (hasPhone) instantMessageSheet(l, "WhatsApp");
                else edit(l);
            });
            box.addView(item);
        }
        ref[0] = sheetDialog("Send WhatsApp", box).negative("Close").show();
    }

    void quickAction(LinearLayout parent, int iconRes, String titleText, String subText, Runnable onTap) {
        LinearLayout tile = row();
        pad(tile, 12, 12);
        tile.setBackground(rippleOf(cardBg(12), dark ? 0x1affffff : 0x10000000));
        tile.setMinimumHeight(dp(56));
        tile.setFocusable(true);
        tile.addView(icon(iconRes, 18, accent));
        hgap(tile, 10);
        LinearLayout txt = col();
        txt.addView(label(titleText, 13, ink, true));
        txt.addView(label(subText, 11, muted, false));
        spread(tile, txt);
        tile.setOnClickListener(v -> onTap.run());
        parent.addView(tile, new LinearLayout.LayoutParams(0, -2, 1f));
    }

    void pair(String left, long a, boolean leftAlert, String right, long b, boolean rightAlert) {
        LinearLayout line = row();
        metric(line, left, a, leftAlert);
        hgap(line, 8);
        metric(line, right, b, rightAlert);
        body.addView(line);
        gap(body, 8);
    }

    void metric(LinearLayout line, String name, long amount, boolean alert) {
        boolean lit = alert && amount > 0;
        LinearLayout tile = col();
        tile.setBackground(cardBg(12));
        pad(tile, 16, 12);
        tile.addView(label(name, 12, lit ? warning : muted, false));
        gap(tile, 6);
        tile.addView(monoLabel(money(amount), 20, lit ? warning : ink, true));
        spread(line, tile);
    }

    void seed() {
        if (!demo || !db.loans().isEmpty()) return;
        String[] names = {"Anika Rao", "Kiran Joseph", "Meera Shah", "Nikhil Das"};
        String[] notes = {"Shared trip advance", "Furniture advance", "Event deposit", "Train tickets"};
        long[] values = {420000, 155000, 85000, 28000};
        long[] offsets = {4, -3, 0, 18};
        boolean[] voice = {false, true, false, false};
        for (int i = 0; i < names.length; i++) {
            Store.Loan l = new Store.Loan();
            l.id = UUID.randomUUID().toString(); l.name = names[i]; l.note = notes[i];
            l.amount = values[i]; l.due = today().plusDays(offsets[i]).toString();
            l.phone = "+1202555010" + i; l.wa = l.phone;
            l.consent = true; l.voiceConsent = voice[i];
            db.save(l, true);
        }
        render();
    }

    void ledger() {
        title(body, "Ledger", 28);
        gap(body, 12);
        body.addView(accentButton("Add loan", R.drawable.ic_plus, this::add));
        EditText search = field(body, "Search", query, TEXT);
        gap(body, 12);

        HorizontalScrollView filterScroll = new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout pillBar = row();
        String[] filters = {"All", "Upcoming", "Due today", "Overdue", "Settled"};
        LinearLayout results = col();
        List<Store.Loan> all = db.loans();
        Runnable[] fillHolder = new Runnable[1];

        Runnable rebuildPills = () -> {
            pillBar.removeAllViews();
            for (String fName : filters) {
                boolean active = fName.equals(filter);
                TextView p = label(fName, 13, active ? (dark ? 0xff111214 : 0xffffffff) : secondary, active);
                pad(p, 12, 8);
                p.setMinHeight(dp(40));
                p.setGravity(Gravity.CENTER);
                p.setBackground(rippleOf(
                    active ? shape(dark ? 0xffededed : NAVY, 10) : outline(surfaceAlt, edge, 10),
                    dark ? 0x20ffffff : 0x12000000));
                p.setSelected(active);
                p.setFocusable(true);
                p.setOnClickListener(v -> { filter = fName; fillHolder[0].run(); });
                pillBar.addView(p);
                hgap(pillBar, 8);
            }
        };

        filterScroll.addView(pillBar);
        body.addView(filterScroll);
        gap(body, 12);
        body.addView(results);

        fillHolder[0] = () -> {
            rebuildPills.run();
            query = value(search);
            results.removeAllViews();
            int matches = 0;
            String term = query.toLowerCase(Locale.ROOT);
            for (Store.Loan l : all) {
                String s = status(l);
                boolean selected = filter.equals("All") || filter.equals(s) || (filter.equals("Upcoming") && s.equals("Due today"));
                if (selected && (l.name + " " + l.phone + " " + l.wa + " " + l.note).toLowerCase(Locale.ROOT).contains(term)) {
                    loanCard(results, l);
                    matches++;
                }
            }
            if (matches == 0) {
                LinearLayout empty = card(results);
                copy(empty, "No loans match this view");
            }
        };
        watch(search, fillHolder[0]);
        fillHolder[0].run();
        body.setFocusableInTouchMode(true);
        body.requestFocus();
    }

    /** Streamlined 4-card Settings for working standalone demo (unnecessary clutter removed). */
    void settings() {
        title(body, "Settings", 28);
        gap(body, 16);

        // 1. Reminders & Voice
        LinearLayout reminders = card(body);
        sectionHeading(reminders, "Reminders");
        CheckBox pause = check(reminders, "Pause all reminders", prefs.getBoolean(prefKey("paused"), false));
        pause.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(prefKey("paused"), on).apply());
        CheckBox autoDigest = check(reminders, "Daily reminder alert (09:00–20:00 IST)", prefs.getBoolean(prefKey("auto_digest"), false));
        autoDigest.setOnCheckedChangeListener((b, on) -> {
            if (on && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifPermGranted = () -> {
                    prefs.edit().putBoolean(prefKey("auto_digest"), true).apply();
                    ReminderScheduler.schedule(this, true);
                    note("Daily reminder alert enabled");
                };
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 22);
                autoDigest.setChecked(false);
                return;
            }
            prefs.edit().putBoolean(prefKey("auto_digest"), on).apply();
            ReminderScheduler.schedule(this, on);
            note(on ? "Daily reminder alert scheduled" : "Daily reminder alert disabled");
        });
        CheckBox includeAmt = check(reminders, "Include amount in voice scripts", voiceIncludeAmount());
        includeAmt.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(prefKey("voice_include_amount"), on).apply());
        String curLang = voiceLang();
        LinearLayout remRow = row();
        TextView tmplBtn = button("Edit templates", false, this::templates);
        TextView langBtn = button("Voice: " + ("hi".equals(curLang) ? "Hindi" : "English"), false, () -> {
            prefs.edit().putString(prefKey("voice_lang"), "hi".equals(curLang) ? "en" : "hi").apply();
            render();
        });
        LinearLayout.LayoutParams rlp1 = new LinearLayout.LayoutParams(0, -2, 1f); rlp1.setMargins(0, 0, dp(4), 0);
        LinearLayout.LayoutParams rlp2 = new LinearLayout.LayoutParams(0, -2, 1f); rlp2.setMargins(dp(4), 0, 0, 0);
        gap(reminders, 8);
        remRow.addView(tmplBtn, rlp1);
        remRow.addView(langBtn, rlp2);
        reminders.addView(remRow);
        int clipsCount = VoiceClips.savedCount(this);
        actionIcon(reminders, "Voice clips (" + clipsCount + "/4 saved)", R.drawable.ic_phone, false, this::voiceClipsDialog);

        // 2. Payment detection (PhonePe / GPay / Paytm / BHIM / Amazon Pay)
        LinearLayout suggest = card(body);
        LinearLayout sHead = row();
        spread(sHead, label("Payment detection", 15, ink, true));
        int pending = db.pendingSuggestionCount();
        if (pending > 0) sHead.addView(tag(pending + " pending", dark ? 0xff0d1814 : 0xffffffff, accent), new LinearLayout.LayoutParams(-2, -2));
        suggest.addView(sHead);
        gap(suggest, 4);
        meta(suggest, "Access: " + (hasNotificationAccess() ? "Granted" : "Not enabled")
            + (ListenerStats.isConnected(this) ? " · Connected" : ""));
        CheckBox notifOn = check(suggest, "Detect incoming UPI alerts", prefs.getBoolean(prefKey("notif_enabled"), false));
        notifOn.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(prefKey("notif_enabled"), on).apply());
        action(suggest, "Review suggestions (" + pending + ")", pending > 0, this::reviewSuggestions);
        LinearLayout pRow = row();
        TextView diagBtn = button("Diagnostics", false, this::diagnosticsDialog);
        TextView appsBtn = button("Allowed apps", false, this::chooseUpiApps);
        LinearLayout.LayoutParams plp1 = new LinearLayout.LayoutParams(0, -2, 1f); plp1.setMargins(0, 0, dp(4), 0);
        LinearLayout.LayoutParams plp2 = new LinearLayout.LayoutParams(0, -2, 1f); plp2.setMargins(dp(4), 0, 0, 0);
        gap(suggest, 8);
        pRow.addView(diagBtn, plp1);
        pRow.addView(appsBtn, plp2);
        suggest.addView(pRow);
        if (demo) action(suggest, "Simulate test alert", false, this::simulatePaymentDialog);

        // 3. Repayment QR
        LinearLayout qrCard = card(body);
        sectionHeading(qrCard, "Repayment QR");
        String curVpa = lenderVpa(), curName = lenderPayee();
        meta(qrCard, curVpa.isEmpty() ? "Not configured" : curName + " · " + curVpa);
        action(qrCard, curVpa.isEmpty() ? "Set my UPI ID" : "Edit my UPI ID", false, this::configureUpiDialog);
        if (!curVpa.isEmpty()) action(qrCard, "Preview sample ₹300 QR", false, this::previewSampleQr);

        // 4. Display, backup & optional cloud account
        LinearLayout dataCard = card(body);
        sectionHeading(dataCard, "Data & display");
        meta(dataCard, "Stored locally with Keystore AES-256-GCM encryption");
        CheckBox theme = check(dataCard, "Dark theme", dark);
        theme.setOnCheckedChangeListener((b, on) -> { dark = on; prefs.edit().putBoolean("dark", on).apply(); render(); });
        actionIcon(dataCard, "Export ledger JSON", R.drawable.ic_download, false, this::export);
        if (!Config.URL.isEmpty() && !demo) {
            gap(dataCard, 8);
            divider(dataCard);
            gap(dataCard, 8);
            meta(dataCard, profile.optString("email"));
            action(dataCard, "Refresh subscription", false, () -> api("/me", null, v -> { update(v); render(); }));
            action(dataCard, "Sign out", false, this::signOut);
            subscriptions();
        }
    }

    // ---- Notification-Listener Diagnostic Screen (counters only, zero raw text!) ----
    void diagnosticsDialog() {
        LinearLayout box = col();
        boolean granted = hasNotificationAccess();
        boolean connected = ListenerStats.isConnected(this);
        String stateText = connected ? "Connected" : granted ? "Granted" : "Not enabled";
        int stateColor = connected ? accent : granted ? secondary : warning;

        LinearLayout statusRow = row();
        spread(statusRow, label("Listener status", 14, ink, true));
        statusRow.addView(tag(stateText, stateColor, surfaceAlt), new LinearLayout.LayoutParams(-2, -2));
        box.addView(statusRow);
        gap(box, 8);
        String lastConn = ListenerStats.lastConnected(this);
        meta(box, "Last connected: " + (lastConn.isEmpty() ? "Never" : time(lastConn)));
        String lastEvt = ListenerStats.lastEvent(this);
        meta(box, "Last event: " + (lastEvt.isEmpty() ? "None yet" : time(lastEvt)));
        meta(box, "Last outcome: " + ListenerStats.lastOutcome(this));
        meta(box, "Counters only — zero message text or OTPs stored");
        gap(box, 12);

        LinearLayout r1 = row();
        diagTile(r1, "Seen", ListenerStats.totalSeen(this), ink);
        hgap(r1, 8);
        diagTile(r1, "Parsed", ListenerStats.totalParsed(this), accent);
        box.addView(r1);
        gap(box, 8);
        LinearLayout r2 = row();
        diagTile(r2, "Rejected", ListenerStats.totalRejected(this), warning);
        hgap(r2, 8);
        diagTile(r2, "Duplicates", ListenerStats.totalDuplicates(this), secondary);
        box.addView(r2);
        gap(box, 12);

        box.addView(label("By app", 12, muted, true));
        gap(box, 6);
        for (String pkg : PaymentParser.ALLOWED_PACKAGES) {
            LinearLayout rowBox = row();
            pad(rowBox, 12, 8);
            rowBox.setBackground(outline(surfaceAlt, edge, 8));
            boolean enabled = prefs.getBoolean(prefKey("app_" + pkg), true);
            spread(rowBox, label(PaymentParser.appLabel(pkg) + (enabled ? "" : " (off)"), 12, enabled ? ink : muted, true));
            rowBox.addView(monoLabel(
                ListenerStats.appSeen(this, pkg) + " / " + ListenerStats.appParsed(this, pkg) + " / " + ListenerStats.appRejected(this, pkg),
                11, muted, false), new LinearLayout.LayoutParams(-2, -2));
            box.addView(rowBox);
            gap(box, 4);
        }

        GlassSheet[] ref = new GlassSheet[1];
        action(box, "Open notification access", true, this::openNotificationSettings);
        action(box, "Battery optimization settings", false, () -> {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); }
            catch (ActivityNotFoundException | SecurityException ex) { note("Open Settings → Battery → Duewell → Unrestricted"); }
        });
        action(box, "Reset counters", false, () -> {
            ListenerStats.reset(this);
            if (ref[0] != null) ref[0].dismiss();
            diagnosticsDialog();
        });
        ref[0] = sheetDialog("Notification diagnostics", box).negative("Close").show();
    }

    private void diagTile(LinearLayout into, String titleText, int count, int color) {
        LinearLayout t = col();
        pad(t, 12, 10);
        t.setBackground(outline(surfaceAlt, edge, 10));
        t.addView(label(titleText, 11, muted, false));
        gap(t, 4);
        t.addView(monoLabel(String.valueOf(count), 20, color, true));
        spread(into, t);
    }

    boolean hasNotificationAccess() {
        String flat = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        if (flat == null) return false;
        ComponentName cn = new ComponentName(this, PaymentListener.class);
        return flat.contains(cn.flattenToString()) || flat.contains(cn.flattenToShortString());
    }

    void openNotificationSettings() {
        try { startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")); }
        catch (ActivityNotFoundException | SecurityException ex) { note("Open Settings → Notification access manually"); }
    }

    void chooseUpiApps() {
        LinearLayout box = col();
        for (String pkg : PaymentParser.ALLOWED_PACKAGES) {
            CheckBox cb = check(box, PaymentParser.appLabel(pkg), prefs.getBoolean(prefKey("app_" + pkg), true));
            cb.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(prefKey("app_" + pkg), on).apply());
        }
        sheetDialog("Allowed apps", box).positive("Done", () -> {}, true).show();
    }

    void simulatePaymentDialog() {
        if (!demo) return;
        LinearLayout box = col();
        long now = System.currentTimeMillis();
        action(box, "PhonePe: ₹500 from Kiran Joseph", true, () -> ingestSimulated("com.phonepe.app", "Money Received", "You received ₹500 from Kiran Joseph. UTR 412345678901", now));
        action(box, "GPay: ₹850 from Meera Shah", false, () -> ingestSimulated("com.google.android.apps.nbu.paisa.user", "Meera Shah paid you", "Meera Shah sent you ₹850.00 via UPI Ref 987654321098", now));
        action(box, "Duplicate UTR (ignored)", false, () -> ingestSimulated("com.phonepe.app", "Money Received", "You received ₹500 from Kiran Joseph. UTR 412345678901", now + 1000));
        action(box, "Missing sender: ₹280", false, () -> ingestSimulated("net.one97.paytm", "Payment Alert", "INR 280 credited to your account", now + 2000));
        action(box, "OTP alert (rejected)", false, () -> ingestSimulated("com.phonepe.app", "Security Alert", "Your OTP is 482910. Do not share OTP for ₹500 received.", now + 3000));
        action(box, "Outgoing debit (rejected)", false, () -> ingestSimulated("com.phonepe.app", "Paid", "You paid ₹500 to Kiran Joseph", now + 4000));
        sheetDialog("Simulate alert", box).negative("Close").show();
    }

    void ingestSimulated(String pkg, String titleText, String text, long postedAt) {
        PaymentParser.ParseResult parsed = PaymentParser.parseWithReason(pkg, titleText, text, postedAt);
        if (parsed.candidate == null) {
            ListenerStats.record(this, pkg, parsed.reason);
            note("Ignored (" + parsed.reason + ")"); return;
        }
        PaymentParser.MatchResult m = PaymentParser.matchLoans(parsed.candidate, PaymentListener.toSnapshots(db.openLoans()));
        if (db.addSuggestion(parsed.candidate, m)) {
            ListenerStats.record(this, pkg, "Queued");
            render();
            note("Queued " + money(parsed.candidate.amountPaise) + (parsed.candidate.senderRaw.isEmpty() ? "" : " from " + parsed.candidate.senderRaw));
        } else {
            ListenerStats.record(this, pkg, "Duplicate");
            note("Duplicate ignored");
        }
    }

    void reviewSuggestions() {
        List<Store.Suggestion> pending = db.pendingSuggestions();
        LinearLayout box = col();
        GlassSheet dlg = sheetDialog("Payment suggestions", box).negative("Close");
        if (pending.isEmpty()) {
            copy(box, "No pending payment suggestions");
        } else {
            meta(box, "Confirm each credit in your UPI app before updating a loan");
            List<Store.Loan> open = db.openLoans();
            for (Store.Suggestion s : pending) {
                gap(box, 12);
                LinearLayout c = col();
                pad(c, 12, 12);
                c.setBackground(outline(surfaceAlt, edge, 12));
                LinearLayout hdr = row();
                spread(hdr, monoLabel(money(s.amountPaise), 20, ink, true));
                hdr.addView(tag(s.confidence + (s.ambiguous ? " · Multiple" : ""), s.ambiguous ? warning : accent, panel), new LinearLayout.LayoutParams(-2, -2));
                c.addView(hdr);
                gap(c, 4);
                meta(c, s.summary);
                meta(c, time(s.receivedAt));
                if (open.isEmpty()) {
                    meta(c, "No open loans to match");
                } else {
                    String[] labels = new String[open.size()];
                    int defaultIdx = 0;
                    for (int i = 0; i < open.size(); i++) {
                        Store.Loan l = open.get(i);
                        labels[i] = l.name + " · " + money(l.left()) + " due " + date(l.due);
                        if (l.id.equals(s.matchedLoanId)) defaultIdx = i;
                    }
                    Spinner picker = new Spinner(this);
                    ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, labels) {
                        @Override public View getView(int i, View v, android.view.ViewGroup p) { return label(getItem(i), 13, ink, true); }
                    };
                    picker.setAdapter(ad);
                    picker.setSelection(defaultIdx);
                    picker.setMinimumHeight(dp(48));
                    c.addView(picker);
                    action(c, "Confirm & apply payment", true, () -> confirmSuggestionDialog(dlg, s, open.get(picker.getSelectedItemPosition())));
                }
                action(c, "Dismiss", false, () -> {
                    db.dismissSuggestion(s.id);
                    dlg.dismiss(); render();
                    if (db.pendingSuggestionCount() > 0) reviewSuggestions();
                });
                box.addView(c);
            }
        }
        dlg.show();
    }

    void confirmSuggestionDialog(GlassSheet parent, Store.Suggestion s, Store.Loan l) {
        if (s.amountPaise > l.left()) {
            note("Amount exceeds " + l.name + "’s remaining balance");
            return;
        }
        long remaining = l.left() - s.amountPaise;
        LinearLayout box = col();
        box.addView(label(money(s.amountPaise) + " received from " + l.name + "?", 15, ink, true));
        gap(box, 4);
        meta(box, s.ref.isEmpty() ? "No UTR found — verify in your UPI app" : "Ref " + s.ref);
        EditText dueInput = null;
        if (remaining > 0) {
            LocalDate earliest = today().plusDays(1), next = LocalDate.parse(l.due).plusDays(1);
            dueInput = dateField(box, "New due date for " + money(remaining), (next.isBefore(earliest) ? earliest : next).toString());
        } else {
            gap(box, 6); meta(box, "This settles the loan and stops reminders");
        }
        EditText finalDue = dueInput;
        GlassSheet[] ref = new GlassSheet[1];
        ref[0] = sheetDialog("Confirm update", box)
            .negative("Cancel")
            .positive("Confirm", () -> {
                try {
                    String nextDate = remaining == 0 ? null : value(finalDue);
                    if (nextDate != null && LocalDate.parse(nextDate).isBefore(today())) throw new IllegalArgumentException("Choose today or a future date");
                    db.payWithSuggestion(s.id, UUID.randomUUID().toString(), l.id, s.amountPaise, nextDate, s.ref);
                    ref[0].dismiss(); parent.dismiss(); render();
                    showRepaymentConfirmation(l, s.amountPaise, remaining, nextDate);
                } catch (IllegalArgumentException ex) { note(ex.getMessage()); }
            }, false).show();
    }

    void configureUpiDialog() {
        LinearLayout box = col();
        EditText vpa = field(box, "UPI ID", lenderVpa(), TEXT);
        EditText payee = field(box, "Payee name", lenderPayee(), TEXT);
        GlassSheet[] ref = new GlassSheet[1];
        ref[0] = sheetDialog("Repayment QR", box)
            .negative("Cancel")
            .positive("Save", () -> {
                try {
                    String cleanVpa = UpiQr.validateVpa(value(vpa));
                    String cleanName = UpiQr.validatePayeeName(value(payee));
                    CryptoBox.putSecretPref(this, prefs, prefKey("lender_upi_id"), cleanVpa);
                    CryptoBox.putSecretPref(this, prefs, prefKey("lender_upi_name"), cleanName);
                    ref[0].dismiss(); render(); note("UPI details saved");
                } catch (IllegalArgumentException ex) { note(ex.getMessage()); }
            }, false).show();
    }

    void previewSampleQr() {
        Store.Loan sample = new Store.Loan();
        sample.id = "sample"; sample.name = "Lokesh"; sample.note = "Sample balance"; sample.amount = 30000; sample.paid = 0; sample.due = today().toString();
        repaymentQrDialog(sample);
    }

    void subscriptions() {
        LinearLayout c = card(body);
        sectionHeading(c, "Subscription");
        if (profile.optBoolean("owner")) {
            meta(c, "Owner access");
            action(c, "Review payment references", true, () -> api("/admin/pending", null, this::review));
        } else {
            meta(c, profile.optBoolean("active") ? "Active until " + date(profile.optString("end")) : "₹50 for three calendar months");
            if (profile.optBoolean("qr")) action(c, "View UPI QR and submit reference", true, this::paymentRequest);
        }
        JSONArray receipts = profile.optJSONArray("receipts");
        if (receipts == null) return;
        for (int i = 0; i < receipts.length(); i++) {
            JSONObject entry = receipts.optJSONObject(i);
            if (entry == null) continue;
            gap(c, 8);
            c.addView(label(entry.optString("status") + " · " + entry.optString("ref"), 13, ink, true));
            if (!entry.isNull("invoice")) meta(c, "Invoice " + entry.optString("invoice") + " · " + date(entry.optString("start")) + " to " + date(entry.optString("end")));
        }
    }

    void paymentRequest() {
        LinearLayout content = col();
        LinearLayout qr = col(); content.addView(qr);
        EditText refInput = field(content, "UPI transaction reference", "", TEXT);
        GlassSheet[] dlg = new GlassSheet[1];
        dlg[0] = sheetDialog("Subscribe or renew", content)
            .negative("Close")
            .positive("Submit", () -> api("/submit", object("ref", value(refInput)), result -> {
                update(result); dlg[0].dismiss(); render();
            }), false).show();
        showQr(qr);
    }

    void review(JSONObject data) {
        LinearLayout box = col();
        JSONArray requests = data.optJSONArray("requests");
        GlassSheet pending = sheetDialog("Payment review", box).negative("Close");
        if (requests == null || requests.length() == 0) copy(box, "No pending references");
        for (int i = 0; requests != null && i < requests.length(); i++) {
            JSONObject item = requests.optJSONObject(i);
            if (item == null) continue;
            gap(box, 8);
            LinearLayout c = col();
            pad(c, 12, 12);
            c.setBackground(outline(surfaceAlt, edge, 10));
            c.addView(label(item.optString("ref"), 14, ink, true));
            meta(c, item.optString("email"));
            action(c, "Approve", true, () -> confirmReview(pending, item, "Approved"));
            action(c, "Reject", false, () -> confirmReview(pending, item, "Rejected"));
            box.addView(c);
        }
        pending.show();
    }

    void confirmReview(GlassSheet list, JSONObject entry, String decision) {
        LinearLayout cb = col();
        copy(cb, entry.optString("ref"));
        sheetDialog(decision.equals("Approved") ? "Confirm ₹50 received" : "Reject reference?", cb)
            .negative("Cancel")
            .positive("Confirm", () -> {
                JSONObject data = object("id", entry.optString("id"));
                try { data.put("decision", decision); } catch (JSONException e) { throw new IllegalStateException(e); }
                api("/admin/review", data, v -> { list.dismiss(); api("/admin/pending", null, this::review); });
            }, true).show();
    }

    void queue() {
        LinearLayout box = col();
        if (prefs.getBoolean(prefKey("paused"), false)) { box.addView(label("All reminders are paused", 13, warning, true)); gap(box, 6); }
        if (quiet()) { meta(box, "Quiet hours active (20:00–09:00 IST)"); gap(box, 6); }
        GlassSheet popup = sheetDialog("Reminder queue", box).negative("Close");
        int count = 0;
        for (Store.Loan l : db.loans()) {
            long days = ChronoUnit.DAYS.between(today(), LocalDate.parse(l.due));
            boolean eligibleText = l.consent && (!db.blocked(l.wa) || (days < 0 && !db.blocked(l.phone)));
            boolean eligibleVoice = days < 0 && l.voiceConsent && !l.phone.isEmpty() && !db.voiceBlocked(l.phone);
            if (l.left() == 0 || l.paused || days == 0 || days > 1 || (!eligibleText && !eligibleVoice)) continue;
            count++;
            gap(box, 8);
            LinearLayout c = col();
            pad(c, 12, 12);
            c.setBackground(outline(surfaceAlt, edge, 12));
            c.addView(monoLabel(l.name + " · " + money(l.left()), 15, ink, true));
            meta(c, days < 0 ? "Overdue since " + date(l.due) : "Due tomorrow");
            if (eligibleText) {
                if (!db.blocked(l.wa)) actionAccent(c, "Send WhatsApp", R.drawable.ic_message, () -> { popup.dismiss(); instantMessageSheet(l, "WhatsApp"); });
                if (days < 0 && !db.blocked(l.phone)) actionIcon(c, "Send SMS", R.drawable.ic_bell, false, () -> { popup.dismiss(); instantMessageSheet(l, "SMS"); });
            }
            if (eligibleVoice) {
                if (db.opened(today().toString(), "Voice", l.phone)) meta(c, "Voice call initiated today");
                else actionIcon(c, "Voice reminder", R.drawable.ic_phone, false, () -> voiceReminderDialog(l, popup));
            }
            box.addView(c);
        }
        if (count == 0) {
            copy(box, "No due-tomorrow or overdue reminders today");
            action(box, "Send WhatsApp to any loan", false, () -> { popup.dismiss(); quickSendSheet(); });
        }
        popup.show();
    }
}
