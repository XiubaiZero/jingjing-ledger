"""Simulated QQ command, OwnerPrivate isolation, fail-closed, 00:07 default, and zero-LLM-tool tests (4F)."""
import ast
import datetime
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

_TESTS_DIR = str(Path(__file__).resolve().parent)
if _TESTS_DIR not in sys.path:
    sys.path.insert(0, _TESTS_DIR)

from _helpers import FakeConfig, FakeContext, FakeEvent, PLUGIN_DIR, SafeTempDir, load_plugin_module


class BotCommandAndSecurityTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.tmp = SafeTempDir("jj4f-cmd-")
        self.mod = load_plugin_module(Path(self.tmp.name))

    async def asyncTearDown(self):
        self.tmp.cleanup()

    async def _make_plugin(self, owner_id="10001", target_umo="", mode="disabled"):
        cfg = FakeConfig(
            {
                "receiver": {"enabled": False, "port": 18641},
                "owner": {"owner_id": owner_id, "target_umo": target_umo},
                "report": {
                    "mode": mode,
                    "timezone": "Asia/Shanghai",
                    "push_time": "00:07",
                    "catchup_enabled": False,
                },
            }
        )
        ctx = FakeContext()
        plugin = self.mod.JingjingLedger(ctx, cfg)
        with patch.object(self.mod.StarTools, "get_data_dir", return_value=Path(self.tmp.name)):
            await plugin.initialize()
        return plugin, cfg

    def _seed_entries(self, plugin, day="2026-12-21"):
        code = plugin.service.admin("pair")
        tok = plugin.service.process("pair", "", {"code": code})["token"]
        auth = f"Bearer {tok}"
        items = [
            ("ev1", "e1", "income", 10000, "wechat", 1, ""),
            ("ev2", "e2", "expense", 1850, "wechat", 0, ""),
            ("ev3", "e3", "expense", 2000, "wechat", 2, ""),
            ("ev4", "e4", "expense", 1600, "alipay", 1, ""),
            ("ev5", "e5", "refund", 500, "wechat", 0, "e2"),
            ("ev6", "e6", "transfer", 5000, "bank", 0, ""),
        ]
        for eid, key, kind, amt, plat, cat, parent in items:
            plugin.service.process(
                "entries/events",
                auth,
                {
                    "event_id": eid,
                    "entry_id": key,
                    "revision": 1,
                    "operation": "upsert",
                    "entry": {
                        "platform": plat,
                        "kind": kind,
                        "amount_fen": amt,
                        "currency": "CNY",
                        "transaction_date": day,
                        "category": cat,
                        "status": "confirmed",
                        "parent": parent,
                    },
                },
            )
        plugin.service.process("reconciliation", auth, {})

    def test_zero_llm_tool_in_entire_plugin_source(self):
        for py_file in PLUGIN_DIR.glob("*.py"):
            src = py_file.read_text("utf-8")
            self.assertNotIn("llm_tool", src, f"Forbidden llm_tool found in {py_file.name}")
            tree = ast.parse(src)
            for node in ast.walk(tree):
                if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
                    for dec in node.decorator_list:
                        self.assertNotIn("llm_tool", ast.dump(dec))

    async def test_fail_closed_when_owner_id_empty(self):
        plugin, _ = await self._make_plugin(owner_id="", target_umo="")
        try:
            self._seed_entries(plugin)
            ev = FakeEvent(sender_id="10001", private=True, platform_name="aiocqhttp")
            self.assertFalse(plugin.guard.filter(ev, plugin.cfg))
            for cmd in ("今日", "昨日", "本周", "本月", "明细", "分类", "状态", "补报", "帮助"):
                res = await plugin.dispatch(ev, cmd, "2026-12-21" if cmd == "补报" else "")
                self.assertIsNone(res, f"Empty owner_id must silently drop /记账 {cmd}")
            self.assertFalse(ev.stopped)
        finally:
            await plugin.terminate()

    async def test_group_non_owner_wrong_platform_and_mismatched_umo_zero_leak(self):
        plugin, _ = await self._make_plugin(
            owner_id="10001", target_umo="aiocqhttp:FriendMessage:10001"
        )
        try:
            self._seed_entries(plugin)
            bad_events = [
                FakeEvent(sender_id="10001", private=False, platform_name="aiocqhttp"),
                FakeEvent(sender_id="20002", private=False, platform_name="aiocqhttp"),
                FakeEvent(sender_id="20002", private=True, platform_name="aiocqhttp"),
                FakeEvent(sender_id="10001", private=True, platform_name="telegram", umo="telegram:FriendMessage:10001"),
                FakeEvent(sender_id="10001", private=True, platform_name="aiocqhttp", umo="otherbot:FriendMessage:10001"),
            ]
            for ev in bad_events:
                self.assertFalse(plugin.guard.filter(ev, plugin.cfg))
                for cmd in ("今日", "昨日", "本周", "本月", "明细", "分类", "状态", "补报", "帮助"):
                    out = await plugin.dispatch(ev, cmd, "2026-12-21" if cmd == "补报" else "")
                    self.assertIsNone(out)
        finally:
            await plugin.terminate()

    async def test_owner_binding_and_all_readonly_commands(self):
        plugin, cfg = await self._make_plugin(owner_id="10001", target_umo="")
        try:
            fixed_today = datetime.date(2026, 12, 21)
            plugin._today = lambda: fixed_today
            self._seed_entries(plugin, day="2026-12-21")

            owner_ev = FakeEvent(sender_id="10001", private=True, platform_name="aiocqhttp")
            self.assertTrue(plugin.guard.filter(owner_ev, cfg))

            pre = await plugin.dispatch(owner_ev, "今日")
            self.assertIn("/记账 状态", pre)
            self.assertTrue(owner_ev.stopped)

            st_ev = FakeEvent(sender_id="10001", private=True, platform_name="aiocqhttp")
            status_out = await plugin.dispatch(st_ev, "状态")
            self.assertTrue(st_ev.stopped)
            self.assertEqual(cfg["owner"]["target_umo"], "aiocqhttp:FriendMessage:10001")
            self.assertGreaterEqual(cfg.saved, 1)
            self.assertIn("已绑定当前主人私聊会话", status_out)
            self.assertIn("服务端无法得知手机端尚未发送的待同步笔数", status_out)
            self.assertIn("已排除内部划转", status_out)
            self.assertIn("同步策略：只读脱敏副本（不含备注/商户/订单号）｜未进通用大模型", status_out)

            today_out = await plugin.dispatch(owner_ev, "今日")
            self.assertIn("收入 ¥100.00　支出 ¥54.50　到账退款 ¥5.00", today_out)
            self.assertIn("净流入 ¥50.50", today_out)

            yest_out = await plugin.dispatch(owner_ev, "昨日")
            self.assertIn("暂无已同步有效账单", yest_out)

            self.assertIn("净流入 ¥50.50", await plugin.dispatch(owner_ev, "本周"))
            self.assertIn("净流入 ¥50.50", await plugin.dispatch(owner_ev, "本月"))

            det_out = await plugin.dispatch(owner_ev, "明细")
            self.assertIn("第 1/1 页 · 共 6 条", det_out)
            self.assertIn("仅展示脱敏副本字段", det_out)
            self.assertIn("内部划转不计入收支汇总", det_out)

            cat_out = await plugin.dispatch(owner_ev, "分类", "本月")
            self.assertIn("第 1/1 页 · 共 3 条", cat_out)
            self.assertIn("已排除内部划转", cat_out)

            rep_out = await plugin.dispatch(owner_ev, "补报", "2026-12-21")
            self.assertIn("🐳 大肥鱼 · 12 月 21 日资金日报", rep_out)
            self.assertIn("净流入 ¥50.50", rep_out)
            self.assertIsNone(plugin.service.get_report("10001", "2026-12-21", "daily_auto"))
            self.assertIsNotNone(plugin.service.get_report("10001", "2026-12-21", "manual_replay"))

            help_out = await plugin.dispatch(owner_ev, "帮助")
            self.assertIn("不支持聊天记账、改账、撤销或删除", help_out)

            self.assertIn("日期格式错误", await plugin.dispatch(owner_ev, "补报", "2026/12/21"))
            self.assertIn("未来日期", await plugin.dispatch(owner_ev, "补报", "2026-12-22"))
            self.assertIn("未来日期", await plugin.dispatch(owner_ev, "明细", "2026-12-22"))
            self.assertIn("页码超出范围", await plugin.dispatch(owner_ev, "明细", "2026-12-21", "9"))
            self.assertIn("仅支持", await plugin.dispatch(owner_ev, "分类", "今年"))
        finally:
            await plugin.terminate()

    async def test_legacy_4d_flat_config_compatibility_and_4f_default_push_time(self):
        cfg = FakeConfig({"enable_receiver": False, "port": 18641})
        settings = self.mod.read_cfg(cfg)
        self.assertFalse(settings["receiver_enabled"])
        self.assertEqual(settings["port_raw"], 18641)
        self.assertEqual(settings["owner_id"], "")
        self.assertEqual(settings["mode"], "disabled")
        self.assertEqual(settings["push_time"], "00:07")


if __name__ == "__main__":
    unittest.main()
