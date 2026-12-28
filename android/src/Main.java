package app.duewell.ledger;

import android.Manifest;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.*;
import android.view.animation.OvershootInterpolator;
import android.widget.*;
import org.json.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

public final class Main extends Ledger {
    String query = "", filter = "All";
    boolean receiverRegistered;
    boolean splashShown;
    final Handler uiHandler = new Handler(Looper.getMainLooper());
    final List<Store.Loan> batchQueue = new ArrayList<>();
    int batchIndex = 0;
    String batchMode = ""; // "wa" | "dial"

    final BroadcastReceiver suggestionReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (db != null && "Dashboard".equals(tab) && !isFinishing() && !isDestroyed()) render();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            tab = state.getString("tab", "Dashboard");
            splashShown = state.getBoolean("splashShown", true);
        }
        if (!splashShown && !reducedMotion()) {
            showAnimatedSplash(() -> {
                splashShown = true;
                restore();
                handleDeepLink(getIntent());
            });
        } else {
            splashShown = true;
            restore();
            handleDeepLink(getIntent());
        }
    }

    /** Animated Duewell logo splash with spring scale-in & ring spinner transition. */
    private void showAnimatedSplash(Runnable onDone) {
        palette();
        FrameLayout splash = new FrameLayout(this);
        AuroraBackdropView bgView = new AuroraBackdropView(this);
        bgView.setTheme(dark);
        splash.addView(bgView, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout center = col();
        center.setGravity(Gravity.CENTER);
        FrameLayout logo = new FrameLayout(this);
        logo.setBackground(heroGlassBg(24));
        elevate(logo, 12f);
        logo.addView(label("D", 34, MINT, true), new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        center.addView(logo, new LinearLayout.LayoutParams(dp(84), dp(84)));
        gap(center, 18);
        TextView word = label("Duewell", 26, ink, true);
        center.addView(word);
        gap(center, 6);
        TextView sub = label("Personal receivables ledger", 12, muted, false);
        center.addView(sub);
        gap(center, 24);
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(MINT));
        center.addView(spinner, new LinearLayout.LayoutParams(dp(26), dp(26)));

        splash.addView(center, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        setContentView(splash);

        logo.setScaleX(0.84f); logo.setScaleY(0.84f); logo.setAlpha(0.45f);
        word.setAlpha(0.35f); word.setTranslationY(dp(10));
        sub.setAlpha(0.25f);
        logo.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(420)
            .setInterpolator(new OvershootInterpolator(1.5f)).start();
        word.animate().alpha(1f).translationY(0f).setStartDelay(120).setDuration(320).start();
        sub.animate().alpha(1f).setStartDelay(220).setDuration(280).start();

        uiHandler.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) onDone.run();
        }, 900);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleDeepLink(intent);
    }

    private void handleDeepLink(Intent intent) {
        if (db == null || intent == null) return;
        String target = intent.getStringExtra("open");
        if ("suggestions".equals(target)) { intent.removeExtra("open"); reviewSuggestions(); }
        else if ("multisend".equals(target) || "queue".equals(target)) { intent.removeExtra("open"); multiSendDialog("wa"); }
    }

    @Override protected void onResume() {
        super.onResume();
        if (!receiverRegistered) {
            IntentFilter f = new IntentFilter(PaymentListener.ACTION_NEW_SUGGESTION);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(suggestionReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(suggestionReceiver, f);
            receiverRegistered = true;
        }
        // Automatically complete Google OAuth sign-in when returning from browser!
        if (!Config.URL.isEmpty() && !poll.isEmpty() && bearer.isEmpty()) {
            finishLogin();
        }
        // Continue guided Multi-send / Auto-dialer step when returning from WhatsApp or Dialer!
        if (batchIndex > 0 && batchIndex < batchQueue.size() && db != null && !isFinishing()) {
            uiHandler.postDelayed(this::promptNextInBatch, 350);
        }
        if (db != null && "Dashboard".equals(tab) && splashShown) render();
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
        state.putBoolean("splashShown", splashShown);
    }

    @Override void landing() {
        scaffold();
        ((View) nav.getParent()).setVisibility(View.GONE);
        gap(body, 28);
        brand();
        gap(body, 32);

        LinearLayout hero = col();
        pad(hero, 22, 24);
        hero.setBackground(heroGlassBg(28));
        elevate(hero, 10f);
        hero.addView(label("Personal ledger for\nmoney you’ve lent", 32, 0xfff4f8f7, true));
        gap(hero, 10);
        hero.addView(label("Telugu reminders, PhonePe alert detection, dynamic UPI QRs, multi-send WhatsApp, and Keystore-encrypted storage.", 14, 0xffb3c4d1, false));
        gap(hero, 20);

        landingLine(hero, R.drawable.ic_message, "Multi-send WhatsApp (Telugu) + Auto dialer");
        landingLine(hero, R.drawable.ic_activity, "On-device PhonePe / GPay payment alerts");
        landingLine(hero, R.drawable.ic_lock, "Hardware-backed AES-256-GCM encryption");
        gap(hero, 20);

        if (!Config.URL.isEmpty()) {
            hero.addView(capsuleButton("Sign in with Google", R.drawable.ic_shield, false, this::beginLogin));
            if (!poll.isEmpty()) action(hero, "Finish sign-in", false, this::finishLogin);
            action(hero, "Open local mode", false, this::startDemo);
        } else {
            hero.addView(capsuleButton("Open Duewell", R.drawable.ic_chevron_right, false, this::startDemo));
        }
        body.addView(hero);
    }

    private void landingLine(LinearLayout into, int iconRes, String text) {
        LinearLayout r = row();
        r.addView(iconBox(iconRes, 32, 15, MINT, 0x441c2c3b));
        hgap(r, 12);
        spread(r, label(text, 13, 0xffe4edf2, false));
        into.addView(r);
        gap(into, 10);
    }

    void brand() {
        LinearLayout header = row();
        FrameLayout mark = new FrameLayout(this);
        mark.setBackground(heroGlassBg(13));
        elevate(mark, 4f);
        mark.addView(label("D", 17, MINT, true), new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        header.addView(mark, new LinearLayout.LayoutParams(dp(40), dp(40)));
        hgap(header, 12);
        LinearLayout wordWrap = col();
        wordWrap.addView(label("Duewell", 20, ink, true));
        String subText = db == null ? "Personal INR ledger"
            : (demo ? "Local workspace" : profile.optString("name", profile.optString("email", "Member")));
        wordWrap.addView(label(subText, 11, muted, false));
        spread(header, wordWrap);
        if (db == null) {
            header.addView(tag("INR", accent, surfaceAlt), new LinearLayout.LayoutParams(-2, -2));
        } else if (!demo && profile != null && !profile.optString("email").isEmpty()) {
            header.addView(tag(profile.optBoolean("owner") ? "Owner" : "Member", accent, surfaceAlt), new LinearLayout.LayoutParams(-2, -2));
        } else {
            header.addView(tag("Local", muted, surfaceAlt), new LinearLayout.LayoutParams(-2, -2));
        }
        body.addView(header);
    }

    @Override void render() {
        if (db == null) { landing(); return; }
        ensureTenglishTemplates();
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
        FrameLayout diagBtn = iconBox(R.drawable.ic_activity, 44, 18, accent, surfaceAlt);
        diagBtn.setMinimumWidth(dp(48)); diagBtn.setMinimumHeight(dp(48));
        diagBtn.setContentDescription("Notification diagnostics");
        diagBtn.setBackground(rippleOf(bevelButtonBg(14), dark ? 0x24b8efdb : 0x16142940));
        attachSpringPress(diagBtn, false);
        diagBtn.setFocusable(true);
        diagBtn.setOnClickListener(v -> diagnosticsDialog());
        headingRow.addView(diagBtn);
        body.addView(headingRow);
        gap(body, 14);

        int pendingCount = db.pendingSuggestionCount();
        if (pendingCount > 0) {
            LinearLayout alert = card(body);
            LinearLayout top = row();
            top.addView(iconBox(R.drawable.ic_bell, 34, 16, 0xff091a14, MINT));
            hgap(top, 10);
            spread(top, label(pendingCount + (pendingCount == 1 ? " payment suggestion" : " payment suggestions"), 14, ink, true));
            top.addView(tag("Confirm", 0xff091a14, MINT), new LinearLayout.LayoutParams(-2, -2));
            alert.addView(top);
            gap(alert, 6);
            meta(alert, "UPI app lo credit check chesi confirm cheyandi");
            actionAccent(alert, "Review suggestions", R.drawable.ic_check, this::reviewSuggestions);
        }

        // Signature Spatial Hero Balance Card (squircle + rim light + tick-scale gauge + ring!)
        LinearLayout hero = col();
        pad(hero, 20, 20);
        hero.setBackground(heroGlassBg(28));
        elevate(hero, 10f);
        float collectedRatio = originalSum > 0 ? (float) paidSum / (float) originalSum : 0f;
        float overdueRatio = originalSum > 0 ? (float) overdue / (float) originalSum : 0f;

        LinearLayout heroTop = row();
        LinearLayout amtCol = col();
        amtCol.addView(label("Total outstanding", 12, MINT, true));
        gap(amtCol, 6);
        amtCol.addView(monoLabel(money(total), 36, 0xfff5f9f8, true));
        spread(heroTop, amtCol);
        RingBadgeView ring = new RingBadgeView(this);
        ring.configure(collectedRatio, 0x44ffffff, overdue > 0 ? EMBER : MINT);
        heroTop.addView(ring);
        hero.addView(heroTop);
        gap(hero, 12);

        TickGaugeView gauge = new TickGaugeView(this);
        gauge.configure(collectedRatio, overdueRatio, 0x33ffffff, MINT, EMBER, 0xfff5f9f8);
        hero.addView(gauge, new LinearLayout.LayoutParams(-1, -2));
        gap(hero, 6);

        LinearLayout legend = row();
        spread(legend, label(money(paidSum) + " collected", 12, 0xffaec2d1, false));
        legend.addView(monoLabel(openCount + " open", 12, 0xffaec2d1, false), new LinearLayout.LayoutParams(-2, -2));
        hero.addView(legend);
        gap(hero, 16);

        hero.addView(capsuleButton("Add loan", R.drawable.ic_plus, false, this::add));
        body.addView(hero);
        gap(body, 14);

        // Bento 2x2 Metrics
        pair("Due today", now, false, "Overdue", overdue, true);
        pair("Next 7 days", week, false, "Next 30 days", month, false);
        gap(body, 6);

        // ONLY TWO primary quick actions requested on Main Page: Multi-send WhatsApp & Auto dialer!
        LinearLayout dual = row();
        quickAction(dual, R.drawable.ic_message, "Multi-send", "WhatsApp batch", accent, () -> multiSendDialog("wa"));
        hgap(dual, 10);
        quickAction(dual, R.drawable.ic_phone, "Auto dialer", "Voice sequence", warning, () -> multiSendDialog("dial"));
        body.addView(dual);
        gap(body, 22);

        LinearLayout upHead = row();
        spread(upHead, label("Upcoming", 17, ink, true));
        if (upcoming.size() > 8) {
            TextView allBtn = label("View all", 13, accent, true);
            allBtn.setPadding(dp(8), dp(8), dp(0), dp(8));
            allBtn.setOnClickListener(v -> { tab = "Ledger"; filter = "Upcoming"; render(); });
            upHead.addView(allBtn);
        }
        body.addView(upHead);
        gap(body, 10);

        if (upcoming.isEmpty()) {
            LinearLayout empty = card(body);
            copy(empty, "No upcoming repayments");
            if (demo && loans.isEmpty()) action(empty, "Load sample loans", false, this::seed);
        }
        for (int i = 0; i < Math.min(upcoming.size(), 8); i++) loanCard(body, upcoming.get(i));
    }

    /** Multi-send WhatsApp ("all" or selected borrowers) & Auto dialer batch flow! */
    void multiSendDialog(String mode) {
        boolean isWa = "wa".equals(mode);
        List<Store.Loan> eligible = new ArrayList<>();
        for (Store.Loan l : db.openLoans()) {
            String target = isWa ? (l.wa.isEmpty() ? l.phone : l.wa) : l.phone;
            if (target.isEmpty() || db.blocked(target)) continue;
            if (!isWa && db.voiceBlocked(target)) continue;
            eligible.add(l);
        }
        LinearLayout box = col();
        if (eligible.isEmpty()) {
            copy(box, isWa ? "Phone/WhatsApp number unna open loans levu." : "Call cheyadaniki open loans levu.");
            sheetDialog(isWa ? "Multi-send WhatsApp" : "Auto dialer", box).positive("Add loan", this::add, true).show();
            return;
        }
        meta(box, isWa
            ? "Andarini leda konthamandini select cheyandi. Telugu WhatsApp drafts oka taruvata okati open avuthayi."
            : "Borrowers ni select cheyandi. Telugu script audio preview tho Auto dialer sequence open avuthundi.");
        gap(box, 8);

        List<CheckBox> boxes = new ArrayList<>();
        LinearLayout toggleRow = row();
        TextView selAll = button("Select all", false, () -> { for (CheckBox cb : boxes) cb.setChecked(true); });
        TextView selOver = button("Overdue only", false, () -> {
            for (int i = 0; i < boxes.size(); i++) boxes.get(i).setChecked("Overdue".equals(status(eligible.get(i))));
        });
        LinearLayout.LayoutParams t1 = new LinearLayout.LayoutParams(0, -2, 1f); t1.setMargins(0, 0, dp(4), 0);
        LinearLayout.LayoutParams t2 = new LinearLayout.LayoutParams(0, -2, 1f); t2.setMargins(dp(4), 0, 0, 0);
        toggleRow.addView(selAll, t1);
        toggleRow.addView(selOver, t2);
        box.addView(toggleRow);
        gap(box, 8);

        for (Store.Loan l : eligible) {
            boolean preSelect = isWa || "Overdue".equals(status(l));
            CheckBox cb = check(box, l.name + " · " + money(l.left()) + " (" + status(l) + ")", preSelect);
            boxes.add(cb);
        }

        GlassSheet[] ref = new GlassSheet[1];
        ref[0] = sheetDialog(isWa ? "Multi-send WhatsApp" : "Auto dialer", box)
            .negative("Cancel")
            .positive(isWa ? "Start WhatsApp batch" : "Start auto dialer", () -> {
                batchQueue.clear();
                for (int i = 0; i < boxes.size(); i++) {
                    if (boxes.get(i).isChecked()) batchQueue.add(eligible.get(i));
                }
                if (batchQueue.isEmpty()) { note("At least okkarini select cheyandi"); return; }
                batchIndex = 0;
                batchMode = mode;
                ref[0].dismiss();
                launchBatchItem(0);
            }, false).show();
    }

    void launchBatchItem(int index) {
        if (index >= batchQueue.size()) {
            batchQueue.clear(); batchIndex = 0; batchMode = "";
            note("All reminders finished!");
            render();
            return;
        }
        Store.Loan l = batchQueue.get(index);
        batchIndex = index + 1;
        if ("wa".equals(batchMode)) {
            String receiver = l.wa.isEmpty() ? l.phone : l.wa;
            String text = draftMessageFor(l, "WhatsApp", receiver);
            String id = UUID.randomUUID().toString();
            db.reserve(id, l.id, today().toString(), "WhatsApp", receiver, 5);
            if (!openMessageDraft("WhatsApp", receiver, text)) db.release(id);
            else note("Opening " + (index + 1) + "/" + batchQueue.size() + ": " + l.name);
        } else {
            String script = VoiceReminder.script("te", voiceIncludeAmount(), l.name, money(l.left()));
            speakPreview(script);
            String id = UUID.randomUUID().toString();
            db.reserve(id, l.id, today().toString(), "Voice", l.phone, 100);
            Intent dial = new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", l.phone, null));
            try {
                startActivity(dial);
                db.logVoice(id, today().toString(), l.phone, l.id, "dialer", "Dialed", "", script);
                note("Dialing " + (index + 1) + "/" + batchQueue.size() + ": " + l.name);
            } catch (ActivityNotFoundException | SecurityException ex) {
                db.release(id); note("No dialer available");
            }
        }
    }

    void promptNextInBatch() {
        if (batchIndex >= batchQueue.size()) {
            batchQueue.clear(); batchIndex = 0; batchMode = "";
            return;
        }
        Store.Loan next = batchQueue.get(batchIndex);
        boolean isWa = "wa".equals(batchMode);
        LinearLayout box = col();
        copy(box, "Progress: " + batchIndex + " / " + batchQueue.size() + " done.");
        gap(box, 6);
        box.addView(label("Next: " + next.name + " · " + money(next.left()), 16, ink, true));
        if (isWa) meta(box, "Telugu draft ready — WhatsApp lo Send tap chesi tirigi randi.");
        else meta(box, "Telugu script speak avuthundi & dialer open avuthundi.");
        int nextIdx = batchIndex;
        sheetDialog(isWa ? "Next WhatsApp" : "Next call", box)
            .negative("Stop batch")
            .positive("Open next (" + (nextIdx + 1) + "/" + batchQueue.size() + ")", () -> launchBatchItem(nextIdx), true)
            .show();
    }

    void quickAction(LinearLayout parent, int iconRes, String titleText, String subText, int tint, Runnable onTap) {
        LinearLayout tile = row();
        pad(tile, 13, 13);
        tile.setBackground(rippleOf(glassCardBg(20), dark ? 0x26b8efdb : 0x16142940));
        elevate(tile, 5f);
        attachSpringPress(tile, true);
        tile.setMinimumHeight(dp(64));
        tile.setFocusable(true);
        tile.addView(iconBox(iconRes, 38, 18, tint, dark ? 0x99232e3b : surfaceAlt));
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
        hgap(line, 10);
        metric(line, right, b, rightAlert);
        body.addView(line);
        gap(body, 10);
    }

    void metric(LinearLayout line, String name, long amount, boolean alert) {
        boolean lit = alert && amount > 0;
        LinearLayout tile = col();
        tile.setBackground(lit
            ? new SpatialGlassDrawable(20, dark ? 0xcc2c1c1a : 0xecfff0ec, dark ? 0xc01b1212 : 0xe4fae1da,
                dark ? 0x55ff8d66 : 0x66d96b52, 0x18ffffff, dark ? 0x18ff7e58 : 0, false)
            : glassCardBg(20));
        elevate(tile, 4f);
        pad(tile, 15, 14);
        tile.addView(label(name, 12, lit ? warning : muted, true));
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
        body.addView(capsuleButton("Add loan", R.drawable.ic_plus, false, this::add));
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
                TextView p = label(fName, 13, active ? 0xff091a14 : secondary, active);
                pad(p, 15, 10);
                p.setMinHeight(dp(40));
                p.setGravity(Gravity.CENTER);
                p.setBackground(rippleOf(active ? accentGlowBg(20, false) : bevelButtonBg(20), dark ? 0x22b8efdb : 0x12000000));
                attachSpringPress(p, false);
                p.setSelected(active);
                p.setFocusable(true);
                p.setOnClickListener(v -> { filter = fName; fillHolder[0].run(); });
                pillBar.addView(p);
                hgap(pillBar, 8);
            }
        };

        filterScroll.addView(pillBar);
        body.addView(filterScroll);
        gap(body, 14);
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

    /** Streamlined Settings + rich Google Profile Card when signed in. */
    void settings() {
        title(body, "Settings", 28);
        gap(body, 16);

        // Google Account / Profile card (with full user details!)
        if (!Config.URL.isEmpty()) {
            LinearLayout acct = card(body);
            if (!demo && profile != null && !profile.optString("email").isEmpty()) {
                LinearLayout top = row();
                String displayName = profile.optString("name", profile.optString("email").split("@")[0]);
                String initial = displayName.isEmpty() ? "U" : displayName.substring(0, 1).toUpperCase(Locale.ROOT);
                FrameLayout avatar = new FrameLayout(this);
                avatar.setBackground(accentGlowBg(24, false));
                avatar.addView(label(initial, 20, 0xff091a14, true), new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
                top.addView(avatar, new LinearLayout.LayoutParams(dp(48), dp(48)));
                hgap(top, 12);
                LinearLayout info = col();
                info.addView(label(displayName, 16, ink, true));
                meta(info, profile.optString("email"));
                spread(top, info);
                top.addView(tag(profile.optBoolean("owner") ? "Owner" : (profile.optBoolean("active") ? "Active" : "Free"),
                    0xff091a14, profile.optBoolean("active") ? MINT : CORAL), new LinearLayout.LayoutParams(-2, -2));
                acct.addView(top);
                gap(acct, 8);
                String end = profile.optString("end", "");
                meta(acct, profile.optBoolean("owner") ? "Owner access · Membership review enabled"
                    : (profile.optBoolean("active") && !end.isEmpty() ? "Valid until " + date(end) : "₹50 / 3 months subscription"));
                action(acct, "Refresh profile", false, () -> api("/me", null, v -> { update(v); render(); }));
                if (profile.optBoolean("owner")) {
                    actionAccent(acct, "Review payment references", R.drawable.ic_shield, () -> api("/admin/pending", null, this::review));
                } else if (profile.optBoolean("qr")) {
                    actionAccent(acct, "Subscribe / renew (₹50)", R.drawable.ic_qr, this::paymentRequest);
                }
                action(acct, "Sign out", false, this::signOut);
            } else {
                sectionHeading(acct, "Google account");
                meta(acct, "Sign in to view your profile, sync membership, and unlock owner controls.");
                actionAccent(acct, "Sign in with Google", R.drawable.ic_shield, this::beginLogin);
                if (!poll.isEmpty()) action(acct, "Finish sign-in", false, this::finishLogin);
            }
        }

        // 1. Reminders (Telugu) & Voice clips
        LinearLayout reminders = card(body);
        sectionHeading(reminders, "Reminders (Telugu)");
        CheckBox pause = check(reminders, "Pause all reminders", prefs.getBoolean(prefKey("paused"), false));
        pause.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(prefKey("paused"), on).apply());
        CheckBox autoDigest = check(reminders, "Daily alert (09:00–20:00 IST)", prefs.getBoolean(prefKey("auto_digest"), false));
        autoDigest.setOnCheckedChangeListener((b, on) -> {
            if (on && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifPermGranted = () -> {
                    prefs.edit().putBoolean(prefKey("auto_digest"), true).apply();
                    ReminderScheduler.schedule(this, true);
                    note("Daily alert enabled");
                };
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 22);
                autoDigest.setChecked(false);
                return;
            }
            prefs.edit().putBoolean(prefKey("auto_digest"), on).apply();
            ReminderScheduler.schedule(this, on);
            note(on ? "Daily alert scheduled" : "Daily alert disabled");
        });
        CheckBox includeAmt = check(reminders, "Include amount in Telugu voice script", voiceIncludeAmount());
        includeAmt.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(prefKey("voice_include_amount"), on).apply());
        action(reminders, "Edit 15 Telugu templates", false, this::templates);
        actionIcon(reminders, "Voice clips (" + VoiceClips.savedCount(this) + "/4 saved)", R.drawable.ic_activity, false, this::voiceClipsDialog);

        // 2. Payment detection
        LinearLayout suggest = card(body);
        LinearLayout sHead = row();
        spread(sHead, label("Payment detection", 15, ink, true));
        int pending = db.pendingSuggestionCount();
        if (pending > 0) sHead.addView(tag(pending + " pending", 0xff091a14, MINT), new LinearLayout.LayoutParams(-2, -2));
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

        // 4. Data & display
        LinearLayout dataCard = card(body);
        sectionHeading(dataCard, "Data & display");
        meta(dataCard, "Encrypted locally with Android Keystore AES-256-GCM");
        CheckBox theme = check(dataCard, "Dark aurora theme", dark);
        theme.setOnCheckedChangeListener((b, on) -> { dark = on; prefs.edit().putBoolean("dark", on).apply(); render(); });
        actionIcon(dataCard, "Export ledger JSON", R.drawable.ic_download, false, this::export);
    }

    // ---- Notification Diagnostics ----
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
            rowBox.setBackground(outline(surfaceAlt, edge, 10));
            boolean enabled = prefs.getBoolean(prefKey("app_" + pkg), true);
            spread(rowBox, label(PaymentParser.appLabel(pkg) + (enabled ? "" : " (off)"), 12, enabled ? ink : muted, true));
            rowBox.addView(monoLabel(
                ListenerStats.appSeen(this, pkg) + " / " + ListenerStats.appParsed(this, pkg) + " / " + ListenerStats.appRejected(this, pkg),
                11, muted, false), new LinearLayout.LayoutParams(-2, -2));
            box.addView(rowBox);
            gap(box, 4);
        }

        GlassSheet[] ref = new GlassSheet[1];
        actionAccent(box, "Open notification access", R.drawable.ic_bell, this::openNotificationSettings);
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
        t.setBackground(outline(surfaceAlt, edge, 12));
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
            meta(box, "UPI app lo confirm chesaka loan update cheyandi");
            List<Store.Loan> open = db.openLoans();
            for (Store.Suggestion s : pending) {
                gap(box, 12);
                LinearLayout c = col();
                pad(c, 12, 12);
                c.setBackground(outline(surfaceAlt, edge, 14));
                LinearLayout hdr = row();
                spread(hdr, monoLabel(money(s.amountPaise), 20, ink, true));
                hdr.addView(tag(s.confidence + (s.ambiguous ? " · Multiple" : ""), 0xff091a14, s.ambiguous ? CORAL : MINT), new LinearLayout.LayoutParams(-2, -2));
                c.addView(hdr);
                gap(c, 4);
                meta(c, s.summary);
                meta(c, time(s.receivedAt));
                if (open.isEmpty()) {
                    meta(c, "Open loans levu");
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
                    actionAccent(c, "Confirm & apply payment", R.drawable.ic_check, () -> confirmSuggestionDialog(dlg, s, open.get(picker.getSelectedItemPosition())));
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
        if (s.amountPaise > l.left()) { note("Amount remaining balance kante ekkuva undi"); return; }
        long remaining = l.left() - s.amountPaise;
        LinearLayout box = col();
        box.addView(label(l.name + " nundi " + money(s.amountPaise) + " vachinda?", 15, ink, true));
        gap(box, 4);
        meta(box, s.ref.isEmpty() ? "UTR ledu — UPI app lo check cheyandi" : "Ref " + s.ref);
        EditText dueInput = null;
        if (remaining > 0) {
            LocalDate earliest = today().plusDays(1), next = LocalDate.parse(l.due).plusDays(1);
            dueInput = dateField(box, "New due date for " + money(remaining), (next.isBefore(earliest) ? earliest : next).toString());
        } else {
            gap(box, 6); meta(box, "Loan settle avuthundi & reminders stop avuthayi");
        }
        EditText finalDue = dueInput;
        GlassSheet[] ref = new GlassSheet[1];
        ref[0] = sheetDialog("Confirm update", box)
            .negative("Cancel")
            .positive("Confirm", () -> {
                try {
                    String nextDate = remaining == 0 ? null : value(finalDue);
                    if (nextDate != null && LocalDate.parse(nextDate).isBefore(today())) throw new IllegalArgumentException("Future date select cheyandi");
                    db.payWithSuggestion(s.id, UUID.randomUUID().toString(), l.id, s.amountPaise, nextDate, s.ref);
                    ref[0].dismiss(); parent.dismiss(); render();
                    showRepaymentConfirmation(l, s.amountPaise, remaining, nextDate);
                } catch (IllegalArgumentException ex) { note(ex.getMessage()); }
            }, false).show();
    }

    void configureUpiDialog() {
        LinearLayout box = col();
        EditText vpa = field(box, "UPI ID", lenderVpa().isEmpty() ? "9398469928@ibl" : lenderVpa(), TEXT);
        EditText payee = field(box, "Payee name", lenderPayee().isEmpty() ? "Ganesh" : lenderPayee(), TEXT);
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

    void paymentRequest() {
        LinearLayout content = col();
        meta(content, "₹50 pay chesi transaction reference enter cheyandi (UPI: " + profile.optString("ownerUpiId", "9398469928@ibl") + ")");
        LinearLayout qr = col(); content.addView(qr);
        EditText refInput = field(content, "UPI transaction reference", "", TEXT);
        GlassSheet[] dlg = new GlassSheet[1];
        dlg[0] = sheetDialog("Subscribe / renew (₹50)", content)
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
            c.setBackground(outline(surfaceAlt, edge, 12));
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
}
