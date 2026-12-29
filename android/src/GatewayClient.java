package app.duewell.ledger;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/**
 * Optional, disabled-by-default Bring-Your-Own HTTPS Gateway client for sending
 * user-confirmed reminders through a self-hosted endpoint (e.g., WavePost, WAHA,
 * Evolution API, capcom6/android-sms-gateway, or a custom HTTPS webhook).
 *
 * Security & policy guarantees:
 * - Strictly HTTPS-only (no cleartext endpoints; credentials encrypted in Keystore).
 * - Disabled until user explicitly configures URL + enables it.
 * - Never embeds any WhatsApp scraper or anti-ban/evasion logic.
 * - Caller must enforce consent, STOP opt-outs, paused flags, quiet hours, and 1/day cap.
 */
final class GatewayClient {
    static final String PREF_ENABLED = "gw_enabled";
    static final String PREF_URL = "gw_url";
    static final String PREF_KEY = "gw_api_key";
    static final String PREF_FORMAT = "gw_format"; // "generic" | "waha" | "evolution"
    static final String PREF_SESSION = "gw_session";
    static final String PREF_AUTH_HEADER = "gw_auth_header"; // "Authorization" | "apikey" | "X-Api-Key"

    static final String[] FORMATS = {"generic", "waha", "evolution"};
    static final String[] FORMAT_LABELS = {
        "Generic / WavePost / SMS webhook",
        "WAHA (/api/sendText)",
        "Evolution API (/message/sendText)"
    };
    static final String[] AUTH_HEADERS = {"Authorization", "apikey", "X-Api-Key"};

    private GatewayClient() {}

    static boolean isConfigured(Context ctx, SharedPreferences prefs, String prefix) {
        if (!prefs.getBoolean(prefix + PREF_ENABLED, false)) return false;
        String url = CryptoBox.getSecretPref(ctx, prefs, prefix + PREF_URL, "");
        return isValidHttpsUrl(url);
    }

    static boolean isValidHttpsUrl(String raw) {
        if (raw == null) return false;
        String u = raw.trim();
        if (u.isEmpty() || u.length() > 300) return false;
        try {
            URL parsed = new URL(u);
            return "https".equalsIgnoreCase(parsed.getProtocol())
                && parsed.getHost() != null
                && !parsed.getHost().isEmpty();
        } catch (MalformedURLException e) {
            return false;
        }
    }

    static String validateAndNormalizeUrl(String raw) {
        String u = raw == null ? "" : raw.trim();
        if (!isValidHttpsUrl(u)) {
            throw new IllegalArgumentException("Enter a valid https:// gateway endpoint URL.");
        }
        return u;
    }

    static JSONObject buildPayload(String format, String session, String channel,
                                   String toE164, String message, String name,
                                   String formattedAmount, String dueDate, String loanId) throws JSONException {
        String digits = toE164 == null ? "" : toE164.replaceAll("[^0-9]", "");
        if ("waha".equals(format)) {
            return new JSONObject()
                .put("session", (session == null || session.isEmpty()) ? "default" : session)
                .put("chatId", digits + "@c.us")
                .put("text", message);
        }
        if ("evolution".equals(format)) {
            return new JSONObject()
                .put("number", digits)
                .put("text", message);
        }
        return new JSONObject()
            .put("channel", channel)
            .put("to", toE164)
            .put("phoneDigits", digits)
            .put("message", message)
            .put("name", name)
            .put("amount", formattedAmount)
            .put("dueDate", dueDate)
            .put("loanId", loanId);
    }

    static final class Result {
        final boolean ok;
        final int statusCode;
        final String error;

        Result(boolean ok, int statusCode, String error) {
            this.ok = ok;
            this.statusCode = statusCode;
            this.error = error;
        }
    }

    static Result post(String urlStr, String authHeader, String apiKey, JSONObject body) {
        if (!isValidHttpsUrl(urlStr)) return new Result(false, 0, "Invalid HTTPS URL");
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(false);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (apiKey != null && !apiKey.isEmpty()) {
                String hdr = "apikey".equals(authHeader) ? "apikey"
                    : ("X-Api-Key".equals(authHeader) ? "X-Api-Key" : "Authorization");
                String val = "Authorization".equals(hdr) && !apiKey.startsWith("Bearer ")
                    ? "Bearer " + apiKey : apiKey;
                conn.setRequestProperty(hdr, val);
            }
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
                out.flush();
            }
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                return new Result(true, code, "");
            }
            String err = "HTTP " + code;
            try (InputStream es = conn.getErrorStream()) {
                if (es != null) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[512];
                    int n = es.read(buf);
                    if (n > 0) {
                        bos.write(buf, 0, n);
                        String txt = bos.toString("UTF-8").replaceAll("\\s+", " ").trim();
                        if (!txt.isEmpty()) err += ": " + (txt.length() > 90 ? txt.substring(0, 90) : txt);
                    }
                }
            } catch (IOException ignored) {}
            return new Result(false, code, err);
        } catch (IOException | RuntimeException ex) {
            return new Result(false, 0, ex.getMessage() == null ? "Network error" : ex.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
