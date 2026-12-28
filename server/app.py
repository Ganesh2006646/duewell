"""Duewell private backend (Phase One + optional Phase Two voice adapter). Python 3.11+, stdlib only."""
import base64
import calendar
import hashlib
import json
import os
import re
import secrets
import sqlite3
import ssl
import threading
import time
from collections import deque
from contextlib import contextmanager
from datetime import date, datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import Request, urlopen
from xml.sax.saxutils import escape as xml_escape

DB = os.getenv("DUEWELL_DB", "duewell.sqlite3")
CLIENT = os.getenv("GOOGLE_CLIENT_ID", "")
SECRET = os.getenv("GOOGLE_CLIENT_SECRET", "")
BASE = os.getenv("PUBLIC_BASE_URL", "").rstrip("/")
OWNER = os.getenv("OWNER_GOOGLE_SUB", "")
OWNER_EMAIL = os.getenv("OWNER_EMAIL", "").strip().lower()
QR = os.getenv("OWNER_QR_FILE", "")
OWNER_UPI_ID = os.getenv("OWNER_UPI_ID", "").strip()
ZONE = timezone(timedelta(hours=5, minutes=30))

# Phase Two §5.3: Opt-in one-way TTS voice adapter (strictly disabled by default).
# Modes: "disabled" | "mock" | "twilio"
VOICE_MODE = os.getenv("VOICE_MODE", "disabled").strip().lower()
VOICE_COMPLIANCE_ACK = os.getenv("VOICE_COMPLIANCE_ACK", "").strip().lower() == "true"
VOICE_ALLOWED_NUMBERS = os.getenv("VOICE_ALLOWED_NUMBERS", "").strip()
TWILIO_ACCOUNT_SID = os.getenv("TWILIO_ACCOUNT_SID", "").strip()
TWILIO_AUTH_TOKEN = os.getenv("TWILIO_AUTH_TOKEN", "").strip()
TWILIO_FROM_NUMBER = os.getenv("TWILIO_FROM_NUMBER", "").strip()

SCHEMA = """
CREATE TABLE IF NOT EXISTS account(sub TEXT PRIMARY KEY,email TEXT NOT NULL,name TEXT NOT NULL DEFAULT '',picture TEXT NOT NULL DEFAULT '');
CREATE TABLE IF NOT EXISTS session(hash TEXT PRIMARY KEY, sub TEXT REFERENCES account, expires INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS auth(state TEXT PRIMARY KEY, poll TEXT UNIQUE, verifier TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'waiting', sub TEXT REFERENCES account, expires INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS subscription(id TEXT PRIMARY KEY,sub TEXT NOT NULL REFERENCES account,ref TEXT UNIQUE NOT NULL,
    status TEXT NOT NULL, created TEXT NOT NULL,start TEXT,end TEXT,invoice TEXT UNIQUE);
CREATE UNIQUE INDEX IF NOT EXISTS one_pending ON subscription(sub) WHERE status='Pending';
CREATE TABLE IF NOT EXISTS outbox(invoice TEXT PRIMARY KEY, recipient TEXT NOT NULL,body TEXT NOT NULL,sent TEXT);
CREATE TABLE IF NOT EXISTS voice_optout(sub TEXT NOT NULL REFERENCES account, receiver TEXT NOT NULL, created TEXT NOT NULL,
    PRIMARY KEY(sub, receiver));
CREATE TABLE IF NOT EXISTS voice_call(id TEXT PRIMARY KEY, sub TEXT NOT NULL REFERENCES account, receiver TEXT NOT NULL,
    loan_id TEXT NOT NULL, day TEXT NOT NULL, mode TEXT NOT NULL, status TEXT NOT NULL, provider_sid TEXT NOT NULL DEFAULT '',
    created TEXT NOT NULL, UNIQUE(sub, receiver, day));
CREATE TABLE IF NOT EXISTS rate_limit(bucket TEXT NOT NULL, ts INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS rate_limit_idx ON rate_limit(bucket, ts);
"""


def check_rate(key, limit, window_sec=60, con=None):
    """SQLite-backed sliding-window rate limiter (persists across restarts & workers)."""
    now = int(time.time())
    cutoff = now - window_sec
    def run(db_con):
        db_con.execute("DELETE FROM rate_limit WHERE ts<=?", (cutoff,))
        count = db_con.execute("SELECT COUNT(*) FROM rate_limit WHERE bucket=?", (key,)).fetchone()[0]
        if count >= limit:
            return False
        db_con.execute("INSERT INTO rate_limit(bucket,ts) VALUES (?,?)", (key, now))
        return True
    try:
        if con is not None:
            return run(con)
        with connect() as own:
            own.execute("BEGIN IMMEDIATE")
            return run(own)
    except sqlite3.Error:
        return True


def reset_rate_limits():
    with connect() as con:
        con.execute("DELETE FROM rate_limit")


@contextmanager
def connect():
    con = sqlite3.connect(DB, timeout=8)
    con.row_factory = sqlite3.Row
    con.execute("PRAGMA foreign_keys=ON")
    try:
        with con:
            yield con
    finally:
        con.close()


def init():
    with connect() as con:
        con.execute("PRAGMA journal_mode=WAL")
        con.executescript(SCHEMA)
        cols = {r[1] for r in con.execute("PRAGMA table_info(account)").fetchall()}
        if "name" not in cols:
            con.execute("ALTER TABLE account ADD COLUMN name TEXT NOT NULL DEFAULT ''")
        if "picture" not in cols:
            con.execute("ALTER TABLE account ADD COLUMN picture TEXT NOT NULL DEFAULT ''")


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def now_ist():
    return datetime.now(ZONE)


def today():
    return now_ist().date().isoformat()


def is_quiet_hours():
    hour = now_ist().hour
    return hour < 9 or hour >= 20


def add_months(day, months=3):
    year, month = divmod(day.year * 12 + day.month - 1 + months, 12)
    return date(year, month + 1, min(day.day, calendar.monthrange(year, month + 1)[1]))


def token(con, sub):
    raw = secrets.token_urlsafe(32)
    con.execute("INSERT INTO session VALUES (?,?,?)", (digest(raw), sub, int(time.time()) + 30 * 86400))
    return raw


def google_json(url, post=None, headers=None):
    request = Request(url, data=urlencode(post).encode() if post else None, headers=headers or {})
    with urlopen(request, timeout=12, context=ssl.create_default_context()) as response:
        return json.load(response)


def voice_config_status():
    if VOICE_MODE == "mock":
        return dict(enabled=True, mode="mock", maxPerDay=1, quietHoursIST="20:00-09:00", recording=False,
                    allowlistEnforced=bool(VOICE_ALLOWED_NUMBERS))
    if VOICE_MODE == "twilio":
        ready = bool(VOICE_COMPLIANCE_ACK and TWILIO_ACCOUNT_SID and TWILIO_AUTH_TOKEN and TWILIO_FROM_NUMBER)
        return dict(enabled=ready, mode="twilio" if ready else "disabled", maxPerDay=1,
                    quietHoursIST="20:00-09:00", recording=False, allowlistEnforced=bool(VOICE_ALLOWED_NUMBERS))
    return dict(enabled=False, mode="disabled", maxPerDay=1, quietHoursIST="20:00-09:00", recording=False,
                allowlistEnforced=bool(VOICE_ALLOWED_NUMBERS))


def voice_allowed_number(phone):
    if not VOICE_ALLOWED_NUMBERS:
        return True
    allowed = {p.strip() for p in VOICE_ALLOWED_NUMBERS.split(",") if p.strip()}
    return phone in allowed


def sanitize_speech(raw, max_len=40):
    cleaned = re.sub(r'[<>"&]', " ", str(raw or ""))
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    return cleaned[:max_len].strip()


def build_voice_script(language, include_amount, name="", amount=""):
    hi = str(language or "en").lower() == "hi"
    safe_name = sanitize_speech(name, 40)
    safe_amt = sanitize_speech(amount, 24)
    if include_amount and safe_name and safe_amt:
        if hi:
            return (f"Namaste {safe_name}, yeh Duewell ki taraf se bhugtan yaad-dilaane ka sandesh hai. "
                    f"{safe_amt} baki hai. Kripya us vyakti se sampark karein jinhone yeh sandesh bheja hai. Dhanyavaad.")
        return (f"Hello {safe_name}, this is a repayment reminder from Duewell. "
                f"{safe_amt} remains due. Please contact the person who sent this reminder. Thank you.")
    if hi:
        return ("Namaste, yeh Duewell ki taraf se bhugtan yaad-dilaane ka sandesh hai. "
                "Kripya us vyakti se sampark karein jinhone yeh sandesh bheja hai. Dhanyavaad.")
    return ("Hello, this is a repayment reminder from Duewell. "
            "Please contact the person who sent this reminder. Thank you.")


def build_one_way_twiml(script, language):
    # Strictly one-way playback and hangup: NO <Record>, NO <Gather>, NO transcription.
    voice_lang = "hi-IN" if str(language or "en").lower() == "hi" else "en-IN"
    return f'<Response><Say language="{voice_lang}">{xml_escape(script)}</Say><Hangup/></Response>'


def twilio_place_call(to_phone, twiml):
    url = f"https://api.twilio.com/2010-04-01/Accounts/{TWILIO_ACCOUNT_SID}/Calls.json"
    auth = base64.b64encode(f"{TWILIO_ACCOUNT_SID}:{TWILIO_AUTH_TOKEN}".encode()).decode()
    payload = urlencode({
        "To": to_phone,
        "From": TWILIO_FROM_NUMBER,
        "Twiml": twiml,
        "Record": "false",
    }).encode()
    req = Request(url, data=payload, headers={
        "Authorization": "Basic " + auth,
        "Content-Type": "application/x-www-form-urlencoded",
    })
    with urlopen(req, timeout=15, context=ssl.create_default_context()) as response:
        data = json.load(response)
        return str(data.get("sid", "")), str(data.get("status", "queued"))


def is_owner_row(sub, email):
    if OWNER and sub == OWNER:
        return True
    if OWNER_EMAIL and str(email or "").strip().lower() == OWNER_EMAIL:
        return True
    return False


def is_active_account(con, sub):
    acct = con.execute("SELECT email FROM account WHERE sub=?", (sub,)).fetchone()
    if acct and is_owner_row(sub, acct["email"]):
        return True
    row = con.execute(
        "SELECT 1 FROM subscription WHERE sub=? AND status='Approved' AND start<=? AND end>?",
        (sub, today(), today())).fetchone()
    return row is not None


def account_info(con, sub):
    acct = con.execute("SELECT email,name,picture FROM account WHERE sub=?", (sub,)).fetchone()
    email = acct["email"]
    name = acct["name"] if acct["name"] else email.split("@", 1)[0]
    picture = acct["picture"] or ""
    owner = is_owner_row(sub, email)
    rows = [dict(r) for r in con.execute("""SELECT subscription.id,ref,status,created,start,end,subscription.invoice,
            CASE WHEN outbox.sent IS NOT NULL THEN 'Sent' ELSE 'Queued' END AS receiptEmail
         FROM subscription LEFT JOIN outbox ON subscription.invoice=outbox.invoice
         WHERE sub=? ORDER BY created DESC,subscription.rowid DESC""", (sub,))]
    ends = [r["end"] for r in rows if r["status"] == "Approved" and r["start"] <= today() < r["end"]]
    for r in rows:
        if r["status"] == "Approved" and r["end"] <= today():
            r["status"] = "Expired"
    return dict(sub=sub, email=email, name=name, picture=picture, owner=owner, active=owner or bool(ends),
                end=max(ends, default=None), receipts=rows, qr=bool(QR and os.path.isfile(QR)),
                ownerUpiId=OWNER_UPI_ID, price=50,
                smtpConfigured=bool(os.getenv("SMTP_HOST")),
                voice=voice_config_status())


class APIError(Exception):
    def __init__(self, code, message):
        self.code, self.message = code, message


class Handler(BaseHTTPRequestHandler):
    timeout = 15

    def log_message(self, fmt, *args):
        # OAuth codes and state must stay out of access logs.
        return

    def send(self, status, obj, kind="application/json"):
        body = json.dumps(obj, ensure_ascii=False).encode() if kind == "application/json" else obj
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'")
        self.send_header("Referrer-Policy", "no-referrer")
        self.end_headers()
        self.wfile.write(body)

    def body(self):
        raw_len = self.headers.get("Content-Length", "0")
        if not raw_len.isdigit():
            raise APIError(400, "Invalid Content-Length.")
        size = int(raw_len)
        if not 0 < size <= 8192:
            raise APIError(400, "Invalid request size.")
        buf = self.rfile.read(size)
        if len(buf) != size:
            raise APIError(400, "Incomplete request body.")
        result = json.loads(buf)
        if not isinstance(result, dict):
            raise APIError(400, "Object required.")
        return result

    def sub(self, con):
        value = self.headers.get("Authorization", "")
        if not value.startswith("Bearer ") or len(value) > 120:
            raise APIError(401, "Sign in again.")
        result = con.execute("SELECT sub FROM session WHERE hash=? AND expires>?",
                             (digest(value[7:]), int(time.time()))).fetchone()
        if not result:
            raise APIError(401, "Sign in again.")
        return result[0]

    def oauth(self, path, query):
        if not (CLIENT and SECRET and BASE.startswith("https://")):
            raise APIError(503, "Google sign-in has not been configured.")
        client_ip = self.client_address[0] if self.client_address else "unknown"
        if not check_rate("oauth:" + client_ip, 60):
            raise APIError(429, "Too many sign-in attempts. Wait a minute and try again.")
        now = int(time.time())
        if path == "/auth/start" and self.command == "POST":
            state, poll, verifier = [secrets.token_urlsafe(32) for _ in range(3)]
            with connect() as con:
                con.execute("DELETE FROM auth WHERE expires<=?", (now,))
                con.execute("DELETE FROM session WHERE expires<=?", (now,))
                con.execute("INSERT INTO auth(state,poll,verifier,expires) VALUES (?,?,?,?)",
                            (digest(state), digest(poll), verifier, now + 600))
            challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
            args = dict(client_id=CLIENT, redirect_uri=BASE + "/auth/callback", response_type="code",
                        scope="openid email profile", state=state, code_challenge=challenge, code_challenge_method="S256",
                        prompt="select_account")
            return self.send(200, dict(url="https://accounts.google.com/o/oauth2/v2/auth?" + urlencode(args), poll=poll))
        if path == "/auth/callback" and self.command == "GET":
            raw_state = query.get("state", [""])[0]
            if not raw_state:
                raise APIError(400, "Missing sign-in state.")
            state = digest(raw_state)
            with connect() as con:
                con.execute("BEGIN IMMEDIATE")
                row = con.execute("SELECT verifier FROM auth WHERE state=? AND status='waiting' AND expires>?",
                                  (state, now)).fetchone()
                if not row:
                    raise APIError(400, "Sign-in expired or already used.")
                con.execute("UPDATE auth SET status='working' WHERE state=?", (state,))
            try:
                code = query.get("code", [""])[0]
                if not code:
                    raise ValueError("Google access declined")
                data = google_json("https://oauth2.googleapis.com/token",
                                   dict(code=code, client_id=CLIENT, client_secret=SECRET,
                                        redirect_uri=BASE + "/auth/callback",
                                        grant_type="authorization_code", code_verifier=row["verifier"]))
                info = google_json("https://openidconnect.googleapis.com/v1/userinfo",
                                   headers={"Authorization": "Bearer " + data["access_token"]})
                if info.get("email_verified") is not True or not info.get("sub") or not info.get("email", "").lower().endswith("@gmail.com"):
                    raise ValueError("A verified Gmail account is required.")
                with connect() as con:
                    con.execute("""INSERT INTO account(sub,email,name,picture) VALUES (?,?,?,?)
                                   ON CONFLICT(sub) DO UPDATE SET email=excluded.email,name=excluded.name,picture=excluded.picture""",
                                (info["sub"], info["email"], str(info.get("name", ""))[:100], str(info.get("picture", ""))[:300]))
                    con.execute("UPDATE auth SET status='ready',sub=? WHERE state=?", (info["sub"], state))
                return self.send(200, b"Google sign-in completed. Return to Duewell and tap Finish sign-in.", "text/plain; charset=utf-8")
            except (KeyError, ValueError, OSError):
                with connect() as con:
                    con.execute("UPDATE auth SET status='failed' WHERE state=?", (state,))
                raise APIError(400, "Google sign-in failed. Use a verified Gmail account and try again.")
        if path == "/auth/finish" and self.command == "POST":
            raw_poll = str(self.body().get("poll", ""))
            if not raw_poll:
                raise APIError(400, "Missing sign-in poll token.")
            poll = digest(raw_poll)
            with connect() as con:
                con.execute("BEGIN IMMEDIATE")
                row = con.execute("SELECT sub,status FROM auth WHERE poll=? AND expires>?", (poll, now)).fetchone()
                if not row or row["status"] == "failed":
                    raise APIError(400, "Sign-in expired or failed. Start again.")
                if row["status"] != "ready":
                    return self.send(202, {"waiting": True})
                con.execute("DELETE FROM auth WHERE poll=?", (poll,))
                answer = dict(token=token(con, row["sub"]), profile=account_info(con, row["sub"]))
            return self.send(200, answer)
        raise APIError(404, "Unknown sign-in route.")

    def route(self):
        parsed = urlsplit(self.path)
        path = parsed.path
        if path in ("/health", "/healthz") and self.command == "GET":
            return self.send(200, dict(status="ok"))
        if path.startswith("/auth/"):
            return self.oauth(path, parse_qs(parsed.query))
        data = self.body() if self.command == "POST" and path != "/logout" else {}
        result = None
        with connect() as con:
            if self.command == "POST":
                con.execute("BEGIN IMMEDIATE")
            sub = self.sub(con)
            if (self.command, path) == ("GET", "/me"):
                result = account_info(con, sub)
            elif (self.command, path) == ("POST", "/logout"):
                con.execute("DELETE FROM session WHERE hash=?", (digest(self.headers["Authorization"][7:]),))
                result = {"ok": True}
            elif (self.command, path) == ("GET", "/qr") and QR and os.path.isfile(QR):
                with open(QR, "rb") as image:
                    content = image.read(1048577)
                if len(content) > 1048576 or not content.startswith(b"\x89PNG\r\n\x1a\n"):
                    raise APIError(503, "QR file must be PNG, up to 1 MB.")
                return self.send(200, content, "image/png")
            elif (self.command, path) == ("POST", "/submit"):
                if not check_rate("submit:" + sub, 30, con=con):
                    raise APIError(429, "Too many submissions. Wait a minute and try again.")
                if not QR or not os.path.isfile(QR):
                    raise APIError(503, "Owner payment QR is unavailable.")
                reference = str(data.get("ref", "")).strip().upper()
                if not re.fullmatch(r"[A-Z0-9-]{6,32}", reference):
                    raise APIError(400, "Enter the UPI transaction reference (6–32 characters).")
                try:
                    con.execute("INSERT INTO subscription(id,sub,ref,status,created) VALUES (?,?,?,'Pending',?)",
                                (secrets.token_hex(16), sub, reference, datetime.now(timezone.utc).isoformat()))
                except sqlite3.IntegrityError:
                    prior = con.execute("SELECT id,sub FROM subscription WHERE ref=?", (reference,)).fetchone()
                    if not prior or prior["sub"] != sub:
                        raise APIError(409, "Reference is already used or you already have a pending request.")
                result = account_info(con, sub)
            elif path.startswith("/voice/"):
                result = self.voice_route(con, sub, path, data)
            elif path.startswith("/admin/"):
                acct_row = con.execute("SELECT email FROM account WHERE sub=?", (sub,)).fetchone()
                if not acct_row or not is_owner_row(sub, acct_row["email"]):
                    raise APIError(403, "Owner access required.")
                if (self.command, path) == ("GET", "/admin/pending"):
                    rows = con.execute("""SELECT subscription.id,ref,email,created FROM subscription
                                   JOIN account USING(sub) WHERE status='Pending' ORDER BY created""")
                    result = dict(requests=[dict(r) for r in rows])
                elif (self.command, path) == ("POST", "/admin/review"):
                    decision = data.get("decision")
                    if decision not in ("Approved", "Rejected"):
                        raise APIError(400, "Invalid review decision.")
                    row = con.execute("""SELECT subscription.*,email FROM subscription JOIN account USING(sub)
                                    WHERE id=?""", (str(data.get("id")),)).fetchone()
                    if not row:
                        raise APIError(404, "Request not found.")
                    if row["status"] not in ("Pending", decision):
                        raise APIError(409, "Request already reviewed.")
                    if row["status"] == "Pending" and decision == "Rejected":
                        con.execute("UPDATE subscription SET status='Rejected' WHERE id=?", (row["id"],))
                    if row["status"] == "Pending" and decision == "Approved":
                        end = con.execute("SELECT MAX(end) FROM subscription WHERE sub=? AND status='Approved'",
                                          (row["sub"],)).fetchone()[0]
                        start = max(today(), end or "")
                        end = add_months(date.fromisoformat(start)).isoformat()
                        invoice = "DW-" + secrets.token_hex(12).upper()
                        con.execute("UPDATE subscription SET status='Approved',start=?,end=?,invoice=? WHERE id=?",
                                    (start, end, invoice, row["id"]))
                        receipt = (f"Duewell subscription receipt\nPrice: INR 50\nUPI reference: {row['ref']}\n"
                                   f"Invoice: {invoice}\nStart: {start}\nEnd (exclusive): {end}\n"
                                   "Dates use India Standard Time.")
                        con.execute("INSERT INTO outbox(invoice,recipient,body) VALUES (?,?,?)",
                                    (invoice, row["email"], receipt))
                    result = {"ok": True}
            if result is None:
                raise APIError(404, "Unknown route.")
        self.send(200, result)

    def voice_route(self, con, sub, path, data):
        if (self.command, path) == ("GET", "/voice/status"):
            return voice_config_status()
        if (self.command, path) == ("GET", "/voice/history"):
            rows = con.execute(
                "SELECT id,receiver,loan_id AS loanId,day,mode,status,provider_sid AS sid,created "
                "FROM voice_call WHERE sub=? ORDER BY created DESC LIMIT 30", (sub,))
            return dict(calls=[dict(r) for r in rows])
        if (self.command, path) == ("POST", "/voice/optout"):
            phone = str(data.get("phone", "")).strip()
            if not re.fullmatch(r"\+[1-9][0-9]{7,14}", phone):
                raise APIError(400, "Valid E.164 phone number required.")
            con.execute("INSERT OR IGNORE INTO voice_optout(sub,receiver,created) VALUES (?,?,?)",
                        (sub, phone, datetime.now(timezone.utc).isoformat()))
            return {"ok": True}
        if (self.command, path) == ("POST", "/voice/remind"):
            if not check_rate("voice:" + sub, 30, con=con):
                raise APIError(429, "Too many voice requests. Wait a minute.")
            if not is_active_account(con, sub):
                raise APIError(403, "An active subscription is required.")
            cfg = voice_config_status()
            if not cfg["enabled"]:
                raise APIError(503, "Automated voice adapter is disabled. Use device dialer or configure a compliant provider.")
            if data.get("consent") is not True:
                raise APIError(400, "Explicit voice reminder consent is required.")
            phone = str(data.get("phone", "")).strip()
            if not re.fullmatch(r"\+[1-9][0-9]{7,14}", phone):
                raise APIError(400, "Valid E.164 phone number required.")
            if not voice_allowed_number(phone):
                raise APIError(403, "Number is not in the verified test allowlist.")
            loan_id = str(data.get("loanId", "")).strip()
            if not loan_id or len(loan_id) > 64:
                raise APIError(400, "Valid loanId required.")
            optout = con.execute("SELECT 1 FROM voice_optout WHERE sub=? AND receiver=?", (sub, phone)).fetchone()
            if optout:
                raise APIError(409, "Recipient opted out of voice reminders.")
            if is_quiet_hours():
                raise APIError(409, "Voice reminders are blocked during quiet hours (20:00–09:00 IST).")
            day = today()
            if data.get("clientDay") and data.get("clientDay") != day:
                raise APIError(409, "Client date does not match server IST date.")
            language = "hi" if str(data.get("language", "en")).lower() == "hi" else "en"
            include_amount = data.get("includeAmount") is True
            script = build_voice_script(language, include_amount, data.get("name", ""), data.get("amount", ""))
            call_id = secrets.token_hex(16)
            now_iso = datetime.now(timezone.utc).isoformat()
            try:
                con.execute(
                    "INSERT INTO voice_call(id,sub,receiver,loan_id,day,mode,status,provider_sid,created) "
                    "VALUES (?,?,?,?,?,?,?,?,?)",
                    (call_id, sub, phone, loan_id, day, cfg["mode"], "Dispatching", "", now_iso))
            except sqlite3.IntegrityError:
                raise APIError(409, "Daily cap reached: max 1 voice reminder per destination per IST day.")
            if cfg["mode"] == "mock":
                sid = "MOCK-" + secrets.token_hex(6).upper()
                status = "MockCompleted"
            else:
                twiml = build_one_way_twiml(script, language)
                try:
                    sid, status = twilio_place_call(phone, twiml)
                except (OSError, ValueError):
                    con.execute("UPDATE voice_call SET status='Failed' WHERE id=?", (call_id,))
                    raise APIError(502, "Voice provider failed to initiate the call.")
            con.execute("UPDATE voice_call SET status=?,provider_sid=? WHERE id=?", (status, sid, call_id))
            return dict(id=call_id, mode=cfg["mode"], status=status, sid=sid, recording=False, maxPerDay=1)
        return None

    def handle_request(self):
        try:
            self.route()
        except APIError as exc:
            self.send(exc.code, dict(error=exc.message))
        except (ValueError, TypeError):
            self.send(400, dict(error="Invalid request."))
        except sqlite3.Error:
            self.send(503, dict(error="Service temporarily unavailable."))
        except (BrokenPipeError, ConnectionResetError, TimeoutError):
            pass

    do_GET = handle_request
    do_POST = handle_request


if __name__ == "__main__":
    os.umask(0o077)
    init()
    host = os.getenv("BIND_HOST", "127.0.0.1")
    listen = int(os.getenv("PORT", "8765"))
    ThreadingHTTPServer((host, listen), Handler).serve_forever()
