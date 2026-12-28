# Duewell · Locked Phase One requirements

**Owner** Raja (Ganesh). **Android package** app.duewell.ledger. The working product name is **Duewell**. The user commissioned a personal INR receivables tracker for loans already made. It has three destinations, Dashboard, Ledger and Settings, and a primary Add loan action. It tracks amounts owed and repayments the user records. It does not move money, act as a wallet, issue loans, or read bank activity.

## Product identity

Deep navy #142940 anchors the wordmark and balance card. Mint #B8EFDB marks primary actions. Ivory #FAF7EF is the light surface and coral #FF9B87 marks overdue emphasis in dark mode. The dark surface #111E2A preserves the navy palette. Amounts, dates and short status labels lead the design. Android system sans typography, touch targets of at least 48 dp for primary controls, labelled fields and a short tab entry transition support touch and screen readers. Dark mode is a Settings preference. Duewell is a project name selected for the build.

## Ledger

- Google sign-in for real accounts, plus an explicit local demo workspace. The app requests read-only device-contact permission only after the user chooses to search. It searches accessible synced contacts by name, phone or email, fills phone and WhatsApp numbers and supports manual entry.
- Each loan stores its own amount in integer paise, borrower, optional description, due date and recorded timestamp. Ledger supports editing, searching, filtering and JSON export. Past and future amounts may be viewed across subscription states. Private records stay in an Android SQLite database partitioned by account on that device.
- Dashboard shows outstanding, due today, overdue, next 7 days and next 30 days. The two rolling windows begin tomorrow and include their final day. Upcoming shows open loans due today or later. Dates and day boundaries use India Standard Time.
- Repayments record the capture time. Partial repayments reduce the remaining amount and allow a new due date. The default is the later of the previous due date plus one day and tomorrow. Confirmation shows the amount received, amount remaining and updated due date, or settlement. Payments and outstanding updates are atomic. Settlement removes reminders.
- Existing ledger data remains available for review, export, editing and repayment logging after expiry. New loans and reminder handoffs require active server entitlements. Existing records do not sync across devices in Phase One.

## Reminders

- WhatsApp one day before the due date. Overdue drafts are available in WhatsApp and SMS. The app lets the user open up to one draft per normalized destination, channel and IST date across their loans.
- Loan-level opt-in, loan pause, global pause and destination unsubscribe. The recipient can reply STOP, which the app user applies with Unsubscribe contact. Quiet hours run from 20:00 to 09:00 IST. Settlement and due-date changes recalculate queue eligibility. Reviewers can preview the 15 editable templates using sample data. Templates rotate across drafts for each destination and channel.
- The app shows eligible drafts when opened. A successful external handoff is recorded locally and a failed launch can be retried. The external application owns the Send action. The app cannot determine delivery, read STOP replies, or retry sent messages. The demo test does not open messaging apps.
- Personal WhatsApp uses the supported click-to-chat draft path. Meta lists peer-to-peer lending and debt collection as prohibited in its Business Messaging Policy, so the build has no Business automation adapter. SMS uses Android’s compose intent and requires the user to send. No silent external messaging or accessibility automation is included.

## Membership

Google verified Gmail, ₹50 for three calendar months, owner-supplied UPI QR and reference submission. The owner checks the actual credit in their UPI account and approves or rejects it in Duewell itself. The backend restricts owner controls to a configured Google subject ID. It enforces Pending, Approved, Rejected and time-derived Expired states. Early renewal begins at the latest approved end date. Subscription fields include price, reference, invoice ID, start and exclusive end, sent to the registered Gmail if private SMTP is configured. Otherwise they remain in the private receipt outbox. QR, OAuth and email settings are supplied by the owner. No bank credential or OTP is collected.

Phase Two is deferred. PhonePe incoming-payment detection and its confirmation flow are excluded.
