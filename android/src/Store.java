package app.duewell.ledger;

import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import java.time.*;
import java.util.*;
import java.math.*;

/**
 * Local account-partitioned SQLite store (schema v3).
 * All PII fields (names, phones, WhatsApp numbers, notes, senders, UTRs, scripts)
 * are AES-256-GCM encrypted at rest via Android Keystore (CryptoBox).
 * Lookup/dedup columns use HMAC-SHA256 blind indexes so zero plaintext leaks on disk.
 */
final class Store extends SQLiteOpenHelper {
    static final int DB_VERSION = 3;
    private final CryptoBox crypto;

    static final class Loan {
        String id, name, phone, wa, note, due, created;
        long amount, paid;
        boolean consent, paused, voiceConsent;
        long left() { return amount - paid; }
    }

    static final class Check {
        long amount;
        String at, externalRef;
        Check(long amount, String at) { this(amount, at, ""); }
        Check(long amount, String at, String externalRef) {
            this.amount = amount;
            this.at = at;
            this.externalRef = externalRef == null ? "" : externalRef;
        }
    }

    static final class Suggestion {
        String id, dedupKey, sourcePkg, senderRaw, ref, matchedLoanId, confidence, summary, receivedAt, status, resolvedAt;
        long amountPaise;
        boolean ambiguous;
    }

    static final class VoiceLog {
        String id, day, receiver, loanId, mode, status, providerSid, script, createdAt;
    }

    Store(Context c, String scope) {
        super(c, "ledger-" + scope + ".db", null, DB_VERSION);
        this.crypto = CryptoBox.get(c);
    }

    private String enc(String plain) { return crypto.encrypt(plain == null ? "" : plain); }
    private String dec(String stored) { return stored == null ? "" : crypto.decrypt(stored); }
    private String idx(String plain) { return crypto.blindIndex(plain == null ? "" : plain); }

    @Override public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE loan(id TEXT PRIMARY KEY,name TEXT NOT NULL,phone TEXT NOT NULL,wa TEXT NOT NULL,note TEXT NOT NULL,due TEXT NOT NULL,created TEXT NOT NULL,amount INTEGER NOT NULL CHECK(amount>0),paid INTEGER NOT NULL CHECK(paid>=0 AND paid<=amount),consent INTEGER NOT NULL,paused INTEGER NOT NULL,voice_consent INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE payment(id TEXT PRIMARY KEY,loan TEXT NOT NULL REFERENCES loan(id),amount INTEGER NOT NULL CHECK(amount>0),at TEXT NOT NULL,external_ref TEXT,ref_enc TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS pay_ext_ref ON payment(external_ref) WHERE external_ref IS NOT NULL AND external_ref<>''");
        db.execSQL("CREATE TABLE handoff(id TEXT PRIMARY KEY,day TEXT NOT NULL,channel TEXT NOT NULL,receiver TEXT NOT NULL,loan TEXT NOT NULL REFERENCES loan(id),slot INTEGER NOT NULL)");
        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS once_receiver_day ON handoff(receiver,day,channel)");
        db.execSQL("CREATE TABLE unsubscribe(receiver TEXT PRIMARY KEY)");
        createPhaseTwoTables(db);
    }

    private void createPhaseTwoTables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS payment_suggestion(" +
            "id TEXT PRIMARY KEY," +
            "dedup_key TEXT NOT NULL UNIQUE," +
            "source_pkg TEXT NOT NULL," +
            "sender_raw TEXT NOT NULL," +
            "amount_paise INTEGER NOT NULL CHECK(amount_paise>0)," +
            "ref TEXT NOT NULL," +
            "matched_loan_id TEXT," +
            "confidence TEXT NOT NULL," +
            "ambiguous INTEGER NOT NULL DEFAULT 0," +
            "summary TEXT NOT NULL," +
            "received_at TEXT NOT NULL," +
            "status TEXT NOT NULL DEFAULT 'Pending'," +
            "resolved_at TEXT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS voice_unsubscribe(receiver TEXT PRIMARY KEY)");
        db.execSQL("CREATE TABLE IF NOT EXISTS voice_log(" +
            "id TEXT PRIMARY KEY," +
            "day TEXT NOT NULL," +
            "receiver TEXT NOT NULL," +
            "loan_id TEXT NOT NULL REFERENCES loan(id)," +
            "mode TEXT NOT NULL," +
            "status TEXT NOT NULL," +
            "provider_sid TEXT NOT NULL DEFAULT ''," +
            "script TEXT NOT NULL," +
            "created_at TEXT NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            if (!hasColumn(db, "loan", "voice_consent")) {
                db.execSQL("ALTER TABLE loan ADD COLUMN voice_consent INTEGER NOT NULL DEFAULT 0");
            }
            if (!hasColumn(db, "payment", "external_ref")) {
                db.execSQL("ALTER TABLE payment ADD COLUMN external_ref TEXT");
            }
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS pay_ext_ref ON payment(external_ref) WHERE external_ref IS NOT NULL AND external_ref<>''");
            createPhaseTwoTables(db);
        }
        if (oldVersion < 3) {
            if (!hasColumn(db, "payment", "ref_enc")) {
                db.execSQL("ALTER TABLE payment ADD COLUMN ref_enc TEXT NOT NULL DEFAULT ''");
            }
            migrateEncryptInPlace(db);
        }
    }

    private void migrateEncryptInPlace(SQLiteDatabase db) {
        db.beginTransaction();
        try {
            try (Cursor c = db.rawQuery("SELECT id,name,phone,wa,note FROM loan", null)) {
                while (c.moveToNext()) {
                    String id = c.getString(0);
                    String name = c.getString(1), phone = c.getString(2), wa = c.getString(3), note = c.getString(4);
                    if (crypto.isEncrypted(name) && crypto.isEncrypted(phone)) continue;
                    ContentValues v = new ContentValues();
                    v.put("name", enc(name)); v.put("phone", enc(phone)); v.put("wa", enc(wa)); v.put("note", enc(note));
                    db.update("loan", v, "id=?", new String[]{id});
                }
            }
            try (Cursor c = db.rawQuery("SELECT id,COALESCE(external_ref,''),COALESCE(ref_enc,'') FROM payment", null)) {
                while (c.moveToNext()) {
                    String id = c.getString(0), ext = c.getString(1), refEnc = c.getString(2);
                    if (ext.isEmpty() || ext.startsWith(CryptoBox.IDX_PREFIX)) continue;
                    ContentValues v = new ContentValues();
                    v.put("external_ref", idx(ext.toUpperCase(Locale.ROOT)));
                    v.put("ref_enc", refEnc.isEmpty() ? enc(ext.toUpperCase(Locale.ROOT)) : refEnc);
                    db.update("payment", v, "id=?", new String[]{id});
                }
            }
            try (Cursor c = db.rawQuery("SELECT id,receiver FROM handoff", null)) {
                while (c.moveToNext()) {
                    String id = c.getString(0), rec = c.getString(1);
                    if (rec.isEmpty() || rec.startsWith(CryptoBox.IDX_PREFIX)) continue;
                    ContentValues v = new ContentValues();
                    v.put("receiver", idx(rec));
                    db.update("handoff", v, "id=?", new String[]{id});
                }
            }
            migrateBlindSetTable(db, "unsubscribe");
            migrateBlindSetTable(db, "voice_unsubscribe");
            try (Cursor c = db.rawQuery("SELECT id,sender_raw,ref,summary FROM payment_suggestion", null)) {
                while (c.moveToNext()) {
                    String id = c.getString(0), sender = c.getString(1), ref = c.getString(2), sum = c.getString(3);
                    if (crypto.isEncrypted(sum)) continue;
                    ContentValues v = new ContentValues();
                    v.put("sender_raw", enc(sender)); v.put("ref", enc(ref)); v.put("summary", enc(sum));
                    db.update("payment_suggestion", v, "id=?", new String[]{id});
                }
            }
            try (Cursor c = db.rawQuery("SELECT id,receiver,script FROM voice_log", null)) {
                while (c.moveToNext()) {
                    String id = c.getString(0), rec = c.getString(1), script = c.getString(2);
                    if (crypto.isEncrypted(rec) && crypto.isEncrypted(script)) continue;
                    ContentValues v = new ContentValues();
                    v.put("receiver", enc(rec)); v.put("script", enc(script));
                    db.update("voice_log", v, "id=?", new String[]{id});
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private void migrateBlindSetTable(SQLiteDatabase db, String table) {
        List<String> legacy = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT receiver FROM " + table, null)) {
            while (c.moveToNext()) {
                String r = c.getString(0);
                if (r != null && !r.isEmpty() && !r.startsWith(CryptoBox.IDX_PREFIX)) legacy.add(r);
            }
        }
        for (String r : legacy) {
            ContentValues v = new ContentValues();
            v.put("receiver", idx(r));
            db.insertWithOnConflict(table, null, v, SQLiteDatabase.CONFLICT_IGNORE);
            db.delete(table, "receiver=?", new String[]{r});
        }
    }

    private static boolean hasColumn(SQLiteDatabase db, String table, String column) {
        try (Cursor c = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            while (c.moveToNext()) {
                if (column.equals(c.getString(1))) return true;
            }
        }
        return false;
    }

    private Loan readLoan(Cursor c) {
        Loan l = new Loan();
        l.id = c.getString(0);
        l.name = dec(c.getString(1));
        l.phone = dec(c.getString(2));
        l.wa = dec(c.getString(3));
        l.note = dec(c.getString(4));
        l.due = c.getString(5);
        l.created = c.getString(6);
        l.amount = c.getLong(7);
        l.paid = c.getLong(8);
        l.consent = c.getInt(9) != 0;
        l.paused = c.getInt(10) != 0;
        l.voiceConsent = c.getInt(11) != 0;
        return l;
    }

    List<Loan> loans() {
        List<Loan> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,name,phone,wa,note,due,created,amount,paid,consent,paused,voice_consent FROM loan ORDER BY due,created", null)) {
            while (c.moveToNext()) result.add(readLoan(c));
        }
        return result;
    }

    List<Loan> openLoans() {
        List<Loan> open = new ArrayList<>();
        for (Loan l : loans()) {
            if (l.left() > 0) open.add(l);
        }
        return open;
    }

    Loan findLoan(String id) {
        if (id == null || id.isEmpty()) return null;
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,name,phone,wa,note,due,created,amount,paid,consent,paused,voice_consent FROM loan WHERE id=?",
                new String[]{id})) {
            return c.moveToFirst() ? readLoan(c) : null;
        }
    }

    void save(Loan l, boolean newLoan) {
        ContentValues v = new ContentValues();
        v.put("name", enc(l.name)); v.put("phone", enc(l.phone)); v.put("wa", enc(l.wa)); v.put("note", enc(l.note));
        v.put("due", l.due); v.put("amount", l.amount); v.put("consent", l.consent ? 1 : 0);
        v.put("paused", l.paused ? 1 : 0); v.put("voice_consent", l.voiceConsent ? 1 : 0);
        SQLiteDatabase db = getWritableDatabase();
        if (newLoan) {
            v.put("id", l.id); v.put("created", Instant.now().toString()); v.put("paid", 0);
            db.insertOrThrow("loan", null, v);
        } else if (db.update("loan", v, "id=? AND paid<=?", new String[]{l.id, Long.toString(l.amount)}) != 1) {
            throw new IllegalArgumentException("Loan amount cannot be below repayments.");
        }
    }

    List<Check> payments(String loan) {
        List<Check> checks = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT amount,at,COALESCE(ref_enc,''),COALESCE(external_ref,'') FROM payment WHERE loan=? ORDER BY at DESC",
                new String[]{loan})) {
            while (c.moveToNext()) {
                String refEnc = c.getString(2);
                String ext = c.getString(3);
                String shownRef = !refEnc.isEmpty() ? dec(refEnc) : (ext.startsWith(CryptoBox.IDX_PREFIX) ? "" : ext);
                checks.add(new Check(c.getLong(0), c.getString(1), shownRef));
            }
        }
        return checks;
    }

    boolean hasPaymentRef(String ref) {
        if (ref == null || ref.isEmpty()) return false;
        String clean = ref.trim().toUpperCase(Locale.ROOT);
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT 1 FROM payment WHERE external_ref=?", new String[]{idx(clean)})) {
            return c.moveToFirst();
        }
    }

    void pay(String id, String loan, long amount, String due) {
        payInternal(id, loan, amount, due, null, null);
    }

    void payWithSuggestion(String suggestionId, String paymentId, String loan, long amount, String due, String externalRef) {
        payInternal(paymentId, loan, amount, due, suggestionId, externalRef);
    }

    private void payInternal(String id, String loan, long amount, String due, String suggestionId, String externalRef) {
        if (id == null || id.isEmpty() || loan == null || loan.isEmpty()) {
            throw new IllegalArgumentException("Invalid payment reference.");
        }
        if (due != null) LocalDate.parse(due);
        String cleanRef = (externalRef == null || externalRef.trim().isEmpty()) ? null : externalRef.trim().toUpperCase(Locale.ROOT);
        String refIndex = cleanRef == null ? null : idx(cleanRef);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (suggestionId != null) {
                try (Cursor s = db.rawQuery("SELECT status FROM payment_suggestion WHERE id=?", new String[]{suggestionId})) {
                    if (!s.moveToFirst()) throw new IllegalArgumentException("Payment suggestion no longer exists.");
                    if (!"Pending".equals(s.getString(0))) throw new IllegalArgumentException("Payment suggestion was already handled.");
                }
            }
            if (refIndex != null) {
                try (Cursor r = db.rawQuery("SELECT 1 FROM payment WHERE external_ref=?", new String[]{refIndex})) {
                    if (r.moveToFirst()) throw new IllegalArgumentException("This transaction reference was already applied.");
                }
            }
            try (Cursor prior = db.rawQuery("SELECT loan,amount FROM payment WHERE id=?", new String[]{id})) {
                if (prior.moveToFirst()) {
                    if (!loan.equals(prior.getString(0)) || amount != prior.getLong(1))
                        throw new IllegalArgumentException("Payment ID already used.");
                    db.setTransactionSuccessful();
                    return;
                }
            }
            if (amount <= 0) throw new IllegalArgumentException("Enter a positive amount.");
            SQLiteStatement change = db.compileStatement(
                "UPDATE loan SET paid=paid+?,due=COALESCE(?,due) WHERE id=? AND ?<=amount-paid");
            try {
                change.bindLong(1, amount);
                if (due == null) change.bindNull(2); else change.bindString(2, due);
                change.bindString(3, loan); change.bindLong(4, amount);
                if (change.executeUpdateDelete() != 1) throw new IllegalArgumentException("Payment exceeds remaining amount.");
            } finally { change.close(); }
            ContentValues v = new ContentValues();
            v.put("id", id); v.put("loan", loan); v.put("amount", amount); v.put("at", Instant.now().toString());
            if (refIndex != null) {
                v.put("external_ref", refIndex);
                v.put("ref_enc", enc(cleanRef));
            }
            db.insertOrThrow("payment", null, v);
            if (suggestionId != null) {
                ContentValues sv = new ContentValues();
                sv.put("status", "Confirmed");
                sv.put("matched_loan_id", loan);
                sv.put("resolved_at", Instant.now().toString());
                db.update("payment_suggestion", sv, "id=? AND status='Pending'", new String[]{suggestionId});
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    boolean addSuggestion(PaymentParser.Candidate c, PaymentParser.MatchResult match) {
        if (c == null) return false;
        if (!c.reference.isEmpty() && hasPaymentRef(c.reference)) return false;
        ContentValues v = new ContentValues();
        v.put("id", UUID.randomUUID().toString());
        v.put("dedup_key", c.dedupKey);
        v.put("source_pkg", c.sourcePkg);
        v.put("sender_raw", enc(c.senderRaw));
        v.put("amount_paise", c.amountPaise);
        v.put("ref", enc(c.reference));
        v.put("matched_loan_id", match == null ? "" : match.bestLoanId);
        v.put("confidence", match == null ? "LOW" : match.confidence);
        v.put("ambiguous", match != null && match.ambiguous ? 1 : 0);
        v.put("summary", enc(c.summary));
        v.put("received_at", PaymentParser.formatIso(c.postedAtMillis));
        v.put("status", "Pending");
        return getWritableDatabase().insertWithOnConflict("payment_suggestion", null, v, SQLiteDatabase.CONFLICT_IGNORE) != -1;
    }

    int pendingSuggestionCount() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM payment_suggestion WHERE status='Pending'", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    List<Suggestion> pendingSuggestions() {
        List<Suggestion> list = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,dedup_key,source_pkg,sender_raw,amount_paise,ref,COALESCE(matched_loan_id,''),confidence,ambiguous,summary,received_at,status,COALESCE(resolved_at,'') " +
                "FROM payment_suggestion WHERE status='Pending' ORDER BY received_at DESC LIMIT 50", null)) {
            while (c.moveToNext()) {
                Suggestion s = new Suggestion();
                s.id = c.getString(0); s.dedupKey = c.getString(1); s.sourcePkg = c.getString(2);
                s.senderRaw = dec(c.getString(3)); s.amountPaise = c.getLong(4); s.ref = dec(c.getString(5));
                s.matchedLoanId = c.getString(6); s.confidence = c.getString(7); s.ambiguous = c.getInt(8) != 0;
                s.summary = dec(c.getString(9)); s.receivedAt = c.getString(10); s.status = c.getString(11);
                s.resolvedAt = c.getString(12);
                list.add(s);
            }
        }
        return list;
    }

    void dismissSuggestion(String id) {
        ContentValues v = new ContentValues();
        v.put("status", "Dismissed");
        v.put("resolved_at", Instant.now().toString());
        getWritableDatabase().update("payment_suggestion", v, "id=? AND status='Pending'", new String[]{id});
    }

    boolean blocked(String phone) {
        if (phone == null || phone.isEmpty()) return true;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM unsubscribe WHERE receiver=?", new String[]{idx(phone)})) {
            return c.moveToFirst();
        }
    }

    void unsubscribe(String phone) {
        if (phone == null || phone.isEmpty()) return;
        ContentValues v = new ContentValues(); v.put("receiver", idx(phone));
        getWritableDatabase().insertWithOnConflict("unsubscribe", null, v, SQLiteDatabase.CONFLICT_IGNORE);
    }

    void unblock(String phone) {
        if (phone == null || phone.isEmpty()) return;
        getWritableDatabase().delete("unsubscribe", "receiver=?", new String[]{idx(phone)});
    }

    boolean voiceBlocked(String phone) {
        if (phone == null || phone.isEmpty()) return true;
        if (blocked(phone)) return true;
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM voice_unsubscribe WHERE receiver=?", new String[]{idx(phone)})) {
            return c.moveToFirst();
        }
    }

    void setVoiceUnsubscribed(String phone, boolean blocked) {
        if (phone == null || phone.isEmpty()) return;
        if (blocked) {
            ContentValues v = new ContentValues(); v.put("receiver", idx(phone));
            getWritableDatabase().insertWithOnConflict("voice_unsubscribe", null, v, SQLiteDatabase.CONFLICT_IGNORE);
        } else {
            getWritableDatabase().delete("voice_unsubscribe", "receiver=?", new String[]{idx(phone)});
        }
    }

    void logVoice(String id, String day, String receiver, String loanId, String mode, String status, String providerSid, String script) {
        ContentValues v = new ContentValues();
        v.put("id", id); v.put("day", day); v.put("receiver", enc(receiver)); v.put("loan_id", loanId);
        v.put("mode", mode); v.put("status", status); v.put("provider_sid", providerSid == null ? "" : providerSid);
        v.put("script", enc(script)); v.put("created_at", Instant.now().toString());
        getWritableDatabase().insertWithOnConflict("voice_log", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    List<VoiceLog> voiceLogs() {
        List<VoiceLog> logs = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,day,receiver,loan_id,mode,status,provider_sid,script,created_at FROM voice_log ORDER BY created_at DESC LIMIT 30", null)) {
            while (c.moveToNext()) {
                VoiceLog vl = new VoiceLog();
                vl.id = c.getString(0); vl.day = c.getString(1); vl.receiver = dec(c.getString(2));
                vl.loanId = c.getString(3); vl.mode = c.getString(4); vl.status = c.getString(5);
                vl.providerSid = c.getString(6); vl.script = dec(c.getString(7)); vl.createdAt = c.getString(8);
                logs.add(vl);
            }
        }
        return logs;
    }

    boolean opened(String day, String channel, String receiver) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM handoff WHERE day=? AND channel=? AND receiver=?",
                new String[]{day, channel, idx(receiver)})) {
            return c.moveToFirst();
        }
    }

    int priorSlot(String channel, String receiver) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT slot FROM handoff WHERE channel=? AND receiver=? ORDER BY day DESC LIMIT 1",
                new String[]{channel, idx(receiver)})) {
            return c.moveToFirst() ? c.getInt(0) : -1;
        }
    }

    boolean reserve(String id, String loan, String day, String channel, String receiver, int slot) {
        ContentValues v = new ContentValues();
        v.put("id", id); v.put("loan", loan); v.put("day", day); v.put("channel", channel);
        v.put("receiver", idx(receiver)); v.put("slot", slot);
        return getWritableDatabase().insertWithOnConflict("handoff", null, v, SQLiteDatabase.CONFLICT_IGNORE) != -1;
    }

    void release(String id) { getWritableDatabase().delete("handoff", "id=?", new String[]{id}); }

    void deleteLoan(String id) {
        if (id == null || id.isEmpty()) return;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete("payment", "loan=?", new String[]{id});
            db.delete("handoff", "loan=?", new String[]{id});
            db.delete("voice_log", "loan_id=?", new String[]{id});
            ContentValues unlink = new ContentValues();
            unlink.put("matched_loan_id", "");
            unlink.put("confidence", "LOW");
            unlink.put("ambiguous", 0);
            db.update("payment_suggestion", unlink, "matched_loan_id=? AND status='Pending'", new String[]{id});
            db.delete("loan", "id=?", new String[]{id});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    static long parseAmount(String value) {
        if (value == null || !value.matches("[0-9]{1,10}(\\.[0-9]{1,2})?")) {
            throw new IllegalArgumentException("Enter INR with up to two decimal places.");
        }
        long amount = new BigDecimal(value).movePointRight(2).longValueExact();
        if (amount <= 0) throw new IllegalArgumentException("Enter a positive amount.");
        return amount;
    }
}
