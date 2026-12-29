package app.duewell.ledger;

import android.content.*;
import android.graphics.*;
import android.text.SpannableString;
import android.text.style.StrikethroughSpan;
import android.view.*;
import android.view.animation.OvershootInterpolator;
import android.widget.*;
import org.json.*;

/**
 * Welcome, 3-step Journey Carousel, Google Sign-In Gate, and Strict Premium Payment Paywall
 * (with dynamic discounted UPI QR, promo code validation/redemption, and pending status polling).
 */
final class OnboardingViews {
    private static final int[] JOURNEY_ART = {
        R.drawable.art_journey_ledger,
        R.drawable.art_journey_reminders,
        R.drawable.art_journey_security
    };
    private static final String[] JOURNEY_TAG = {
        "STEP 1 OF 3  ·  LEDGER",
        "STEP 2 OF 3  ·  REMINDERS",
        "STEP 3 OF 3  ·  SECURITY"
    };
    private static final String[] JOURNEY_TITLE = {
        "Track every rupee & UPI alert automatically",
        "Polite Telugu reminders & voice sequences",
        "Dynamic QR passes & locked local vault"
    };
    private static final String[] JOURNEY_DESC = {
        "Log advances in seconds, forecast due dates cleanly, and review incoming PhonePe, GPay, Paytm, BHIM, or Amazon Pay credits on-device before settling.",
        "Multi-send WhatsApp drafts in Telugu (English letters), run the guided Auto dialer with TTS audio previews, and keep 4 reusable voice note clips.",
        "Send loan-specific UPI QR cards that update after partial payments. Every contact, note, and UTR stays AES-256-GCM encrypted with Android Keystore."
    };

    private OnboardingViews() {}

    static void renderStage(Main act) {
        act.scaffold();
        ((View) act.nav.getParent()).setVisibility(View.GONE);
        String stage = act.authStage;
        if ("journey".equals(stage)) journey(act);
        else if ("signin".equals(stage)) signIn(act);
        else if ("paywall".equals(stage)) paywall(act);
        else welcome(act);
    }

    private static void topBrand(Main act, String badgeText) {
        LinearLayout header = act.row();
        FrameLayout mark = new FrameLayout(act);
        mark.setBackground(act.heroGlassBg(13));
        act.elevate(mark, 4f);
        mark.addView(act.label("D", 17, Ui.MINT, true), new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        header.addView(mark, new LinearLayout.LayoutParams(act.dp(40), act.dp(40)));
        act.hgap(header, 12);
        LinearLayout w = act.col();
        w.addView(act.label("Duewell", 20, act.ink, true));
        w.addView(act.label("Personal INR ledger", 11, act.muted, false));
        act.spread(header, w);
        header.addView(act.tag(badgeText, act.accent, act.surfaceAlt), new LinearLayout.LayoutParams(-2, -2));
        act.body.addView(header);
    }

    /** 1. Welcome Landing Page with bespoke 3D illustration + floating perspective motion. */
    private static void welcome(Main act) {
        act.gap(act.body, 8);
        topBrand(act, "Pro");
        act.gap(act.body, 18);

        FrameLayout art = act.imageCard(R.drawable.art_welcome_hero, 188, 26);
        act.attachTilt3D(art);
        act.startFloat3D(art, 4.5f, 2.2f, 4400);
        act.body.addView(art);
        act.gap(act.body, 20);

        LinearLayout hero = act.card(act.body);
        hero.addView(act.label("Money you lent,\ntrack with calm.", 30, act.ink, true));
        act.gap(hero, 8);
        hero.addView(act.label(
            "Smart receivables ledger with Telugu WhatsApp batches, PhonePe alert matching, dynamic UPI QRs, and hardware-encrypted storage.",
            14, act.secondary, false));
        act.gap(hero, 16);
        featureLine(act, hero, R.drawable.ic_activity, "On-device PhonePe, GPay & Paytm alert matching");
        featureLine(act, hero, R.drawable.ic_message, "Multi-send Telugu WhatsApp & Auto dialer");
        featureLine(act, hero, R.drawable.ic_lock, "Keystore AES-256-GCM vault + owner-approved access");
        act.gap(hero, 14);

        if (!Config.URL.isEmpty()) {
            hero.addView(act.capsuleButton("Start journey", R.drawable.ic_chevron_right, false, () -> {
                act.journeyIndex = 0;
                act.authStage = "journey";
                act.landing();
            }));
            act.action(hero, "Already paid? Sign in with Google", false, () -> {
                act.authStage = "signin";
                act.landing();
            });
        } else {
            hero.addView(act.capsuleButton("Open local mode", R.drawable.ic_chevron_right, false, act::startDemo));
        }
    }

    private static void featureLine(Main act, LinearLayout into, int iconRes, String text) {
        LinearLayout r = act.row();
        r.addView(act.iconBox(iconRes, 32, 15, act.accent, act.surfaceAlt));
        act.hgap(r, 12);
        act.spread(r, act.label(text, 13, act.ink, false));
        into.addView(r);
        act.gap(into, 9);
    }

    /** 2. Three-step Journey Screens with bespoke 3D art & smooth perspective slide-in. */
    private static void journey(Main act) {
        int idx = Math.max(0, Math.min(2, act.journeyIndex));
        act.gap(act.body, 8);
        LinearLayout top = act.row();
        act.spread(top, act.label("Journey", 16, act.muted, true));
        TextView skip = act.label("Skip", 13, act.accent, true);
        skip.setPadding(act.dp(10), act.dp(8), act.dp(4), act.dp(8));
        skip.setOnClickListener(v -> { act.authStage = "signin"; act.landing(); });
        top.addView(skip);
        act.body.addView(top);
        act.gap(act.body, 14);

        FrameLayout slideWrap = new FrameLayout(act);
        FrameLayout art = act.imageCard(JOURNEY_ART[idx], 260, 28);
        act.attachTilt3D(art);
        act.startFloat3D(art, 3.5f, 1.8f, 4000);
        slideWrap.addView(art);
        act.body.addView(slideWrap);
        act.gap(act.body, 18);

        LinearLayout copyCard = act.card(act.body);
        copyCard.addView(act.tag(JOURNEY_TAG[idx], act.accent, act.surfaceAlt), new LinearLayout.LayoutParams(-2, -2));
        act.gap(copyCard, 12);
        copyCard.addView(act.label(JOURNEY_TITLE[idx], 24, act.ink, true));
        act.gap(copyCard, 8);
        copyCard.addView(act.label(JOURNEY_DESC[idx], 14, act.secondary, false));
        act.gap(copyCard, 18);

        // Step indicator dots
        LinearLayout dots = act.row();
        dots.setGravity(Gravity.CENTER);
        for (int i = 0; i < 3; i++) {
            boolean active = i == idx;
            View dot = new View(act);
            dot.setBackground(act.shape(active ? act.accent : act.edge, 6));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(act.dp(active ? 26 : 8), act.dp(8));
            dlp.setMargins(act.dp(4), 0, act.dp(4), 0);
            dots.addView(dot, dlp);
        }
        copyCard.addView(dots);
        act.gap(copyCard, 18);

        LinearLayout navRow = act.row();
        TextView back = act.button(idx == 0 ? "Welcome" : "Back", false, () -> {
            if (idx == 0) act.authStage = "welcome";
            else act.journeyIndex = idx - 1;
            act.landing();
        });
        TextView next = act.capsuleButton(idx == 2 ? "Continue to Sign-In" : "Next", R.drawable.ic_chevron_right, false, () -> {
            if (idx < 2) act.journeyIndex = idx + 1;
            else act.authStage = "signin";
            act.landing();
        });
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, -2, 0.42f); l1.setMargins(0, 0, act.dp(6), 0);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, -2, 0.58f); l2.setMargins(act.dp(6), 0, 0, 0);
        navRow.addView(back, l1);
        navRow.addView(next, l2);
        copyCard.addView(navRow);

        if (!act.reducedMotion()) {
            slideWrap.setCameraDistance(act.getResources().getDisplayMetrics().density * 7200f);
            slideWrap.setRotationY(14f); slideWrap.setAlpha(0.35f); slideWrap.setTranslationX(act.dp(26));
            slideWrap.animate().rotationY(0f).alpha(1f).translationX(0f)
                .setDuration(380).setInterpolator(new OvershootInterpolator(1.05f)).start();
            copyCard.setAlpha(0.4f); copyCard.setTranslationY(act.dp(14));
            copyCard.animate().alpha(1f).translationY(0f).setDuration(320).start();
        }
    }

    /** 3. Google Sign-In Gate (verifies Gmail & checks Owner / Paid status on backend). */
    private static void signIn(Main act) {
        act.gap(act.body, 8);
        topBrand(act, "Sign in");
        act.gap(act.body, 22);

        FrameLayout art = act.imageCard(R.drawable.art_journey_security, 190, 26);
        act.attachTilt3D(art);
        act.body.addView(art);
        act.gap(act.body, 20);

        LinearLayout box = act.card(act.body);
        box.addView(act.label("Sign in with Google", 25, act.ink, true));
        act.gap(box, 8);
        box.addView(act.label(
            "Verify your Gmail account to unlock your subscription, apply a promo code, or access Owner controls.",
            14, act.secondary, false));
        act.gap(box, 16);

        box.addView(act.capsuleButton("Sign in with Google", R.drawable.ic_shield, false, act::beginLogin));
        if (!act.poll.isEmpty()) {
            act.gap(box, 8);
            act.meta(box, "Finish signing in inside your browser, then return here.");
            act.action(box, "Finish sign-in", true, () -> act.finishLogin(false));
        }
        act.action(box, "Back to journey", false, () -> { act.journeyIndex = 2; act.authStage = "journey"; act.landing(); });
    }

    /** 4. Strict Paywall: Premium UPI QR + Promo Code Apply/Redeem + Pending Approval Check. */
    private static void paywall(Main act) {
        act.gap(act.body, 6);
        topBrand(act, act.profile.optBoolean("pending") ? "Pending" : "Locked");
        act.gap(act.body, 14);

        JSONObject p = act.profile;
        String userName = p.optString("name", p.optString("email", "Member"));
        String userEmail = p.optString("email", "");
        String planLabel = p.optString("planLabel", "Duewell Pro");
        int baseInr = p.optInt("price", 50);
        int planMonths = p.optInt("planMonths", 3);
        String ownerUpi = p.optString("ownerUpiId", "9398469928@ibl");
        String ownerPayee = p.optString("ownerPayee", "Duewell");
        boolean isPending = p.optBoolean("pending");

        // User identity + status card
        LinearLayout idCard = act.card(act.body);
        LinearLayout idRow = act.row();
        String initial = userName.isEmpty() ? "U" : userName.substring(0, 1).toUpperCase(java.util.Locale.ROOT);
        FrameLayout av = new FrameLayout(act);
        av.setBackground(act.accentGlowBg(20, false));
        av.addView(act.label(initial, 18, 0xff091a14, true), new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        idRow.addView(av, new LinearLayout.LayoutParams(act.dp(42), act.dp(42)));
        act.hgap(idRow, 12);
        LinearLayout idText = act.col();
        idText.addView(act.label(userName, 15, act.ink, true));
        act.meta(idText, userEmail);
        act.spread(idRow, idText);
        idRow.addView(act.tag(isPending ? "Pending" : "Payment due", 0xff1c0b05, isPending ? Ui.MINT : Ui.CORAL),
            new LinearLayout.LayoutParams(-2, -2));
        idCard.addView(idRow);

        // Show latest rejection reason if last submission was rejected
        JSONArray receipts = p.optJSONArray("receipts");
        JSONObject latest = (receipts != null && receipts.length() > 0) ? receipts.optJSONObject(0) : null;
        if (latest != null && "Rejected".equals(latest.optString("status"))) {
            act.gap(idCard, 10);
            LinearLayout rej = act.col();
            act.pad(rej, 12, 10);
            rej.setBackground(act.outline(act.dark ? 0x33ff7e58 : 0x22bd3f2e, act.warning, 12));
            String reason = latest.optString("rejectReason", "Reference could not be verified.");
            rej.addView(act.label("Last reference rejected: " + latest.optString("ref"), 12, act.warning, true));
            act.meta(rej, reason.isEmpty() ? "Please re-check your UTR and resubmit." : reason);
            idCard.addView(rej);
        }

        // Active pending card — live polling button
        if (isPending && latest != null) {
            LinearLayout pendCard = act.card(act.body);
            pendCard.addView(act.label("Approval in progress", 20, act.ink, true));
            act.gap(pendCard, 6);
            act.copy(pendCard, "Owner verification pending for UTR " + latest.optString("ref")
                + " (₹" + latest.opt("payableInr") + "). App unlocks automatically right after approval.");
            if (!latest.optString("promoCode").isEmpty()) {
                act.gap(pendCard, 6);
                pendCard.addView(act.tag("Promo: " + latest.optString("promoCode"), act.accent, act.surfaceAlt),
                    new LinearLayout.LayoutParams(-2, -2));
            }
            act.actionAccent(pendCard, "Check approval status", R.drawable.ic_check, () -> act.refreshMe(true, null));
            act.action(pendCard, "Replay journey", false, () -> { act.journeyIndex = 0; act.authStage = "journey"; act.landing(); });
            act.action(pendCard, "Sign out", false, act::signOut);
            return;
        }

        // Plan & Promo Code Section
        JSONObject promo = act.appliedPromo;
        long payablePaise = promo != null ? promo.optLong("payablePaise", baseInr * 100L) : baseInr * 100L;
        boolean freeActivation = promo != null && promo.optBoolean("freeActivation");
        String appliedCode = promo != null ? promo.optString("code", "") : "";

        LinearLayout planCard = act.col();
        act.pad(planCard, 18, 18);
        planCard.setBackground(act.heroGlassBg(24));
        act.elevate(planCard, 10f);
        act.attachTilt3D(planCard);
        LinearLayout pHead = act.row();
        act.spread(pHead, act.label(planLabel, 14, Ui.MINT, true));
        pHead.addView(act.tag(planMonths + " months", 0xff091a14, Ui.MINT), new LinearLayout.LayoutParams(-2, -2));
        planCard.addView(pHead);
        act.gap(planCard, 8);

        LinearLayout priceRow = act.row();
        priceRow.addView(act.monoLabel(Ui.money(payablePaise), 34, 0xfff5f9f8, true));
        if (promo != null && payablePaise < baseInr * 100L) {
            act.hgap(priceRow, 10);
            SpannableString oldStr = new SpannableString("₹" + baseInr);
            oldStr.setSpan(new StrikethroughSpan(), 0, oldStr.length(), 0);
            TextView oldLbl = act.label("", 18, 0xff9bb0c2, false);
            oldLbl.setText(oldStr);
            priceRow.addView(oldLbl);
        }
        planCard.addView(priceRow);
        if (promo != null) {
            act.gap(planCard, 6);
            planCard.addView(act.label(promo.optString("message", "Promo applied") + " (" + appliedCode + ")", 13, Ui.MINT, true));
        } else {
            act.gap(planCard, 4);
            planCard.addView(act.label("Pay once to unlock Dashboard, Multi-send, Auto dialer, UPI QR & Alerts.", 12, 0xffaec2d1, false));
        }
        act.body.addView(planCard);
        act.gap(act.body, 14);

        // Promo code box
        LinearLayout promoBox = act.card(act.body);
        act.sectionHeading(promoBox, "Have a promo code?");
        EditText codeInput = act.field(promoBox, "Promo code", appliedCode,
            android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout promoBtns = act.row();
        TextView applyBtn = act.button("Apply code", true, () -> {
            String entered = act.value(codeInput).toUpperCase(java.util.Locale.ROOT);
            if (entered.isEmpty()) { act.note("Enter a promo code first"); return; }
            act.api("/promo/validate", act.object("code", entered), res -> {
                act.appliedPromo = res;
                act.note(res.optString("message", "Promo applied!"));
                act.landing();
            });
        });
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, -2, 1f);
        aLp.setMargins(0, act.dp(8), promo != null ? act.dp(4) : 0, 0);
        promoBtns.addView(applyBtn, aLp);
        if (promo != null) {
            TextView clearBtn = act.button("Clear", false, () -> { act.appliedPromo = null; act.landing(); });
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, -2, 0.55f);
            cLp.setMargins(act.dp(4), act.dp(8), 0, 0);
            promoBtns.addView(clearBtn, cLp);
        }
        promoBox.addView(promoBtns);

        // 100% Free / Free-trial Promo Activation path (skips QR & UTR!)
        if (freeActivation) {
            LinearLayout freeCard = act.card(act.body);
            freeCard.addView(act.label("Free access unlocked!", 18, act.accent, true));
            act.gap(freeCard, 4);
            act.copy(freeCard, "Tap below to activate your membership immediately with promo code " + appliedCode + ".");
            act.actionAccent(freeCard, "Activate free access", R.drawable.ic_check, () ->
                act.api("/promo/redeem", act.object("code", appliedCode), updated -> {
                    act.appliedPromo = null;
                    act.update(updated);
                    if (act.isPaidOrOwner()) {
                        act.authStage = "app";
                        act.openStore();
                        act.tab = "Dashboard";
                        act.note("Membership activated!");
                        act.render();
                    } else act.landing();
                }));
            act.action(freeCard, "Sign out", false, act::signOut);
            return;
        }

        // Premium Payment QR Card (dynamic post-promo amount!)
        LinearLayout payCard = act.card(act.body);
        act.sectionHeading(payCard, "Scan & pay " + Ui.money(payablePaise));
        if (!ownerUpi.isEmpty()) {
            try {
                String upiUri = UpiQr.buildUri(ownerUpi, ownerPayee, payablePaise, planLabel);
                String amountStr = Ui.money(payablePaise);
                Bitmap bmp = QrShare.renderCard(upiUri, ownerPayee, ownerUpi, amountStr,
                    planLabel + " · " + planMonths + "mo", Ledger.today().format(Ledger.FRIENDLY));
                ImageView iv = new ImageView(act);
                iv.setImageBitmap(bmp);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setContentDescription("Premium UPI payment QR for " + amountStr);
                payCard.addView(iv, new LinearLayout.LayoutParams(-1, act.dp(330)));
                act.gap(payCard, 10);
                act.actionAccent(payCard, "Open UPI app (" + amountStr + ")", R.drawable.ic_qr, () -> act.openUpiApp(upiUri));
                act.action(payCard, "Copy UPI ID (" + ownerUpi + ")", false, () -> {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Duewell UPI ID", ownerUpi));
                    act.note("UPI ID copied: " + ownerUpi);
                });
            } catch (IllegalArgumentException ex) {
                LinearLayout qrSlot = act.col();
                payCard.addView(qrSlot);
                act.showQr(qrSlot);
            }
        } else {
            LinearLayout qrSlot = act.col();
            payCard.addView(qrSlot);
            act.showQr(qrSlot);
        }

        act.gap(payCard, 8);
        act.divider(payCard);
        EditText refInput = act.field(payCard, "UPI transaction reference (UTR, 6–32 chars)", "",
            android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        act.actionAccent(payCard, "Submit payment for approval", R.drawable.ic_check, () -> {
            String ref = act.value(refInput);
            if (ref.length() < 6) { refInput.setError("Enter valid 6–32 char UTR"); return; }
            JSONObject payload = act.object("ref", ref);
            if (!appliedCode.isEmpty()) {
                try { payload.put("promoCode", appliedCode); } catch (JSONException ignored) {}
            }
            act.api("/submit", payload, updated -> {
                act.appliedPromo = null;
                act.update(updated);
                act.note("Submitted! Waiting for owner approval.");
                act.landing();
            });
        });

        LinearLayout foot = act.card(act.body);
        act.action(foot, "Check approval status", false, () -> act.refreshMe(true, null));
        act.action(foot, "Replay journey", false, () -> { act.journeyIndex = 0; act.authStage = "journey"; act.landing(); });
        act.action(foot, "Sign out", false, act::signOut);
    }
}
