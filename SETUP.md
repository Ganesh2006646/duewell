# Duewell · Installation and setup

## Try the APK

Copy **Duewell-Demo.apk** to an Android 8.0 (API 26) or later phone and open it. For direct installation, Android may ask you to allow installs from the app that opened the file. Alternatively use `adb install Duewell-Demo.apk`. Open Duewell from the launcher, tap **Open demo**, and use **Load sample loans** or **Add loan**. To test the remainder calculation, open a loan, record a smaller payment and check Ledger and Dashboard. Settings provides a local reminder test and export. The demo APK has no backend address and never opens a live reminder draft. Any samples are fictional.

## Rebuild the Android app

Use Linux with Android SDK command-line tools, Java 21, Python 3, zip and ECJ 3.40.0. Install SDK **platforms;android-35**, **build-tools;35.0.0** and **platform-tools** using sdkmanager. Obtain the [ECJ 3.40.0 JAR](https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.40.0/ecj-3.40.0.jar) from Maven Central. SDK versions are pinned in build.sh. The Android app uses native Java Views and Android SQLite, with no Gradle or external Android library dependency.

Set `ANDROID_HOME` to your SDK root and `ECJ_JAR` to the compiler JAR. Create a release keystore with Java keytool and back it up securely. Set `APK_KEYSTORE`, `APK_KEY_ALIAS`, `APK_STORE_PASS` and optionally `APK_KEY_PASS` using a private shell environment. Run `bash build.sh`. The signed file is `build/Duewell.apk`. An empty `DUEWELL_URL` builds the demo. For real accounts set `DUEWELL_URL` to your private HTTPS host before running the same build. Use your release key for every release. The demo APK is signed with an isolated build key, so a release with a different key needs a fresh install. Export any demo records to keep a copy first. The demo build key is excluded from the archive.

## Configure the private account server

1. Run the Python 3.11+ server under a dedicated, low-privilege account. Set an absolute `DUEWELL_DB` in a protected persistent directory and keep backups under the owner's control. Set `PORT` if needed. The server binds to loopback. Put it behind an HTTPS reverse proxy that forwards Authorization, passes request bodies, uses request rate limits and timeouts and redacts OAuth callback URLs from logs. Maintain the proxy and Python security updates. Do not use the Python HTTP server directly on a public interface.
2. In Google Cloud, configure the OAuth consent screen and a **Web application** OAuth client. Add the exact redirect URI `https://your-host/auth/callback`. Use Google’s consent-screen test-user controls before production and follow Google's publishing requirements for your distribution. Set `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` and `PUBLIC_BASE_URL` privately on the server. The app opens Google's browser consent flow. The server exchanges the authorization code with Google and fetches verified Gmail and the Google subject from Google's UserInfo endpoint. Secrets stay on the server.
3. Start with `cd server && python3 app.py`. Check `/health` over the configured HTTPS hostname. Build, install and sign in for the owner first. In the owner's private database, find the owner’s immutable Google subject in the `account` table, then set `OWNER_GOOGLE_SUB` and restart. Do not use a friend's account as the first sign-in. The owner uses **Settings → Review payment references** in the same APK.
4. Place the owner's UPI QR, a PNG of up to 1 MB, in a private server path and set `OWNER_QR_FILE`. Confirm the displayed QR resolves to the owner's intended payee before distributing the APK. Enter UPI references in Duewell after paying outside the app. Before approving, confirm the real ₹50 credit and reference in your own UPI app. No live payment, bank or purchase verification is integrated.
5. Optional receipt email. Set `SMTP_HOST`, `SMTP_PORT` (default 465), `SMTP_FROM`, `SMTP_USER` and `SMTP_PASSWORD` for an authenticated SMTP-over-TLS service. Run one scheduled instance of `python3 send_receipts.py` using the same server environment and database. Start with a controlled test inbox. With SMTP unset, approval creates a private outbox record and does not send email. If SMTP accepts a message immediately before a worker interruption, retry can resend the same invoice with the same Message-ID.
6. Put a retention policy in place before inviting friends. Expired auth challenges and sessions are removed during sign-in startup. Subscription references, invoices and receipt records remain until the owner applies a retention policy based on their obligations. Keep receipt data and credentials out of shared logs and backups protected. Loan data stays local, with Android Auto Backup disabled. Keep exports private. Uninstalling or clearing data removes the local ledger. Provide account support and deletion through the owner for this direct-distribution version.

Run backend tests using `cd server && python3 -B -m unittest -v`. Tests use temporary databases, loopback only and a mocked Google exchange. No test sends messages or requests payment.

## Messaging behavior and references

Personal WhatsApp opens a prefilled draft. Its user presses Send. SMS opens the default app’s composer by Android intent. The queue records successful draft handoffs only and can retry a failed app launch. Opt-out replies are handled by the ledger owner in person or in the messaging app. The ledger owner then unsubscribes that contact inside Duewell. No SMS provider or WhatsApp Business credential is required. Meta’s business prohibitions cover peer-to-peer lending and debt collection, so a Business adapter is not included.

- [WhatsApp click to chat](https://faq.whatsapp.com/5913398998672934)
- [WhatsApp Business Messaging Policy](https://whatsappbusiness.com/policy/)
- [Android SMS compose intent](https://developer.android.com/guide/components/intents-common.html#ComposeSMS)
- [Google OAuth web-server flow](https://developers.google.com/identity/protocols/oauth2/web-server)
- [Google OpenID Connect](https://developers.google.com/identity/openid-connect/openid-connect)
