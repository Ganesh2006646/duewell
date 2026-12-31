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
    boolean splashRunning;
    JSONObject appliedPromo;
    final Handler uiHandler = new Handler(Looper.getMainLooper());
    final List<Store.Loan> batchQueue = new ArrayList<>();
    int batchIndex = 0;
    long batchLaunchedAt = 0L;
    boolean batchActive = false;
    String batchMode = ""; // "wa" | "dial"

    final BroadcastReceiver suggestionReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (db != null && "app".equals(authStage) && "Dashboard".equals(tab) && !isFinishing() && !isDestroyed()) render();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            tab = state.getString("tab", "Dashboard");
            splashShown = state.getBoolean("splashShown", true);
            authStage = state.getString("authStage", "welcome");
            journeyIndex = state.getInt("journeyIndex", 0);
        }
        if (!splashShown && !reducedMotion()) {
            splashRunning = true;
            showAnimatedSplash(() -> {
                splashRunning = false;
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

    /** Smooth animated Duewell logo splash visible from frame 1 (no black/empty frame!). */
    private void showAnimatedSplash(Runnable onDone) {
        palette();
        FrameLayout splash = new FrameLayout(this);
        AuroraBackdropView bgView = new AuroraBackdropView(this);
        bgView.setTheme(dark);
        splash.addView(bgView, new FrameLayout.LayoutParams(-1, -1));

        OrbitalMotionView orb = new OrbitalMotionView(this);
        orb.configure(dark, true);
        splash.addView(orb, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout center = col();
        center.setGravity(Gravity.CENTER);
        FrameLayout logo = new FrameLayout(this);
        logo.setBackground(heroGlassBg(26));
        elevate(logo, 14f);
        logo.addView(label("D", 38, MINT, true), new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        center.addView(logo, new LinearLayout.LayoutParams(dp(92), dp(92)));
        gap(center, 18);
        TextView word = label("Duewell", 28, ink, true);
        center.addView(word);
        gap(center, 6);
        TextView sub = label("Personal receivables ledger", 12, muted, false);
        center.addView(sub);
        gap(center, 24);
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(dark ? MINT : accent));
        center.addView(spinner, new LinearLayout.LayoutParams(dp(26), dp(26)));

        splash.addView(center, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        setContentView(splash);

        logo.setScaleX(0.86f); logo.setScaleY(0.86f);
        logo.setCameraDistance(getResources().getDisplayMetrics().density * 5200f);
        logo.setRotationY(-14f);
        logo.animate().scaleX(1f).scaleY(1f).rotationY(0f).setDuration(480)
            .setInterpolator(new OvershootInterpolator(1.35f)).start();
        word.setTranslationY(dp(8));
        word.animate().translationY(0f).setDuration(380).start();

        uiHandler.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) onDone.run();
        }, 950);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDeepLink(intent);
    }

    private void handleDeepLink(Intent intent) {
        if (intent == null) return;
        Uri data = intent.getData();
        if (data != null && "duewell".equals(data.getScheme()) && "auth-done".equals(data.getHost())) {
            intent.setData(null);
            if (!Config.URL.isEmpty() && !poll.isEmpty() && bearer.isEmpty()) {
                finishLogin(false);
            }
            return;
        }
        if (db == null || !"app".equals(authStage)) return;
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
        // Silently finish OAuth when returning from browser (wait until splash completes so we never double-render)
        if (splashShown && !splashRunning && !Config.URL.isEmpty() && !poll.isEmpty() && bearer.isEmpty()) {
            finishLogin(true);
        }
        // Silently re-check membership approval if sitting on Paywall!
        if (splashShown && "paywall".equals(authStage) && hasSession()) {
            refreshMe(false, null);
        }
        // Continue guided Multi-send / Auto-dialer step ONLY if user actively launched batch!
        if (batchActive && batchIndex > 0 && batchIndex < batchQueue.size() && db != null && !isFinishing()
                && System.currentTimeMillis() - batchLaunchedAt > 900L) {
            batchLaunchedAt = System.currentTimeMillis();
            uiHandler.postDelayed(this::promptNextInBatch, 320);
        }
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
        state.putString("authStage", authStage);
        state.putInt("journeyIndex", journeyIndex);
    }

    @Override void landing() {
        OnboardingViews.renderStage(this);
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
        String subText = demo ? "Local workspace" : profile.optString("name", profile.optString("email", "Member"));
        wordWrap.addView(label(subText, 11, muted, false));
        spread(header, wordWrap);
        if (!demo && profile != null && !profile.optString("email").isEmpty()) {
            header.addView(tag(profile.optBoolean("owner") ? "Owner" : "Pro", accent, surfaceAlt), new LinearLayout.LayoutParams(-2, -2));
        } else {
            header.addView(tag("Local", muted, surfaceAlt), new LinearLayout.LayoutParams(-2, -2));
        }
        body.addView(header);
    }

    @Override void render() {
        if (db == null || !isPaidOrOwner()) {
            if (hasSession()) authStage = "paywall";
            landing();
            return;
        }
        authStage = "app";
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

        // Living 3D Spatial Hero Balance Card (touch 3D tilt + floating orbital backdrop behind!)
        LinearLayout hero = col();
        pad(hero, 20, 20);
        hero.setBackground(heroGlassBg(28));
        elevate(hero, 12f);
        attachTilt3D(hero);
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

        pair("Due today", now, false, "Overdue", overdue, true);
        pair("Next 7 days", week, false, "Next 30 days", month, false);
        gap(body, 6);

        // EXACTLY TWO main-page quick actions: Multi-send WhatsApp & Auto dialer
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
            if (loans.isEmpty()) action(empty, "Load sample loans", false, this::seed);
        }
        for (int i = 0; i < Math.min(upcoming.size(), 8); i++) loanCard(body, upcoming.get(i));
    }

    /** Multi-send WhatsApp & Auto dialer respecting paused, consent, and voiceConsent flags. */
    void multiSendDialog(String mode) {
        boolean isWa = "wa".equals(mode);
        List<Store.Loan> eligible = new ArrayList<>();
        int skippedConsent = 0;
        for (Store.Loan l : db.openLoans()) {
            String target = isWa ? (l.wa.isEmpty() ? l.phone : l.wa) : l.phone;
            if (target.isEmpty() || l.paused || db.blocked(target)) continue;
            if (isWa && !l.consent) { skippedConsent++; continue; }
            if (!isWa && (!l.voiceConsent || db.voiceBlocked(target))) { skippedConsent++; continue; }
            eligible.add(l);
        }
        LinearLayout box = col();
        if (eligible.isEmpty()) {
            copy(box, isWa
                ? "Consent on lo unna open WhatsApp loans levu."
                : "Voice consent on lo unna open loans levu.");
            if (skippedConsent > 0) meta(box, skippedConsent + " loan(s) paused or missing consent.");
            sheetDialog(isWa ? "Multi-send WhatsApp" : "Auto dialer", box).positive("Add loan", this::add, true).show();
            return;
        }
        meta(box, isWa
            ? "Andarini leda konthamandini select cheyandi. Telugu WhatsApp drafts oka taruvata okati open avuthayi."
            : "Borrowers ni select cheyandi. Telugu script audio preview tho Auto dialer sequence open avuthundi.");
        if (skippedConsent > 0) meta(box, skippedConsent + " loan(s) skipped (paused / consent off).");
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
        boolean gwReady = GatewayClient.isConfigured(this, prefs, prefKey(""));
        if (isWa && gwReady) {
            actionIcon(box, "Send via self-hosted gateway", R.drawable.ic_activity, false, () -> {
                List<Store.Loan> chosen = new ArrayList<>();
                for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) chosen.add(eligible.get(i));
                if (chosen.isEmpty()) { note("At least okkarini select cheyandi"); return; }
                ref[0].dismiss();
                confirmGatewayBatch(chosen, "WhatsApp");
            });
            actionIcon(box, "Send SMS via gateway", R.drawable.ic_sms, false, () -> {
                List<Store.Loan> chosen = new ArrayList<>();
                for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) chosen.add(eligible.get(i));
                if (chosen.isEmpty()) { note("At least okkarini select cheyandi"); return; }
                ref[0].dismiss();
                confirmGatewayBatch(chosen, "SMS");
            });
        }
        if (!isWa && !demo && !Config.URL.isEmpty()) {
            actionAccent(box, "Auto-call all via server (no dial)", R.drawable.ic_phone, () -> {
                List<Store.Loan> chosen = new ArrayList<>();
                for (int i = 0; i < boxes.size(); i++) if (boxes.get(i).isChecked()) chosen.add(eligible.get(i));
                if (chosen.isEmpty()) { note("At least okkarini select cheyandi"); return; }
                ref[0].dismiss();
                confirmServerVoiceBatch(chosen);
            });
        }
        ref[0] = sheetDialog(isWa ? "Multi-send WhatsApp" : "Auto dialer", box)
            .negative("Cancel")
            .positive(isWa ? "Start WhatsApp batch" : "Manual dialer queue", () -> {
                batchQueue.clear();
                for (int i = 0; i < boxes.size(); i++) {
                    if (boxes.get(i).isChecked()) batchQueue.add(eligible.get(i));
                }
                if (batchQueue.isEmpty()) { note("At least okkarini select cheyandi"); return; }
                batchIndex = 0;
                batchMode = mode;
                batchActive = true;
                ref[0].dismiss();
                launchBatchItem(0);
            }, false).show();
    }

    void launchBatchItem(int index) {
        if (index >= batchQueue.size()) {
            batchQueue.clear(); batchIndex = 0; batchMode = ""; batchActive = false;
            note("All reminders finished!");
            render();
            return;
        }
        Store.Loan l = batchQueue.get(index);
        batchIndex = index + 1;
        batchLaunchedAt = System.currentTimeMillis();
        if ("wa".equals(batchMode)) {
            String receiver = l.wa.isEmpty() ? l.phone : l.wa;
            String text = draftMessageFor(l, "WhatsApp", receiver);
            String id = UUID.randomUUID().toString();
            boolean reserved = db.reserve(id, l.id, today().toString(), "WhatsApp", receiver, lastDraftSlot());
            if (!openMessageDraft("WhatsApp", receiver, text)) {
                if (reserved) db.release(id);
            } else {
                note((reserved ? "Opening " : "Re-opening ") + (index + 1) + "/" + batchQueue.size() + ": " + l.name);
            }
        } else {
            String script = VoiceReminder.script("te", voiceIncludeAmount(), l.name, money(l.left()));
            String id = UUID.randomUUID().toString();
            boolean reserved = db.reserve(id, l.id, today().toString(), "Voice", l.phone, 100);
            if (!reserved) {
                note("Already dialed " + l.name + " today — skipping.");
                uiHandler.postDelayed(() -> promptNextInBatch(), 300);
                return;
            }
            Intent dial = new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", l.phone, null));
            try {
                startActivity(dial);
                db.logVoice(id, today().toString(), l.phone, l.id, "dialer", "Dialed", "", script);
                note("Opening dialer " + (index + 1) + "/" + batchQueue.size() + ": " + l.name);
            } catch (ActivityNotFoundException | SecurityException ex) {
                db.release(id); note("No dialer available");
            }
        }
    }

    void promptNextInBatch() {
        if (batchIndex >= batchQueue.size()) {
            batchQueue.clear(); batchIndex = 0; batchMode = ""; batchActive = false;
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
        boolean[] advancing = {false};
        GlassSheet dlg = sheetDialog(isWa ? "Next WhatsApp" : "Next call", box)
            .negative("Stop batch")
            .positive("Open next (" + (nextIdx + 1) + "/" + batchQueue.size() + ")", () -> {
                advancing[0] = true;
                launchBatchItem(nextIdx);
            }, true);
        dlg.dlg.setOnDismissListener(d -> {
            if (!advancing[0]) {
                batchActive = false;
                batchQueue.clear();
                batchIndex = 0;
                batchMode = "";
            }
        });
        dlg.show();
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
        if (!db.loans().isEmpty()) return;
        String[] names = {"Anika Rao", "Kiran Joseph", "Meera Shah", "Nikhil Das"};
        String[] notes = {"Shared trip advance", "Furniture advance", "Event deposit", "Train tickets"};
        long[] values = {420000, 155000, 85000, 28000};
        long[] offsets = {4, -3, 0, 18};
        boolean[] voice = {false, true, false, false};
        for (int i = 0; i < names.length; i++) {
            Store.Loan l = new Store.Loan();
            l.id = UUID.randomUUID().toString(); l.name = names[i]; l.note = notes[i];
            l.amount = values[i]; l.due = today().plusDays(offsets[i]).toString();
            l.phone = "+91987654321" + i; l.wa = l.phone;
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
        Runnable[] fillResults = new Runnable[1];
        Runnable[] rebuildPills = new Runnable[1];

        rebuildPills[0] = () -> {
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
                p.setOnClickListener(v -> { filter = fName; rebuildPills[0].run(); fillResults[0].run(); });
                pillBar.addView(p);
                hgap(pillBar, 8);
            }
        };

        filterScroll.addView(pillBar);
        body.addView(filterScroll);
        gap(body, 14);
        body.addView(results);

        // Fixed bug: typing in Search only refreshes results list — never rebuilds filter pills!
        fillResults[0] = () -> {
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
        watch(search, fillResults[0]);
        rebuildPills[0].run();
        fillResults[0].run();
    }

    /** Streamlined Settings + Google Profile + Owner Console & Promo Config. */
    void settings() {
        title(body, "Settings", 28);
        gap(body, 16);

        if (!Config.URL.isEmpty() && !demo && !profile.optString("email").isEmpty()) {
            LinearLayout acct = card(body);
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
            top.addView(tag(profile.optBoolean("owner") ? "Owner" : "Active",
                0xff091a14, MINT), new LinearLayout.LayoutParams(-2, -2));
            acct.addView(top);
            gap(acct, 8);
            String end = profile.optString("end", "");
            meta(acct, profile.optBoolean("owner")
                ? "Owner access · Admin console & promo config enabled"
                : ("Valid until " + (end.isEmpty() ? "—" : date(end))));

            if (profile.optBoolean("owner")) {
                actionAccent(acct, "Owner Console (Web)", R.drawable.ic_shield, () -> {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(Config.URL + "/admin"))); }
                    catch (ActivityNotFoundException ex) { note("No browser available"); }
                });
                actionIcon(acct, "Approve payments & promos", R.drawable.ic_qr, false,
                    () -> api("/admin/overview", null, this::ownerOverviewDialog));
            }
            action(acct, "Replay welcome journey", false, () -> { journeyIndex = 0; authStage = "journey"; landing(); });
            action(acct, "Refresh membership", false, () -> refreshMe(true, null));
            action(acct, "Sign out", false, this::signOut);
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
        boolean gwOn = GatewayClient.isConfigured(this, prefs, prefKey(""));
        actionIcon(reminders, "Self-hosted gateway (" + (gwOn ? "On" : "Off") + ")", R.drawable.ic_message, false, this::configureGatewayDialog);
        if (!demo && !Config.URL.isEmpty()) {
            JSONObject vInfo = profile.optJSONObject("voice");
            String vMode = vInfo != null ? vInfo.optString("mode", "disabled") : "disabled";
            meta(reminders, "Server auto-call: " + ("disabled".equals(vMode) ? "Off (set VOICE_MODE on Render)" : vMode));
            action(reminders, "Check server auto-call status", false, () -> api("/voice/status", null, res -> {
                String modeStr = res.optString("mode", "disabled");
                boolean en = res.optBoolean("enabled");
                messageDialog("Server auto-call",
                    en ? ("Enabled (" + modeStr + " mode).\nVoice plays remotely on the borrower's call — nothing plays on your phone.\nMax 1/day · Quiet hours 20:00–09:00 IST.")
                       : "Disabled on server.\nTo place real remote calls (no Dial click, zero audio on your phone), set VOICE_MODE=twilio, TWILIO_ACCOUNT_SID, TWILIO_AUTH_TOKEN, TWILIO_FROM_NUMBER, and VOICE_COMPLIANCE_ACK=true in Render (or VOICE_MODE=mock to test free).",
                    "OK").show();
            }));
        }

        // 2. Payment detection
        LinearLayout suggest = card(body);
        LinearLayout sHead = row();
        spread(sHead, label("Payment detection", 15, ink, true));
        int pending = db.pendingSuggestionCount();
        if (pending > 0) sHead.addView(tag(pending + " pending", 0xff091a14, MINT), new LinearLayout.LayoutParams(-2, -2));
        suggest.addView(sHead);
        gap(suggest, 4);
        if (!Config.LISTENER_ENABLED) {
            meta(suggest, "Share edition: Notification listener omitted so WhatsApp APK installs are not blocked by Google Play Protect. Record repayments manually (or install the Full edition via USB for auto PhonePe/GPay alert matching).");
            if (demo || profile.optBoolean("owner")) action(suggest, "Simulate test alert", false, this::simulatePaymentDialog);
            if (pending > 0) action(suggest, "Review suggestions (" + pending + ")", true, this::reviewSuggestions);
        } else {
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
            if (demo || profile.optBoolean("owner")) action(suggest, "Simulate test alert", false, this::simulatePaymentDialog);
        }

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

    /** In-app Owner Dashboard: pending payment approvals + quick promo code creation/toggle. */
    void ownerOverviewDialog(JSONObject ov) {
        LinearLayout box = col();
        JSONObject k = ov.optJSONObject("kpis");
        if (k != null) {
            LinearLayout kr = row();
            diagTile(kr, "Pending", k.optInt("pendingCount"), warning);
            hgap(kr, 6);
            diagTile(kr, "Active", k.optInt("activeMembers"), accent);
            hgap(kr, 6);
            diagTile(kr, "Rev ₹", k.optInt("approvedRevenueInr"), ink);
            hgap(kr, 6);
            diagTile(kr, "Promos", k.optInt("promoRedemptions"), secondary);
            box.addView(kr);
            gap(box, 12);
        }

        GlassSheet[] dlgRef = new GlassSheet[1];
        box.addView(label("Pending approvals", 13, accent, true));
        gap(box, 6);
        JSONArray requests = ov.optJSONArray("pending");
        if (requests == null || requests.length() == 0) {
            meta(box, "No pending UPI references.");
        } else {
            for (int i = 0; i < requests.length(); i++) {
                JSONObject item = requests.optJSONObject(i);
                if (item == null) continue;
                LinearLayout c = col();
                pad(c, 12, 10);
                c.setBackground(outline(surfaceAlt, edge, 12));
                LinearLayout hdr = row();
                spread(hdr, label(item.optString("name", "Member"), 14, ink, true));
                hdr.addView(monoLabel("₹" + item.opt("payableInr"), 15, accent, true), new LinearLayout.LayoutParams(-2, -2));
                c.addView(hdr);
                meta(c, item.optString("email") + " · UTR " + item.optString("ref"));
                if (!item.optString("promoCode").isEmpty()) {
                    meta(c, "Promo: " + item.optString("promoCode") + " (-₹" + item.opt("discountInr") + ")");
                }
                LinearLayout br = row();
                gap(c, 6);
                TextView ap = button("Approve", true, () -> confirmReview(dlgRef[0], item, "Approved"));
                TextView rj = button("Reject", false, () -> confirmReview(dlgRef[0], item, "Rejected"));
                LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, -2, 1f); b1.setMargins(0, 0, dp(4), 0);
                LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, -2, 1f); b2.setMargins(dp(4), 0, 0, 0);
                br.addView(ap, b1); br.addView(rj, b2);
                c.addView(br);
                box.addView(c);
                gap(box, 8);
            }
        }

        gap(box, 12);
        box.addView(label("Promo codes", 13, accent, true));
        gap(box, 6);
        JSONArray promos = ov.optJSONArray("promos");
        if (promos == null || promos.length() == 0) meta(box, "No promo codes configured.");
        for (int i = 0; promos != null && i < promos.length(); i++) {
            JSONObject pr = promos.optJSONObject(i);
            if (pr == null) continue;
            LinearLayout cardBox = col();
            pad(cardBox, 12, 10);
            cardBox.setBackground(outline(surfaceAlt, edge, 12));
            LinearLayout r = row();
            String offer = "percent".equals(pr.optString("discountType")) ? pr.optInt("value") + "% off"
                : "flat".equals(pr.optString("discountType")) ? "₹" + pr.optInt("value") + " off"
                : pr.optInt("value") + " free days";
            String pCode = pr.optString("code");
            LinearLayout left = col();
            left.addView(label(pCode + " · " + offer, 13, ink, true));
            meta(left, pr.optInt("usedCount") + "/" + (pr.optInt("maxUses") == 0 ? "∞" : pr.optInt("maxUses")) + " used");
            spread(r, left);
            boolean on = pr.optBoolean("active");
            r.addView(tag(on ? "Active" : "Paused", on ? accent : muted, bg), new LinearLayout.LayoutParams(-2, -2));
            cardBox.addView(r);
            gap(cardBox, 8);
            LinearLayout btns = row();
            TextView toggleBtn = button(on ? "Pause" : "Enable", false, () -> {
                JSONObject p = object("code", pCode);
                try { p.put("active", !on); } catch (JSONException ignored) {}
                api("/admin/promos/toggle", p, res -> { dlgRef[0].dismiss(); api("/admin/overview", null, this::ownerOverviewDialog); });
            });
            TextView delBtn = button("Delete", false, () -> {
                LinearLayout cb = col();
                copy(cb, "Remove or archive promo code " + pCode + "?");
                sheetDialog("Delete promo?", cb).negative("Cancel").positive("Remove", () ->
                    api("/admin/promos/delete", object("code", pCode), res -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        api("/admin/overview", null, this::ownerOverviewDialog);
                    }), true).show();
            });
            LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(0, -2, 1f); p1.setMargins(0, 0, dp(4), 0);
            LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, -2, 1f); p2.setMargins(dp(4), 0, 0, 0);
            btns.addView(toggleBtn, p1); btns.addView(delBtn, p2);
            cardBox.addView(btns);
            box.addView(cardBox);
            gap(box, 8);
        }
        actionAccent(box, "Add promo code", R.drawable.ic_plus, () -> addPromoDialog(dlgRef[0]));
        dlgRef[0] = sheetDialog("Owner dashboard", box).negative("Close").show();
    }

    void addPromoDialog(GlassSheet parent) {
        LinearLayout box = col();
        EditText code = field(box, "Code (e.g. WELCOME20)", "",
            android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        String[] types = {"percent", "flat", "free_days"};
        String[] labels = {"Percent off (%)", "Flat INR off (₹)", "Free access (days)"};
        Spinner sp = themedSpinner(labels);
        gap(box, 10);
        box.addView(label("Discount type", 12, secondary, true));
        box.addView(sp);
        EditText val = field(box, "Value (%)", "20", android.text.InputType.TYPE_CLASS_NUMBER);
        TextView valHint = label("Enter 1–100%", 11, muted, false);
        box.addView(valHint);
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                valHint.setText(pos == 0 ? "Enter 1–100%" : (pos == 1 ? "Enter ₹1–₹50,000 off" : "Enter 1–365 free days"));
            }
            @Override public void onNothingSelected(AdapterView<?> p) {}
        });
        EditText maxUses = field(box, "Max uses (0 = unlimited)", "50", android.text.InputType.TYPE_CLASS_NUMBER);
        EditText noteField = field(box, "Note (optional)", "Launch offer", TEXT);
        GlassSheet[] ref = new GlassSheet[1];
        ref[0] = sheetDialog("New promo code", box)
            .negative("Cancel")
            .positive("Save", () -> {
                String cStr = value(code).toUpperCase(Locale.ROOT);
                if (!cStr.matches("[A-Z0-9_-]{3,24}")) { code.setError("3–24 chars: A-Z, 0-9, _ or -"); return; }
                int vNum;
                try { vNum = Integer.parseInt(value(val)); } catch (NumberFormatException ex) { val.setError("Enter a whole number"); return; }
                int pos = sp.getSelectedItemPosition();
                if (pos == 0 && (vNum < 1 || vNum > 100)) { val.setError("1–100 only"); return; }
                if (pos == 1 && (vNum < 1 || vNum > 50000)) { val.setError("1–50000 only"); return; }
                if (pos == 2 && (vNum < 1 || vNum > 365)) { val.setError("1–365 only"); return; }
                int mUses;
                try { mUses = value(maxUses).isEmpty() ? 0 : Integer.parseInt(value(maxUses)); } catch (NumberFormatException ex) { maxUses.setError("Enter a whole number"); return; }
                try {
                    JSONObject body = new JSONObject();
                    body.put("code", cStr);
                    body.put("discountType", types[pos]);
                    body.put("value", vNum);
                    body.put("maxUses", Math.max(0, mUses));
                    body.put("note", value(noteField));
                    body.put("active", true);
                    api("/admin/promos/save", body, r -> {
                        ref[0].dismiss();
                        if (parent != null) parent.dismiss();
                        note("Promo saved");
                        api("/admin/overview", null, this::ownerOverviewDialog);
                    });
                } catch (JSONException ex) { note("Enter valid promo values"); }
            }, false).show();
    }

    private Spinner themedSpinner(String[] labels) {
        Spinner picker = new Spinner(this);
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, labels) {
            @Override public View getView(int i, View v, ViewGroup p) {
                TextView tv = label(getItem(i), 13, ink, true);
                pad(tv, 10, 10);
                return tv;
            }
            @Override public View getDropDownView(int i, View v, ViewGroup p) {
                TextView tv = label(getItem(i), 14, ink, false);
                tv.setBackgroundColor(dark ? 0xff161f29 : 0xfff8f6f0);
                pad(tv, 14, 12);
                return tv;
            }
        };
        picker.setAdapter(ad);
        picker.setMinimumHeight(dp(48));
        picker.setBackground(outline(surfaceAlt, edge, 12));
        return picker;
    }

    // ---- Notification Diagnostics ----
    void diagnosticsDialog() {
        LinearLayout box = col();
        if (!Config.LISTENER_ENABLED) {
            copy(box, "This is the Share edition (WhatsApp-friendly). Notification listener access is removed so Google Play Protect allows direct sideloading.");
            gap(box, 8);
            meta(box, "All other features — Ledger, Telugu WhatsApp Multi-send, Auto dialer, Voice clips, Dynamic UPI QR, Paywall & Promo codes — work identically. Use the Full edition via USB adb for automatic PhonePe/GPay alert detection.");
            sheetDialog("Payment alerts (Share edition)", box).negative("Close").show();
            return;
        }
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
        if (!demo && !profile.optBoolean("owner")) return;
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
                    Spinner picker = themedSpinner(labels);
                    picker.setSelection(defaultIdx);
                    gap(c, 6);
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
        if (s.amountPaise > l.left()) { note("Amount (" + money(s.amountPaise) + ") exceeds remaining " + money(l.left())); return; }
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
        EditText vpa = field(box, "UPI ID", lenderVpa().isEmpty() ? "9398469928@ibl" : lenderVpa(),
            android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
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

    void configureGatewayDialog() {
        String p = prefKey("");
        LinearLayout box = col();
        meta(box, "Optional BYO HTTPS endpoint (WavePost, WAHA, Evolution API, or capcom6/android-sms-gateway). Warning: unofficial WhatsApp Web gateways violate Meta ToS and risk permanent number bans.");
        CheckBox enabled = check(box, "Enable self-hosted gateway", prefs.getBoolean(p + GatewayClient.PREF_ENABLED, false));
        EditText urlField = field(box, "HTTPS endpoint URL",
            CryptoBox.getSecretPref(this, prefs, p + GatewayClient.PREF_URL, ""),
            android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        EditText keyField = field(box, "API key / Bearer token (optional, encrypted)",
            CryptoBox.getSecretPref(this, prefs, p + GatewayClient.PREF_KEY, ""),
            android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        gap(box, 10);
        box.addView(label("Payload format", 12, secondary, true));
        Spinner fmt = themedSpinner(GatewayClient.FORMAT_LABELS);
        String curFmt = prefs.getString(p + GatewayClient.PREF_FORMAT, "generic");
        for (int i = 0; i < GatewayClient.FORMATS.length; i++) if (GatewayClient.FORMATS[i].equals(curFmt)) fmt.setSelection(i);
        box.addView(fmt);
        gap(box, 10);
        box.addView(label("Auth header", 12, secondary, true));
        Spinner hdr = themedSpinner(GatewayClient.AUTH_HEADERS);
        String curHdr = prefs.getString(p + GatewayClient.PREF_AUTH_HEADER, "Authorization");
        for (int i = 0; i < GatewayClient.AUTH_HEADERS.length; i++) if (GatewayClient.AUTH_HEADERS[i].equals(curHdr)) hdr.setSelection(i);
        box.addView(hdr);
        EditText sessField = field(box, "Session name (WAHA only)", prefs.getString(p + GatewayClient.PREF_SESSION, "default"), TEXT);
        EditText testPhone = field(box, "Test number (optional, E.164)", "", PHONE);
        action(box, "Send test ping", false, () -> {
            String rawUrl = value(urlField);
            try { rawUrl = GatewayClient.validateAndNormalizeUrl(rawUrl); }
            catch (IllegalArgumentException ex) { urlField.setError(ex.getMessage()); return; }
            String to = value(testPhone).isEmpty() ? "+919999999999" : value(testPhone);
            String fUrl = rawUrl, fKey = value(keyField);
            String fFmt = GatewayClient.FORMATS[fmt.getSelectedItemPosition()];
            String fHdr = GatewayClient.AUTH_HEADERS[hdr.getSelectedItemPosition()];
            String fSess = value(sessField).isEmpty() ? "default" : value(sessField);
            JSONObject payload;
            try {
                payload = GatewayClient.buildPayload(fFmt, fSess, "WhatsApp", to,
                    "Duewell gateway test ping.", "Test", "₹1", today().toString(), "test-ping");
            } catch (JSONException ex) { note("Payload error"); return; }
            note("Testing gateway...");
            runBg(() -> {
                GatewayClient.Result res = GatewayClient.post(fUrl, fHdr, fKey, payload);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    messageDialog(res.ok ? "Gateway connected" : "Gateway failed",
                        res.ok ? ("HTTP " + res.statusCode + " OK.") : res.error, "OK").show();
                });
            });
        });

        GlassSheet[] ref = new GlassSheet[1];
        ref[0] = sheetDialog("Self-hosted gateway", box)
            .negative("Cancel")
            .positive("Save", () -> {
                boolean on = enabled.isChecked();
                String rawUrl = value(urlField);
                if (on || !rawUrl.isEmpty()) {
                    try { rawUrl = GatewayClient.validateAndNormalizeUrl(rawUrl); }
                    catch (IllegalArgumentException ex) { urlField.setError(ex.getMessage()); return; }
                }
                prefs.edit()
                    .putBoolean(p + GatewayClient.PREF_ENABLED, on)
                    .putString(p + GatewayClient.PREF_FORMAT, GatewayClient.FORMATS[fmt.getSelectedItemPosition()])
                    .putString(p + GatewayClient.PREF_AUTH_HEADER, GatewayClient.AUTH_HEADERS[hdr.getSelectedItemPosition()])
                    .putString(p + GatewayClient.PREF_SESSION, value(sessField).isEmpty() ? "default" : value(sessField))
                    .apply();
                CryptoBox.putSecretPref(this, prefs, p + GatewayClient.PREF_URL, rawUrl);
                CryptoBox.putSecretPref(this, prefs, p + GatewayClient.PREF_KEY, value(keyField));
                ref[0].dismiss();
                render();
                note(on ? "Gateway saved" : "Gateway disabled");
            }, false).show();
    }

    void confirmGatewayBatch(List<Store.Loan> chosen, String channel) {
        String p = prefKey("");
        if (!GatewayClient.isConfigured(this, prefs, p)) {
            note("Configure an HTTPS gateway in Settings first"); return;
        }
        if (prefs.getBoolean(p + "paused", false)) {
            note("All reminders are paused in Settings"); return;
        }
        if (quiet()) {
            note("Quiet hours (20:00–09:00 IST) — gateway dispatch paused"); return;
        }
        String gwUrl = CryptoBox.getSecretPref(this, prefs, p + GatewayClient.PREF_URL, "");
        String gwKey = CryptoBox.getSecretPref(this, prefs, p + GatewayClient.PREF_KEY, "");
        String gwFmt = prefs.getString(p + GatewayClient.PREF_FORMAT, "generic");
        String gwHdr = prefs.getString(p + GatewayClient.PREF_AUTH_HEADER, "Authorization");
        String gwSess = prefs.getString(p + GatewayClient.PREF_SESSION, "default");

        LinearLayout box = col();
        meta(box, "Channel: " + channel + " · Format: " + gwFmt);
        meta(box, "Endpoint: " + gwUrl);
        gap(box, 8);
        StringBuilder preview = new StringBuilder();
        for (int i = 0; i < Math.min(chosen.size(), 8); i++) {
            Store.Loan l = chosen.get(i);
            preview.append("• ").append(l.name).append(" (").append(money(l.left())).append(")\n");
        }
        if (chosen.size() > 8) preview.append("… +").append(chosen.size() - 8).append(" more");
        copy(box, preview.toString().trim());
        gap(box, 8);
        meta(box, "Only consented, non-opted-out borrowers not yet messaged today (max 1/day) will be sent.");

        sheetDialog("Confirm gateway send (" + chosen.size() + ")", box)
            .negative("Cancel")
            .positive("Send now", () -> {
                String dayStr = today().toString();
                List<Object[]> jobs = new ArrayList<>();
                int preSkipped = 0;
                for (Store.Loan l : chosen) {
                    String receiver = "SMS".equals(channel) ? l.phone : (l.wa.isEmpty() ? l.phone : l.wa);
                    if (receiver.isEmpty() || l.paused || !l.consent || db.blocked(receiver)) { preSkipped++; continue; }
                    String msg = draftMessageFor(l, channel, receiver);
                    String hid = UUID.randomUUID().toString();
                    if (!db.reserve(hid, l.id, dayStr, channel, receiver, lastDraftSlot())) { preSkipped++; continue; }
                    try {
                        JSONObject payload = GatewayClient.buildPayload(gwFmt, gwSess, channel, receiver, msg, l.name, money(l.left()), l.due, l.id);
                        jobs.add(new Object[]{hid, payload});
                    } catch (JSONException ex) { db.release(hid); preSkipped++; }
                }
                if (jobs.isEmpty()) {
                    note("No new eligible recipients (skipped " + preSkipped + ").");
                    return;
                }
                final int baseSkipped = preSkipped;
                note("Dispatching " + jobs.size() + " via gateway...");
                runBg(() -> {
                    int sent = 0, failed = 0;
                    String lastErr = "";
                    for (int idx = 0; idx < jobs.size(); idx++) {
                        if (idx > 0) {
                            try { Thread.sleep(1500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); break; }
                        }
                        Object[] job = jobs.get(idx);
                        String hid = (String) job[0];
                        JSONObject payload = (JSONObject) job[1];
                        GatewayClient.Result res = GatewayClient.post(gwUrl, gwHdr, gwKey, payload);
                        if (res.ok) sent++;
                        else {
                            try { if (db != null) db.release(hid); } catch (RuntimeException ignored) {}
                            failed++;
                            lastErr = res.error;
                        }
                    }
                    final int fSent = sent, fFail = failed;
                    final String fErr = lastErr;
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        String summary = "Sent " + fSent + " · Skipped " + baseSkipped + " · Failed " + fFail
                            + (fErr.isEmpty() ? "" : "\nLast error: " + fErr);
                        messageDialog("Gateway dispatch complete", summary, "OK").show();
                    });
                });
            }, true).show();
    }

    void confirmServerVoiceBatch(List<Store.Loan> chosen) {
        if (demo || Config.URL.isEmpty()) { note("Sign in to the cloud backend for server auto-calls"); return; }
        String p = prefKey("");
        if (prefs.getBoolean(p + "paused", false)) { note("All reminders are paused in Settings"); return; }
        if (quiet()) { note("Quiet hours (20:00–09:00 IST) — server voice calls paused"); return; }

        LinearLayout box = col();
        meta(box, "Places real one-way Telugu calls from the server. Voice plays on the borrower's call — nothing plays from your phone.");
        gap(box, 8);
        StringBuilder preview = new StringBuilder();
        for (int i = 0; i < Math.min(chosen.size(), 8); i++) {
            Store.Loan l = chosen.get(i);
            preview.append("• ").append(l.name).append(" (").append(money(l.left())).append(")\n");
        }
        if (chosen.size() > 8) preview.append("… +").append(chosen.size() - 8).append(" more");
        copy(box, preview.toString().trim());
        gap(box, 8);
        meta(box, "Only overdue, voice-consented, non-opted-out borrowers not called today (max 1/day) will be called.");

        sheetDialog("Auto-call via server (" + chosen.size() + ")", box)
            .negative("Cancel")
            .positive("Place server calls", () -> {
                String dayStr = today().toString();
                LocalDate day = today();
                boolean includeAmt = voiceIncludeAmount();
                List<Object[]> jobs = new ArrayList<>();
                int preSkipped = 0;
                for (Store.Loan l : chosen) {
                    VoiceReminder.Eligibility gate = VoiceReminder.check(
                        l.left(), l.due, day, l.voiceConsent, l.paused, false, false,
                        l.phone.isEmpty() || db.blocked(l.phone), l.phone.isEmpty() || db.voiceBlocked(l.phone),
                        db.opened(dayStr, "Voice", l.phone), l.phone);
                    if (!gate.allowed) { preSkipped++; continue; }
                    String callId = UUID.randomUUID().toString();
                    if (!db.reserve(callId, l.id, dayStr, "Voice", l.phone, 100)) { preSkipped++; continue; }
                    String script = VoiceReminder.script("te", includeAmt, l.name, money(l.left()));
                    try {
                        JSONObject payload = new JSONObject()
                            .put("phone", l.phone)
                            .put("loanId", l.id)
                            .put("consent", true)
                            .put("language", "te")
                            .put("includeAmount", includeAmt)
                            .put("name", l.name)
                            .put("amount", money(l.left()))
                            .put("clientDay", dayStr);
                        jobs.add(new Object[]{callId, l.phone, l.id, script, payload});
                    } catch (JSONException ex) { db.release(callId); preSkipped++; }
                }
                if (jobs.isEmpty()) {
                    note("No overdue voice-consented loans eligible right now (skipped " + preSkipped + ").");
                    return;
                }
                final int baseSkipped = preSkipped;
                final String session = bearer;
                note("Placing " + jobs.size() + " server call(s)...");
                runBg(() -> {
                    int called = 0, failed = 0;
                    String lastErr = "";
                    for (int idx = 0; idx < jobs.size(); idx++) {
                        if (idx > 0) {
                            try { Thread.sleep(1000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); break; }
                        }
                        Object[] job = jobs.get(idx);
                        String callId = (String) job[0], phone = (String) job[1], loanId = (String) job[2], script = (String) job[3];
                        JSONObject payload = (JSONObject) job[4];
                        try {
                            JSONObject res = request("/voice/remind", payload, session);
                            called++;
                            try {
                                if (db != null) db.logVoice(callId, dayStr, phone, loanId,
                                    res.optString("mode", "server"), res.optString("status", "Queued"),
                                    res.optString("sid", ""), script);
                            } catch (RuntimeException ignored) {}
                        } catch (Exception ex) {
                            try { if (db != null) db.release(callId); } catch (RuntimeException ignored) {}
                            failed++;
                            lastErr = ex.getMessage() == null ? "Call failed" : ex.getMessage();
                        }
                    }
                    final int fCalled = called, fFail = failed;
                    final String fErr = lastErr;
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        String summary = "Called " + fCalled + " · Skipped " + baseSkipped + " · Failed " + fFail
                            + (fErr.isEmpty() ? "" : "\nLast error: " + fErr);
                        messageDialog("Server auto-call complete", summary, "OK").show();
                    });
                });
            }, true).show();
    }

    void previewSampleQr() {
        Store.Loan sample = new Store.Loan();
        sample.id = "sample"; sample.name = "Lokesh"; sample.note = "Sample balance"; sample.amount = 30000; sample.paid = 0; sample.due = today().toString();
        repaymentQrDialog(sample);
    }

    void confirmReview(GlassSheet list, JSONObject entry, String decision) {
        LinearLayout cb = col();
        copy(cb, entry.optString("ref") + " · ₹" + entry.opt("payableInr"));
        EditText reasonInput = "Rejected".equals(decision) ? field(cb, "Reason (optional)", "Reference not found", TEXT) : null;
        sheetDialog(decision.equals("Approved") ? "Confirm payment received" : "Reject reference?", cb)
            .negative("Cancel")
            .positive("Confirm", () -> {
                JSONObject data = object("id", entry.optString("id"));
                try {
                    data.put("decision", decision);
                    if (reasonInput != null) data.put("reason", value(reasonInput));
                } catch (JSONException e) { throw new IllegalStateException(e); }
                api("/admin/review", data, v -> {
                    if (list != null) list.dismiss();
                    api("/admin/overview", null, this::ownerOverviewDialog);
                });
            }, true).show();
    }

    @Override public void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
