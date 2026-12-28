# Duewell

Personal INR receivables ledger for Android (native Java Views + SQLite, zero external runtime SDKs) with an optional stdlib Python membership backend.

## Features (v0.4.0)
- **Ledger & Dashboard:** Tracks loans, partial/full repayments (atomic integer paise), rolling forecasts (`Due today`, `Overdue`, `Next 7 days`, `Next 30 days`), collected-vs-overdue tick gauge, search & status filter pills, and JSON export (persisted across process death).
- **Local Encryption at Rest:** Android Keystore AES-256-GCM encryption for session tokens, UPI settings, and SQLite PII columns, plus HMAC-SHA256 blind indexes for deduplication and opt-out lookups.
- **Instant & Scheduled Reminders:** One-tap **Send WhatsApp** and **Send SMS** drafts right inside every open loan and from Dashboard, rotated 15 editable templates, opt-out/pause/quiet hours (`20:00–09:00 IST`), and automated daily local digest alerts via `JobScheduler`.
- **Voice Clips & Dialer:** 4 customizable reusable voice note slots (`.m4a`, max 30s each) shareable directly to WhatsApp, plus EN/HI privacy-safe `TextToSpeech` previews and free `ACTION_DIAL` SIM calling.
- **Incoming Payment Suggestions:** Opt-in on-device `NotificationListenerService` for PhonePe, Google Pay, Paytm, BHIM, and Amazon Pay with OTP/PIN/debit/promo rejection, UTR deduplication, confirmation modal, and a privacy-safe **Notification diagnostics** screen (counters only, zero raw text).
- **Dynamic Borrower UPI QR:** Pure-Java ISO/IEC 18004 QR encoder (EC Level M, V1–V10) generating loan-specific payment QR cards shared via `ShareProvider`.

## Build APK
- **Windows:** `powershell -ExecutionPolicy Bypass -File build.ps1` (outputs `build/Duewell.apk`)
- **Linux:** `bash build.sh` (requires `ANDROID_HOME`, `ECJ_JAR`, keystore env vars)

## Optional Backend (`server/`)
A backend is **not required** for standalone APK sharing. It is only needed for centralized Google OAuth login, manual ₹50 / 3-month subscription approvals, receipt emails, and optional server-side voice dispatch.

```bash
cd server
python3 -B -m unittest -v
```

Deploy to Render via `render.yaml` + `Dockerfile` (note: Render `free` plan uses ephemeral disk; attach a persistent disk at `/data` or switch to Postgres for durable subscription records).
