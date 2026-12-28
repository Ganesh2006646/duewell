package app.duewell.ledger;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Pure-Java NPCI UPI URI validator and builder for borrower repayments.
 * Strictly separate from the owner's fixed INR 50 membership QR.
 * Does not transmit money or embed any credentials or debtor PII.
 */
final class UpiQr {
    private static final Pattern VPA_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{2,64}@[A-Za-z][A-Za-z0-9]{1,31}$");
    private static final Pattern SAFE_NAME = Pattern.compile("^[A-Za-z0-9 .'&\\-]{1,50}$");

    private UpiQr() {}

    static String validateVpa(String raw) {
        String vpa = raw == null ? "" : raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (!VPA_PATTERN.matcher(vpa).matches()) {
            throw new IllegalArgumentException("Enter a valid UPI ID (for example, name@okicici).");
        }
        return vpa;
    }

    static String validatePayeeName(String raw) {
        String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        if (!SAFE_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Enter a payee name (1–50 letters, numbers, spaces or . ' & -).");
        }
        return name;
    }

    static String sanitizeNote(String raw) {
        if (raw == null) return "Duewell repayment";
        // Strip phone numbers and reserved URI delimiters; avoid exposing extra debtor data.
        String cleaned = raw.replaceAll("\\+?[0-9][0-9\\s\\-]{7,}", "")
            .replaceAll("[^A-Za-z0-9 \\-]", " ")
            .replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) return "Duewell repayment";
        if (cleaned.length() > 40) cleaned = cleaned.substring(0, 40).trim();
        return cleaned;
    }

    static String formatAmount(long paise) {
        if (paise <= 0) throw new IllegalArgumentException("QR amount must be greater than zero.");
        if (paise > 999999999999L) throw new IllegalArgumentException("QR amount exceeds supported limit.");
        return BigDecimal.valueOf(paise, 2).toPlainString();
    }

    static String buildUri(String vpa, String payeeName, long leftPaise, String note) {
        String cleanVpa = validateVpa(vpa);
        String cleanName = validatePayeeName(payeeName);
        String amount = formatAmount(leftPaise);
        String cleanNote = sanitizeNote(note);
        return "upi://pay?pa=" + encode(cleanVpa)
            + "&pn=" + encode(cleanName)
            + "&am=" + encode(amount)
            + "&cu=INR"
            + "&tn=" + encode(cleanNote);
    }

    static String encode(String value) {
        try {
            // Use %20 instead of + for maximum interoperability across UPI PSP apps.
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
