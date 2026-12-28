package app.duewell.ledger;

import java.time.LocalDate;

/**
 * Pure-Java deterministic script generator and safety-gate evaluator
 * for Phase Two one-way voice reminders. Zero LLM usage, no recording,
 * privacy-safe default script omits balance to avoid leaking debt info.
 */
final class VoiceReminder {
    private VoiceReminder() {}

    static final class Eligibility {
        final boolean allowed;
        final String reason;

        Eligibility(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason;
        }
    }

    static Eligibility check(long leftPaise, String dueIso, LocalDate todayIst, boolean voiceConsent,
                             boolean loanPaused, boolean globalPaused, boolean quietHours,
                             boolean allBlocked, boolean voiceBlocked, boolean calledToday, String phone) {
        if (leftPaise <= 0) return new Eligibility(false, "Loan is already settled.");
        LocalDate due;
        try { due = LocalDate.parse(dueIso); }
        catch (RuntimeException ex) { return new Eligibility(false, "Invalid due date."); }
        if (!due.isBefore(todayIst)) return new Eligibility(false, "Voice reminders are only available for overdue loans.");
        if (phone == null || phone.isEmpty()) return new Eligibility(false, "Add a phone number first.");
        if (!voiceConsent) return new Eligibility(false, "Explicit voice reminder consent is not enabled for this loan.");
        if (allBlocked || voiceBlocked) return new Eligibility(false, "Contact has opted out of voice reminders.");
        if (globalPaused) return new Eligibility(false, "All reminders are paused.");
        if (loanPaused) return new Eligibility(false, "This loan's reminders are paused.");
        if (quietHours) return new Eligibility(false, "Voice reminders are paused during quiet hours (20:00–09:00 IST).");
        if (calledToday) return new Eligibility(false, "Daily cap reached (max 1 voice reminder per number today).");
        return new Eligibility(true, "Eligible for one-way voice reminder.");
    }

    static String script(String language, boolean includeAmount, String name, String formattedAmount) {
        boolean hi = "hi".equalsIgnoreCase(language);
        String safeName = sanitizeSpeech(name, 40);
        String safeAmount = sanitizeSpeech(formattedAmount, 24);
        if (includeAmount && !safeName.isEmpty() && !safeAmount.isEmpty()) {
            if (hi) {
                return "Namaste " + safeName + ", yeh Duewell ki taraf se bhugtan yaad-dilaane ka sandesh hai. "
                    + safeAmount + " baki hai. Kripya us vyakti se sampark karein jinhone yeh sandesh bheja hai. Dhanyavaad.";
            }
            return "Hello " + safeName + ", this is a repayment reminder from Duewell. "
                + safeAmount + " remains due. Please contact the person who sent this reminder. Thank you.";
        }
        if (hi) {
            return "Namaste, yeh Duewell ki taraf se bhugtan yaad-dilaane ka sandesh hai. "
                + "Kripya us vyakti se sampark karein jinhone yeh sandesh bheja hai. Dhanyavaad.";
        }
        return "Hello, this is a repayment reminder from Duewell. "
            + "Please contact the person who sent this reminder. Thank you.";
    }

    static String sanitizeSpeech(String raw, int maxLen) {
        if (raw == null) return "";
        String s = raw.replaceAll("[<>\"&]", " ").replaceAll("\\s+", " ").trim();
        return s.length() > maxLen ? s.substring(0, maxLen).trim() : s;
    }
}
