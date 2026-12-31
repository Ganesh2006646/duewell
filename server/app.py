"""Duewell backend (v0.6.0): Google OAuth, strict paywall, promo codes, hosted Owner Admin Console, and voice adapter. Python 3.11+, stdlib only."""
import base64
import calendar
import hashlib
import json
import os
import re
import secrets
import sqlite3
import ssl
import time
from contextlib import contextmanager
from datetime import date, datetime, timedelta, timezone
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlencode, urlsplit
from urllib.request import Request, urlopen
from xml.sax.saxutils import escape as xml_escape

import admin_ui

DB = os.getenv("DUEWELL_DB", "duewell.sqlite3")
CLIENT = os.getenv("GOOGLE_CLIENT_ID", "")
SECRET = os.getenv("GOOGLE_CLIENT_SECRET", "")
BASE = os.getenv("PUBLIC_BASE_URL", "").rstrip("/")
OWNER = os.getenv("OWNER_GOOGLE_SUB", "")
OWNER_EMAIL = os.getenv("OWNER_EMAIL", "").strip().lower()
QR = os.getenv("OWNER_QR_FILE", "")
OWNER_UPI_ID = os.getenv("OWNER_UPI_ID", "").strip()
ZONE = timezone(timedelta(hours=5, minutes=30))
COOKIE_NAME = "duewell_admin"

VOICE_MODE = os.getenv("VOICE_MODE", "disabled").strip().lower()
VOICE_COMPLIANCE_ACK = os.getenv("VOICE_COMPLIANCE_ACK", "").strip().lower() == "true"
VOICE_ALLOWED_NUMBERS = os.getenv("VOICE_ALLOWED_NUMBERS", "").strip()
TWILIO_ACCOUNT_SID = os.getenv("TWILIO_ACCOUNT_SID", "").strip()
TWILIO_AUTH_TOKEN = os.getenv("TWILIO_AUTH_TOKEN", "").strip()
TWILIO_FROM_NUMBER = os.getenv("TWILIO_FROM_NUMBER", "").strip()

SCHEMA = """
CREATE TABLE IF NOT EXISTS account(
    sub TEXT PRIMARY KEY,
    email TEXT NOT NULL,
    name TEXT NOT NULL DEFAULT '',
    picture TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS session(
    hash TEXT PRIMARY KEY,
    sub TEXT REFERENCES account,
    expires INTEGER NOT NULL,
    csrf TEXT NOT NULL DEFAULT ''
);
CREATE TABLE IF NOT EXISTS auth(
    state TEXT PRIMARY KEY,
    poll TEXT UNIQUE,
    verifier TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'waiting',
    sub TEXT REFERENCES account,
    expires INTEGER NOT NULL,
    mode TEXT NOT NULL DEFAULT 'app'
);
CREATE TABLE IF NOT EXISTS subscription(
    id TEXT PRIMARY KEY,
    sub TEXT NOT NULL REFERENCES account,
    ref TEXT UNIQUE NOT NULL,
    status TEXT NOT NULL,
    created TEXT NOT NULL,
    start TEXT,
    end TEXT,
    invoice TEXT UNIQUE,
    amount_paise INTEGER NOT NULL DEFAULT 5000,
    discount_paise INTEGER NOT NULL DEFAULT 0,
    payable_paise INTEGER NOT NULL DEFAULT 5000,
    promo_code TEXT NOT NULL DEFAULT '',
    plan_months INTEGER NOT NULL DEFAULT 3,
    plan_days INTEGER NOT NULL DEFAULT 0,
    reject_reason TEXT NOT NULL DEFAULT '',
    reviewed_at TEXT NOT NULL DEFAULT ''
);
CREATE UNIQUE INDEX IF NOT EXISTS one_pending ON subscription(sub) WHERE status='Pending';
CREATE TABLE IF NOT EXISTS settings(
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS promo_code(
    code TEXT PRIMARY KEY,
    discount_type TEXT NOT NULL,
    value INTEGER NOT NULL,
    max_uses INTEGER NOT NULL DEFAULT 0,
    used_count INTEGER NOT NULL DEFAULT 0,
    expires TEXT NOT NULL DEFAULT '',
    active INTEGER NOT NULL DEFAULT 1,
    note TEXT NOT NULL DEFAULT '',
    created TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS promo_redemption(
    id TEXT PRIMARY KEY,
    code TEXT NOT NULL REFERENCES promo_code(code),
    sub TEXT NOT NULL REFERENCES account(sub),
    subscription_id TEXT NOT NULL DEFAULT '',
    discount_paise INTEGER NOT NULL DEFAULT 0,
    created TEXT NOT NULL,
    UNIQUE(code, sub)
);
CREATE TABLE IF NOT EXISTS outbox(
    invoice TEXT PRIMARY KEY,
    recipient TEXT NOT NULL,
    body TEXT NOT NULL,
    sent TEXT
);
CREATE TABLE IF NOT EXISTS voice_optout(
    sub TEXT NOT NULL REFERENCES account,
    receiver TEXT NOT NULL,
    created TEXT NOT NULL,
    PRIMARY KEY(sub, receiver)
);
CREATE TABLE IF NOT EXISTS voice_call(
    id TEXT PRIMARY KEY,
    sub TEXT NOT NULL REFERENCES account,
    receiver TEXT NOT NULL,
    loan_id TEXT NOT NULL,
    day TEXT NOT NULL,
    mode TEXT NOT NULL,
    status TEXT NOT NULL,
    provider_sid TEXT NOT NULL DEFAULT '',
    created TEXT NOT NULL,
    UNIQUE(sub, receiver, day)
);
CREATE TABLE IF NOT EXISTS rate_limit(bucket TEXT NOT NULL, ts INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS rate_limit_idx ON rate_limit(bucket, ts);
"""

DEFAULT_SETTINGS = {
    "price_inr": "50",
    "plan_months": "3",
    "plan_label": "Duewell Pro",
    "owner_payee": "Duewell",
}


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
    con = sqlite3.connect(DB, timeout=10)
    con.row_factory = sqlite3.Row
    con.execute("PRAGMA foreign_keys=ON")
    try:
        with con:
            yield con
    finally:
        con.close()


def _ensure_column(con, table, col, definition):
    cols = {r[1] for r in con.execute(f"PRAGMA table_info({table})").fetchall()}
    if col not in cols:
        con.execute(f"ALTER TABLE {table} ADD COLUMN {col} {definition}")


def init():
    with connect() as con:
        con.execute("PRAGMA journal_mode=WAL")
        con.executescript(SCHEMA)
        _ensure_column(con, "account", "name", "TEXT NOT NULL DEFAULT ''")
        _ensure_column(con, "account", "picture", "TEXT NOT NULL DEFAULT ''")
        _ensure_column(con, "session", "csrf", "TEXT NOT NULL DEFAULT ''")
        _ensure_column(con, "auth", "mode", "TEXT NOT NULL DEFAULT 'app'")
        _ensure_column(con, "subscription", "amount_paise", "INTEGER NOT NULL DEFAULT 5000")
        _ensure_column(con, "subscription", "discount_paise", "INTEGER NOT NULL DEFAULT 0")
        _ensure_column(con, "subscription", "payable_paise", "INTEGER NOT NULL DEFAULT 5000")
        _ensure_column(con, "subscription", "promo_code", "TEXT NOT NULL DEFAULT ''")
        _ensure_column(con, "subscription", "plan_months", "INTEGER NOT NULL DEFAULT 3")
        _ensure_column(con, "subscription", "plan_days", "INTEGER NOT NULL DEFAULT 0")
        _ensure_column(con, "subscription", "reject_reason", "TEXT NOT NULL DEFAULT ''")
        _ensure_column(con, "subscription", "reviewed_at", "TEXT NOT NULL DEFAULT ''")
        for k, v in DEFAULT_SETTINGS.items():
            con.execute("INSERT OR IGNORE INTO settings(key,value) VALUES (?,?)", (k, v))
        if OWNER_UPI_ID:
            con.execute("INSERT OR IGNORE INTO settings(key,value) VALUES ('owner_upi_id',?)", (OWNER_UPI_ID,))


def app_settings(con):
    rows = {r["key"]: r["value"] for r in con.execute("SELECT key,value FROM settings").fetchall()}
    try:
        price_inr = max(1, int(rows.get("price_inr", "50")))
    except ValueError:
        price_inr = 50
    try:
        plan_months = max(1, min(24, int(rows.get("plan_months", "3"))))
    except ValueError:
        plan_months = 3
    upi = rows.get("owner_upi_id", "") or OWNER_UPI_ID
    payee = rows.get("owner_payee", "Duewell") or "Duewell"
    label = rows.get("plan_label", "Duewell Pro") or "Duewell Pro"
    return dict(ownerUpiId=upi, ownerPayee=payee, priceInr=price_inr, pricePaise=price_inr * 100,
                planMonths=plan_months, planLabel=label)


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
    csrf = secrets.token_urlsafe(24)
    con.execute("INSERT INTO session(hash,sub,expires,csrf) VALUES (?,?,?,?)",
                (digest(raw), sub, int(time.time()) + 30 * 86400, csrf))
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
    lang = str(language or "te").lower()
    safe_name = sanitize_speech(name, 40)
    safe_amt = sanitize_speech(amount, 24)
    if lang == "en":
        if include_amount and safe_name and safe_amt:
            return (f"Hello {safe_name}, this is a repayment reminder from Duewell. "
                    f"{safe_amt} remains due. Please contact the person who sent this reminder. Thank you.")
        return ("Hello, this is a repayment reminder from Duewell. "
                "Please contact the person who sent this reminder. Thank you.")
    if lang == "hi":
        if include_amount and safe_name and safe_amt:
            return (f"Namaste {safe_name}, yeh Duewell ki taraf se bhugtan yaad-dilaane ka sandesh hai. "
                    f"{safe_amt} baki hai. Kripya us vyakti se sampark karein jinhone yeh sandesh bheja hai. Dhanyavaad.")
        return ("Namaste, yeh Duewell ki taraf se bhugtan yaad-dilaane ka sandesh hai. "
                "Kripya us vyakti se sampark karein jinhone yeh sandesh bheja hai. Dhanyavaad.")
    if include_amount and safe_name and safe_amt:
        return (f"Namaskaram {safe_name} garu, idi Duewell nundi chinna repayment reminder. "
                f"Inka {safe_amt} balance pending undi. Kudirinappudu pampandi leda mee friend ni contact cheyandi. Dhanyavadalu.")
    return ("Namaskaram, idi Duewell nundi chinna repayment reminder. "
            "Dayachesi ee message pampina mee friend ni oka saari contact cheyandi. Dhanyavadalu.")


def build_one_way_twiml(script, language):
    lang = str(language or "te").lower()
    if lang == "hi":
        voice_attr = 'language="hi-IN" voice="Google.hi-IN-Standard-A"'
    elif lang == "en":
        voice_attr = 'language="en-IN" voice="Google.en-IN-Standard-A"'
    else:
        voice_attr = 'language="te-IN" voice="Google.te-IN-Standard-A"'
    return f'<Response><Say {voice_attr}>{xml_escape(script)}</Say><Hangup/></Response>'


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
        "SELECT 1 FROM subscription WHERE sub=? AND status='Approved' AND start IS NOT NULL AND end IS NOT NULL AND start<=? AND end>?",
        (sub, today(), today())).fetchone()
    return row is not None


def _fmt_inr_num(paise):
    val = (paise or 0) / 100.0
    return int(val) if val == int(val) else round(val, 2)


def eval_promo(con, raw_code, sub, base_paise, plan_months):
    code = str(raw_code or "").strip().upper()
    if not re.fullmatch(r"[A-Z0-9_-]{3,24}", code):
        raise APIError(400, "Promo code must be 3–24 letters, digits, _ or -.")
    row = con.execute("SELECT * FROM promo_code WHERE code=?", (code,)).fetchone()
    if not row:
        raise APIError(404, "Promo code not found.")
    if not row["active"]:
        raise APIError(400, "Promo code is currently paused.")
    if row["expires"] and today() > row["expires"]:
        raise APIError(400, "Promo code has expired.")
    if row["max_uses"] > 0 and row["used_count"] >= row["max_uses"]:
        raise APIError(400, "Promo code usage limit reached.")
    used = con.execute("SELECT 1 FROM promo_redemption WHERE code=? AND sub=?", (code, sub)).fetchone()
    if used:
        raise APIError(409, "You have already used this promo code.")

    dtype = row["discount_type"]
    val = int(row["value"])
    grant_days = 0
    if dtype == "percent":
        pct = max(0, min(100, val))
        discount_paise = min(base_paise, (base_paise * pct + 50) // 100)
        payable_paise = max(0, base_paise - discount_paise)
        summary = f"{pct}% off applied"
    elif dtype == "flat":
        discount_paise = min(base_paise, max(0, val * 100))
        payable_paise = max(0, base_paise - discount_paise)
        summary = f"₹{val} off applied"
    elif dtype == "free_days":
        discount_paise = base_paise
        payable_paise = 0
        grant_days = max(1, min(365, val))
        summary = f"{grant_days} days free access"
    else:
        raise APIError(400, "Unsupported promo code type.")

    return dict(
        valid=True,
        code=code,
        discountType=dtype,
        value=val,
        basePaise=base_paise,
        baseInr=_fmt_inr_num(base_paise),
        discountPaise=discount_paise,
        discountInr=_fmt_inr_num(discount_paise),
        payablePaise=payable_paise,
        payableInr=_fmt_inr_num(payable_paise),
        freeActivation=(payable_paise == 0),
        grantDays=grant_days,
        planMonths=plan_months,
        note=row["note"],
        message=summary,
    )


def account_info(con, sub):
    cfg = app_settings(con)
    acct = con.execute("SELECT email,name,picture FROM account WHERE sub=?", (sub,)).fetchone()
    email = acct["email"]
    name = acct["name"] if acct["name"] else email.split("@", 1)[0]
    picture = acct["picture"] or ""
    owner = is_owner_row(sub, email)
    rows = [dict(r) for r in con.execute("""SELECT subscription.id,ref,status,created,start,end,subscription.invoice,
            amount_paise,discount_paise,payable_paise,promo_code,plan_months,plan_days,reject_reason,reviewed_at,
            CASE WHEN outbox.sent IS NOT NULL THEN 'Sent' ELSE 'Queued' END AS receiptEmail
         FROM subscription LEFT JOIN outbox ON subscription.invoice=outbox.invoice
         WHERE sub=? ORDER BY created DESC,subscription.rowid DESC""", (sub,))]
    ends = [r["end"] for r in rows if r["status"] == "Approved" and r["start"] and r["end"] and r["start"] <= today() < r["end"]]
    pending = any(r["status"] == "Pending" for r in rows)
    clean_receipts = []
    for r in rows:
        status = r["status"]
        if status == "Approved" and r["end"] and r["end"] <= today():
            status = "Expired"
        clean_receipts.append(dict(
            id=r["id"],
            ref=r["ref"],
            status=status,
            created=r["created"],
            start=r["start"],
            end=r["end"],
            invoice=r["invoice"],
            receiptEmail=r["receiptEmail"],
            amountInr=_fmt_inr_num(r["amount_paise"]),
            discountInr=_fmt_inr_num(r["discount_paise"]),
            payableInr=_fmt_inr_num(r["payable_paise"]),
            promoCode=r["promo_code"] or "",
            rejectReason=r["reject_reason"] or "",
        ))
    return dict(
        sub=sub,
        email=email,
        name=name,
        picture=picture,
        owner=owner,
        active=owner or bool(ends),
        pending=pending,
        end=max(ends, default=None),
        receipts=clean_receipts,
        qr=bool(QR and os.path.isfile(QR)),
        ownerUpiId=cfg["ownerUpiId"],
        ownerPayee=cfg["ownerPayee"],
        price=cfg["priceInr"],
        pricePaise=cfg["pricePaise"],
        planMonths=cfg["planMonths"],
        planLabel=cfg["planLabel"],
        smtpConfigured=bool(os.getenv("SMTP_HOST")),
        voice=voice_config_status(),
    )


def admin_overview(con):
    cfg = app_settings(con)
    cur = today()
    pending_rows = con.execute("""SELECT subscription.*, account.email, account.name
        FROM subscription JOIN account USING(sub) WHERE status='Pending' ORDER BY created""").fetchall()
    pending = [dict(
        id=r["id"], sub=r["sub"], email=r["email"], name=r["name"] or r["email"].split("@", 1)[0],
        ref=r["ref"], created=r["created"], amountInr=_fmt_inr_num(r["amount_paise"]),
        discountInr=_fmt_inr_num(r["discount_paise"]), payableInr=_fmt_inr_num(r["payable_paise"]),
        promoCode=r["promo_code"] or "", planMonths=r["plan_months"]
    ) for r in pending_rows]

    recent_rows = con.execute("""SELECT subscription.*, account.email, account.name
        FROM subscription JOIN account USING(sub) WHERE status!='Pending' ORDER BY reviewed_at DESC, created DESC LIMIT 40""").fetchall()
    recent = [dict(
        id=r["id"], email=r["email"], ref=r["ref"], status=r["status"],
        start=r["start"] or "", end=r["end"] or "", promoCode=r["promo_code"] or "",
        payableInr=_fmt_inr_num(r["payable_paise"]), rejectReason=r["reject_reason"] or "",
        reviewedAt=r["reviewed_at"] or r["created"]
    ) for r in recent_rows]

    accts = con.execute("SELECT sub,email,name FROM account ORDER BY email").fetchall()
    members = []
    active_count = 0
    for a in accts:
        is_own = is_owner_row(a["sub"], a["email"])
        end_row = con.execute(
            "SELECT MAX(end) FROM subscription WHERE sub=? AND status='Approved' AND start<=? AND end>?",
            (a["sub"], cur, cur)).fetchone()
        active_end = end_row[0] if end_row and end_row[0] else ""
        is_act = is_own or bool(active_end)
        if is_act and not is_own:
            active_count += 1
        members.append(dict(
            sub=a["sub"], email=a["email"], name=a["name"] or a["email"].split("@", 1)[0],
            owner=is_own, active=is_act, end=active_end
        ))

    promo_rows = con.execute("SELECT * FROM promo_code ORDER BY active DESC, created DESC").fetchall()
    promos = [dict(
        code=p["code"], discountType=p["discount_type"], value=p["value"],
        maxUses=p["max_uses"], usedCount=p["used_count"], expires=p["expires"],
        active=bool(p["active"]), note=p["note"], created=p["created"]
    ) for p in promo_rows]

    rev_paise = con.execute("SELECT COALESCE(SUM(payable_paise),0) FROM subscription WHERE status='Approved'").fetchone()[0]
    promo_uses = con.execute("SELECT COUNT(*) FROM promo_redemption").fetchone()[0]

    return dict(
        kpis=dict(
            pendingCount=len(pending),
            activeMembers=active_count,
            totalUsers=len(members),
            approvedRevenueInr=_fmt_inr_num(rev_paise),
            promoRedemptions=promo_uses,
        ),
        pending=pending,
        recent=recent,
        members=members,
        promos=promos,
        settings=cfg,
        qrAvailable=bool(QR and os.path.isfile(QR)),
    )


class APIError(Exception):
    def __init__(self, code, message):
        self.code, self.message = code, message


class Handler(BaseHTTPRequestHandler):
    timeout = 15

    def log_message(self, fmt, *args):
        return

    def send(self, status, obj, kind="application/json", extra_headers=None, csp=None):
        if kind == "application/json":
            body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        elif isinstance(obj, str):
            body = obj.encode("utf-8")
        else:
            body = obj
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Content-Security-Policy", csp or "default-src 'none'; frame-ancestors 'none'")
        self.send_header("Referrer-Policy", "no-referrer")
        if extra_headers:
            for k, v in extra_headers.items():
                self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def send_html(self, status, html, extra_headers=None):
        csp = ("default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; "
               "img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; form-action 'self'")
        self.send(status, html, "text/html; charset=utf-8", extra_headers=extra_headers, csp=csp)

    def redirect(self, location, cookie_header=None):
        self.send_response(302)
        self.send_header("Location", location)
        self.send_header("Cache-Control", "no-store")
        if cookie_header:
            self.send_header("Set-Cookie", cookie_header)
        self.end_headers()

    def body(self):
        raw_len = self.headers.get("Content-Length", "0")
        if not raw_len.isdigit():
            raise APIError(400, "Invalid Content-Length.")
        size = int(raw_len)
        if not 0 < size <= 16384:
            raise APIError(400, "Invalid request size.")
        buf = self.rfile.read(size)
        if len(buf) != size:
            raise APIError(400, "Incomplete request body.")
        result = json.loads(buf)
        if not isinstance(result, dict):
            raise APIError(400, "Object required.")
        return result

    def _extract_auth(self):
        value = self.headers.get("Authorization", "")
        if value.startswith("Bearer ") and len(value) <= 120:
            return value[7:], False
        cookie_raw = self.headers.get("Cookie", "")
        if cookie_raw:
            c = SimpleCookie()
            try:
                c.load(cookie_raw)
            except Exception:
                return "", False
            if COOKIE_NAME in c:
                val = c[COOKIE_NAME].value
                if val and len(val) <= 120:
                    return val, True
        return "", False

    def auth_session(self, con, require_csrf=False):
        raw, via_cookie = self._extract_auth()
        if not raw:
            raise APIError(401, "Sign in again.")
        row = con.execute("SELECT sub,csrf FROM session WHERE hash=? AND expires>?",
                          (digest(raw), int(time.time()))).fetchone()
        if not row:
            raise APIError(401, "Sign in again.")
        if via_cookie and require_csrf:
            sent_csrf = self.headers.get("X-CSRF-Token", "")
            if not row["csrf"] or not secrets.compare_digest(sent_csrf, row["csrf"]):
                raise APIError(403, "Invalid CSRF token.")
        return row["sub"], row["csrf"], raw, via_cookie

    def _cookie_str(self, raw_token, max_age=30 * 86400):
        secure = "; Secure" if BASE.startswith("https://") else ""
        return f"{COOKIE_NAME}={raw_token}; Path=/; HttpOnly; SameSite=Lax; Max-Age={max_age}{secure}"

    def oauth(self, path, query):
        if not (CLIENT and SECRET and BASE.startswith("https://")):
            raise APIError(503, "Google sign-in has not been configured.")
        client_ip = self.client_address[0] if self.client_address else "unknown"
        if not check_rate("oauth:" + client_ip, 60):
            raise APIError(429, "Too many sign-in attempts. Wait a minute and try again.")
        now = int(time.time())
        if path == "/auth/start" and self.command == "POST":
            payload = self.body()
            mode = "admin" if str(payload.get("mode", "app")) == "admin" else "app"
            state, poll, verifier = [secrets.token_urlsafe(32) for _ in range(3)]
            with connect() as con:
                con.execute("DELETE FROM auth WHERE expires<=?", (now,))
                con.execute("DELETE FROM session WHERE expires<=?", (now,))
                con.execute("INSERT INTO auth(state,poll,verifier,expires,mode) VALUES (?,?,?,?,?)",
                            (digest(state), digest(poll), verifier, now + 600, mode))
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
                row = con.execute("SELECT verifier,mode FROM auth WHERE state=? AND status='waiting' AND expires>?",
                                  (state, now)).fetchone()
                if not row:
                    raise APIError(400, "Sign-in expired or already used.")
                mode = row["mode"]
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
                    if mode == "admin":
                        con.execute("DELETE FROM auth WHERE state=?", (state,))
                        if not is_owner_row(info["sub"], info["email"]):
                            return self.send_html(403, admin_ui.render_login_page("This Google account does not have Owner access.", True))
                        raw_sess = token(con, info["sub"])
                        return self.redirect("/admin", self._cookie_str(raw_sess))
                    con.execute("UPDATE auth SET status='ready',sub=? WHERE state=?", (info["sub"], state))
                return self.send_html(200, admin_ui.render_oauth_app_done())
            except (KeyError, ValueError, OSError):
                with connect() as con:
                    con.execute("UPDATE auth SET status='failed' WHERE state=?", (state,))
                if mode == "admin":
                    return self.send_html(400, admin_ui.render_login_page("Google sign-in failed. Please try again.", True))
                raise APIError(400, "Google sign-in failed. Use a verified Gmail account and try again.")
        if path == "/auth/finish" and self.command == "POST":
            raw_poll = str(self.body().get("poll", ""))
            if not raw_poll:
                raise APIError(400, "Missing sign-in poll token.")
            poll = digest(raw_poll)
            with connect() as con:
                con.execute("BEGIN IMMEDIATE")
                row = con.execute("SELECT sub,status FROM auth WHERE poll=? AND expires>? AND mode='app'", (poll, now)).fetchone()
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
        if path == "/" and self.command == "GET":
            with connect() as con:
                cfg = app_settings(con)
            if "application/json" in self.headers.get("Accept", ""):
                return self.send(200, dict(service="duewell", status="ok", adminUrl="/admin", priceInr=cfg["priceInr"]))
            return self.send_html(200, admin_ui.render_public_home(cfg["planLabel"], cfg["priceInr"], cfg["planMonths"]))
        if path == "/admin" and self.command == "GET":
            with connect() as con:
                try:
                    sub, csrf, _, _ = self.auth_session(con, require_csrf=False)
                except APIError:
                    return self.send_html(200, admin_ui.render_login_page())
                acct = con.execute("SELECT email,name FROM account WHERE sub=?", (sub,)).fetchone()
                if not acct or not is_owner_row(sub, acct["email"]):
                    return self.send_html(403, admin_ui.render_login_page("Signed-in account is not the Owner.", True))
                if not csrf:
                    csrf = secrets.token_urlsafe(24)
                    con.execute("UPDATE session SET csrf=? WHERE hash=?", (csrf, digest(self._extract_auth()[0])))
                owner_name = acct["name"] or acct["email"].split("@", 1)[0]
                return self.send_html(200, admin_ui.render_admin_dashboard(owner_name, acct["email"], csrf))
        if path.startswith("/auth/"):
            return self.oauth(path, parse_qs(parsed.query))

        data = self.body() if self.command == "POST" and path != "/logout" else {}
        result = None
        extra_headers = None
        with connect() as con:
            if self.command == "POST":
                con.execute("BEGIN IMMEDIATE")
            sub, _, raw_sess, via_cookie = self.auth_session(con, require_csrf=(self.command == "POST" and path != "/logout"))
            if (self.command, path) == ("GET", "/me"):
                result = account_info(con, sub)
            elif (self.command, path) == ("POST", "/logout"):
                con.execute("DELETE FROM session WHERE hash=?", (digest(raw_sess),))
                if via_cookie:
                    extra_headers = {"Set-Cookie": self._cookie_str("", max_age=0)}
                result = {"ok": True}
            elif (self.command, path) == ("GET", "/qr") and QR and os.path.isfile(QR):
                with open(QR, "rb") as image:
                    content = image.read(1048577)
                if len(content) > 1048576 or not content.startswith(b"\x89PNG\r\n\x1a\n"):
                    raise APIError(503, "QR file must be PNG, up to 1 MB.")
                return self.send(200, content, "image/png")
            elif (self.command, path) == ("POST", "/promo/validate"):
                if not check_rate("promo:" + sub, 40, con=con):
                    raise APIError(429, "Too many promo checks. Wait a minute.")
                cfg = app_settings(con)
                result = eval_promo(con, data.get("code", ""), sub, cfg["pricePaise"], cfg["planMonths"])
            elif (self.command, path) == ("POST", "/promo/redeem"):
                if not check_rate("redeem:" + sub, 20, con=con):
                    raise APIError(429, "Too many attempts. Wait a minute.")
                cfg = app_settings(con)
                ev = eval_promo(con, data.get("code", ""), sub, cfg["pricePaise"], cfg["planMonths"])
                if not ev["freeActivation"]:
                    raise APIError(400, "This promo code gives a discount — pay the remaining ₹" + str(ev["payableInr"]) + " and submit your UPI reference.")
                end_prior = con.execute("SELECT MAX(end) FROM subscription WHERE sub=? AND status='Approved'", (sub,)).fetchone()[0]
                start = max(today(), end_prior or "")
                start_d = date.fromisoformat(start)
                if ev["grantDays"] > 0:
                    end = (start_d + timedelta(days=ev["grantDays"])).isoformat()
                else:
                    end = add_months(start_d, cfg["planMonths"]).isoformat()
                sub_id = secrets.token_hex(16)
                ref = "PROMO-" + secrets.token_hex(6).upper()
                invoice = "DW-PROMO-" + secrets.token_hex(8).upper()
                now_iso = datetime.now(timezone.utc).isoformat()
                con.execute("""INSERT INTO subscription(id,sub,ref,status,created,start,end,invoice,
                               amount_paise,discount_paise,payable_paise,promo_code,plan_months,plan_days,reviewed_at)
                               VALUES (?,?,?,'Approved',?,?,?,?,?,?,?,?,?,?,?)""",
                            (sub_id, sub, ref, now_iso, start, end, invoice,
                             cfg["pricePaise"], ev["discountPaise"], 0, ev["code"], cfg["planMonths"], ev["grantDays"], now_iso))
                con.execute("UPDATE promo_code SET used_count=used_count+1 WHERE code=?", (ev["code"],))
                con.execute("INSERT INTO promo_redemption(id,code,sub,subscription_id,discount_paise,created) VALUES (?,?,?,?,?,?)",
                            (secrets.token_hex(16), ev["code"], sub, sub_id, ev["discountPaise"], now_iso))
                acct_email = con.execute("SELECT email FROM account WHERE sub=?", (sub,)).fetchone()["email"]
                con.execute("INSERT INTO outbox(invoice,recipient,body) VALUES (?,?,?)",
                            (invoice, acct_email,
                             f"Duewell promo activation receipt\nPromo: {ev['code']}\nPrice: INR 0 (saved INR {ev['discountInr']})\n"
                             f"Invoice: {invoice}\nStart: {start}\nEnd (exclusive): {end}\nDates use India Standard Time."))
                result = account_info(con, sub)
            elif (self.command, path) == ("POST", "/submit"):
                if not check_rate("submit:" + sub, 30, con=con):
                    raise APIError(429, "Too many submissions. Wait a minute and try again.")
                cfg = app_settings(con)
                if not cfg["ownerUpiId"] and not (QR and os.path.isfile(QR)):
                    raise APIError(503, "Owner payment QR is unavailable.")
                reference = str(data.get("ref", "")).strip().upper()
                if not re.fullmatch(r"[A-Z0-9-]{6,32}", reference):
                    raise APIError(400, "Enter the UPI transaction reference (6–32 characters).")
                raw_promo = str(data.get("promoCode", "")).strip()
                base_paise = cfg["pricePaise"]
                discount_paise = 0
                payable_paise = base_paise
                applied_code = ""
                if raw_promo:
                    ev = eval_promo(con, raw_promo, sub, base_paise, cfg["planMonths"])
                    if ev["freeActivation"]:
                        raise APIError(400, "This promo unlocks free access — tap Apply & Activate instead of submitting a UTR.")
                    discount_paise = ev["discountPaise"]
                    payable_paise = ev["payablePaise"]
                    applied_code = ev["code"]
                sub_id = secrets.token_hex(16)
                now_iso = datetime.now(timezone.utc).isoformat()
                inserted = False
                try:
                    con.execute("""INSERT INTO subscription(id,sub,ref,status,created,amount_paise,discount_paise,payable_paise,promo_code,plan_months)
                                   VALUES (?,?,?,'Pending',?,?,?,?,?,?)""",
                                (sub_id, sub, reference, now_iso, base_paise, discount_paise, payable_paise, applied_code, cfg["planMonths"]))
                    inserted = True
                except sqlite3.IntegrityError:
                    prior = con.execute("SELECT id,sub FROM subscription WHERE ref=?", (reference,)).fetchone()
                    if not prior or prior["sub"] != sub:
                        raise APIError(409, "Reference is already used or you already have a pending request.")
                if inserted and applied_code:
                    updated_promo = con.execute(
                        "UPDATE promo_code SET used_count=used_count+1 WHERE code=? AND (max_uses=0 OR used_count<max_uses)",
                        (applied_code,)).rowcount
                    if updated_promo != 1:
                        raise APIError(409, "Promo code usage limit reached.")
                    con.execute("INSERT INTO promo_redemption(id,code,sub,subscription_id,discount_paise,created) VALUES (?,?,?,?,?,?)",
                                (secrets.token_hex(16), applied_code, sub, sub_id, discount_paise, now_iso))
                result = account_info(con, sub)
            elif path.startswith("/voice/"):
                result = self.voice_route(con, sub, path, data)
            elif path.startswith("/admin/"):
                acct_row = con.execute("SELECT email FROM account WHERE sub=?", (sub,)).fetchone()
                if not acct_row or not is_owner_row(sub, acct_row["email"]):
                    raise APIError(403, "Owner access required.")
                result = self.admin_route(con, path, data)
            if result is None:
                raise APIError(404, "Unknown route.")
        self.send(200, result, extra_headers=extra_headers)

    def admin_route(self, con, path, data):
        if (self.command, path) == ("GET", "/admin/overview"):
            return admin_overview(con)
        if (self.command, path) == ("GET", "/admin/pending"):
            return dict(requests=admin_overview(con)["pending"])
        if (self.command, path) == ("POST", "/admin/review"):
            decision = data.get("decision")
            if decision not in ("Approved", "Rejected"):
                raise APIError(400, "Invalid review decision.")
            reason = str(data.get("reason", "")).strip()[:160]
            row = con.execute("""SELECT subscription.*,email FROM subscription JOIN account USING(sub)
                            WHERE id=?""", (str(data.get("id")),)).fetchone()
            if not row:
                raise APIError(404, "Request not found.")
            if row["status"] not in ("Pending", decision):
                raise APIError(409, "Request already reviewed.")
            now_iso = datetime.now(timezone.utc).isoformat()
            if row["status"] == "Pending" and decision == "Rejected":
                con.execute("UPDATE subscription SET status='Rejected',reject_reason=?,reviewed_at=? WHERE id=?",
                            (reason, now_iso, row["id"]))
                if row["promo_code"]:
                    deleted = con.execute("DELETE FROM promo_redemption WHERE code=? AND sub=? AND subscription_id=?",
                                          (row["promo_code"], row["sub"], row["id"])).rowcount
                    if deleted:
                        con.execute("UPDATE promo_code SET used_count=MAX(0,used_count-1) WHERE code=?", (row["promo_code"],))
            if row["status"] == "Pending" and decision == "Approved":
                end_prior = con.execute("SELECT MAX(end) FROM subscription WHERE sub=? AND status='Approved'",
                                        (row["sub"],)).fetchone()[0]
                start = max(today(), end_prior or "")
                start_d = date.fromisoformat(start)
                months = int(row["plan_months"] or 3)
                days = int(row["plan_days"] or 0)
                end = (start_d + timedelta(days=days)).isoformat() if days > 0 else add_months(start_d, months).isoformat()
                invoice = "DW-" + secrets.token_hex(12).upper()
                con.execute("UPDATE subscription SET status='Approved',start=?,end=?,invoice=?,reviewed_at=? WHERE id=?",
                            (start, end, invoice, now_iso, row["id"]))
                promo_line = f"Promo: {row['promo_code']} (saved INR {_fmt_inr_num(row['discount_paise'])})\n" if row["promo_code"] else ""
                receipt = (f"Duewell subscription receipt\nPrice: INR {_fmt_inr_num(row['payable_paise'])}\n"
                           f"{promo_line}UPI reference: {row['ref']}\nInvoice: {invoice}\n"
                           f"Start: {start}\nEnd (exclusive): {end}\nDates use India Standard Time.")
                con.execute("INSERT INTO outbox(invoice,recipient,body) VALUES (?,?,?)",
                            (invoice, row["email"], receipt))
            return {"ok": True}
        if (self.command, path) == ("POST", "/admin/promos/save"):
            code = str(data.get("code", "")).strip().upper()
            if not re.fullmatch(r"[A-Z0-9_-]{3,24}", code):
                raise APIError(400, "Promo code must be 3–24 uppercase letters, digits, _ or -.")
            dtype = str(data.get("discountType", "percent")).strip()
            if dtype not in ("percent", "flat", "free_days"):
                raise APIError(400, "Invalid discount type.")
            try:
                val = int(data.get("value", 0))
                max_uses = int(data.get("maxUses", 0))
            except (TypeError, ValueError):
                raise APIError(400, "Value and max uses must be integers.")
            if dtype == "percent" and not (1 <= val <= 100):
                raise APIError(400, "Percent discount must be 1–100.")
            if dtype == "flat" and not (1 <= val <= 50000):
                raise APIError(400, "Flat discount must be ₹1–₹50,000.")
            if dtype == "free_days" and not (1 <= val <= 365):
                raise APIError(400, "Free access days must be 1–365.")
            if not (0 <= max_uses <= 100000):
                raise APIError(400, "Max uses must be 0–100,000.")
            expires = str(data.get("expires", "")).strip()
            if expires:
                try:
                    date.fromisoformat(expires)
                except ValueError:
                    raise APIError(400, "Expiry must be YYYY-MM-DD.")
            note = str(data.get("note", "")).strip()[:80]
            active = 1 if data.get("active", True) else 0
            now_iso = datetime.now(timezone.utc).isoformat()
            con.execute("""INSERT INTO promo_code(code,discount_type,value,max_uses,expires,active,note,created)
                           VALUES (?,?,?,?,?,?,?,?)
                           ON CONFLICT(code) DO UPDATE SET discount_type=excluded.discount_type,value=excluded.value,
                           max_uses=excluded.max_uses,expires=excluded.expires,active=excluded.active,note=excluded.note""",
                        (code, dtype, val, max_uses, expires, active, note, now_iso))
            return {"ok": True, "code": code}
        if (self.command, path) == ("POST", "/admin/promos/toggle"):
            code = str(data.get("code", "")).strip().upper()
            active = 1 if data.get("active", False) else 0
            if con.execute("UPDATE promo_code SET active=? WHERE code=?", (active, code)).rowcount == 0:
                raise APIError(404, "Promo code not found.")
            return {"ok": True}
        if (self.command, path) == ("POST", "/admin/promos/delete"):
            code = str(data.get("code", "")).strip().upper()
            used = con.execute("SELECT COUNT(*) FROM promo_redemption WHERE code=?", (code,)).fetchone()[0]
            if used > 0:
                con.execute("UPDATE promo_code SET active=0 WHERE code=?", (code,))
                return {"ok": True, "archived": True}
            con.execute("DELETE FROM promo_code WHERE code=?", (code,))
            return {"ok": True, "deleted": True}
        if (self.command, path) == ("POST", "/admin/settings"):
            upi = str(data.get("ownerUpiId", "")).strip().lower()
            if not re.fullmatch(r"[a-z0-9._-]{2,64}@[a-z][a-z0-9]{1,31}", upi):
                raise APIError(400, "Enter a valid UPI ID (example: name@ibl).")
            payee = str(data.get("ownerPayee", "")).strip()[:50]
            if not re.fullmatch(r"[A-Za-z0-9 .'&-]{1,50}", payee):
                raise APIError(400, "Enter a valid payee name.")
            try:
                price_inr = int(data.get("priceInr", 50))
                plan_months = int(data.get("planMonths", 3))
            except (TypeError, ValueError):
                raise APIError(400, "Price and months must be whole numbers.")
            if not (1 <= price_inr <= 50000):
                raise APIError(400, "Price must be ₹1–₹50,000.")
            if not (1 <= plan_months <= 24):
                raise APIError(400, "Duration must be 1–24 months.")
            plan_label = str(data.get("planLabel", "Duewell Pro")).strip()[:40] or "Duewell Pro"
            for k, v in [("owner_upi_id", upi), ("owner_payee", payee), ("price_inr", str(price_inr)),
                         ("plan_months", str(plan_months)), ("plan_label", plan_label)]:
                con.execute("""INSERT INTO settings(key,value) VALUES (?,?)
                               ON CONFLICT(key) DO UPDATE SET value=excluded.value""", (k, v))
            return {"ok": True, "settings": app_settings(con)}
        if (self.command, path) == ("POST", "/admin/member/grant"):
            target_sub = str(data.get("sub", "")).strip()
            acct = con.execute("SELECT email FROM account WHERE sub=?", (target_sub,)).fetchone()
            if not acct:
                raise APIError(404, "Member not found.")
            if is_owner_row(target_sub, acct["email"]):
                raise APIError(400, "Owner already has permanent access.")
            now_iso = datetime.now(timezone.utc).isoformat()
            if data.get("revoke") is True:
                con.execute("UPDATE subscription SET end=?,reject_reason='Revoked by owner',reviewed_at=? WHERE sub=? AND status='Approved' AND end>?",
                            (today(), now_iso, target_sub, today()))
                return {"ok": True}
            try:
                days = int(data.get("days", 30))
            except (TypeError, ValueError):
                raise APIError(400, "Days must be an integer.")
            if not (1 <= days <= 3650):
                raise APIError(400, "Days must be 1–3650.")
            end_prior = con.execute("SELECT MAX(end) FROM subscription WHERE sub=? AND status='Approved'", (target_sub,)).fetchone()[0]
            start = max(today(), end_prior or "")
            end = (date.fromisoformat(start) + timedelta(days=days)).isoformat()
            con.execute("""INSERT INTO subscription(id,sub,ref,status,created,start,end,invoice,amount_paise,discount_paise,payable_paise,plan_days,reviewed_at)
                           VALUES (?,?,?,'Approved',?,?,?,?,0,0,0,?,?)""",
                        (secrets.token_hex(16), target_sub, "GRANT-" + secrets.token_hex(6).upper(),
                         now_iso, start, end, "DW-GRANT-" + secrets.token_hex(8).upper(), days, now_iso))
            return {"ok": True, "end": end}
        return None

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
            language = str(data.get("language", "te")).lower()
            if language not in ("te", "hi", "en"):
                language = "te"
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
