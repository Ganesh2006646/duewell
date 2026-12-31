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
                                     OWNER="owner", OWNER_EMAIL="", QR=str(qr), OWNER_UPI_ID="9398469928@ibl",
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

    def request(self, path, user=None, body=None, raw=False, extra_headers=None):
        c = http.client.HTTPConnection("127.0.0.1", self.http.server_port, timeout=5)
        headers = dict(extra_headers or {})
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

    def submit(self, user, ref, promo_code=""):
        payload = {"ref": ref}
        if promo_code:
            payload["promoCode"] = promo_code
        status, data = self.request("/submit", user, payload)
        self.assertEqual(200, status, data)
        return data["receipts"][0]["id"]

    def review(self, id, decision="Approved", user="owner", reason=""):
        return self.request("/admin/review", user, {"id": id, "decision": decision, "reason": reason})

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
            self.assertEqual(200, self.review(rejected, "Rejected", reason="UTR mismatch")[0])
            renew = self.submit("raja", "NEXT123456")
            self.assertEqual(200, self.review(renew)[0])
            receipts = self.request("/me", "raja")[1]["receipts"]
            self.assertEqual(("2026-04-30", "2026-07-30"), (receipts[0]["start"], receipts[0]["end"]))
            self.assertEqual("UTR mismatch", receipts[1]["rejectReason"])
        with patch.object(app, "today", return_value="2026-07-30"):
            info = self.request("/me", "raja")[1]
            self.assertFalse(info["active"])
            self.assertEqual(["Expired", "Rejected", "Expired"], [r["status"] for r in info["receipts"]])
        self.assertEqual(date(2024, 2, 29), app.add_months(date(2023, 11, 30)))

    def test_promo_codes_discounts_free_trial_and_release_on_reject(self):
        # Owner creates percent, flat, free_days, and expired promos
        self.assertEqual(200, self.request("/admin/promos/save", "owner", {
            "code": "SAVE20P", "discountType": "percent", "value": 20, "maxUses": 1, "note": "20% off"
        })[0])
        self.assertEqual(200, self.request("/admin/promos/save", "owner", {
            "code": "FLAT15", "discountType": "flat", "value": 15, "maxUses": 5
        })[0])
        self.assertEqual(200, self.request("/admin/promos/save", "owner", {
            "code": "TRIAL7", "discountType": "free_days", "value": 7, "maxUses": 2
        })[0])
        self.assertEqual(200, self.request("/admin/promos/save", "owner", {
            "code": "OLD10", "discountType": "flat", "value": 10, "expires": "2020-01-01"
        })[0])
        # Non-owner cannot create promos
        self.assertEqual(403, self.request("/admin/promos/save", "raja", {
            "code": "HACK99", "discountType": "percent", "value": 99
        })[0])
        # Expired rejected
        self.assertEqual(400, self.request("/promo/validate", "raja", {"code": "OLD10"})[0])
        # 20% off INR 50 => INR 40
        st, ev = self.request("/promo/validate", "raja", {"code": "save20p"})
        self.assertEqual(200, st)
        self.assertEqual(40, ev["payableInr"])
        self.assertFalse(ev["freeActivation"])
        # Submit with SAVE20P consumes the 1 slot
        req_id = self.submit("raja", "PROMOUTR123", promo_code="SAVE20P")
        self.assertEqual(400, self.request("/promo/validate", "friend", {"code": "SAVE20P"})[0])
        # Rejecting releases promo slot so friend can use it!
        self.assertEqual(200, self.review(req_id, "Rejected", reason="Bad UTR")[0])
        st_f, ev_f = self.request("/promo/validate", "friend", {"code": "SAVE20P"})
        self.assertEqual(200, st_f)
        self.assertEqual(40, ev_f["payableInr"])
        # Free trial activates immediately without UTR
        self.assertEqual(400, self.request("/submit", "raja", {"ref": "NOUTR1234", "promoCode": "TRIAL7"})[0])
        st_t, me_t = self.request("/promo/redeem", "raja", {"code": "TRIAL7"})
        self.assertEqual(200, st_t)
        self.assertTrue(me_t["active"])
        # Same user cannot redeem same promo twice
        self.assertEqual(409, self.request("/promo/redeem", "raja", {"code": "TRIAL7"})[0])
        # Deleting used promo archives instead of destroying audit row
        st_d, res_d = self.request("/admin/promos/delete", "owner", {"code": "TRIAL7"})
        self.assertEqual(200, st_d)
        self.assertTrue(res_d.get("archived"))
        # Discounted UTR submission approved with exact payable ₹35
        flat_id = self.submit("friend", "FLATUTR987", promo_code="FLAT15")
        self.assertEqual(200, self.review(flat_id, "Approved")[0])
        _, ov = self.request("/admin/overview", "owner")
        self.assertEqual(35, ov["kpis"]["approvedRevenueInr"])
        self.assertEqual(2, ov["kpis"]["activeMembers"])
        self.assertEqual(2, ov["kpis"]["promoRedemptions"])

    def test_admin_settings_member_grant_and_html_console(self):
        # Unauthenticated /admin renders login HTML
        st, html = self.request("/admin", raw=True)
        self.assertEqual(200, st)
        self.assertIn(b"Sign in with Google", html)
        # Non-owner gets 403
        st_no, html_no = self.request("/admin", "raja", raw=True)
        self.assertEqual(403, st_no)
        self.assertIn(b"not the Owner", html_no)
        # Owner gets full console HTML with CSRF token
        st_ok, html_ok = self.request("/admin", "owner", raw=True)
        self.assertEqual(200, st_ok)
        self.assertIn(b"Promo codes", html_ok)
        # Cookie POST without CSRF rejected
        with app.connect() as con:
            tok = app.token(con, "owner")
        st_csrf, _ = self.request("/admin/settings", body={
            "ownerUpiId": "test@ibl", "ownerPayee": "Duewell Test", "priceInr": 99, "planMonths": 6, "planLabel": "Pro"
        }, extra_headers={"Cookie": f"{app.COOKIE_NAME}={tok}"})
        self.assertEqual(403, st_csrf)
        # Update settings via Bearer
        st_s, s_res = self.request("/admin/settings", "owner", {
            "ownerUpiId": "9398469928@ibl", "ownerPayee": "Ganesh", "priceInr": 99, "planMonths": 6, "planLabel": "Duewell Gold"
        })
        self.assertEqual(200, st_s)
        self.assertEqual(99, self.request("/me", "raja")[1]["price"])
        # Grant & revoke member access
        self.assertEqual(200, self.request("/admin/member/grant", "owner", {"sub": "raja", "days": 30})[0])
        self.assertTrue(self.request("/me", "raja")[1]["active"])
        self.assertEqual(200, self.request("/admin/member/grant", "owner", {"sub": "raja", "revoke": True})[0])
        self.assertFalse(self.request("/me", "raja")[1]["active"])
        # Exact integer percent rounding check (33% of INR 99 = 3267 paise -> INR 32.67 off -> INR 66.33 payable)
        self.assertEqual(200, self.request("/admin/promos/save", "owner", {
            "code": "ODD33", "discountType": "percent", "value": 33, "maxUses": 2
        })[0])
        st_o, ev_o = self.request("/promo/validate", "raja", {"code": "ODD33"})
        self.assertEqual(200, st_o)
        self.assertEqual(3267, ev_o["discountPaise"])
        self.assertEqual(6633, ev_o["payablePaise"])
        # Verify HTML max attr updates dynamically for flat discounts > 365
        self.assertIn(b"inp.max='50000'", html_ok)

    def test_google_flow_mocked_and_logout(self):
        status, start = self.request("/auth/start", body={})
        self.assertEqual(200, status)
        self.assertEqual(202, self.request("/auth/finish", body={"poll": start["poll"]})[0])
        self.assertEqual(400, self.request("/auth/callback?code=fake", raw=True)[0])
        state = parse_qs(urlsplit(start["url"]).query)["state"][0]
        with patch.object(app, "google_json", side_effect=[{"access_token": "mock"}, {"email": "google@gmail.com", "email_verified": True, "sub": "google-user"}]):
            st_cb, html_cb = self.request("/auth/callback?code=fake&state=" + state, raw=True)
            self.assertEqual(200, st_cb)
            self.assertIn(b"duewell://auth-done", html_cb)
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
        self.assertEqual(503, self.request("/voice/remind", "owner", {
            "phone": "+12025550101", "loanId": "l1", "consent": True
        })[0])
        self.assertEqual(403, self.request("/voice/remind", "raja", {
            "phone": "+12025550101", "loanId": "l1", "consent": True
        })[0])

    def test_voice_mock_gates_cap_quiet_optout_allowlist(self):
        with patch.multiple(app, VOICE_MODE="mock", VOICE_ALLOWED_NUMBERS="+12025550101,+12025550102"), \
             patch.object(app, "is_quiet_hours", return_value=False), \
             patch.object(app, "today", return_value="2026-12-28"):
            req_id = self.submit("raja", "VOICE123456")
            self.assertEqual(200, self.review(req_id)[0])
            self.assertEqual(400, self.request("/voice/remind", "raja", {
                "phone": "+12025550101", "loanId": "l1", "consent": False, "clientDay": "2026-12-28"
            })[0])
            self.assertEqual(403, self.request("/voice/remind", "raja", {
                "phone": "+12025550199", "loanId": "l1", "consent": True, "clientDay": "2026-12-28"
            })[0])
            st, res = self.request("/voice/remind", "raja", {
                "phone": "+12025550101", "loanId": "l1", "consent": True,
                "language": "te", "includeAmount": False, "clientDay": "2026-12-28"
            })
            self.assertEqual(200, st)
            self.assertEqual("MockCompleted", res["status"])
            self.assertEqual(409, self.request("/voice/remind", "raja", {
                "phone": "+12025550101", "loanId": "l2", "consent": True, "clientDay": "2026-12-28"
            })[0])
            self.assertEqual([], self.request("/voice/history", "friend")[1]["calls"])
            self.assertEqual(1, len(self.request("/voice/history", "raja")[1]["calls"]))
            self.assertEqual(200, self.request("/voice/optout", "raja", {"phone": "+12025550102"})[0])
            self.assertEqual(409, self.request("/voice/remind", "raja", {
                "phone": "+12025550102", "loanId": "l3", "consent": True, "clientDay": "2026-12-28"
            })[0])
        with patch.multiple(app, VOICE_MODE="mock", VOICE_ALLOWED_NUMBERS=""), \
             patch.object(app, "is_quiet_hours", return_value=True):
            self.assertEqual(409, self.request("/voice/remind", "raja", {
                "phone": "+12025550103", "loanId": "l4", "consent": True
            })[0])

    def test_twiml_safety_and_escaping(self):
        script = app.build_voice_script("te", True, 'A<script>&"B', "₹300")
        self.assertIn("Namaskaram", script)
        self.assertNotIn("<script>", script)
        twiml = app.build_one_way_twiml(script, "te")
        self.assertIn('<Say language="te-IN" voice="Google.te-IN-Standard-A">', twiml)
        self.assertIn("<Hangup/>", twiml)
        self.assertNotIn("<Record", twiml)
        self.assertNotIn("<Gather", twiml)
        self.assertIn("&lt;", app.build_one_way_twiml("Test <tag> & \"q\"", "hi"))


if __name__ == "__main__":
    unittest.main()
