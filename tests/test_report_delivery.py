"""Daily report state machine (pending/sent/failed/uncertain), 00:07 catchup, revisions, and 3-mode isolation (4F)."""
import asyncio
import datetime
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

_TESTS_DIR = str(Path(__file__).resolve().parent)
if _TESTS_DIR not in sys.path:
    sys.path.insert(0, _TESTS_DIR)

from _helpers import FakeConfig, FakeContext, FakePlatform, SafeTempDir, load_plugin_module


class FakeApiNotAvailable(Exception):
    pass


FakeApiNotAvailable.__name__ = "ApiNotAvailable"


class FakeActionFailed(Exception):
    def __init__(self, retcode=-1):
        super().__init__("ActionFailed")
        self.result = {"retcode": retcode}


FakeActionFailed.__name__ = "ActionFailed"


class FakeOneBotClient:
    def __init__(self, behavior):
        self.behavior = list(behavior)
        self.calls = []

    async def send_private_msg(self, user_id, message):
        self.calls.append((user_id, message[0]["data"]["text"]))
        action = self.behavior.pop(0) if self.behavior else {"message_id": 9001}
        if isinstance(action, Exception):
            raise action
        if callable(action):
            return await action()
        return action


class ReportDeliveryAndSchedulerTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.tmp = SafeTempDir("jj4f-rep-")
        self.mod = load_plugin_module(Path(self.tmp.name))

    async def asyncTearDown(self):
        self.tmp.cleanup()

    async def _setup_plugin(self, mode="standalone", catchup=False, behavior=None):
        client = FakeOneBotClient(behavior or [{"message_id": 1001}])
        ctx = FakeContext(platforms={"aiocqhttp": FakePlatform("aiocqhttp", client)})
        cfg = FakeConfig(
            {
                "receiver": {"enabled": False, "port": 18641},
                "owner": {"owner_id": "10001", "target_umo": "aiocqhttp:FriendMessage:10001"},
                "report": {
                    "mode": mode,
                    "timezone": "Asia/Shanghai",
                    "push_time": "00:07",
                    "catchup_enabled": catchup,
                },
            }
        )
        plugin = self.mod.JingjingLedger(ctx, cfg)
        plugin.retry_delay = 0.01
        plugin.send_timeout = 0.2
        with patch.object(self.mod.StarTools, "get_data_dir", return_value=Path(self.tmp.name)):
            await plugin.initialize()
        return plugin, client

    def _pair_and_submit(self, plugin, events):
        code = plugin.service.admin("pair")
        tok = plugin.service.process("pair", "", {"code": code})["token"]
        auth = f"Bearer {tok}"
        for ev in events:
            plugin.service.process("entries/events", auth, ev)
        return auth

    async def test_sent_dedup_across_restart_and_manual_replay_isolation(self):
        plugin, client = await self._setup_plugin(mode="standalone", catchup=False, behavior=[{"message_id": 5001}])
        try:
            res1 = await plugin._send_auto_daily_report("2026-12-20", source="auto")
            self.assertEqual(res1.status, "sent")
            self.assertEqual(res1.message_id, "5001")
            self.assertEqual(len(client.calls), 1)
            res2 = await plugin._send_auto_daily_report("2026-12-20", source="auto")
            self.assertIsNone(res2)
            self.assertEqual(len(client.calls), 1)
        finally:
            await plugin.terminate()

        plugin2, client2 = await self._setup_plugin(mode="standalone", catchup=False, behavior=[{"message_id": 5002}])
        try:
            plugin2.cfg["report"]["catchup_enabled"] = True
            sent = await plugin2.check_catchup(
                now=datetime.datetime(2026, 12, 21, 5, 0, tzinfo=plugin2.zone)
            )
            self.assertFalse(sent)
            self.assertEqual(len(client2.calls), 0)
        finally:
            await plugin2.terminate()

    async def test_retryable_fail_retries_once_and_uncertain_never_retries(self):
        plugin, client = await self._setup_plugin(
            mode="standalone",
            behavior=[FakeApiNotAvailable(), {"message_id": 6001}],
        )
        try:
            res = await plugin._send_auto_daily_report("2026-12-18", source="auto")
            self.assertEqual(res.status, "sent")
            self.assertEqual(res.message_id, "6001")
            self.assertEqual(len(client.calls), 2)
        finally:
            await plugin.terminate()

        plugin2, client2 = await self._setup_plugin(
            mode="standalone",
            behavior=[FakeActionFailed(retcode=1200), {"message_id": 6002}],
        )
        try:
            res = await plugin2._send_auto_daily_report("2026-12-19", source="auto")
            self.assertEqual(res.status, "uncertain")
            self.assertEqual(res.reason, "action_failed_1200")
            self.assertEqual(len(client2.calls), 1)
            row = plugin2.service.get_report("10001", "2026-12-19", "daily_auto")
            self.assertEqual(row["status"], "uncertain")
            plugin2.cfg["report"]["catchup_enabled"] = True
            sent = await plugin2.check_catchup(
                now=datetime.datetime(2026, 12, 20, 5, 0, tzinfo=plugin2.zone)
            )
            self.assertFalse(sent)
            self.assertEqual(len(client2.calls), 1)
        finally:
            await plugin2.terminate()

        async def slow_hang():
            await asyncio.sleep(5)
            return {"message_id": 9999}

        plugin3, client3 = await self._setup_plugin(
            mode="standalone",
            behavior=[slow_hang, {"message_id": 6003}],
        )
        try:
            res = await plugin3._send_auto_daily_report("2026-12-20", source="auto")
            self.assertEqual(res.status, "uncertain")
            self.assertEqual(len(client3.calls), 1)
        finally:
            await plugin3.terminate()

    async def test_restart_catchup_respects_00_07_and_sends_once(self):
        plugin, client = await self._setup_plugin(mode="standalone", catchup=False, behavior=[{"message_id": 7001}])
        try:
            plugin.cfg["report"]["catchup_enabled"] = True
            # At 00:06 (before 00:07 push_time) -> do NOT catch up yet
            early = await plugin.check_catchup(
                now=datetime.datetime(2026, 12, 21, 0, 6, tzinfo=plugin.zone)
            )
            self.assertFalse(early)
            self.assertEqual(len(client.calls), 0)
            # At 00:08 (after 00:07) -> catch up yesterday (2026-12-20) once
            ok = await plugin.check_catchup(
                now=datetime.datetime(2026, 12, 21, 0, 8, tzinfo=plugin.zone)
            )
            self.assertTrue(ok)
            self.assertEqual(len(client.calls), 1)
            self.assertIn("12 月 20 日资金日报", client.calls[0][1])
            # At 05:00 restart -> no duplicate
            again = await plugin.check_catchup(
                now=datetime.datetime(2026, 12, 21, 5, 0, tzinfo=plugin.zone)
            )
            self.assertFalse(again)
            self.assertEqual(len(client.calls), 1)
        finally:
            await plugin.terminate()

    async def test_late_and_cross_date_revisions_trigger_notice_and_manual_replay(self):
        plugin, client = await self._setup_plugin(
            mode="standalone",
            behavior=[{"message_id": 8001}, {"message_id": 8002}],
        )
        try:
            auth = self._pair_and_submit(
                plugin,
                [
                    {
                        "event_id": "ev-d19-1",
                        "entry_id": "bill-19",
                        "revision": 1,
                        "operation": "upsert",
                        "entry": {
                            "platform": "wechat",
                            "kind": "expense",
                            "amount_fen": 1850,
                            "currency": "CNY",
                            "transaction_date": "2026-12-19",
                            "category": 0,
                            "status": "confirmed",
                            "parent": "",
                        },
                    }
                ],
            )
            r1 = await plugin._send_auto_daily_report("2026-12-19", source="auto")
            self.assertEqual(r1.status, "sent")
            self.assertIn("支出 ¥18.50", client.calls[0][1])

            plugin.service.process(
                "entries/events",
                auth,
                {
                    "event_id": "ev-d19-2",
                    "entry_id": "bill-19",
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
                },
            )

            r2 = await plugin._send_auto_daily_report("2026-12-20", source="auto")
            self.assertEqual(r2.status, "sent")
            self.assertIn("支出 ¥18.05", client.calls[1][1])
            self.assertIn("修订提示：2026-12-19 账单有更新", client.calls[1][1])

            plugin._today = lambda: datetime.date(2026, 12, 21)
            replay_text = await plugin._handle_manual_replay("2026-12-19")
            self.assertIn("当日暂无已同步账单", replay_text)
            auto_row = plugin.service.get_report("10001", "2026-12-19", "daily_auto")
            self.assertEqual(auto_row["status"], "sent")
            self.assertEqual(auto_row["message_id"], "8001")
        finally:
            await plugin.terminate()

    async def test_three_mode_mutual_exclusion_and_exception_isolation(self):
        p_dis, _ = await self._setup_plugin(mode="disabled")
        try:
            self.assertIsNone(p_dis.scheduler)
            ext = await p_dis.run_external_daily_report("2026-12-20")
            self.assertTrue(ext["skipped"])
        finally:
            await p_dis.terminate()

        p_st, _ = await self._setup_plugin(mode="standalone")
        try:
            self.assertIsNotNone(p_st.scheduler)
            job = p_st.scheduler.get_job("daily_report")
            self.assertIsNotNone(job)
            ext = await p_st.run_external_daily_report("2026-12-20")
            self.assertTrue(ext["skipped"])

            async def boom(*args, **kwargs):
                raise RuntimeError("simulated scheduler crash")

            p_st._send_auto_daily_report = boom
            concurrent_ran = False

            async def sibling_task():
                nonlocal concurrent_ran
                await asyncio.sleep(0.01)
                concurrent_ran = True

            await asyncio.gather(p_st._scheduled_daily_job(), sibling_task())
            self.assertTrue(concurrent_ran)
        finally:
            await p_st.terminate()

        p_ext, c_ext = await self._setup_plugin(mode="external_hook", behavior=[{"message_id": 9101}])
        try:
            self.assertIsNone(p_ext.scheduler)
            ext = await p_ext.run_external_daily_report("2026-12-20")
            self.assertFalse(ext["skipped"])
            self.assertEqual(ext["status"], "sent")
            self.assertEqual(len(c_ext.calls), 1)
        finally:
            await p_ext.terminate()


if __name__ == "__main__":
    unittest.main()
