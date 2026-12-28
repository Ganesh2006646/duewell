"""Optional receipt worker. Run as one service/cron job per database."""
import os
import smtplib
import ssl
import sys
from datetime import datetime, timezone
from email.message import EmailMessage
from app import DB, connect, init


def clean_header(value):
    s = str(value or "").strip()
    if "\r" in s or "\n" in s:
        raise ValueError("Invalid header value.")
    return s


def acquire_lock(path):
    fh = open(path, "a+")
    try:
        if os.name == "nt":
            import msvcrt
            msvcrt.locking(fh.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(fh.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        return fh
    except OSError:
        fh.close()
        return None


def main():
    if not os.getenv("SMTP_HOST"):
        print("SMTP is unconfigured. Receipts stay in the private outbox.")
        return
    required = ("SMTP_FROM", "SMTP_USER", "SMTP_PASSWORD")
    missing = [k for k in required if not os.getenv(k)]
    if missing:
        print("Missing SMTP settings: " + ", ".join(missing), file=sys.stderr)
        raise SystemExit(1)

    lock = acquire_lock(DB + ".receipts.lock")
    if lock is None:
        print("Another receipt worker is already running.")
        return
    try:
        init()
        context = ssl.create_default_context()
        smtp_from = clean_header(os.environ["SMTP_FROM"])
        with connect() as con:
            rows = con.execute("SELECT * FROM outbox WHERE sent IS NULL ORDER BY rowid LIMIT 20").fetchall()
        for row in rows:
            message = EmailMessage()
            message["From"] = smtp_from
            message["To"] = clean_header(row["recipient"])
            invoice = clean_header(row["invoice"])
            message["Subject"] = "Duewell subscription receipt " + invoice
            domain = smtp_from.rsplit("@", 1)[-1]
            message["Message-ID"] = "<" + invoice + "@" + domain + ">"
            message.set_content(row["body"])
            with smtplib.SMTP_SSL(os.environ["SMTP_HOST"], int(os.getenv("SMTP_PORT", "465")),
                                  timeout=20, context=context) as smtp:
                smtp.login(os.environ["SMTP_USER"], os.environ["SMTP_PASSWORD"])
                smtp.send_message(message)
            with connect() as con:
                con.execute("UPDATE outbox SET sent=? WHERE invoice=?",
                            (datetime.now(timezone.utc).isoformat(), row["invoice"]))
    finally:
        lock.close()


if __name__ == "__main__":
    main()
