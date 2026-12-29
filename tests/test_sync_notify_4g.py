"""4G G-P01: Sync-success private notice tests (default off, single/batch debounce, idempotency, async isolation, status)."""
import asyncio
import socket
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

_TESTS_DIR = str(Path(__file__).resolve().parent)
if _TESTS_DIR not in sys.path:
    sys.path.insert(0, _TESTS_DIR)

import aiohttp

from _helpers import (
    FakeConfig,
    FakeContext,
    FakeEvent,
    FakePlatform,
    SafeTempDir,
    load_plugin_module,
)


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class RecordingClient:
    def __init__(self, fail_exc=None):
        self.sent = []
        self.fail_exc = fail_exc

    async def send_private_msg(self, user_id, message):
        text = message[0]["data"]["text"]
        self.sent.append((user_id, text))
        if self.fail_exc:
            raise self.fail_exc
        return {"message_id": 7000 + len(self.sent)}


class SyncNotify4GTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.tmp = SafeTempDir("jj4g-ntf-")
        self.mod = load_plugin_module(Path(self.tmp.name))

    async def asyncTearDown(self):
        self.tmp.cleanup()

    async def _start_plugin(
        self,
        on_sync_success=False,
        owner_id="10001",
        target_umo="aiocqhttp:FriendMessage:10001",
        fail_exc=None,
    ):
        port = _free_port()
        client = RecordingClient(fail_exc=fail_exc)
        ctx = FakeContext(platforms={"aiocqhttp": FakePlatform("aiocqhttp", client)})
        cfg = FakeConfig(
            {
                "receiver": {"enabled": True, "port": port},
                "owner": {"owner_id": owner_id, "target_umo": target_umo},
                "report": {"mode": "disabled", "timezone": "Asia/Shanghai", "push_time": "00:07", "catchup_enabled": False},
                "notify": {"on_sync_success": on_sync_success, "batch_window_seconds": 3},
            }
        )
        plugin = self.mod.JingjingLedger(ctx, cfg)
        plugin.notify_window_override = 0.05
        plugin.send_timeout = 1.0
        with patch.object(self.mod.StarTools, "get_data_dir", return_value=Path(self.tmp.name)):
            await plugin.initialize()
        code = plugin.service.admin("pair")
        async with aiohttp.ClientSession() as session:
            async with session.post(f"http://127.0.0.1:{port}/v1/pair", json={"code": code}) as r:
                tok = (await r.json())["token"]
        return plugin, client, port, {"Authorization": f"Bearer {tok}"}

    async def _post_event(self, port, headers, eid, key, rev, op="upsert", amount=1850, kind="expense", cat=0, day="2026-12-25"):
        entry = (
            None
            if op != "upsert"
            else {
                "platform": "wechat",
                "kind": kind,
                "amount_fen": amount,
                "currency": "CNY",
                "transaction_date": day,
                "category": cat,
                "status": "confirmed",
                "parent": "",
            }
        )
        async with aiohttp.ClientSession() as session:
            async with session.post(
                f"http://127.0.0.1:{port}/v1/entries/events",
                headers=headers,
                json={"event_id": eid, "entry_id": key, "revision": rev, "operation": op, "entry": entry},
            ) as r:
                return r.status, await r.json()

    async def test_default_disabled_sends_zero_and_status_shows_disabled(self):
        plugin, client, port, hdr = await self._start_plugin(on_sync_success=False)
        try:
            st, _ = await self._post_event(port, hdr, "ev-off-1", "b1", 1)
            self.assertEqual(st, 200)
            await asyncio.sleep(0.12)
            self.assertEqual(len(client.sent), 0)

            ev = FakeEvent(sender_id="10001", private=True, platform_name="aiocqhttp")
            status_txt = await plugin.dispatch(ev, "状态")
            self.assertIn("同步提醒：已关闭（默认）", status_txt)
        finally:
            await plugin.terminate()

    async def test_single_event_idempotent_replay_and_void_delete_notices(self):
        plugin, client, port, hdr = await self._start_plugin(on_sync_success=True)
        try:
            # 1. Single upsert -> 1 sanitized message
            st, _ = await self._post_event(port, hdr, "ev-s1", "bill-s1", 1, "upsert", 1850, "expense", 0, "2026-12-25")
            self.assertEqual(st, 200)
            await asyncio.sleep(0.12)
            self.assertEqual(len(client.sent), 1)
            self.assertEqual(client.sent[0][0], 10001)
            self.assertEqual(client.sent[0][1], "🐳 鲸鲸已同步：支出 ¥18.50 · 餐饮 · 2026-12-25")

            # 2. Idempotent replay of exact same event_id -> 0 extra notice
            st_dup, _ = await self._post_event(port, hdr, "ev-s1", "bill-s1", 1, "upsert", 1850, "expense", 0, "2026-12-25")
            self.assertEqual(st_dup, 200)
            await asyncio.sleep(0.12)
            self.assertEqual(len(client.sent), 1)

            # 3. Single void -> sanitized void notice
            st_v, _ = await self._post_event(port, hdr, "ev-s2", "bill-s1", 2, "void")
            self.assertEqual(st_v, 200)
            await asyncio.sleep(0.12)
            self.assertEqual(len(client.sent), 2)
            self.assertEqual(client.sent[1][1], "🐳 鲸鲸已同步：撤销 1 笔账单副本")

            # 4. Single delete -> sanitized delete notice
            st_d, _ = await self._post_event(port, hdr, "ev-s3", "bill-s1", 3, "delete")
            self.assertEqual(st_d, 200)
            await asyncio.sleep(0.12)
            self.assertEqual(len(client.sent), 3)
            self.assertEqual(client.sent[2][1], "🐳 鲸鲸已同步：清除 1 笔账单副本")

            # 5. /记账 状态 displays enabled window
            ev = FakeEvent(sender_id="10001", private=True, platform_name="aiocqhttp")
            status_txt = await plugin.dispatch(ev, "状态")
            self.assertIn("同步提醒：已开启（合并窗口 3s）", status_txt)
        finally:
            await plugin.terminate()

    async def test_batch_debounce_coalesces_multiple_events_into_one_message(self):
        plugin, client, port, hdr = await self._start_plugin(on_sync_success=True)
        try:
            self.assertEqual((await self._post_event(port, hdr, "ev-b1", "x1", 1, "upsert", 1000))[0], 200)
            self.assertEqual((await self._post_event(port, hdr, "ev-b2", "x2", 1, "upsert", 2000))[0], 200)
            self.assertEqual((await self._post_event(port, hdr, "ev-b3", "x1", 2, "void"))[0], 200)
            await asyncio.sleep(0.15)
            self.assertEqual(len(client.sent), 1)
            self.assertEqual(client.sent[0][1], "🐳 鲸鲸已批量同步 3 笔账单（入账/更新 2 笔 · 撤销/删除 1 笔）")
        finally:
            await plugin.terminate()

    async def test_qq_failure_never_blocks_http_200_and_unbound_zero_leak(self):
        # 1. QQ send failure isolated from HTTP 200
        plugin, client, port, hdr = await self._start_plugin(
            on_sync_success=True,
            fail_exc=RuntimeError("simulated qq failure"),
        )
        try:
            st, body = await self._post_event(port, hdr, "ev-f1", "f1", 1)
            self.assertEqual(st, 200)
            self.assertEqual(body["status"], "committed")
            await asyncio.sleep(0.12)
            self.assertEqual(len(client.sent), 1)
        finally:
            await plugin.terminate()

        # 2. Unbound target_umo -> 0 sends, 0 leaks
        plugin2, client2, port2, hdr2 = await self._start_plugin(
            on_sync_success=True,
            owner_id="10001",
            target_umo="",
        )
        try:
            st2, _ = await self._post_event(port2, hdr2, "ev-u1", "u1", 1)
            self.assertEqual(st2, 200)
            await asyncio.sleep(0.12)
            self.assertEqual(len(client2.sent), 0)
        finally:
            await plugin2.terminate()


if __name__ == "__main__":
    unittest.main()
