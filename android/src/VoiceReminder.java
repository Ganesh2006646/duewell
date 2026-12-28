package app.duewell.ledger;

import java.time.LocalDate;

/**
 * Pure-Java Telugu-in-English (Tenglish) script generator and safety-gate evaluator
 * for one-way voice reminders. Privacy-safe default omits name & balance unless enabled.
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
        if (leftPaise <= 0) return new Eligibility(false, "Amount mothham clear ayindi.");
        LocalDate due;
        try { due = LocalDate.parse(dueIso); }
        catch (RuntimeException ex) { return new Eligibility(false, "Due date sarigga ledu."); }
        if (!due.isBefore(todayIst)) return new Eligibility(false, "Voice reminder overdue loans ki matrame.");
        if (phone == null || phone.isEmpty()) return new Eligibility(false, "Mundu phone number add cheyandi.");
        if (!voiceConsent) return new Eligibility(false, "Ee loan ki voice reminder consent on lo ledu.");
        if (allBlocked || voiceBlocked) return new Eligibility(false, "Ee contact reminders STOP chesaru.");
        if (globalPaused) return new Eligibility(false, "Anni reminders pause lo unnayi.");
        if (loanPaused) return new Eligibility(false, "Ee loan reminders pause lo unnayi.");
        if (quietHours) return new Eligibility(false, "Quiet hours (20:00–09:00 IST) lo voice call pause.");
        if (calledToday) return new Eligibility(false, "Ee roju daily cap (1 call/day) ayipoindi.");
        return new Eligibility(true, "Call cheyadaniki ready.");
    }

    /** Telugu written in English letters (Tenglish) — clear, polite, respectful tone. */
    static String script(String language, boolean includeAmount, String name, String formattedAmount) {
        String safeName = sanitizeSpeech(name, 40);
        String safeAmount = sanitizeSpeech(formattedAmount, 24);
        if (includeAmount && !safeName.isEmpty() && !safeAmount.isEmpty()) {
            return "Namaskaram " + safeName + " garu, idi Duewell nundi chinna repayment reminder. "
                + "Inka " + safeAmount + " balance pending undi. "
                + "Kudirinappudu pampandi leda mee friend ni contact cheyandi. Dhanyavadalu.";
        }
        return "Namaskaram, idi Duewell nundi chinna repayment reminder. "
            + "Dayachesi ee message pampina mee friend ni oka saari contact cheyandi. Dhanyavadalu.";
    }

    static String sanitizeSpeech(String raw, int maxLen) {
        if (raw == null) return "";
        String s = raw.replaceAll("[<>\"&]", " ").replaceAll("\\s+", " ").trim();
        return s.length() > maxLen ? s.substring(0, maxLen).trim() : s;
    }
}
