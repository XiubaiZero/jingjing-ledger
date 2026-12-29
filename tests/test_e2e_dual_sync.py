"""End-to-end dual-side simulation: Android client sync semantics <-> AstrBot plugin 4F HTTP & QQ report."""
import datetime
import hashlib
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

_TESTS_DIR = str(Path(__file__).resolve().parent)
if _TESTS_DIR not in sys.path:
    sys.path.insert(0, _TESTS_DIR)

from aiohttp.test_utils import AioHTTPTestCase

from _helpers import FakeConfig, FakeContext, FakeEvent, SafeTempDir, load_plugin_module
from astrbot_plugin_jingjing_ledger.service import Service


def sha256(s: str) -> str:
    return hashlib.sha256(s.encode("utf-8")).hexdigest()


class DualSideEndToEndTest(AioHTTPTestCase):
    async def get_application(self):
        self.tmp = SafeTempDir("jj4f-e2e-")
        self.service = Service(self.tmp.name)
        return self.service.app()

    async def tearDownAsync(self):
        await super().tearDownAsync()
        self.tmp.cleanup()

    async def test_offline_edit_dropped_ack_void_restore_and_refund_reconcile(self):
        code = self.service.admin("pair")
        r_pair = await self.client.post("/v1/pair", json={"code": code})
        self.assertEqual(r_pair.status, 200)
        pair_data = await r_pair.json()
        book, token = pair_data["book"], pair_data["token"]
        headers = {"Authorization": f"Bearer {token}"}

        ev1 = {
            "event_id": "ev-off-1",
            "entry_id": "bill-offline",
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
        ev2 = {
            "event_id": "ev-off-2",
            "entry_id": "bill-offline",
            "revision": 2,
            "operation": "upsert",
            "entry": {
                "platform": "wechat",
                "kind": "expense",
                "amount_fen": 1805,
                "currency": "CNY",
                "transaction_date": "2026-12-21",
                "category": 0,
                "status": "confirmed",
                "parent": "",
            },
        }
        self.assertEqual((await self.client.post("/v1/entries/events", headers=headers, json=ev1)).status, 200)
        self.assertEqual((await self.client.post("/v1/entries/events", headers=headers, json=ev1)).status, 200)
        self.assertEqual((await self.client.post("/v1/entries/events", headers=headers, json=ev2)).status, 200)

        rec = await (await self.client.get("/v1/reconciliation", headers=headers)).json()
        self.assertEqual(rec["book"], book)
        self.assertEqual(rec["count"], 1)
        self.assertEqual(rec["expense"], 1805)
        self.assertEqual(rec["net"], -1805)

        ev_ref = {
            "event_id": "ev-ref-1",
            "entry_id": "ref-offline",
            "revision": 1,
            "operation": "upsert",
            "entry": {
                "platform": "wechat",
                "kind": "refund",
                "amount_fen": 500,
                "currency": "CNY",
                "transaction_date": "2026-12-21",
                "category": 0,
                "status": "confirmed",
                "parent": "bill-offline",
            },
        }
        self.assertEqual((await self.client.post("/v1/entries/events", headers=headers, json=ev_ref)).status, 200)
        self.assertEqual(
            (
                await self.client.post(
                    "/v1/entries/events",
                    headers=headers,
                    json={"event_id": "ev-ref-void", "entry_id": "ref-offline", "revision": 2, "operation": "void", "entry": None},
                )
            ).status,
            200,
        )
        self.assertEqual(
            (
                await self.client.post(
                    "/v1/entries/events",
                    headers=headers,
                    json={"event_id": "ev-bill-void", "entry_id": "bill-offline", "revision": 3, "operation": "void", "entry": None},
                )
            ).status,
            200,
        )
        rec_void = await (await self.client.get("/v1/reconciliation", headers=headers)).json()
        self.assertEqual(rec_void["count"], 0)
        self.assertEqual(rec_void["expense"], 0)

        ev_restore = {
            "event_id": "ev-bill-restore",
            "entry_id": "bill-offline",
            "revision": 4,
            "operation": "upsert",
            "entry": {
                "platform": "wechat",
                "kind": "expense",
                "amount_fen": 1805,
                "currency": "CNY",
                "transaction_date": "2026-12-21",
                "category": 0,
                "status": "confirmed",
                "parent": "",
            },
        }
        self.assertEqual((await self.client.post("/v1/entries/events", headers=headers, json=ev_restore)).status, 200)
        rec_restored = await (await self.client.get("/v1/reconciliation", headers=headers)).json()
        self.assertEqual(rec_restored["count"], 1)
        self.assertEqual(rec_restored["expense"], 1805)

        expected_entry_digest = sha256("wechat|expense|1805|2026-12-21|0|")
        expected_lines = sorted(
            [
                f"bill-offline|4|upsert|{expected_entry_digest}",
                "ref-offline|2|void|-",
            ]
        )
        self.assertEqual(rec_restored["digest"], sha256("\n".join(expected_lines)))

        mod = load_plugin_module(Path(self.tmp.name))
        cfg = FakeConfig(
            {
                "receiver": {"enabled": False, "port": 18641},
                "owner": {"owner_id": "10001", "target_umo": "aiocqhttp:FriendMessage:10001"},
                "report": {"mode": "disabled", "timezone": "Asia/Shanghai", "push_time": "00:07", "catchup_enabled": False},
            }
        )
        plugin = mod.JingjingLedger(FakeContext(), cfg)
        with patch.object(mod.StarTools, "get_data_dir", return_value=Path(self.tmp.name)):
            await plugin.initialize()
        try:
            plugin._today = lambda: datetime.date(2026, 12, 21)
            ev = FakeEvent(sender_id="10001", private=True, platform_name="aiocqhttp")
            reply = await plugin.dispatch(ev, "今日")
            self.assertIn("支出 ¥18.05", reply)
            self.assertIn("已同步 1 笔", reply)
        finally:
            await plugin.terminate()

        # Preserve the existing schema and verify a real void -> delete and 102 FIFO removals.
        async def send(key, rev, op, data=None):
            body = {"event_id": f"bulk-{key}-{rev}", "entry_id": key, "revision": rev,
                    "operation": op, "entry": data}
            response = await self.client.post("/v1/entries/events", headers=headers, json=body)
            self.assertEqual(response.status, 200)
            self.assertEqual((await response.json())["status"], "committed")

        await send("ref-offline", 3, "delete")
        children = [f"bulk-ref-{i}" for i in range(101)]
        for key in children:
            await send(key, 1, "upsert", {**ev_ref["entry"], "amount_fen": 1})
        for key in children[:100]:
            await send(key, 2, "delete")
        partial = await (await self.client.get("/v1/reconciliation", headers=headers)).json()
        self.assertEqual((partial["count"], partial["net"]), (2, -1804))
        await send(children[-1], 2, "delete")
        await send("bill-offline", 5, "delete")
        empty = await (await self.client.get("/v1/reconciliation", headers=headers)).json()
        lines = ["ref-offline|3|delete|-", "bill-offline|5|delete|-"]
        lines.extend(f"{key}|2|delete|-" for key in children)
        self.assertEqual((empty["count"], empty["net"]), (0, 0))
        self.assertEqual(empty["digest"], sha256("\n".join(sorted(lines, key=lambda line: line.partition("|")[0]))))


if __name__ == "__main__":
    unittest.main()
