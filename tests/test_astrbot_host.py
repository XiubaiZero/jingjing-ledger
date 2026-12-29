"""Isolated AstrBot host & ZIP import lifecycle verification (v0.2.0-4G)."""
import importlib
import json
import os
import socket
import sys
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

_TESTS_DIR = str(Path(__file__).resolve().parent)
if _TESTS_DIR not in sys.path:
    sys.path.insert(0, _TESTS_DIR)

import aiohttp
import yaml

from _helpers import FakeConfig, FakeContext, SafeTempDir, ZIP_PATH_4G, ensure_astrbot_importable


def pick_free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def port_is_open(port: int) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.settimeout(0.3)
        return s.connect_ex(("127.0.0.1", port)) == 0


class ZipPackageAuditTest(unittest.TestCase):
    def test_zip_structure_metadata_and_4g_defaults(self):
        self.assertTrue(ZIP_PATH_4G.is_file(), f"Missing ZIP: {ZIP_PATH_4G}")
        with zipfile.ZipFile(ZIP_PATH_4G, "r") as zf:
            names = zf.namelist()
            self.assertGreaterEqual(len(names), 9)
            for n in names:
                self.assertTrue(
                    n.startswith("astrbot_plugin_jingjing_ledger/"),
                    f"ZIP entry missing top-level dir: {n}",
                )
                self.assertNotIn("__pycache__", n)
                self.assertFalse(n.endswith(".pyc"))

            meta = yaml.safe_load(zf.read("astrbot_plugin_jingjing_ledger/metadata.yaml").decode("utf-8"))
            self.assertEqual(meta["name"], "astrbot_plugin_jingjing_ledger")
            self.assertEqual(meta["version"], "v0.2.2")
            self.assertEqual(meta["astrbot_version"], ">=4.29.3,<5")
            self.assertEqual(meta["support_platforms"], ["aiocqhttp"])

            schema = json.loads(zf.read("astrbot_plugin_jingjing_ledger/_conf_schema.json").decode("utf-8"))
            self.assertFalse(schema["receiver"]["items"]["enabled"]["default"])
            self.assertEqual(schema["receiver"]["items"]["port"]["default"], 18641)
            self.assertEqual(schema["owner"]["items"]["owner_id"]["default"], "")
            self.assertEqual(schema["report"]["items"]["mode"]["default"], "disabled")
            self.assertEqual(schema["report"]["items"]["push_time"]["default"], "00:07")
            self.assertFalse(schema["notify"]["items"]["on_sync_success"]["default"])
            self.assertEqual(schema["notify"]["items"]["batch_window_seconds"]["default"], 3)

            main_src = zf.read("astrbot_plugin_jingjing_ledger/main.py").decode("utf-8")
            self.assertIn("reuse_address=True", main_src)
            self.assertNotIn("llm_tool", main_src)

            reqs = zf.read("astrbot_plugin_jingjing_ledger/requirements.txt").decode("utf-8")
            self.assertIn("aiohttp", reqs)
            self.assertIn("apscheduler", reqs)

            readme = zf.read("astrbot_plugin_jingjing_ledger/README.md").decode("utf-8")
            self.assertIn("数据流向与权限边界一览表", readme)
            self.assertIn("路线 A", readme)
            self.assertIn("--bootstrap", readme)
            self.assertIn("Tailscale Serve", readme)
            self.assertIn("Nginx", readme)


class IsolatedHostLifecycleTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.tmp_extract = SafeTempDir("jj4g-ext-")
        self.tmp_data = SafeTempDir("jj4g-dat-")
        self.data_dir = Path(self.tmp_data.name)

        with zipfile.ZipFile(ZIP_PATH_4G, "r") as zf:
            zf.extractall(self.tmp_extract.name)

        self.has_real_astrbot = ensure_astrbot_importable(self.data_dir)
        if os.environ.get("REQUIRE_REAL_ASTRBOT") == "1":
            self.assertTrue(
                self.has_real_astrbot,
                "REQUIRE_REAL_ASTRBOT=1 set, but real `astrbot` package is not installed in this Python env.",
            )

        self._saved_path = list(sys.path)
        self._saved_mods = {
            k: sys.modules.pop(k)
            for k in list(sys.modules)
            if k == "astrbot_plugin_jingjing_ledger" or k.startswith("astrbot_plugin_jingjing_ledger.")
        }
        sys.path.insert(0, self.tmp_extract.name)
        self.plugin_mod = importlib.import_module("astrbot_plugin_jingjing_ledger.main")
        loaded_file = Path(self.plugin_mod.__file__).resolve()
        self.assertTrue(
            str(loaded_file).startswith(str(Path(self.tmp_extract.name).resolve())),
            f"Plugin must load from extracted ZIP, got {loaded_file}",
        )

    async def asyncTearDown(self):
        for k in list(sys.modules):
            if k == "astrbot_plugin_jingjing_ledger" or k.startswith("astrbot_plugin_jingjing_ledger."):
                sys.modules.pop(k, None)
        sys.modules.update(self._saved_mods)
        sys.path[:] = self._saved_path
        self.tmp_extract.cleanup()
        self.tmp_data.cleanup()

    async def test_zip_import_default_off_enable_bind_reload_port_release_and_persistence(self):
        port = pick_free_port()
        self.assertFalse(port_is_open(port))

        cfg_default = FakeConfig(
            {
                "receiver": {"enabled": False, "port": port},
                "owner": {"owner_id": "", "target_umo": ""},
                "report": {"mode": "disabled", "timezone": "Asia/Shanghai", "push_time": "00:07", "catchup_enabled": True},
                "notify": {"on_sync_success": False, "batch_window_seconds": 3},
            }
        )
        p_off = self.plugin_mod.JingjingLedger(FakeContext(), cfg_default)
        with patch.object(self.plugin_mod.StarTools, "get_data_dir", return_value=self.data_dir):
            await p_off.initialize()
        try:
            self.assertFalse(port_is_open(port))
            self.assertTrue((self.data_dir / "ledger.sqlite").is_file())
        finally:
            await p_off.terminate()

        cfg_on = FakeConfig(
            {
                "receiver": {"enabled": True, "port": port},
                "owner": {"owner_id": "10001", "target_umo": "aiocqhttp:FriendMessage:10001"},
                "report": {"mode": "standalone", "timezone": "Asia/Shanghai", "push_time": "00:07", "catchup_enabled": False},
                "notify": {"on_sync_success": False, "batch_window_seconds": 3},
            }
        )
        p_on = self.plugin_mod.JingjingLedger(FakeContext(), cfg_on)
        with patch.object(self.plugin_mod.StarTools, "get_data_dir", return_value=self.data_dir):
            await p_on.initialize()
        try:
            self.assertTrue(port_is_open(port))
            code = p_on.service.admin("pair")
            async with aiohttp.ClientSession() as session:
                async with session.post(f"http://127.0.0.1:{port}/v1/pair", json={"code": code}) as r:
                    self.assertEqual(r.status, 200)
                    pdata = await r.json()
                    book1, token = pdata["book"], pdata["token"]
                headers = {"Authorization": f"Bearer {token}"}
                async with session.post(
                    f"http://127.0.0.1:{port}/v1/entries/events",
                    headers=headers,
                    json={
                        "event_id": "host-ev-4g",
                        "entry_id": "host-bill-4g",
                        "revision": 1,
                        "operation": "upsert",
                        "entry": {
                            "platform": "wechat",
                            "kind": "expense",
                            "amount_fen": 2500,
                            "currency": "CNY",
                            "transaction_date": "2026-12-25",
                            "category": 0,
                            "status": "confirmed",
                            "parent": "",
                        },
                    },
                ) as r:
                    self.assertEqual(r.status, 200)
        finally:
            await p_on.terminate()

        self.assertFalse(port_is_open(port))

        for _ in range(2):
            p_reload = self.plugin_mod.JingjingLedger(FakeContext(), cfg_on)
            with patch.object(self.plugin_mod.StarTools, "get_data_dir", return_value=self.data_dir):
                await p_reload.initialize()
            try:
                self.assertTrue(port_is_open(port))
                async with aiohttp.ClientSession() as session:
                    async with session.get(
                        f"http://127.0.0.1:{port}/v1/reconciliation",
                        headers={"Authorization": f"Bearer {token}"},
                    ) as r:
                        self.assertEqual(r.status, 200)
                        rec = await r.json()
                        self.assertEqual(rec["book"], book1)
                        self.assertEqual(rec["count"], 1)
                        self.assertEqual(rec["expense"], 2500)
            finally:
                await p_reload.terminate()
            self.assertFalse(port_is_open(port))

    async def test_real_astrbot_config_schema_startools_and_handler_registry(self):
        if not self.has_real_astrbot:
            self.skipTest("Real `astrbot` package is not installed in this Python env.")

        from astrbot.api import AstrBotConfig
        from astrbot.core.star import star_tools
        from astrbot.core.star.register.star_handler import llm_tools
        from astrbot.core.star.star_handler import EventType, star_handlers_registry

        schema_path = Path(self.tmp_extract.name) / "astrbot_plugin_jingjing_ledger" / "_conf_schema.json"
        schema = json.loads(schema_path.read_text("utf-8"))
        cfg_file = self.data_dir / "plugin_config.json"
        real_cfg = AstrBotConfig(config_path=str(cfg_file), default_config={}, schema=schema)

        self.assertFalse(real_cfg["receiver"]["enabled"])
        self.assertEqual(real_cfg["receiver"]["port"], 18641)
        self.assertEqual(real_cfg["owner"]["owner_id"], "")
        self.assertEqual(real_cfg["report"]["mode"], "disabled")
        self.assertEqual(real_cfg["report"]["push_time"], "00:07")
        self.assertFalse(real_cfg["notify"]["on_sync_success"])
        self.assertEqual(real_cfg["notify"]["batch_window_seconds"], 3)

        isolated_root = self.data_dir / "astrbot_data"
        plugin = self.plugin_mod.JingjingLedger(FakeContext(), real_cfg)
        with patch.object(star_tools, "get_astrbot_data_path", return_value=str(isolated_root)):
            await plugin.initialize()
            try:
                expected_db = isolated_root / "plugin_data" / "astrbot_plugin_jingjing_ledger" / "ledger.sqlite"
                self.assertTrue(expected_db.is_file())
                self.assertIn(plugin.guard, plugin.ledger_group.parent_group.custom_filter_list)
                plugin_handlers = [
                    h for h in star_handlers_registry
                    if getattr(h, "handler_module_path", "").startswith("astrbot_plugin_jingjing_ledger")
                ]
                self.assertGreaterEqual(len(plugin_handlers), 9)
                llm_handlers = [
                    h for h in plugin_handlers
                    if getattr(h, "event_type", None) == EventType.OnLLMRequestEvent
                    or "llm_tool" in str(getattr(h, "handler_name", "")).lower()
                ]
                self.assertEqual(llm_handlers, [])
                ledger_tools = [
                    t for t in getattr(llm_tools, "func_list", [])
                    if "jingjing" in str(getattr(t, "handler_module_path", "")).lower()
                    or "ledger" in str(getattr(t, "name", "")).lower()
                ]
                self.assertEqual(ledger_tools, [])
            finally:
                await plugin.terminate()
                self.assertNotIn(plugin.guard, plugin.ledger_group.parent_group.custom_filter_list)


if __name__ == "__main__":
    unittest.main()
