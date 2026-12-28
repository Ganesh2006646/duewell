import http.client
import json
import tempfile
import threading
import unittest
from concurrent.futures import ThreadPoolExecutor
from datetime import date
from pathlib import Path
from unittest.mock import patch
from urllib.parse import parse_qs, urlsplit
import app


class API(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        qr = Path(self.tmp.name, "test.png")
        qr.write_bytes(b"\x89PNG\r\n\x1a\nfixture")
        self.config = patch.multiple(app, DB=str(Path(self.tmp.name, "test.sqlite")),
                                     OWNER="owner", QR=str(qr),
                                     CLIENT="fixture", SECRET="fixture", BASE="https://fixture.invalid",
                                     VOICE_MODE="disabled", VOICE_ALLOWED_NUMBERS="", VOICE_COMPLIANCE_ACK=False)
        self.config.start()
        app.init()
        app.reset_rate_limits()
        self.http = app.ThreadingHTTPServer(("127.0.0.1", 0), app.Handler)
        self.thread = threading.Thread(target=self.http.serve_forever, daemon=True)
        self.thread.start()
        self.tokens = {}
        with app.connect() as con:
            for sub in ("owner", "raja", "friend"):
                con.execute("INSERT INTO account(sub,email,name,picture) VALUES (?,?,?,?)", (sub, sub + "@gmail.com", sub.title(), ""))
                self.tokens[sub] = app.token(con, sub)

    def tearDown(self):
        self.http.shutdown()
        self.thread.join()
        self.http.server_close()
        self.config.stop()
        self.tmp.cleanup()

    def request(self, path, user=None, body=None, raw=False):
        c = http.client.HTTPConnection("127.0.0.1", self.http.server_port, timeout=5)
        headers = {}
        if user:
            headers["Authorization"] = "Bearer " + self.tokens[user]
        if body is not None:
            headers["Content-Type"] = "application/json"
        c.request("GET" if body is None else "POST", path, json.dumps(body) if body is not None else None, headers)
        r = c.getresponse()
        status, data, resp_headers = r.status, r.read(), dict(r.getheaders())
        c.close()
        self.last_headers = resp_headers
        return status, data if raw else json.loads(data)

    def submit(self, user, ref):
        status, payload = self.request("/submit", user, {"ref": ref})
        self.assertEqual(200, status)
        return payload["receipts"][0]["id"]

    def review(self, id, decision="Approved", user="owner"):
        return self.request("/admin/review", user, {"id": id, "decision": decision})

    def test_approval_isolation_and_outbox(self):
        self.assertEqual(401, self.request("/me")[0])
        self.assertEqual("DENY", self.last_headers.get("X-Frame-Options"))
        self.assertEqual(403, self.request("/admin/pending", "raja")[0])
        self.assertEqual(200, self.request("/qr", "raja", raw=True)[0])
        id = self.submit("raja", "RAJA123456")
        self.assertEqual(id, self.submit("raja", "RAJA123456"))
        self.assertEqual(409, self.request("/submit", "friend", {"ref": "RAJA123456"})[0])
        self.assertEqual(409, self.request("/submit", "raja", {"ref": "OTHER123456"})[0])
        self.assertEqual(403, self.review(id, user="friend")[0])
        self.assertEqual(200, self.review(id)[0])
        self.assertEqual(200, self.review(id)[0])
        self.assertEqual(409, self.review(id, "Rejected")[0])
        _, state = self.request("/me", "raja")
        self.assertTrue(state["active"])
        self.assertEqual("Approved", state["receipts"][0]["status"])
        self.assertEqual([], self.request("/me", "friend")[1]["receipts"])
        with app.connect() as con:
            rows = con.execute("SELECT * FROM outbox").fetchall()
            self.assertEqual(1, len(rows))
            self.assertEqual("raja@gmail.com", rows[0]["recipient"])
            self.assertIsNone(rows[0]["sent"])
            self.assertIn("INR 50", rows[0]["body"])

    def test_concurrent_owner_approvals(self):
        req_id = self.submit("raja", "CONCUR12345")
        with ThreadPoolExecutor(max_workers=5) as pool:
            statuses = list(pool.map(lambda _: self.review(req_id)[0], range(5)))
        self.assertEqual([200, 200, 200, 200, 200], statuses)
        with app.connect() as con:
            self.assertEqual(1, con.execute("SELECT COUNT(*) FROM outbox").fetchone()[0])
            row = con.execute("SELECT invoice,status FROM subscription WHERE id=?", (req_id,)).fetchone()
            self.assertEqual("Approved", row["status"])
            self.assertTrue(row["invoice"].startswith("DW-"))

    def test_reject_renewal_and_expiry(self):
        with patch.object(app, "today", return_value="2026-01-31"):
            first = self.submit("raja", "ONE123456")
            self.assertEqual(200, self.review(first)[0])
            rejected = self.submit("raja", "FAIL123456")
            self.assertEqual(200, self.review(rejected, "Rejected")[0])
            renew = self.submit("raja", "NEXT123456")
            self.assertEqual(200, self.review(renew)[0])
            receipts = self.request("/me", "raja")[1]["receipts"]
            self.assertEqual(("2026-04-30", "2026-07-30"), (receipts[0]["start"], receipts[0]["end"]))
        with patch.object(app, "today", return_value="2026-07-30"):
            info = self.request("/me", "raja")[1]
            self.assertFalse(info["active"])
            self.assertEqual(["Expired", "Rejected", "Expired"], [r["status"] for r in info["receipts"]])
        self.assertEqual(date(2024, 2, 29), app.add_months(date(2023, 11, 30)))

    def test_google_flow_mocked_and_logout(self):
        status, start = self.request("/auth/start", body={})
        self.assertEqual(200, status)
        self.assertEqual(202, self.request("/auth/finish", body={"poll": start["poll"]})[0])
        self.assertEqual(400, self.request("/auth/callback?code=fake", raw=True)[0])
        state = parse_qs(urlsplit(start["url"]).query)["state"][0]
        with patch.object(app, "google_json", side_effect=[{"access_token": "mock"}, {"email": "google@gmail.com", "email_verified": True, "sub": "google-user"}]):
            self.assertEqual(200, self.request("/auth/callback?code=fake&state=" + state, raw=True)[0])
        status, success = self.request("/auth/finish", body={"poll": start["poll"]})
        self.assertEqual(200, status)
        self.assertEqual("google-user", success["profile"]["sub"])
        self.assertEqual(400, self.request("/auth/finish", body={"poll": start["poll"]})[0])
        self.tokens["google"] = success["token"]
        self.assertEqual(200, self.request("/logout", "google", {})[0])
        self.assertEqual(401, self.request("/me", "google")[0])

    def test_voice_disabled_by_default_and_security(self):
        st, info = self.request("/voice/status", "owner")
        self.assertEqual(200, st)
        self.assertFalse(info["enabled"])
        self.assertEqual("disabled", info["mode"])
        self.assertFalse(info["recording"])
        # Active owner still gets 503 when voice adapter disabled.
        self.assertEqual(503, self.request("/voice/remind", "owner", {
            "phone": "+12025550101", "loanId": "l1", "consent": True
        })[0])
        # Non-subscriber gets 403 first.
        self.assertEqual(403, self.request("/voice/remind", "raja", {
            "phone": "+12025550101", "loanId": "l1", "consent": True
        })[0])

    def test_voice_mock_gates_cap_quiet_optout_allowlist(self):
        req_id = self.submit("raja", "VOICE123456")
        self.assertEqual(200, self.review(req_id)[0])
        with patch.multiple(app, VOICE_MODE="mock", VOICE_ALLOWED_NUMBERS="+12025550101,+12025550102"), \
             patch.object(app, "is_quiet_hours", return_value=False), \
             patch.object(app, "today", return_value="2026-12-28"):
            # Missing consent rejected
            self.assertEqual(400, self.request("/voice/remind", "raja", {
                "phone": "+12025550101", "loanId": "l1", "consent": False, "clientDay": "2026-12-28"
            })[0])
            # Non-allowlisted number rejected
            self.assertEqual(403, self.request("/voice/remind", "raja", {
                "phone": "+12025550199", "loanId": "l1", "consent": True, "clientDay": "2026-12-28"
            })[0])
            # Valid call succeeds in mock mode
            st, res = self.request("/voice/remind", "raja", {
                "phone": "+12025550101", "loanId": "l1", "consent": True,
                "language": "en", "includeAmount": False, "clientDay": "2026-12-28"
            })
            self.assertEqual(200, st)
            self.assertEqual("MockCompleted", res["status"])
            self.assertFalse(res["recording"])
            # Second call same day hits hard cap (409)
            self.assertEqual(409, self.request("/voice/remind", "raja", {
                "phone": "+12025550101", "loanId": "l2", "consent": True, "clientDay": "2026-12-28"
            })[0])
            # Isolation: friend cannot see raja's history
            self.assertEqual([], self.request("/voice/history", "friend")[1]["calls"])
            self.assertEqual(1, len(self.request("/voice/history", "raja")[1]["calls"]))
            # Opt-out blocks future calls
            self.assertEqual(200, self.request("/voice/optout", "raja", {"phone": "+12025550102"})[0])
            self.assertEqual(409, self.request("/voice/remind", "raja", {
                "phone": "+12025550102", "loanId": "l3", "consent": True, "clientDay": "2026-12-28"
            })[0])
        # Quiet hours block
        with patch.multiple(app, VOICE_MODE="mock", VOICE_ALLOWED_NUMBERS=""), \
             patch.object(app, "is_quiet_hours", return_value=True):
            self.assertEqual(409, self.request("/voice/remind", "raja", {
                "phone": "+12025550103", "loanId": "l4", "consent": True
            })[0])

    def test_twiml_safety_and_escaping(self):
        script = app.build_voice_script("en", True, 'A<script>&"B', "₹300")
        self.assertNotIn("<script>", script)
        twiml = app.build_one_way_twiml(script, "en")
        self.assertIn("<Say ", twiml)
        self.assertIn("<Hangup/>", twiml)
        self.assertNotIn("<Record", twiml)
        self.assertNotIn("<Gather", twiml)
        self.assertIn("&lt;", app.build_one_way_twiml("Test <tag> & \"q\"", "hi"))


if __name__ == "__main__":
    unittest.main()
