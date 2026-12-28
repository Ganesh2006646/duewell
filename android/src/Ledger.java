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
    static final String[] TEMPLATES = {
        "Hi {name}, a quick reminder that {amount} is due on {date}. Thanks",
        "Hi {name}, checking in ahead of {date}. The remaining amount is {amount}. Thank you",
        "Hi {name}, just a heads-up that the {amount} repayment is due on {date}",
        "Hi {name}, a friendly note before {date}: your remaining repayment is {amount}",
        "Hi {name}, just sharing a reminder for {date}. The amount due is {amount}",
        "Hi {name}, {amount} remains outstanding after {date}. Please let me know when you can repay",
        "Hi {name}, I’m following up on the {amount} that was due on {date}. Can you confirm a repayment date?",
        "Hi {name}, the outstanding amount is {amount}, due on {date}. Please send an update when you can",
        "Hi {name}, the {date} due date has passed and {amount} remains due. Please confirm your plan",
        "Hi {name}, I’m checking on the {amount} repayment due on {date}. Could you share when you expect to pay?",
        "Hi {name}, my record shows {amount} outstanding since {date}. Please confirm the next step",
        "Hi {name}, following up after {date}. Could you let me know when you’ll be able to repay {amount}?",
        "Hi {name}, {amount} is still due from {date}. Please let me know a date that works for repayment",
        "Hi {name}, please update me on the {amount} repayment originally due on {date}. Thanks",
        "Hi {name}, I’m checking the overdue {amount} from {date}. Please reply with your expected repayment date"
    };
    Runnable contactsGranted;
    Runnable notifPermGranted;
    Runnable micPermGranted;
    final VoiceClips voiceClips = new VoiceClips();
    TextToSpeech tts;
    boolean ttsReady;

    static LocalDate today() { return LocalDate.now(INDIA); }
    static String date(String date) { return LocalDate.parse(date).format(FRIENDLY); }
    static String time(String iso) { return Instant.parse(iso).atZone(INDIA).format(STAMP) + " IST"; }
    boolean quiet() {
        int hour = LocalTime.now(INDIA).getHour();
        return hour < 9 || hour >= 20;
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
                    if (l.consent && l.phone.isEmpty() && l.wa.isEmpty()) { phone.setError("Phone needed for reminders"); throw new IllegalArgumentException("Add a phone number for reminders"); }
                    if (l.voiceConsent && l.phone.isEmpty()) { phone.setError("Phone needed for voice"); throw new IllegalArgumentException("Add a phone number for voice reminders"); }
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
                            note("Could not save. Review the loan and try again");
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
        header.addView(iconBox(icRes, 36, 16, iconTint, surfaceAlt));
        hgap(header, 12);

        LinearLayout mid = col();
        mid.addView(label(l.name, 15, ink, true));
        gap(mid, 2);
        mid.addView(label(st + " · " + date(l.due), 12, isOverdue ? warning : muted, false));
        spread(header, mid);

        LinearLayout right = col();
        right.setGravity(Gravity.END);
        right.addView(monoLabel(money(l.left()), 15, isOverdue ? warning : ink, true), new LinearLayout.LayoutParams(-2, -2));
        if (l.left() > 0 && l.voiceConsent && !l.paused) {
            gap(right, 4);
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

    /** Builds the right rotated reminder message for a loan right now (instant manual send). */
    String draftMessageFor(Store.Loan l, String channel, String receiver) {
        long days = ChronoUnit.DAYS.between(today(), LocalDate.parse(l.due));
        if (days == 0) {
            return "Hi " + l.name + ", just a friendly reminder that " + money(l.left()) + " is due today (" + date(l.due) + "). Thanks.";
        }
        if (days > 1) {
            return "Hi " + l.name + ", a quick note about " + money(l.left()) + " due on " + date(l.due) + ". Thank you.";
        }
        boolean overdue = days < 0;
        int min = overdue ? 5 : 0, range = overdue ? 10 : 5;
        int prev = db.priorSlot(channel, receiver);
        int slot = prev < min || prev >= min + range ? min : min + (prev - min + 1) % range;
        return message(slot, l);
    }

    /** Instant WhatsApp/SMS reminder sheet directly reachable from ANY open loan (including standalone demo!). */
    void instantMessageSheet(Store.Loan l, String channel) {
        String receiver = "SMS".equals(channel) ? l.phone : (l.wa.isEmpty() ? l.phone : l.wa);
        if (receiver == null || receiver.isEmpty()) {
            note("Add a phone number on this loan first");
            return;
        }
        if (db.blocked(receiver)) {
            messageDialog("Contact unsubscribed", l.name + " opted out of reminders. Restore contact reminders first if they asked to resume", "OK").show();
            return;
        }
        String text = draftMessageFor(l, channel, receiver);
        LinearLayout box = col();
        LinearLayout preview = col();
        pad(preview, 12, 12);
        preview.setBackground(outline(surfaceAlt, edge, 10));
        preview.addView(label(text, 14, ink, false));
        box.addView(preview);
        gap(box, 8);
        StringBuilder notes = new StringBuilder("To: " + receiver);
        if (quiet()) notes.append(" · Quiet hours (20:00–09:00 IST)");
        if (!l.consent) notes.append(" · Reminder consent off");
        if (db.opened(today().toString(), channel, receiver)) notes.append(" · Already sent today");
        meta(box, notes.toString());

        GlassSheet dlg = sheetDialog(channel + " reminder", box).negative("Cancel");
        actionAccent(box, "Open in " + channel, R.drawable.ic_message, () -> {
            String handoffId = UUID.randomUUID().toString();
            int slot = ChronoUnit.DAYS.between(today(), LocalDate.parse(l.due)) < 0 ? 5 : 0;
            db.reserve(handoffId, l.id, today().toString(), channel, receiver, slot);
            if (!openMessageDraft(channel, receiver, text)) {
                db.release(handoffId);
            } else {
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

    void detail(Store.Loan l) {
        LinearLayout box = col();
        String st = status(l);
        boolean isOverdue = "Overdue".equals(st);

        LinearLayout top = row();
        spread(top, monoLabel(money(l.left()), 28, isOverdue ? warning : ink, true));
        top.addView(tag(st, isOverdue ? warning : secondary, surfaceAlt), new LinearLayout.LayoutParams(-2, -2));
        box.addView(top);
        gap(box, 4);
        meta(box, "Due " + date(l.due) + " · Original " + money(l.amount) + " · Paid " + money(l.paid));
        if (!l.note.isEmpty()) { gap(box, 8); copy(box, l.note); }
        gap(box, 4);
        meta(box, "Added " + time(l.created));

        if (!l.phone.isEmpty() || !l.wa.isEmpty()) {
            gap(box, 8);
            boolean anyBlocked = (!l.wa.isEmpty() && db.blocked(l.wa)) || (!l.phone.isEmpty() && db.blocked(l.phone));
            if (anyBlocked) {
                box.addView(label("Unsubscribed across all loans", 12, warning, true));
            } else {
                String opts = (l.consent ? "Reminders on" : "Reminders off")
                    + " · " + (l.voiceConsent ? "Voice on" : "Voice off")
                    + (l.paused ? " · Paused" : "");
                meta(box, opts);
            }
        }

        // Instant messaging buttons RIGHT at the top for open loans!
        if (l.left() > 0) {
            gap(box, 16);
            box.addView(label("Send reminder now", 12, muted, true));
            gap(box, 8);
            boolean hasPhone = !l.wa.isEmpty() || !l.phone.isEmpty();
            if (hasPhone) {
                actionAccent(box, "Send WhatsApp", R.drawable.ic_message, () -> {
                    dlgSafeDismiss(currentDetail[0]);
                    instantMessageSheet(l, "WhatsApp");
                });
                LinearLayout secondaryRow = row();
                TextView smsBtn = buttonWithIcon("Send SMS", R.drawable.ic_bell, false, () -> {
                    dlgSafeDismiss(currentDetail[0]);
                    instantMessageSheet(l, "SMS");
                });
                TextView qrBtn = buttonWithIcon("Repayment QR", R.drawable.ic_qr, false, () -> {
                    dlgSafeDismiss(currentDetail[0]);
                    repaymentQrDialog(l);
                });
                LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1f);
                lp1.setMargins(0, 0, dp(4), 0);
                LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1f);
                lp2.setMargins(dp(4), 0, 0, 0);
                secondaryRow.addView(smsBtn, lp1);
                secondaryRow.addView(qrBtn, lp2);
                gap(box, 8);
                box.addView(secondaryRow);
            } else {
                actionIcon(box, "Repayment QR", R.drawable.ic_qr, false, () -> {
                    dlgSafeDismiss(currentDetail[0]);
                    repaymentQrDialog(l);
                });
                meta(box, "Add a phone number via Edit loan to message on WhatsApp or SMS");
            }
            if (isOverdue && !l.phone.isEmpty()) {
                actionIcon(box, "Voice reminder", R.drawable.ic_phone, false, () -> {
                    dlgSafeDismiss(currentDetail[0]);
                    voiceReminderDialog(l, null);
                });
            }
            if (VoiceClips.savedCount(this) > 0) {
                actionIcon(box, "Share voice clip to WhatsApp", R.drawable.ic_phone, false, () -> {
                    dlgSafeDismiss(currentDetail[0]);
                    pickClipToShare(l);
                });
            }
            gap(box, 8);
            divider(box);
            gap(box, 4);
            actionIcon(box, "Record repayment", R.drawable.ic_check, true, () -> {
                dlgSafeDismiss(currentDetail[0]);
                repay(l);
            });
        }

        action(box, "Edit loan", false, () -> {
            dlgSafeDismiss(currentDetail[0]);
            edit(l);
        });

        List<Store.Check> payments = db.payments(l.id);
        if (!payments.isEmpty()) {
            gap(box, 16);
            box.addView(label("Repayments", 12, muted, true));
            for (Store.Check p : payments) {
                gap(box, 8);
                LinearLayout rowBox = col();
                pad(rowBox, 12, 10);
                rowBox.setBackground(outline(surfaceAlt, edge, 10));
                rowBox.addView(monoLabel(money(p.amount), 14, ink, true));
                meta(rowBox, time(p.at) + (p.externalRef.isEmpty() ? "" : " · Ref " + p.externalRef));
                box.addView(rowBox);
            }
        }

        // Quiet opt-out controls
        if (!l.phone.isEmpty() || !l.wa.isEmpty()) {
            gap(box, 12);
            divider(box);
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
            boolean blocked = (!l.phone.isEmpty() && db.blocked(l.phone)) || (!l.wa.isEmpty() && db.blocked(l.wa));
            if (!blocked) {
                action(box, "Unsubscribe contact", false, () -> {
                    LinearLayout cb = col();
                    copy(cb, "Stops reminders to this contact across all loans");
                    sheetDialog("Unsubscribe " + l.name + "?", cb)
                        .negative("Cancel")
                        .positive("Unsubscribe", () -> {
                            db.unsubscribe(l.phone); db.unsubscribe(l.wa); dlgSafeDismiss(currentDetail[0]); render(); note("Contact unsubscribed");
                        }, true).show();
                });
            } else {
                action(box, "Restore contact reminders", false, () -> {
                    LinearLayout cb = col();
                    copy(cb, "Only restore if the contact asked to receive reminders again");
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

    private final GlassSheet[] currentDetail = new GlassSheet[1];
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
        String confirmation = "Hi " + l.name + ", I received " + money(amount) + ". "
            + (remaining == 0 ? "The loan is settled. Thank you" : money(remaining) + " remains, due on " + date(nextDate) + ". Thank you");
        LinearLayout box = col();
        copy(box, confirmation);
        if (remaining > 0) {
            gap(box, 8);
            meta(box, "Generate a fresh QR for " + money(remaining) + " if you previously shared one");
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

    // ---- Dynamic Borrower Repayment QR (Keystore-encrypted UPI ID) ----
    String lenderVpa() { return CryptoBox.getSecretPref(this, prefs, prefKey("lender_upi_id"), ""); }
    String lenderPayee() { return CryptoBox.getSecretPref(this, prefs, prefKey("lender_upi_name"), ""); }

    void repaymentQrDialog(Store.Loan l) {
        if (l.left() <= 0) { note("This loan is already settled"); return; }
        String vpa = lenderVpa(), payee = lenderPayee();
        if (vpa.isEmpty() || payee.isEmpty()) {
            LinearLayout cb = col();
            copy(cb, "Add your UPI ID and payee name in Settings to generate loan-specific QR codes");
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
            iv.setBackground(shape(0xffffffff, 12));
            iv.setContentDescription("Dynamic UPI repayment QR for " + amountText + " to " + payee);
            box.addView(iv, new LinearLayout.LayoutParams(-1, dp(280)));
            gap(box, 12);
            box.addView(label(payee + " · " + vpa, 13, ink, true));
            meta(box, "Balance as of " + genDate + " · " + amountText);
            gap(box, 4);
            meta(box, "Some UPI apps allow payers to edit the amount; old images cannot be recalled");

            String shareText = "Hi " + l.name + ", here is the UPI QR for " + amountText + " as of " + genDate
                + " (pay to " + payee + " / " + vpa + "). Please verify payee and amount before paying";
            GlassSheet dlg = sheetDialog("Repayment QR · " + amountText, box).negative("Close");
            actionAccent(box, "Share QR image", R.drawable.ic_qr, () -> shareQrCard(cardBmp, shareText));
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

    // ---- One-Way Voice Reminder ----
    String voiceLang() { return prefs.getString(prefKey("voice_lang"), "en"); }
    boolean voiceIncludeAmount() { return prefs.getBoolean(prefKey("voice_include_amount"), false); }

    void speakPreview(String text, String langCode) {
        Runnable speak = () -> {
            try {
                Locale loc = "hi".equalsIgnoreCase(langCode) ? Locale.forLanguageTag("hi-IN") : Locale.forLanguageTag("en-IN");
                int avail = tts.setLanguage(loc);
                if (avail == TextToSpeech.LANG_MISSING_DATA || avail == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.setLanguage(Locale.ENGLISH);
                }
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "duewell-preview");
                note("Playing audio preview");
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
        String lang = voiceLang();
        boolean includeAmt = voiceIncludeAmount();
        String script = VoiceReminder.script(lang, includeAmt, l.name, money(l.left()));

        LinearLayout box = col();
        if (!gate.allowed) {
            box.addView(label(gate.reason, 13, warning, true));
            gap(box, 8);
        }
        LinearLayout scriptCard = col();
        pad(scriptCard, 12, 12);
        scriptCard.setBackground(outline(surfaceAlt, edge, 10));
        scriptCard.addView(label("Script (" + ("hi".equals(lang) ? "Hindi" : "English") + ")", 12, muted, true));
        gap(scriptCard, 4);
        scriptCard.addView(label(script, 14, ink, false));
        box.addView(scriptCard);
        actionIcon(box, "Preview audio", R.drawable.ic_phone, false, () -> speakPreview(script, lang));

        GlassSheet dlg = sheetDialog("Voice reminder · " + l.name, box).negative("Close");
        if (!phone.isEmpty() && !allBlocked && !vBlocked) {
            actionAccent(box, "Open dialer", R.drawable.ic_phone, () -> {
                String id = UUID.randomUUID().toString();
                if (!db.reserve(id, l.id, today().toString(), "Voice", phone, 100)) {
                    note("Daily cap reached (1 call/day)"); return;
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
    String template(int slot) { return prefs.getString(prefKey("template" + slot), TEMPLATES[slot]); }
    String message(int slot, Store.Loan l) {
        Map<String, String> data = new HashMap<>();
        data.put("{name}", l.name); data.put("{amount}", money(l.left())); data.put("{date}", date(l.due));
        java.util.regex.Matcher keys = java.util.regex.Pattern.compile("\\{(?:name|amount|date)\\}").matcher(template(slot));
        StringBuffer rendered = new StringBuffer();
        while (keys.find()) keys.appendReplacement(rendered, java.util.regex.Matcher.quoteReplacement(data.get(keys.group())));
        keys.appendTail(rendered);
        String body = rendered.toString().trim();
        String sep = (body.endsWith(".") || body.endsWith("?") || body.endsWith("!")) ? " " : ". ";
        return body + sep + "Reply STOP to opt out.";
    }

    void templates() {
        LinearLayout box = col();
        meta(box, "Placeholders: {name}, {amount}, {date}");
        EditText[] fields = new EditText[TEMPLATES.length];
        for (int i = 0; i < fields.length; i++) {
            fields[i] = field(box, (i < 5 ? "Before due " + (i + 1) : "Overdue " + (i - 4)), template(i), TEXT);
            fields[i].setSingleLine(false); fields[i].setMinLines(2);
        }
        action(box, "Reset defaults", false, () -> {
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
                writer.apply(); ref[0].dismiss(); note("Templates saved");
            }, false).show();
    }

    // ---- Persistent Export Recovery ----
    private File pendingExportFile() { return new File(getCacheDir(), EXPORT_TEMP); }

    @Override protected void onActivityResult(int code, int result, Intent payload) {
        super.onActivityResult(code, result, payload);
        if (code != 61) return;
        File temp = pendingExportFile();
        String savedScope = prefs.getString("pending_export_scope", "");
        try {
            if (result != RESULT_OK || payload == null || payload.getData() == null || !temp.isFile() || !prefKey("export").equals(savedScope)) {
                return;
            }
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
        } catch (JSONException | IOException | ActivityNotFoundException ex) { note("Export unavailable"); }
    }

    void voiceClipsDialog() {
        LinearLayout box = col();
        meta(box, "Record up to 4 clips (max 30s each). Android blocks injecting audio into live WhatsApp calls, so clips share directly as WhatsApp voice attachments");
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
            c.setBackground(outline(surfaceAlt, edge, 12));
            LinearLayout top = row();
            spread(top, label(slot + ". " + clipName, 14, ink, true));
            top.addView(tag(recording ? "Recording" : (hasClip ? "Saved" : "Empty"),
                recording ? warning : (hasClip ? accent : muted), panel), new LinearLayout.LayoutParams(-2, -2));
            c.addView(top);
            gap(c, 8);
            LinearLayout btnRow = row();
            TextView recBtn = button(recording ? "Stop" : (hasClip ? "Re-record" : "Record"), recording, () -> {
                if (voiceClips.recordingSlot() == slot) {
                    voiceClips.stopRecording();
                    reopen.run();
                    return;
                }
                Runnable start = () -> {
                    try {
                        voiceClips.startRecording(this, slot);
                        reopen.run();
                        note("Recording clip " + slot + " (max 30s)");
                    } catch (IOException ex) {
                        note("Could not start microphone");
                    }
                };
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    micPermGranted = start;
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 23);
                } else {
                    start.run();
                }
            });
            LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1f);
            lp1.setMargins(0, 0, dp(4), 0);
            btnRow.addView(recBtn, lp1);
            if (hasClip && !recording) {
                TextView playBtn = button("Play", false, () -> {
                    try { voiceClips.play(this, slot, null); note("Playing clip " + slot); }
                    catch (IOException ex) { note("Could not play clip"); }
                });
                LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, -2, 1f);
                lp2.setMargins(dp(4), 0, 0, 0);
                btnRow.addView(playBtn, lp2);
            }
            c.addView(btnRow);
            if (hasClip && !recording) {
                LinearLayout row2 = row();
                gap(c, 6);
                TextView shareBtn = button("Share WhatsApp", false, () -> {
                    try { VoiceClips.shareToWhatsApp(this, slot, clipName); }
                    catch (ActivityNotFoundException | SecurityException ex) { note("No app available to share audio"); }
                });
                TextView delBtn = button("Delete", false, () -> {
                    voiceClips.delete(this, slot);
                    reopen.run();
                });
                LinearLayout.LayoutParams s1 = new LinearLayout.LayoutParams(0, -2, 1f); s1.setMargins(0, 0, dp(4), 0);
                LinearLayout.LayoutParams s2 = new LinearLayout.LayoutParams(0, -2, 1f); s2.setMargins(dp(4), 0, 0, 0);
                row2.addView(shareBtn, s1);
                row2.addView(delBtn, s2);
                c.addView(row2);
            }
            action(c, "Rename label", false, () -> {
                LinearLayout nb = col();
                EditText nameField = field(nb, "Clip label", clipName, TEXT);
                sheetDialog("Rename clip " + slot, nb)
                    .negative("Cancel")
                    .positive("Save", () -> {
                        VoiceClips.setLabel(prefs, prefKey(""), slot, value(nameField));
                        reopen.run();
                    }, true).show();
            });
            box.addView(c);
        }
        ref[0] = sheetDialog("Voice clips (4 slots)", box).negative("Close").show();
        ref[0].dlg.setOnDismissListener(d -> { if (!reopening[0]) voiceClips.release(); });
    }

    void pickClipToShare(Store.Loan l) {
        LinearLayout box = col();
        meta(box, "Select a saved clip to send to WhatsApp for " + l.name);
        GlassSheet[] ref = new GlassSheet[1];
        for (int s = 1; s <= VoiceClips.SLOTS; s++) {
            if (!VoiceClips.exists(this, s)) continue;
            final int slot = s;
            String clipName = VoiceClips.label(prefs, prefKey(""), slot);
            actionIcon(box, clipName, R.drawable.ic_phone, false, () -> {
                if (ref[0] != null) ref[0].dismiss();
                String caption = "Hi " + l.name + ", reminder for " + money(l.left()) + " due " + date(l.due);
                try { VoiceClips.shareToWhatsApp(this, slot, caption); }
                catch (ActivityNotFoundException | SecurityException ex) { note("No app available to share audio"); }
            });
        }
        ref[0] = sheetDialog("Share voice clip", box).negative("Close").show();
    }

    @Override public void onDestroy() {
        voiceClips.release();
        if (tts != null) { try { tts.stop(); tts.shutdown(); } catch (RuntimeException ignored) {} tts = null; ttsReady = false; }
        super.onDestroy();
    }
}
