package app.duewell.ledger;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

/**
 * Hardware-backed Android Keystore AES-256-GCM envelope encryption for session tokens,
 * sensitive SharedPreferences, and SQLite PII columns, plus HMAC-SHA256 blind indexes
 * for deterministic lookups/deduplication without exposing plaintext on disk.
 */
final class CryptoBox {
    static final String ENC_PREFIX = "enc:v1:";
    static final String IDX_PREFIX = "idx:v1:";
    private static final String KEYSTORE_TYPE = "AndroidKeyStore";
    private static final String MASTER_ALIAS = "duewell_master_aes_v1";
    private static final String PREF_FILE = "duewell_keystore_meta";
    private static final String PREF_HMAC_WRAPPED = "hmac_key_wrapped";
    private static final int GCM_IV_LEN = 12;
    private static final int GCM_TAG_BITS = 128;

    private static volatile CryptoBox instance;
    private final SecretKey aesKey;
    private final SecretKey hmacKey;
    private final SecureRandom random = new SecureRandom();

    CryptoBox(SecretKey aesKey, SecretKey hmacKey) {
        this.aesKey = aesKey;
        this.hmacKey = hmacKey;
    }

    static synchronized CryptoBox get(Context ctx) {
        if (instance != null) return instance;
        try {
            SecretKey master = loadOrCreateMasterKey();
            CryptoBox temp = new CryptoBox(master, new SecretKeySpec(new byte[32], "HmacSHA256"));
            SharedPreferences meta = ctx.getApplicationContext().getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
            String wrapped = meta.getString(PREF_HMAC_WRAPPED, "");
            byte[] hmacBytes;
            if (wrapped.startsWith(ENC_PREFIX)) {
                String b64 = temp.decrypt(wrapped);
                hmacBytes = Base64.getDecoder().decode(b64);
            } else {
                hmacBytes = new byte[32];
                new SecureRandom().nextBytes(hmacBytes);
                String enc = temp.encrypt(Base64.getEncoder().encodeToString(hmacBytes));
                meta.edit().putString(PREF_HMAC_WRAPPED, enc).apply();
            }
            instance = new CryptoBox(master, new SecretKeySpec(hmacBytes, "HmacSHA256"));
            return instance;
        } catch (Exception e) {
            throw new IllegalStateException("Keystore initialization failed.", e);
        }
    }

    private static SecretKey loadOrCreateMasterKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE_TYPE);
        ks.load(null);
        KeyStore.Entry entry = ks.getEntry(MASTER_ALIAS, null);
        if (entry instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
        }
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_TYPE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
            MASTER_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build();
        gen.init(spec);
        return gen.generateKey();
    }

    String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        if (plain.startsWith(ENC_PREFIX)) return plain;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            // Let Android Keystore generate the randomized 12-byte IV (required unless randomizedEncryption=false).
            cipher.init(Cipher.ENCRYPT_MODE, aesKey);
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length != GCM_IV_LEN) {
                throw new IllegalStateException("Unexpected GCM IV length.");
            }
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ct, 0, combined, iv.length, ct.length);
            return ENC_PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Encryption failed.", e);
        }
    }

    String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        // Graceful migration support for legacy plaintext values.
        if (!stored.startsWith(ENC_PREFIX)) return stored;
        try {
            byte[] combined = Base64.getDecoder().decode(stored.substring(ENC_PREFIX.length()));
            if (combined.length <= GCM_IV_LEN) throw new IllegalStateException("Corrupt ciphertext.");
            byte[] iv = new byte[GCM_IV_LEN];
            byte[] ct = new byte[combined.length - GCM_IV_LEN];
            System.arraycopy(combined, 0, iv, 0, GCM_IV_LEN);
            System.arraycopy(combined, GCM_IV_LEN, ct, 0, ct.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Decryption failed.", e);
        }
    }

    boolean isEncrypted(String stored) {
        return stored != null && stored.startsWith(ENC_PREFIX);
    }

    /** Deterministic HMAC-SHA256 blind index for exact-match DB constraints without plaintext storage. */
    String blindIndex(String value) {
        if (value == null || value.isEmpty()) return "";
        if (value.startsWith(IDX_PREFIX)) return value;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(hmacKey);
            byte[] out = mac.doFinal(value.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(IDX_PREFIX.length() + out.length * 2);
            hex.append(IDX_PREFIX);
            for (byte b : out) hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Blind index failed.", e);
        }
    }

    static String getSecretPref(Context ctx, SharedPreferences prefs, String key, String fallback) {
        String raw = prefs.getString(key, "");
        if (raw == null || raw.isEmpty()) return fallback;
        CryptoBox box = get(ctx);
        String val = box.decrypt(raw);
        if (!box.isEncrypted(raw) && !val.isEmpty()) {
            prefs.edit().putString(key, box.encrypt(val)).apply();
        }
        return val;
    }

    static void putSecretPref(Context ctx, SharedPreferences prefs, String key, String plain) {
        if (plain == null || plain.isEmpty()) {
            prefs.edit().remove(key).apply();
            return;
        }
        prefs.edit().putString(key, get(ctx).encrypt(plain)).apply();
    }
}
