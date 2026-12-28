package app.duewell.ledger;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java parser and matcher for incoming UPI payment notifications.
 * Strictly on-device, rejects OTP/PIN/debit/failed/promotional alerts,
 * and never auto-settles any loan.
 */
final class PaymentParser {
    static final String[] ALLOWED_PACKAGES = {
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
        "in.org.npci.upiapp",
        "in.amazon.mShop.android.shopping"
    };

    static String appLabel(String pkg) {
        if ("com.phonepe.app".equals(pkg)) return "PhonePe";
        if ("com.google.android.apps.nbu.paisa.user".equals(pkg)) return "Google Pay";
        if ("net.one97.paytm".equals(pkg)) return "Paytm";
        if ("in.org.npci.upiapp".equals(pkg)) return "BHIM";
        if ("in.amazon.mShop.android.shopping".equals(pkg)) return "Amazon Pay";
        return pkg == null ? "Unknown" : pkg;
    }

    static final class Candidate {
        final String sourcePkg;
        final long amountPaise;
        final String senderRaw;
        final String reference;
        final String dedupKey;
        final String summary;
        final long postedAtMillis;

        Candidate(String sourcePkg, long amountPaise, String senderRaw, String reference,
                  String dedupKey, String summary, long postedAtMillis) {
            this.sourcePkg = sourcePkg;
            this.amountPaise = amountPaise;
            this.senderRaw = senderRaw;
            this.reference = reference;
            this.dedupKey = dedupKey;
            this.summary = summary;
            this.postedAtMillis = postedAtMillis;
        }
    }

    static final class LoanSnapshot {
        final String id;
        final String name;
        final String phone;
        final long leftPaise;

        LoanSnapshot(String id, String name, String phone, long leftPaise) {
            this.id = id;
            this.name = name;
            this.phone = phone;
            this.leftPaise = leftPaise;
        }
    }

    static final class MatchResult {
        final String bestLoanId;
        final String confidence; // HIGH, MEDIUM, LOW
        final boolean ambiguous;
        final List<String> candidateLoanIds;

        MatchResult(String bestLoanId, String confidence, boolean ambiguous, List<String> candidateLoanIds) {
            this.bestLoanId = bestLoanId;
            this.confidence = confidence;
            this.ambiguous = ambiguous;
            this.candidateLoanIds = candidateLoanIds;
        }
    }

    private static final Pattern BLOCKLIST = Pattern.compile(
        "\\b(otp|one[ -]?time[ -]?password|pin|mpin|upi[ -]?pin|cvv|passcode|password|verification\\s+code|" +
        "do\\s+not\\s+share|never\\s+share|login|sign[ -]?in|debited|debit|sent\\s+to|paid\\s+to|you\\s+paid|" +
        "you\\s+sent|payment\\s+of\\s+.*\\s+to|failed|declined|unsuccessful|reversed|collect\\s+request|" +
        "requested\\s+(?:rs\\.?|inr|₹)|has\\s+requested|autopay|mandate|cashback|scratch\\s+card|reward|" +
        "coupon|voucher|offer|promo|loan\\s+approved|credit\\s+limit|emi\\s+due|reminder\\s+to\\s+pay|" +
        "pending\\s+approval|approve\\s+payment)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern INCOMING = Pattern.compile(
        "\\b(received|credited|deposited|sent\\s+you|paid\\s+you|money\\s+received|payment\\s+received)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern AMOUNT = Pattern.compile(
        "(?:₹|rs\\.?|inr)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)(?![0-9]|\\.[0-9])",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern REF = Pattern.compile(
        "(?:upi\\s*ref(?:erence)?(?:\\s*no\\.?)?|utr(?:\\s*no\\.?)?|txn\\s*(?:id|ref)|transaction\\s*(?:id|ref)|ref(?:erence)?(?:\\s*no\\.?|\\s*id)?)\\s*[:#\\-]?\\s*([A-Z0-9][A-Z0-9\\-]{5,31})",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SENDER_FROM = Pattern.compile(
        "(?:received\\s+from|from|by)\\s+([A-Za-z][A-Za-z0-9 .'\\-]{1,48}?)(?=\\s+(?:via|on|using|to\\s+your|into|in\\s+your|for|ref|utr|upi|txn)\\b|\\s*[.,;\\n]|\\s*$)",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SENDER_PAID_YOU = Pattern.compile(
        "^\\s*([A-Za-z][A-Za-z0-9 .'\\-]{1,48}?)\\s+(?:has\\s+)?(?:sent\\s+you|paid\\s+you)\\b",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern ACCOUNT_DIGITS = Pattern.compile("\\b\\d{6,}\\b");

    private PaymentParser() {}

    static final class ParseResult {
        final Candidate candidate;
        final String reason; // "Queued", "Unknown app", "Filtered: Blocklist", "Filtered: Non-incoming", "Filtered: Invalid amount"

        ParseResult(Candidate candidate, String reason) {
            this.candidate = candidate;
            this.reason = reason;
        }
    }

    static Candidate parse(String sourcePkg, String title, String text, long postedAtMillis) {
        return parseWithReason(sourcePkg, title, text, postedAtMillis).candidate;
    }

    static ParseResult parseWithReason(String sourcePkg, String title, String text, long postedAtMillis) {
        if (sourcePkg == null || !isKnownPackage(sourcePkg)) return new ParseResult(null, "Unknown app");
        String safeTitle = title == null ? "" : title.trim();
        String safeText = text == null ? "" : text.trim();
        String combined = (safeTitle + " " + safeText).replaceAll("\\s+", " ").trim();
        if (combined.isEmpty() || combined.length() > 1000) return new ParseResult(null, "Filtered: Empty/too long");

        // Hard privacy/safety gates: drop OTP, PIN, debit, failed, collect request, promo alerts immediately.
        if (BLOCKLIST.matcher(combined).find()) return new ParseResult(null, "Filtered: Blocklist");
        if (!INCOMING.matcher(combined).find()) return new ParseResult(null, "Filtered: Non-incoming");

        // Extract and validate positive integer paise (rejects > 2 decimal places or > 10 integer digits).
        long amountPaise = extractAmountPaise(combined);
        if (amountPaise <= 0) return new ParseResult(null, "Filtered: Invalid amount");

        String ref = extractRef(combined);
        String sender = extractSender(safeTitle, safeText, combined);
        String dedupKey = computeDedupKey(sourcePkg, amountPaise, sender, ref, postedAtMillis);
        String summary = buildSanitizedSummary(sourcePkg, amountPaise, sender, ref);
        return new ParseResult(new Candidate(sourcePkg, amountPaise, sender, ref, dedupKey, summary, postedAtMillis), "Queued");
    }

    static boolean isKnownPackage(String pkg) {
        for (String allowed : ALLOWED_PACKAGES) {
            if (allowed.equals(pkg)) return true;
        }
        return false;
    }

    private static long extractAmountPaise(String text) {
        Matcher m = AMOUNT.matcher(text);
        if (!m.find()) return -1;
        String raw = m.group(1).replace(",", "");
        try {
            if (!raw.matches("[0-9]{1,10}(\\.[0-9]{1,2})?")) return -1;
            BigDecimal val = new BigDecimal(raw).movePointRight(2);
            long paise = val.longValueExact();
            return paise > 0 ? paise : -1;
        } catch (ArithmeticException | NumberFormatException ex) {
            return -1;
        }
    }

    private static String extractRef(String text) {
        Matcher m = REF.matcher(text);
        if (!m.find()) return "";
        String candidate = m.group(1).toUpperCase(Locale.ROOT).trim();
        if (!candidate.matches("[A-Z0-9-]{6,32}")) return "";
        // Avoid matching English filler words accidentally captured as reference.
        if (!candidate.matches(".*[0-9].*")) return "";
        return candidate;
    }

    private static String extractSender(String title, String text, String combined) {
        String s = matchSender(SENDER_PAID_YOU, combined);
        if (s.isEmpty()) s = matchSender(SENDER_PAID_YOU, title);
        if (s.isEmpty()) s = matchSender(SENDER_FROM, text);
        if (s.isEmpty()) s = matchSender(SENDER_FROM, combined);
        if (s.isEmpty() && title.length() >= 2 && title.length() <= 45) {
            String tLower = title.toLowerCase(Locale.ROOT);
            if (!tLower.contains("phonepe") && !tLower.contains("google pay") && !tLower.contains("gpay")
                && !tLower.contains("paytm") && !tLower.contains("bhim") && !tLower.contains("amazon")
                && !tLower.contains("received") && !tLower.contains("credited") && !tLower.contains("payment")
                && !tLower.contains("money") && !tLower.contains("rs") && !tLower.contains("inr")
                && !title.contains("₹") && title.matches("[A-Za-z][A-Za-z .'\\-]{1,44}")) {
                s = title.trim();
            }
        }
        s = cleanSender(s);
        return s;
    }

    private static String matchSender(Pattern p, String input) {
        if (input == null || input.isEmpty()) return "";
        // Add trailing space so end anchor in SENDER_FROM matches cleanly.
        Matcher m = p.matcher(input + " ");
        return m.find() ? m.group(1).trim() : "";
    }

    private static String cleanSender(String raw) {
        if (raw == null) return "";
        String s = raw.replaceAll("[^A-Za-z0-9 .'\\-]", " ").replaceAll("\\s+", " ").trim();
        s = ACCOUNT_DIGITS.matcher(s).replaceAll("").trim();
        if (s.length() > 50) s = s.substring(0, 50).trim();
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.equals("a friend") || lower.equals("someone") || lower.equals("bank")
            || lower.equals("upi") || lower.equals("account") || lower.equals("your account")
            || lower.equals("wallet") || lower.equals("unknown") || lower.length() < 2) {
            return "";
        }
        return s;
    }

    static String normalizeName(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
    }

    static String computeDedupKey(String pkg, long amountPaise, String sender, String ref, long postedAtMillis) {
        String basis;
        if (ref != null && !ref.isEmpty()) {
            basis = "ref|" + pkg + "|" + ref;
        } else {
            long fiveMinBucket = postedAtMillis / 300_000L;
            basis = "evt|" + pkg + "|" + amountPaise + "|" + normalizeName(sender) + "|" + fiveMinBucket;
        }
        return sha256(basis);
    }

    private static String buildSanitizedSummary(String pkg, long amountPaise, String sender, String ref) {
        StringBuilder sb = new StringBuilder();
        sb.append(appLabel(pkg));
        if (!sender.isEmpty()) sb.append(" · from ").append(sender);
        else sb.append(" · sender missing");
        if (!ref.isEmpty()) sb.append(" · Ref ").append(ref);
        return sb.toString();
    }

    static String sha256(String s) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(hash.length * 2);
            for (byte b : hash) out.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static MatchResult matchLoans(Candidate candidate, List<LoanSnapshot> openLoans) {
        if (openLoans == null || openLoans.isEmpty()) {
            return new MatchResult("", "LOW", false, Collections.emptyList());
        }
        String senderNorm = normalizeName(candidate.senderRaw);
        Set<String> senderTokens = tokenSet(senderNorm);

        int bestScore = 0;
        List<String> bestIds = new ArrayList<>();
        List<String> allRanked = new ArrayList<>();
        List<int[]> scored = new ArrayList<>();

        for (int i = 0; i < openLoans.size(); i++) {
            LoanSnapshot loan = openLoans.get(i);
            if (loan.leftPaise <= 0) continue;
            int nameScore = scoreName(senderNorm, senderTokens, loan.name);
            int amountScore = 0;
            if (candidate.amountPaise == loan.leftPaise) amountScore = 40;
            else if (candidate.amountPaise < loan.leftPaise) amountScore = 15;
            // Only boost amount score when name also matches OR sender is completely absent.
            int total = nameScore + (nameScore > 0 ? amountScore : (senderNorm.isEmpty() && amountScore == 40 ? 25 : 0));
            if (total > 0) {
                scored.add(new int[]{i, total, nameScore});
                if (total > bestScore) {
                    bestScore = total;
                    bestIds.clear();
                    bestIds.add(loan.id);
                } else if (total == bestScore) {
                    bestIds.add(loan.id);
                }
            }
        }

        scored.sort((a, b) -> Integer.compare(b[1], a[1]));
        for (int[] s : scored) allRanked.add(openLoans.get(s[0]).id);

        if (bestScore == 0 || bestIds.isEmpty()) {
            return new MatchResult("", "LOW", false, Collections.emptyList());
        }
        boolean ambiguous = bestIds.size() > 1;
        String confidence;
        if (ambiguous) {
            confidence = "MEDIUM";
        } else {
            int bestName = scored.get(0)[2];
            if (bestName >= 80 && !candidate.reference.isEmpty()) confidence = "HIGH";
            else if (bestName >= 100 && bestScore >= 115) confidence = "HIGH";
            else if (bestName >= 50 || bestScore >= 40) confidence = "MEDIUM";
            else confidence = "LOW";
        }
        return new MatchResult(ambiguous ? "" : bestIds.get(0), confidence, ambiguous, allRanked);
    }

    private static int scoreName(String senderNorm, Set<String> senderTokens, String loanName) {
        if (senderNorm.isEmpty()) return 0;
        String loanNorm = normalizeName(loanName);
        if (loanNorm.isEmpty()) return 0;
        if (senderNorm.equals(loanNorm)) return 100;
        if (loanNorm.startsWith(senderNorm + " ") || senderNorm.startsWith(loanNorm + " ")) return 80;
        Set<String> loanTokens = tokenSet(loanNorm);
        int shared = 0;
        for (String t : senderTokens) {
            if (t.length() >= 3 && loanTokens.contains(t)) shared++;
        }
        if (shared >= 2) return 85;
        if (shared == 1) return 55;
        return 0;
    }

    private static Set<String> tokenSet(String norm) {
        Set<String> set = new HashSet<>();
        if (norm.isEmpty()) return set;
        Collections.addAll(set, norm.split(" "));
        return set;
    }

    static String formatIso(long millis) {
        return Instant.ofEpochMilli(millis).toString();
    }
}
