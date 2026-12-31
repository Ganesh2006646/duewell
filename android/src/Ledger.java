package app.duewell.ledger;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.ContactsContract;
import android.speech.tts.TextToSpeech;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.json.*;

abstract class Ledger extends Account {
    static final int TEXT = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES;
    static final int CASH = InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;
    static final int PHONE = InputType.TYPE_CLASS_PHONE;
    static final DateTimeFormatter FRIENDLY = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);
    static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("d MMM uuuu, HH:mm", Locale.ENGLISH);
    static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");
    static final String EXPORT_TEMP = "pending_export.json";
    static final int TEMPLATE_VERSION = 2;

    // ALL SMS & WhatsApp templates strictly in Telugu written in English letters (Tenglish).
    static final String[] TEMPLATES = {
        "Namaskaram {name} garu, chinna reminder — {amount} amount {date} roju due undi. Thank you.",
        "Hi {name}, {date} ki mundu oka chinna check-in. Inka {amount} balance undi. Dhanyavadalu.",
        "Namaste {name}, {amount} repayment {date} naadu due undi. Kudirinappudu pampandi.",
        "Hi {name}, friendly reminder — {date} lopala {amount} clear cheyali. Thanks.",
        "Namaskaram {name}, {date} roju {amount} repayment undi ani gurtu chestunnanu. Thank you.",
        "Namaskaram {name}, {date} due date daatindi. Inka {amount} pending undi. Eppudu pampagalaro cheppandi.",
        "Hi {name}, {date} roju due unna {amount} gurinchi follow-up. Kotta date confirm cheyagalaru?",
        "Namaste {name}, inka {amount} balance undi ({date} due). Kudirinappudu update ivvandi.",
        "Hi {name}, {date} date ayipoindi, inka {amount} pending undi. Meeru eppudu send chestaro cheppandi.",
        "Namaskaram {name}, {amount} repayment ({date} due) gurinchi adugutunnanu. Please update ivvandi.",
        "Hi {name}, naa record lo {date} nundi {amount} pending undi. Next step cheppandi.",
        "Namaste {name}, {date} taruvata follow-up. {amount} eppudu repay cheyagalaru?",
        "Hi {name}, {date} nundi {amount} inka pending lo undi. Meeku convenient date cheppandi.",
        "Namaskaram {name}, {date} roju due unna {amount} gurinchi oka update ivvandi. Thanks.",
        "Hi {name}, overdue unna {amount} ({date} due) gurinchi check chestunnanu. Expected date cheppandi."
    };

    Runnable contactsGranted;
    Runnable notifPermGranted;
    Runnable micPermGranted;
    final VoiceClips voiceClips = new VoiceClips();
    TextToSpeech tts;
    boolean ttsReady;
    private final GlassSheet[] currentDetail = new GlassSheet[1];

    static LocalDate today() { return LocalDate.now(INDIA); }
    static String date(String date) { return LocalDate.parse(date).format(FRIENDLY); }
    static String time(String iso) { return Instant.parse(iso).atZone(INDIA).format(STAMP) + " IST"; }
    boolean quiet() {
        int hour = LocalTime.now(INDIA).getHour();
        return hour < 9 || hour >= 20;
    }

    void ensureTenglishTemplates() {
        String key = prefKey("template_ver");
        if (prefs.getInt(key, 0) < TEMPLATE_VERSION) {
            SharedPreferences.Editor ed = prefs.edit();
            for (int i = 0; i < TEMPLATES.length; i++) ed.putString(prefKey("template" + i), TEMPLATES[i]);
            ed.putInt(key, TEMPLATE_VERSION).apply();
        }
    }

    EditText dateField(LinearLayout into, String name, String value) {
        EditText e = field(into, name, value, TEXT);
        e.setFocusable(false);
        e.setClickable(true);
        e.setOnClickListener(v -> {
            LocalDate d;
            try { d = LocalDate.parse(value(e)); } catch (RuntimeException ex) { d = today().plusDays(1); }
            new DatePickerDialog(this, dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert,
                (p, y, m, day) -> e.setText(LocalDate.of(y, m + 1, day).toString()),
                d.getYear(), d.getMonthValue() - 1, d.getDayOfMonth()).show();
        });
        return e;
    }

    void edit(Store.Loan prior) {
        boolean create = prior == null;
        LinearLayout box = col();
        EditText name = field(box, "Contact name", create ? "" : prior.name, TEXT);
        EditText phone = field(box, "Phone", create ? "" : prior.phone, PHONE);
        EditText wa = field(box, "WhatsApp number (optional, defaults to phone)", create ? "" : prior.wa, PHONE);
        actionIcon(box, "Pick from contacts", R.drawable.ic_search, false, () -> chooseContact(name, phone, wa));
        String amount = create ? "" : java.math.BigDecimal.valueOf(prior.amount, 2).stripTrailingZeros().toPlainString();
        EditText cash = field(box, "Amount in INR", amount, CASH);
        EditText description = field(box, "Note (optional)", create ? "" : prior.note, TEXT);
        EditText due = dateField(box, "Due date", create ? today().plusDays(1).toString() : prior.due);
        CheckBox consent = check(box, "Contact agreed to reminders", create || prior.consent);
        CheckBox voiceConsent = check(box, "Consent to overdue voice reminders", !create && prior.voiceConsent);
        CheckBox pause = check(box, "Pause reminders for this loan", !create && prior.paused);
        String id = create ? UUID.randomUUID().toString() : prior.id;
        GlassSheet[] ref = new GlassSheet[1];
        ref[0] = sheetDialog(create ? "Add loan" : "Edit loan", box)
            .negative("Cancel")
            .positive("Save", () -> {
                try {
                    Store.Loan l = new Store.Loan();
                    l.id = id;
                    l.name = value(name);
                    l.phone = normalize(value(phone));
                    l.wa = value(wa).isEmpty() ? l.phone : normalize(value(wa));
                    l.note = value(description);
                    l.due = LocalDate.parse(value(due)).toString();
                    l.amount = Store.parseAmount(value(cash));
                    l.consent = consent.isChecked();
                    l.voiceConsent = voiceConsent.isChecked();
                    l.paused = pause.isChecked();
                    if (l.name.isEmpty() || l.name.length() > 100) { name.setError("Enter a name (1–100 chars)"); throw new IllegalArgumentException("Enter a contact name up to 100 characters"); }
                    if (l.note.length() > 250) { description.setError("Max 250 chars"); throw new IllegalArgumentException("Description is limited to 250 characters"); }
                    if (l.consent && l.phone.isEmpty() && l.wa.isEmpty()) { phone.setError("Phone needed"); throw new IllegalArgumentException("Add a phone number for reminders"); }
                    if (l.voiceConsent && l.phone.isEmpty()) { phone.setError("Phone needed"); throw new IllegalArgumentException("Add a phone number for voice reminders"); }
                    if (!create && l.amount < prior.paid) { cash.setError("Below repayments"); throw new IllegalArgumentException("Amount cannot be below repayments"); }
                    Runnable save = () -> {
                        if (ref[0] == null || !ref[0].isShowing()) return;
                        try {
                            db.save(l, create);
                            ReminderScheduler.schedule(this, prefs.getBoolean(prefKey("auto_digest"), false));
                            ref[0].dismiss();
                            tab = "Ledger";
                            render();
                            note(create ? "Loan added" : "Loan updated");
                        } catch (IllegalArgumentException | android.database.sqlite.SQLiteException e) {
                            note("Could not save. Review and try again");
                        }
                    };
                    boolean needsGrant = create
                        || (l.consent && !l.paused && (!prior.consent || prior.paused))
                        || (l.voiceConsent && !l.paused && (!prior.voiceConsent || prior.paused));
                    if (needsGrant) grant(save);
                    else save.run();
                } catch (IllegalArgumentException e) { note(e.getMessage()); }
            }, false).show();
    }

    static String normalize(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String p = raw.replaceAll("[\\s().-]", "");
        if (p.startsWith("00")) p = "+" + p.substring(2);
        else if (p.matches("0[6-9][0-9]{9}")) p = "+91" + p.substring(1);
        else if (p.matches("[6-9][0-9]{9}")) p = "+91" + p;
        else if (p.matches("91[6-9][0-9]{9}")) p = "+" + p;
        if (!p.matches("\\+[1-9][0-9]{7,14}")) throw new IllegalArgumentException("Use a mobile number or international format such as +91");
        return p;
    }

    void chooseContact(EditText name, EditText phone, EditText wa) {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            contactsGranted = () -> chooseContact(name, phone, wa);
            requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 21);
            return;
        }
        LinearLayout content = col();
        EditText query = field(content, "Search", "", TEXT);
        LinearLayout matches = col();
        content.addView(matches);
        GlassSheet picker = sheetDialog("Contacts", content).negative("Close").show();
        watch(query, () -> {
            String q = value(query);
            matches.removeAllViews();
            if (q.length() < 2) { meta(matches, "Type at least two characters"); return; }
            runBg(() -> {
                List<String[]> rows = new ArrayList<>();
                String mime = ContactsContract.Data.MIMETYPE;
                String display = ContactsContract.Data.DISPLAY_NAME_PRIMARY;
                String escapedTerm = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                String plain = "%" + escapedTerm + "%";
                String escaped = " LIKE ? ESCAPE '\\'";
                String where = "(" + mime + "=? OR " + mime + "=?) AND (" + display + escaped + " OR data1" + escaped + " OR data4" + escaped + ")";
                String[] args = {ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, plain, plain, plain};
                Set<String> seen = new HashSet<>();
                try (Cursor c = getContentResolver().query(ContactsContract.Data.CONTENT_URI, new String[]{"contact_id", display, mime, "data1"}, where, args, display + " COLLATE NOCASE")) {
                    while (c != null && c.moveToNext() && rows.size() < 20) {
                        String id = c.getString(0), person = c.getString(1), num = c.getString(3);
                        if (ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE.equals(c.getString(2))) {
                            try (Cursor p = getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, new String[]{"data1"}, "contact_id=?", new String[]{id}, "is_primary DESC")) {
                                num = p != null && p.moveToFirst() ? p.getString(0) : "";
                            }
                        }
                        if (person != null && seen.add(id + ":" + num)) rows.add(new String[]{person, num == null ? "" : num});
                    }
                } catch (RuntimeException ignored) {}
                runOnUiThread(() -> {
                    if (!picker.isShowing() || !value(query).equals(q)) return;
                    matches.removeAllViews();
                    if (rows.isEmpty()) meta(matches, "No matching contacts");
                    for (String[] item : rows) action(matches, item[0] + (item[1].isEmpty() ? "" : " · " + item[1]), false, () -> {
                        name.setText(item[0]); phone.setText(item[1]); wa.setText(item[1]); picker.dismiss();
                    });
                });
            });
        });
        meta(matches, "Type at least two characters");
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] results) {
        super.onRequestPermissionsResult(code, names, results);
        if (code == 21) {
            Runnable callback = contactsGranted; contactsGranted = null;
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && callback != null) callback.run();
            else note("Contact access is optional");
        } else if (code == 22) {
            Runnable callback = notifPermGranted; notifPermGranted = null;
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && callback != null) callback.run();
            else note("Allow notifications to get daily reminder alerts");
        } else if (code == 23) {
            Runnable callback = micPermGranted; micPermGranted = null;
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED && callback != null) callback.run();
            else note("Microphone permission is needed to record voice clips");
        }
    }

    void watch(EditText input, Runnable callback) {
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { callback.run(); }
            public void afterTextChanged(Editable s) {}
        });
    }

    String status(Store.Loan l) {
        if (l.left() == 0) return "Settled";
        try {
            int order = LocalDate.parse(l.due).compareTo(today());
            return order < 0 ? "Overdue" : order == 0 ? "Due today" : "Upcoming";
        } catch (RuntimeException ex) { return "Upcoming"; }
    }

    void loanCard(LinearLayout target, Store.Loan l) {
        LinearLayout c = card(target);
        String st = status(l);
        boolean isOverdue = "Overdue".equals(st);
        boolean isSettled = "Settled".equals(st);

        LinearLayout header = row();
        int iconTint = isOverdue ? warning : isSettled ? accent : secondary;
        int icRes = isOverdue ? R.drawable.ic_alert : isSettled ? R.drawable.ic_check : R.drawable.ic_message;
        header.addView(iconBox(icRes, 40, 17, iconTint, surfaceAlt));
        hgap(header, 12);

        LinearLayout mid = col();
        mid.addView(label(l.name, 15, ink, true));
        gap(mid, 3);
        mid.addView(label(st + " · " + date(l.due), 12, isOverdue ? warning : muted, isOverdue));
        spread(header, mid);

        LinearLayout right = col();
        right.setGravity(Gravity.END);
        right.addView(monoLabel(money(l.left()), 16, isOverdue ? warning : ink, true), new LinearLayout.LayoutParams(-2, -2));
        if (l.left() > 0 && l.voiceConsent && !l.paused) {
            gap(right, 3);
            right.addView(label("Voice", 11, muted, false), new LinearLayout.LayoutParams(-2, -2));
        }
        header.addView(right, new LinearLayout.LayoutParams(-2, -2));
        hgap(header, 8);
        header.addView(icon(R.drawable.ic_chevron_right, 16, muted));

        c.addView(header);
        if (!l.note.isEmpty()) {
            gap(c, 8);
            meta(c, l.note);
        }
        makeClickable(c, () -> detail(l));
        c.setContentDescription(l.name + ", " + money(l.left()) + ", " + st + ". Open loan");
    }

    private int lastSlotUsed = 0;

    /** Telugu-in-English (Tenglish) draft message for any open loan. */
    String draftMessageFor(Store.Loan l, String channel, String receiver) {
        ensureTenglishTemplates();
        long days = ChronoUnit.DAYS.between(today(), LocalDate.parse(l.due));
        if (days == 0) {
            lastSlotUsed = 100;
            return "Namaskaram " + l.name + " garu, ee roju (" + date(l.due) + ") " + money(l.left())
                + " due undi ani chinna reminder. Thank you. Vaddu ante STOP ani reply ivvandi.";
        }
        if (days > 1) {
            lastSlotUsed = 101;
            return "Hi " + l.name + ", " + money(l.left()) + " repayment " + date(l.due)
                + " roju due undi ani gurtu chestunnanu. Dhanyavadalu. Vaddu ante STOP ani reply ivvandi.";
        }
        boolean overdue = days < 0;
        int min = overdue ? 5 : 0, range = overdue ? 10 : 5;
        int prev = db.priorSlot(channel, receiver);
        int slot = prev < min || prev >= min + range ? min : min + (prev - min + 1) % range;
        lastSlotUsed = slot;
        return message(slot, l);
    }

    int lastDraftSlot() { return lastSlotUsed; }

    void instantMessageSheet(Store.Loan l, String channel) {
        String receiver = "SMS".equals(channel) ? l.phone : (l.wa.isEmpty() ? l.phone : l.wa);
        if (receiver == null || receiver.isEmpty()) {
            note("Mundu ee loan lo phone number add cheyandi");
            return;
        }
        if (db.blocked(receiver)) {
            messageDialog("Unsubscribed", l.name + " reminders STOP chesaru. Restore chesaka message pampandi.", "OK").show();
            return;
        }
        String text = draftMessageFor(l, channel, receiver);
        LinearLayout box = col();
        LinearLayout preview = col();
        pad(preview, 14, 12);
        preview.setBackground(outline(surfaceAlt, edge, 14));
        preview.addView(label("Telugu (English letters)", 11, accent, true));
        gap(preview, 6);
        preview.addView(label(text, 14, ink, false));
        box.addView(preview);
        gap(box, 8);
        StringBuilder notes = new StringBuilder("To: " + receiver);
        if (quiet()) notes.append(" · Quiet hours (20:00–09:00 IST)");
        if (!l.consent) notes.append(" · Consent off");
        if (db.opened(today().toString(), channel, receiver)) notes.append(" · Ee roju sent");
        meta(box, notes.toString());

        GlassSheet dlg = sheetDialog(channel + " reminder", box).negative("Cancel");
        actionAccent(box, "Open in " + channel, R.drawable.ic_message, () -> {
            String handoffId = UUID.randomUUID().toString();
            boolean reserved = db.reserve(handoffId, l.id, today().toString(), channel, receiver, lastSlotUsed);
            if (!openMessageDraft(channel, receiver, text)) {
                if (reserved) db.release(handoffId);
            } else {
                if (!reserved) note("Ee roju already " + channel + " draft open chesaru.");
                dlg.dismiss();
            }
        });
        action(box, "Copy message", false, () -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Duewell reminder", text));
            note("Message copied");
        });
        dlg.show();
    }

    /** Clean section-wise Loan Detail sheet (zero clutter!). */
    void detail(Store.Loan l) {
        LinearLayout box = col();
        String st = status(l);
        boolean isOverdue = "Overdue".equals(st);

        // Summary block
        LinearLayout summary = col();
        pad(summary, 14, 14);
        summary.setBackground(outline(surfaceAlt, edge, 16));
        LinearLayout top = row();
        spread(top, monoLabel(money(l.left()), 28, isOverdue ? warning : ink, true));
        top.addView(tag(st, isOverdue ? warning : secondary, bg), new LinearLayout.LayoutParams(-2, -2));
        summary.addView(top);
        gap(summary, 4);
        meta(summary, "Due " + date(l.due) + " · Original " + money(l.amount) + " · Paid " + money(l.paid));
        if (!l.note.isEmpty()) { gap(summary, 6); copy(summary, l.note); }
        meta(summary, "Added " + time(l.created));
        box.addView(summary);

        if (l.left() > 0) {
            // Section 1: Send reminder
            gap(box, 16);
            box.addView(label("1. Send reminder (Telugu)", 12, muted, true));
            gap(box, 8);
            boolean hasPhone = !l.wa.isEmpty() || !l.phone.isEmpty();
            if (hasPhone) {
                actionAccent(box, "Send WhatsApp", R.drawable.ic_message, () -> {
                    dlgSafeDismiss(currentDetail[0]);
                    instantMessageSheet(l, "WhatsApp");
                });
                gap(box, 8);
                LinearLayout row2 = row();
                TextView smsBtn = buttonWithIcon("Send SMS", R.drawable.ic_sms, false, () -> {
                    dlgSafeDismiss(currentDetail[0]);
                    instantMessageSheet(l, "SMS");
                });
                TextView qrBtn = buttonWithIcon("Repayment QR", R.drawable.ic_qr, false, () -> {
                    dlgSafeDismiss(currentDetail[0]);
                    repaymentQrDialog(l);
                });
                LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1f); lp1.setMargins(0, 0, dp(4), 0);
                LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1f); lp2.setMargins(dp(4), 0, 0, 0);
                row2.addView(smsBtn, lp1);
                row2.addView(qrBtn, lp2);
                box.addView(row2);
                if (VoiceClips.savedCount(this) > 0) {
                    actionIcon(box, "Share voice clip", R.drawable.ic_activity, false, () -> {
                        dlgSafeDismiss(currentDetail[0]);
                        pickClipToShare(l);
                    });
                }
            } else {
                actionIcon(box, "Repayment QR", R.drawable.ic_qr, false, () -> {
                    dlgSafeDismiss(currentDetail[0]);
                    repaymentQrDialog(l);
                });
                meta(box, "Phone number add cheste WhatsApp & SMS open avuthundi");
            }

            // Section 2: Payments
            gap(box, 16);
            box.addView(label("2. Payments", 12, muted, true));
            actionIcon(box, "Record repayment", R.drawable.ic_check, true, () -> {
                dlgSafeDismiss(currentDetail[0]);
                repay(l);
            });
        }

        List<Store.Check> payments = db.payments(l.id);
        if (!payments.isEmpty()) {
            gap(box, 8);
            for (Store.Check p : payments) {
                LinearLayout rowBox = col();
                pad(rowBox, 12, 10);
                rowBox.setBackground(outline(surfaceAlt, edge, 12));
                rowBox.addView(monoLabel(money(p.amount) + " received", 14, ink, true));
                meta(rowBox, time(p.at) + (p.externalRef.isEmpty() ? "" : " · Ref " + p.externalRef));
                box.addView(rowBox);
                gap(box, 6);
            }
        }

        // Section 3: Manage loan
        gap(box, 16);
        box.addView(label("3. Manage loan", 12, muted, true));
        action(box, "Edit loan", false, () -> {
            dlgSafeDismiss(currentDetail[0]);
            edit(l);
        });
        if (l.left() > 0 && !l.phone.isEmpty()) {
            actionIcon(box, "Voice call (Auto dialer)", R.drawable.ic_phone, false, () -> {
                dlgSafeDismiss(currentDetail[0]);
                voiceReminderDialog(l, null);
            });
        }
        action(box, "Delete loan", false, () -> {
            LinearLayout cb = col();
            copy(cb, l.name + " loan & payment history permanently delete avuthundi.");
            sheetDialog("Delete " + l.name + "?", cb)
                .negative("Cancel")
                .positive("Delete", () -> {
                    db.deleteLoan(l.id);
                    dlgSafeDismiss(currentDetail[0]);
                    render();
                    note("Loan deleted");
                }, true).show();
        });

        // Section 4: Consent & opt-out
        if (!l.phone.isEmpty() || !l.wa.isEmpty()) {
            gap(box, 16);
            box.addView(label("4. Consent & opt-out", 12, muted, true));
            gap(box, 4);
            boolean anyBlocked = (!l.wa.isEmpty() && db.blocked(l.wa)) || (!l.phone.isEmpty() && db.blocked(l.phone));
            meta(box, anyBlocked ? "Contact unsubscribed across all loans"
                : (l.consent ? "Reminders on" : "Reminders off") + " · " + (l.voiceConsent ? "Voice on" : "Voice off") + (l.paused ? " · Paused" : ""));
            if (!l.phone.isEmpty()) {
                boolean vBlocked = db.voiceBlocked(l.phone);
                if (l.voiceConsent && !vBlocked) {
                    action(box, "Withdraw voice consent", false, () -> {
                        db.setVoiceUnsubscribed(l.phone, true);
                        dlgSafeDismiss(currentDetail[0]); render(); note("Voice reminders stopped");
                    });
                } else if (vBlocked && !db.blocked(l.phone)) {
                    action(box, "Restore voice reminders", false, () -> {
                        db.setVoiceUnsubscribed(l.phone, false);
                        dlgSafeDismiss(currentDetail[0]); render(); note("Voice opt-out cleared");
                    });
                }
            }
            if (!anyBlocked) {
                action(box, "Unsubscribe contact", false, () -> {
                    LinearLayout cb = col();
                    copy(cb, "Ee number ki anni loans lo reminders stop avuthayi.");
                    sheetDialog("Unsubscribe " + l.name + "?", cb)
                        .negative("Cancel")
                        .positive("Unsubscribe", () -> {
                            db.unsubscribe(l.phone); db.unsubscribe(l.wa); dlgSafeDismiss(currentDetail[0]); render(); note("Contact unsubscribed");
                        }, true).show();
                });
            } else {
                action(box, "Restore contact reminders", false, () -> {
                    LinearLayout cb = col();
                    copy(cb, "Contact malli adigithe matrame restore cheyandi.");
                    sheetDialog("Restore reminders for " + l.name + "?", cb)
                        .negative("Cancel")
                        .positive("Restore", () -> {
                            db.unblock(l.phone); db.unblock(l.wa); dlgSafeDismiss(currentDetail[0]); render(); note("Reminders restored");
                        }, true).show();
                });
            }
        }

        currentDetail[0] = sheetDialog(l.name, box).negative("Close").show();
    }

    private static void dlgSafeDismiss(GlassSheet s) { if (s != null) s.dismiss(); }

    void repay(Store.Loan l) {
        LinearLayout box = col();
        meta(box, "Remaining " + money(l.left()));
        EditText payment = field(box, "Amount received", "", CASH);
        action(box, "Use full remaining amount", false, () -> payment.setText(java.math.BigDecimal.valueOf(l.left(), 2).toPlainString()));
        LocalDate earliest = today().plusDays(1), next = LocalDate.parse(l.due).plusDays(1);
        EditText due = dateField(box, "New due date if balance remains", (next.isBefore(earliest) ? earliest : next).toString());
        String key = UUID.randomUUID().toString();
        GlassSheet[] ref = new GlassSheet[1];
        ref[0] = sheetDialog("Record repayment", box)
            .negative("Cancel")
            .positive("Record", () -> {
                try {
                    long amount = Store.parseAmount(value(payment));
                    if (amount > l.left()) { payment.setError("Exceeds remaining balance"); throw new IllegalArgumentException("Payment exceeds remaining amount"); }
                    long remaining = l.left() - amount;
                    String nextDate = remaining == 0 ? null : value(due);
                    if (nextDate != null && LocalDate.parse(nextDate).isBefore(today())) throw new IllegalArgumentException("Choose today or a future due date");
                    db.pay(key, l.id, amount, nextDate);
                    ref[0].dismiss();
                    render();
                    showRepaymentConfirmation(l, amount, remaining, nextDate);
                } catch (IllegalArgumentException ex) { note(ex.getMessage()); }
            }, false).show();
    }

    void showRepaymentConfirmation(Store.Loan l, long amount, long remaining, String nextDate) {
        String confirmation = "Hi " + l.name + ", " + money(amount) + " vachindi, chala thank you. "
            + (remaining == 0 ? "Mothham balance clear ayindi!" : "Inka " + money(remaining) + " pending undi, kotta due date " + date(nextDate) + ".");
        LinearLayout box = col();
        copy(box, confirmation);
        if (remaining > 0) {
            gap(box, 8);
            meta(box, "Mundu QR pampite, ippudu " + money(remaining) + " ki kotta QR pampandi.");
        }
        GlassSheet done = sheetDialog("Repayment recorded", box).positive("Done", () -> {}, true);
        if (!l.wa.isEmpty() || !l.phone.isEmpty()) {
            String target = l.wa.isEmpty() ? l.phone : l.wa;
            String ch = l.wa.isEmpty() ? "SMS" : "WhatsApp";
            actionAccent(box, "Send " + ch + " confirmation", R.drawable.ic_message, () -> openMessageDraft(ch, target, confirmation));
        }
        if (remaining > 0) {
            Store.Loan refreshed = db.findLoan(l.id);
            if (refreshed != null) actionIcon(box, "Updated repayment QR", R.drawable.ic_qr, false, () -> { done.dismiss(); repaymentQrDialog(refreshed); });
        }
        done.show();
    }

    boolean openMessageDraft(String channel, String receiver, String text) {
        if (receiver == null || !receiver.startsWith("+") || receiver.length() < 8) {
            note("Invalid phone number"); return false;
        }
        Intent external;
        if ("SMS".equals(channel)) {
            external = new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", receiver, null)).putExtra("sms_body", text);
        } else {
            Uri link = new Uri.Builder().scheme("https").authority("wa.me").appendPath(receiver.substring(1)).appendQueryParameter("text", text).build();
            external = new Intent(Intent.ACTION_VIEW, link);
        }
        try { startActivity(external); return true; }
        catch (ActivityNotFoundException | SecurityException ex) { note("No app found to open " + channel); return false; }
    }

    // ---- Dynamic Borrower Repayment QR ----
    String lenderVpa() { return CryptoBox.getSecretPref(this, prefs, prefKey("lender_upi_id"), ""); }
    String lenderPayee() { return CryptoBox.getSecretPref(this, prefs, prefKey("lender_upi_name"), ""); }

    void repaymentQrDialog(Store.Loan l) {
        if (l.left() <= 0) { note("Ee loan clear ayindi"); return; }
        String vpa = lenderVpa(), payee = lenderPayee();
        if (vpa.isEmpty() || payee.isEmpty()) {
            LinearLayout cb = col();
            copy(cb, "Settings lo mee UPI ID & payee name add cheyandi");
            sheetDialog("Set up UPI ID", cb)
                .negative("Cancel")
                .positive("Open Settings", () -> { tab = "Settings"; render(); }, true).show();
            return;
        }
        try {
            String noteText = l.note.isEmpty() ? "Duewell repayment" : l.note;
            String uri = UpiQr.buildUri(vpa, payee, l.left(), noteText);
            String amountText = money(l.left());
            String genDate = today().format(FRIENDLY);
            Bitmap cardBmp = QrShare.renderCard(uri, payee, vpa, amountText, UpiQr.sanitizeNote(noteText), genDate);

            LinearLayout box = col();
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(cardBmp);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setContentDescription("Dynamic UPI repayment QR for " + amountText + " to " + payee);
            box.addView(iv, new LinearLayout.LayoutParams(-1, dp(330)));
            gap(box, 10);
            box.addView(label(payee + " · " + vpa, 13, ink, true));
            meta(box, "Balance as of " + genDate + " · " + amountText);

            String shareText = "Namaskaram " + l.name + " garu, " + amountText + " repayment kosam ee UPI QR (" + genDate
                + " naati balance) pampistunnanu. Payee: " + payee + " (" + vpa + "). Thank you.";
            GlassSheet dlg = sheetDialog("Repayment QR · " + amountText, box).negative("Close");
            actionAccent(box, "Share QR to WhatsApp", R.drawable.ic_qr, () -> shareQrCard(cardBmp, shareText));
            action(box, "Copy UPI link", false, () -> {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("Duewell UPI link", uri));
                note("UPI link copied");
            });
            dlg.show();
        } catch (IllegalArgumentException ex) { note(ex.getMessage()); }
    }

    void shareQrCard(Bitmap bmp, String shareText) {
        try {
            Uri uri = QrShare.writeCachePng(this, bmp);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("image/png");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_TEXT, shareText);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Share repayment QR"));
        } catch (IOException | ActivityNotFoundException | SecurityException ex) {
            note("Could not open share sheet");
        }
    }

    // ---- Voice Reminder (Tenglish TTS preview + free SIM dialer) ----
    boolean voiceIncludeAmount() { return prefs.getBoolean(prefKey("voice_include_amount"), true); }

    void speakPreview(String text) {
        Runnable speak = () -> {
            try {
                int avail = tts.setLanguage(Locale.forLanguageTag("te-IN"));
                if (avail == TextToSpeech.LANG_MISSING_DATA || avail == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.forLanguageTag("en-IN"));
                }
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "duewell-preview");
                note("Telugu script play avuthundi");
            } catch (RuntimeException ex) {
                note("Audio preview unavailable");
            }
        };
        if (tts != null && ttsReady) { speak.run(); return; }
        tts = new TextToSpeech(this, status -> {
            ttsReady = (status == TextToSpeech.SUCCESS);
            runOnUiThread(() -> {
                if (ttsReady && !isFinishing() && !isDestroyed()) speak.run();
                else note("No TTS engine ready");
            });
        });
    }

    void voiceReminderDialog(Store.Loan l, GlassSheet parentQueue) {
        String phone = l.phone;
        boolean globalPaused = prefs.getBoolean(prefKey("paused"), false);
        boolean calledToday = !phone.isEmpty() && db.opened(today().toString(), "Voice", phone);
        boolean allBlocked = phone.isEmpty() || db.blocked(phone);
        boolean vBlocked = phone.isEmpty() || db.voiceBlocked(phone);
        VoiceReminder.Eligibility gate = VoiceReminder.check(
            l.left(), l.due, today(), l.voiceConsent, l.paused, globalPaused, quiet(), allBlocked, vBlocked, calledToday, phone);
        String script = VoiceReminder.script("te", voiceIncludeAmount(), l.name, money(l.left()));

        LinearLayout box = col();
        if (!gate.allowed) {
            box.addView(label(gate.reason, 13, warning, true));
            gap(box, 8);
        }
        LinearLayout scriptCard = col();
        pad(scriptCard, 12, 12);
        scriptCard.setBackground(outline(surfaceAlt, edge, 12));
        scriptCard.addView(label("Call script (Telugu)", 12, accent, true));
        gap(scriptCard, 4);
        scriptCard.addView(label(script, 14, ink, false));
        box.addView(scriptCard);
        actionIcon(box, "Preview script on my phone (optional)", R.drawable.ic_activity, false, () -> speakPreview(script));

        GlassSheet dlg = sheetDialog("Voice call · " + l.name, box).negative("Close");
        if (!demo && !Config.URL.isEmpty() && gate.allowed) {
            actionAccent(box, "Auto-call from server", R.drawable.ic_phone, () -> {
                String callId = UUID.randomUUID().toString();
                if (!db.reserve(callId, l.id, today().toString(), "Voice", phone, 100)) {
                    note("Ee roju daily cap ayipoindi"); return;
                }
                JSONObject payload = new JSONObject();
                try {
                    payload.put("phone", phone)
                        .put("loanId", l.id)
                        .put("consent", true)
                        .put("language", "te")
                        .put("includeAmount", voiceIncludeAmount())
                        .put("name", l.name)
                        .put("amount", money(l.left()))
                        .put("clientDay", today().toString());
                } catch (JSONException ex) { db.release(callId); note("Could not build request"); return; }
                note("Placing server call to " + l.name + "...");
                api("/voice/remind", payload, res -> {
                    String status = res.optString("status", "Queued");
                    String sid = res.optString("sid", "");
                    String modeStr = res.optString("mode", "server");
                    db.logVoice(callId, today().toString(), phone, l.id, modeStr, status, sid, script);
                    dlg.dismiss();
                    if (parentQueue != null && parentQueue.isShowing()) parentQueue.dismiss();
                    note("Server call " + status + (sid.isEmpty() ? "" : " · " + sid));
                }, err -> {
                    db.release(callId);
                    note(err);
                });
            });
        }
        if (!phone.isEmpty() && !allBlocked && !vBlocked) {
            actionIcon(box, "Open phone dialer (manual)", R.drawable.ic_phone, false, () -> {
                String id = UUID.randomUUID().toString();
                if (!db.reserve(id, l.id, today().toString(), "Voice", phone, 100)) {
                    note("Ee roju daily cap ayipoindi"); return;
                }
                Intent dial = new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null));
                try {
                    startActivity(dial);
                    db.logVoice(id, today().toString(), phone, l.id, "dialer", "Dialed", "", script);
                    dlg.dismiss(); if (parentQueue != null && parentQueue.isShowing()) parentQueue.dismiss();
                    render();
                } catch (ActivityNotFoundException | SecurityException ex) {
                    db.release(id);
                    note("No dialer app available");
                }
            });
        }
        dlg.show();
    }

    String prefKey(String id) { return (demo ? "demo" : profile.optString("sub")) + ":" + id; }
    String template(int slot) {
        ensureTenglishTemplates();
        return prefs.getString(prefKey("template" + slot), TEMPLATES[slot]);
    }
    String message(int slot, Store.Loan l) {
        Map<String, String> data = new HashMap<>();
        data.put("{name}", l.name); data.put("{amount}", money(l.left())); data.put("{date}", date(l.due));
        java.util.regex.Matcher keys = java.util.regex.Pattern.compile("\\{(?:name|amount|date)\\}").matcher(template(slot));
        StringBuffer rendered = new StringBuffer();
        while (keys.find()) keys.appendReplacement(rendered, java.util.regex.Matcher.quoteReplacement(data.get(keys.group())));
        keys.appendTail(rendered);
        String b = rendered.toString().trim();
        String sep = (b.endsWith(".") || b.endsWith("?") || b.endsWith("!")) ? " " : ". ";
        return b + sep + "Vaddu ante STOP ani reply ivvandi.";
    }

    void templates() {
        ensureTenglishTemplates();
        LinearLayout box = col();
        meta(box, "Telugu (English letters) · Placeholders: {name}, {amount}, {date}");
        EditText[] fields = new EditText[TEMPLATES.length];
        for (int i = 0; i < fields.length; i++) {
            fields[i] = field(box, (i < 5 ? "Before due " + (i + 1) : "Overdue " + (i - 4)), template(i), TEXT);
            fields[i].setSingleLine(false); fields[i].setMinLines(2);
        }
        action(box, "Reset Telugu defaults", false, () -> {
            for (int i = 0; i < fields.length; i++) fields[i].setText(TEMPLATES[i]);
        });
        GlassSheet[] ref = new GlassSheet[1];
        ref[0] = sheetDialog("Message templates", box)
            .negative("Cancel")
            .positive("Save", () -> {
                SharedPreferences.Editor writer = prefs.edit();
                for (int i = 0; i < fields.length; i++) {
                    String wording = value(fields[i]);
                    if (wording.length() > 440 || !wording.contains("{name}") || !wording.contains("{amount}") || !wording.contains("{date}")) {
                        fields[i].setError("Include all three placeholders (max 440 chars)"); return;
                    }
                    writer.putString(prefKey("template" + i), wording);
                }
                writer.putInt(prefKey("template_ver"), TEMPLATE_VERSION).apply();
                ref[0].dismiss(); note("Templates saved");
            }, false).show();
    }

    void voiceClipsDialog() {
        LinearLayout box = col();
        meta(box, "4 custom clips (max 30s each). Android live WhatsApp call lo audio inject cheyanivvadu — WhatsApp chat voice note ga share avuthundi.");
        GlassSheet[] ref = new GlassSheet[1];
        boolean[] reopening = {false};
        Runnable reopen = () -> {
            reopening[0] = true;
            if (ref[0] != null) ref[0].dismiss();
            voiceClipsDialog();
        };
        for (int s = 1; s <= VoiceClips.SLOTS; s++) {
            final int slot = s;
            boolean hasClip = VoiceClips.exists(this, slot);
            boolean recording = voiceClips.recordingSlot() == slot;
            String clipName = VoiceClips.label(prefs, prefKey(""), slot);
            gap(box, 10);
            LinearLayout c = col();
            pad(c, 12, 12);
            c.setBackground(outline(surfaceAlt, edge, 14));
            LinearLayout top = row();
            spread(top, label(slot + ". " + clipName, 14, ink, true));
            top.addView(tag(recording ? "Recording" : (hasClip ? "Saved" : "Empty"),
                recording ? warning : (hasClip ? accent : muted), bg), new LinearLayout.LayoutParams(-2, -2));
            c.addView(top);
            gap(c, 8);
            LinearLayout btnRow = row();
            TextView recBtn = button(recording ? "Stop" : (hasClip ? "Re-record" : "Record"), recording, () -> {
                if (voiceClips.recordingSlot() == slot) {
                    voiceClips.stopRecording(); reopen.run(); return;
                }
                Runnable start = () -> {
                    try {
                        voiceClips.startRecording(this, slot, () -> runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed() && ref[0] != null && ref[0].isShowing()) reopen.run();
                            note("Clip " + slot + " reached 30s limit & saved.");
                        }));
                        reopen.run();
                        note("Recording clip " + slot);
                    }
                    catch (IOException ex) { note("Could not start microphone"); }
                };
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    micPermGranted = start;
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 23);
                } else start.run();
            });
            LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1f); lp1.setMargins(0, 0, dp(4), 0);
            btnRow.addView(recBtn, lp1);
            if (hasClip && !recording) {
                TextView playBtn = button("Play", false, () -> {
                    try { voiceClips.play(this, slot, null); note("Playing clip " + slot); }
                    catch (IOException ex) { note("Could not play clip"); }
                });
                LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1f); lp2.setMargins(dp(4), 0, 0, 0);
                btnRow.addView(playBtn, lp2);
            }
            c.addView(btnRow);
            if (hasClip && !recording) {
                LinearLayout row2 = row();
                gap(c, 6);
                TextView shareBtn = button("Share WhatsApp", false, () -> {
                    try { VoiceClips.shareToWhatsApp(this, slot, clipName); }
                    catch (ActivityNotFoundException | SecurityException ex) { note("No app available"); }
                });
                TextView delBtn = button("Delete", false, () -> { voiceClips.delete(this, slot); reopen.run(); });
                LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0, -2, 1f); s1.setMargins(0, 0, dp(4), 0);
                LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0, -2, 1f); s2.setMargins(dp(4), 0, 0, 0);
                row2.addView(shareBtn, s1);
                row2.addView(delBtn, s2);
                c.addView(row2);
            }
            action(c, "Rename label", false, () -> {
                LinearLayout nb = col();
                EditText nameField = field(nb, "Clip label", clipName, TEXT);
                sheetDialog("Rename clip " + slot, nb).negative("Cancel")
                    .positive("Save", () -> { VoiceClips.setLabel(prefs, prefKey(""), slot, value(nameField)); reopen.run(); }, true).show();
            });
            box.addView(c);
        }
        ref[0] = sheetDialog("Voice clips (4 slots)", box).negative("Close").show();
        ref[0].dlg.setOnDismissListener(d -> { if (!reopening[0]) voiceClips.release(); });
    }

    void pickClipToShare(Store.Loan l) {
        LinearLayout box = col();
        meta(box, l.name + " ki WhatsApp lo share cheyataniki clip select cheyandi");
        GlassSheet[] ref = new GlassSheet[1];
        for (int s = 1; s <= VoiceClips.SLOTS; s++) {
            if (!VoiceClips.exists(this, s)) continue;
            final int slot = s;
            String clipName = VoiceClips.label(prefs, prefKey(""), slot);
            actionIcon(box, clipName, R.drawable.ic_phone, false, () -> {
                if (ref[0] != null) ref[0].dismiss();
                String caption = "Namaskaram " + l.name + " garu, " + money(l.left()) + " repayment reminder (due " + date(l.due) + ").";
                try { VoiceClips.shareToWhatsApp(this, slot, caption); }
                catch (ActivityNotFoundException | SecurityException ex) { note("No app available"); }
            });
        }
        ref[0] = sheetDialog("Share voice clip", box).negative("Close").show();
    }

    // ---- Persistent Export Recovery ----
    private File pendingExportFile() { return new File(getCacheDir(), EXPORT_TEMP); }

    @Override protected void onActivityResult(int code, int result, Intent payload) {
        super.onActivityResult(code, result, payload);
        if (code != 61) return;
        File temp = pendingExportFile();
        String savedScope = prefs.getString("pending_export_scope", "");
        try {
            if (result != RESULT_OK || payload == null || payload.getData() == null || !temp.isFile() || !prefKey("export").equals(savedScope)) return;
            byte[] bytes = readFileBytes(temp);
            try (OutputStream stream = getContentResolver().openOutputStream(payload.getData(), "wt")) {
                if (stream == null) throw new IOException();
                stream.write(bytes);
                note("Ledger exported");
            }
        } catch (IOException | RuntimeException ex) {
            note("Export could not be written");
        } finally {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            prefs.edit().remove("pending_export_scope").apply();
        }
    }

    private static byte[] readFileBytes(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096]; int n;
            while ((n = fis.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    void export() {
        try {
            JSONArray loans = new JSONArray();
            for (Store.Loan l : db.loans()) {
                JSONObject o = new JSONObject();
                o.put("id", l.id).put("name", l.name).put("phone", l.phone).put("whatsapp", l.wa).put("description", l.note)
                    .put("dueDateIST", l.due).put("recordedAt", l.created).put("amountPaise", l.amount).put("remainingPaise", l.left())
                    .put("consent", l.consent).put("voiceConsent", l.voiceConsent).put("paused", l.paused);
                JSONArray payments = new JSONArray();
                for (Store.Check p : db.payments(l.id)) {
                    JSONObject po = new JSONObject().put("amountPaise", p.amount).put("recordedAt", p.at);
                    if (!p.externalRef.isEmpty()) po.put("externalRef", p.externalRef);
                    payments.put(po);
                }
                loans.put(o.put("payments", payments));
            }
            String json = new JSONObject().put("schemaVersion", 3).put("currency", "INR").put("loans", loans).toString(2);
            try (FileOutputStream fos = new FileOutputStream(pendingExportFile())) {
                fos.write(json.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
            prefs.edit().putString("pending_export_scope", prefKey("export")).apply();
            Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, "duewell-" + today() + ".json");
            startActivityForResult(picker, 61);
        } catch (JSONException | IOException | ActivityNotFoundException ex) {
            //noinspection ResultOfMethodCallIgnored
            pendingExportFile().delete();
            prefs.edit().remove("pending_export_scope").apply();
            note("Export unavailable");
        }
    }

    @Override public void onDestroy() {
        voiceClips.release();
        if (tts != null) { try { tts.stop(); tts.shutdown(); } catch (RuntimeException ignored) {} tts = null; ttsReady = false; }
        super.onDestroy();
    }
}
