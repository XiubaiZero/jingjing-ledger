"""4D/4E/4F/4G HTTP protocol regression, G-P02 per-IP /v1/pair rate limit, port validation & SQLite migration tests."""
import sqlite3
import sys
import time
import unittest
from contextlib import closing
from pathlib import Path

_TESTS_DIR = str(Path(__file__).resolve().parent)
if _TESTS_DIR not in sys.path:
    sys.path.insert(0, _TESTS_DIR)

from aiohttp.test_utils import AioHTTPTestCase

from _helpers import SafeTempDir
from astrbot_plugin_jingjing_ledger.service import Service, validate_port


class ServiceProtocolTest(AioHTTPTestCase):
    async def get_application(self):
        self.tmp = SafeTempDir("jj4g-srv-")
        self.service = Service(self.tmp.name)
        return self.service.app()

    async def tearDownAsync(self):
        await super().tearDownAsync()
        self.tmp.cleanup()

    async def _pair(self, headers=None):
        code = self.service.admin("pair")
        resp = await self.client.post("/v1/pair", json={"code": code}, headers=headers)
        self.assertEqual(resp.status, 200)
        data = await resp.json()
        self.assertIn("book", data)
        self.assertIn("token", data)
        return data["book"], data["token"]

    async def test_pair_rate_limit_counts_failures_only_and_isolates_by_ip(self):
        # 8 consecutive successful pairings must NOT trigger 429
        for _ in range(8):
            await self._pair(headers={"X-Real-IP": "198.51.100.22"})

        # Attacker IP-A fails 6 times -> 7th returns 429
        self.service.admin("pair")
        attacker_hdr = {"X-Real-IP": "203.0.113.10"}
        for _ in range(6):
            r = await self.client.post("/v1/pair", json={"code": "wrong-code"}, headers=attacker_hdr)
            self.assertEqual(r.status, 401)
        r7 = await self.client.post("/v1/pair", json={"code": "wrong-code"}, headers=attacker_hdr)
        self.assertEqual(r7.status, 429)

        # G-P02: Legitimate owner IP-B is NOT locked out by attacker IP-A!
        await self._pair(headers={"X-Real-IP": "198.51.100.22"})

        # Bucket cap prevents unbounded memory growth when >256 distinct scanner IPs hit /v1/pair
        now = time.monotonic()
        for idx in range(300):
            self.service._record_pair_failure(f"192.0.2.{idx}", now + idx * 0.001)
        self.assertLessEqual(len(self.service.fail), Service.MAX_FAIL_BUCKETS)

    async def test_whitelist_rejects_sensitive_and_recipient_fields(self):
        _, token = await self._pair()
        headers = {"Authorization": f"Bearer {token}"}
        base_entry = {
            "platform": "wechat",
            "kind": "expense",
            "amount_fen": 1850,
            "currency": "CNY",
            "transaction_date": "2026-12-21",
            "category": 0,
            "status": "confirmed",
            "parent": "",
        }
        for bad_key in ("note", "merchant", "order_id", "screenshot", "recipient", "owner_id", "target_umo"):
            bad = dict(base_entry)
            bad[bad_key] = "forbidden"
            r = await self.client.post(
                "/v1/entries/events",
                headers=headers,
                json={
                    "event_id": f"ev-bad-{bad_key}",
                    "entry_id": "entry-bad",
                    "revision": 1,
                    "operation": "upsert",
                    "entry": bad,
                },
            )
            self.assertEqual(r.status, 400, f"Must reject extra field {bad_key}")

        r = await self.client.post(
            "/v1/entries/events",
            headers=headers,
            json={
                "event_id": "ev-bad-top",
                "entry_id": "entry-bad",
                "revision": 1,
                "operation": "upsert",
                "entry": base_entry,
                "recipient": "123456",
            },
        )
        self.assertEqual(r.status, 400)

    async def test_events_revisions_reconciliation_manifest_and_refund_constraints(self):
        book, token = await self._pair()
        headers = {"Authorization": f"Bearer {token}"}

        r_unauth = await self.client.get("/v1/reconciliation")
        self.assertEqual(r_unauth.status, 401)

        ev1 = {
            "event_id": "ev-1",
            "entry_id": "e1",
            "revision": 1,
            "operation": "upsert",
            "entry": {
                "platform": "wechat",
                "kind": "expense",
                "amount_fen": 1850,
                "currency": "CNY",
                "transaction_date": "2026-12-21",
                "category": 0,
                "status": "confirmed",
                "parent": "",
            },
        }
        r1 = await self.client.post("/v1/entries/events", headers=headers, json=ev1)
        self.assertEqual(r1.status, 200)
        body1 = await r1.json()
        # Internal hook keys must NEVER leak onto HTTP wire JSON
        self.assertEqual(set(body1.keys()), {"book", "event_id", "entry_id", "revision", "status"})
        self.assertEqual((await self.client.post("/v1/entries/events", headers=headers, json=ev1)).status, 200)

        ev2 = {
            "event_id": "ev-2",
            "entry_id": "e1",
            "revision": 2,
            "operation": "upsert",
            "entry": {
                "platform": "wechat",
                "kind": "expense",
                "amount_fen": 1805,
                "currency": "CNY",
                "transaction_date": "2026-12-20",
                "category": 0,
                "status": "confirmed",
                "parent": "",
            },
        }
        self.assertEqual((await self.client.post("/v1/entries/events", headers=headers, json=ev2)).status, 200)

        with closing(sqlite3.connect(self.service.path)) as db:
            revs = list(
                db.execute(
                    "SELECT entry_id, rev, op, affected_date FROM revisions WHERE book=? ORDER BY id",
                    (book,),
                )
            )
        self.assertEqual(
            revs,
            [
                ("e1", 1, "upsert", "2026-12-21"),
                ("e1", 2, "upsert", "2026-12-20"),
                ("e1", 2, "upsert", "2026-12-21"),
            ],
        )

        r_over = await self.client.post(
            "/v1/entries/events",
            headers=headers,
            json={
                "event_id": "ev-over",
                "entry_id": "ref1",
                "revision": 1,
                "operation": "upsert",
                "entry": {
                    "platform": "wechat",
                    "kind": "refund",
                    "amount_fen": 1806,
                    "currency": "CNY",
                    "transaction_date": "2026-12-20",
                    "category": 0,
                    "status": "confirmed",
                    "parent": "e1",
                },
            },
        )
        self.assertEqual(r_over.status, 409)

        r_ref = await self.client.post(
            "/v1/entries/events",
            headers=headers,
            json={
                "event_id": "ev-ref",
                "entry_id": "ref1",
                "revision": 1,
                "operation": "upsert",
                "entry": {
                    "platform": "wechat",
                    "kind": "refund",
                    "amount_fen": 500,
                    "currency": "CNY",
                    "transaction_date": "2026-12-20",
                    "category": 0,
                    "status": "confirmed",
                    "parent": "e1",
                },
            },
        )
        self.assertEqual(r_ref.status, 200)

        r_bad_void = await self.client.post(
            "/v1/entries/events",
            headers=headers,
            json={"event_id": "ev-bad-void", "entry_id": "e1", "revision": 3, "operation": "void", "entry": None},
        )
        self.assertEqual(r_bad_void.status, 409)

        rec = await self.client.get("/v1/reconciliation", headers=headers)
        self.assertEqual(rec.status, 200)
        rec_data = await rec.json()
        self.assertEqual(rec_data["expense"], 1805)
        self.assertEqual(rec_data["refund"], 500)
        self.assertEqual(rec_data["net"], -1305)
        self.assertEqual(rec_data["count"], 2)

        man = await self.client.get("/v1/entries/manifest?offset=0", headers=headers)
        self.assertEqual(man.status, 200)
        man_data = await man.json()
        self.assertEqual(len(man_data["rows"]), 2)
        self.assertFalse(man_data["more"])

        self.assertEqual(self.service.admin("revoke"), "revoked")
        rec2 = await self.client.get("/v1/reconciliation", headers=headers)
        self.assertEqual(rec2.status, 401)


class PortAndMigrationTest(unittest.TestCase):
    def test_validate_port(self):
        self.assertEqual(validate_port(1024), 1024)
        self.assertEqual(validate_port(18641), 18641)
        self.assertEqual(validate_port(65535), 65535)
        for bad in (0, 80, 1023, 65536, -1, True, False, "abc", None):
            with self.assertRaises(ValueError):
                validate_port(bad)

    def test_4d_sqlite_incremental_upgrade(self):
        with SafeTempDir("jj4g-mig-") as tmp:
            db_path = Path(tmp) / "ledger.sqlite"
            with closing(sqlite3.connect(db_path)) as db, db:
                db.executescript(
                    """
                    CREATE TABLE config(k TEXT PRIMARY KEY, v TEXT);
                    CREATE TABLE events(id TEXT PRIMARY KEY, hash TEXT);
                    CREATE TABLE entries(id TEXT PRIMARY KEY, rev INTEGER, op TEXT, data TEXT);
                    INSERT INTO config VALUES('book', '0123456789abcdef0123456789abcdef');
                    INSERT INTO entries VALUES(
                        'legacy-1', 1, 'upsert',
                        '{"amount_fen":1850,"category":0,"currency":"CNY","kind":"expense","parent":"","platform":"wechat","status":"confirmed","transaction_date":"2026-12-21"}'
                    );
                    """
                )
            srv = Service(tmp)
            self.assertEqual(srv.book_id(), "0123456789abcdef0123456789abcdef")
            rows = srv.list_entries()
            self.assertEqual(len(rows), 1)
            self.assertEqual(rows[0]["entry"]["amount_fen"], 1850)
            with closing(sqlite3.connect(db_path)) as db:
                tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
            for tbl in ("config", "events", "entries", "revisions", "reports", "report_attempts"):
                self.assertIn(tbl, tables)


if __name__ == "__main__":
    unittest.main()
