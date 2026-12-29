"""Shared test helpers for Jingjing Ledger v0.2.0-4G tests."""
import atexit
import importlib
import logging
import os
import secrets
import shutil
import sys
import types
from pathlib import Path

ROOT_4G = Path(__file__).resolve().parent.parent
PLUGIN_PARENT = ROOT_4G / "plugin"
PLUGIN_DIR = PLUGIN_PARENT / "astrbot_plugin_jingjing_ledger"
DEPLOY_DIR = ROOT_4G / "deploy"
ZIP_PATH_4G = ROOT_4G / "astrbot_plugin_jingjing_ledger-v0.2.2.zip"
DEPLOY_ZIP_4G = ROOT_4G / "jingjing-ledger-0.2.2-deploy-kit.zip"
SOURCE_ZIP_4G = ROOT_4G / "Jingjing-0.2.2-source.zip"
APK_PATH_4G = ROOT_4G / "Jingjing-0.2.2.apk"

_ASTRBOT_TEST_ROOT = ROOT_4G / ".tmp_tests" / f"astrbot-root-{os.getpid()}"
os.makedirs(_ASTRBOT_TEST_ROOT, mode=0o777, exist_ok=True)
os.environ["ASTRBOT_ROOT"] = str(_ASTRBOT_TEST_ROOT)


def _cleanup_astrbot_root():
    shutil.rmtree(_ASTRBOT_TEST_ROOT, ignore_errors=True)
    parent = ROOT_4G / ".tmp_tests"
    try:
        if parent.is_dir() and not any(parent.iterdir()):
            parent.rmdir()
    except OSError:
        pass


atexit.register(_cleanup_astrbot_root)

for _p in (str(Path(__file__).resolve().parent), str(PLUGIN_PARENT)):
    if _p not in sys.path:
        sys.path.insert(0, _p)


class SafeTempDir:
    """Sandbox-friendly temporary directory (avoids 0o700 ACL lockouts and read-only C:\\Temp)."""

    def __init__(self, prefix: str = "jj4g-"):
        base = ROOT_4G / ".tmp_tests"
        os.makedirs(base, mode=0o777, exist_ok=True)
        self.base = base
        self.path = base / f"{prefix}{os.getpid()}-{secrets.token_hex(6)}"
        os.makedirs(self.path, mode=0o777, exist_ok=True)
        self.name = str(self.path)

    def __enter__(self) -> str:
        return self.name

    def __exit__(self, exc_type, exc, tb):
        self.cleanup()

    def cleanup(self):
        shutil.rmtree(self.path, ignore_errors=True)
        try:
            if self.base.is_dir() and not any(self.base.iterdir()):
                self.base.rmdir()
        except OSError:
            pass


class FakeConfig(dict):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.saved = 0

    def save_config(self):
        self.saved += 1

    async def save_config_async(self):
        self.saved += 1


class FakeMessageChain:
    def __init__(self):
        self.parts = []

    def message(self, text):
        self.parts.append(text)
        return self

    def __str__(self):
        return "".join(self.parts)


class FakeEvent:
    def __init__(
        self,
        sender_id: str,
        private: bool = True,
        platform_name: str = "aiocqhttp",
        umo: str = None,
    ):
        self._sender_id = str(sender_id)
        self._private = private
        self._platform = platform_name
        if umo is None:
            kind = "FriendMessage" if private else "GroupMessage"
            umo = f"{platform_name}:{kind}:{self._sender_id if private else '999999'}"
        self.unified_msg_origin = umo
        self.stopped = False

    def is_private_chat(self):
        return self._private

    def get_sender_id(self):
        return self._sender_id

    def get_platform_name(self):
        return self._platform

    def stop_event(self):
        self.stopped = True

    def plain_result(self, text):
        return {"type": "plain", "text": text}


class FakePlatformMeta:
    def __init__(self, name):
        self.name = name


class FakePlatform:
    def __init__(self, name="aiocqhttp", client=None):
        self._name = name
        self._client = client

    def meta(self):
        return FakePlatformMeta(self._name)

    def get_client(self):
        return self._client


class FakeContext:
    def __init__(self, platforms=None, send_message_fn=None):
        self._platforms = platforms or {}
        self._send_message_fn = send_message_fn
        self.sent_via_framework = []

    def get_platform_inst(self, platform_id):
        return self._platforms.get(platform_id)

    async def send_message(self, umo, chain):
        self.sent_via_framework.append((umo, chain))
        if self._send_message_fn:
            return await self._send_message_fn(umo, chain)
        return True


def ensure_astrbot_importable(data_dir: Path):
    """Return True if real `astrbot` is installed; otherwise install minimal unit-test shims."""
    try:
        from astrbot.api.star import StarTools  # noqa: F401
        return True
    except ImportError:
        pass

    astrbot_mod = types.ModuleType("astrbot")
    api_mod = types.ModuleType("astrbot.api")
    event_mod = types.ModuleType("astrbot.api.event")
    star_mod = types.ModuleType("astrbot.api.star")

    api_mod.AstrBotConfig = FakeConfig
    api_mod.logger = logging.getLogger("astrbot_test")

    class CustomFilter:
        def __init__(self, raise_error=False):
            self.raise_error = raise_error

    class _GroupMeta:
        def __init__(self, name):
            self.name = name
            self.custom_filter_list = []

        def add_custom_filter(self, f):
            self.custom_filter_list.append(f)

    class _CommandGroupWrapper:
        def __init__(self, fn, name):
            self._fn = fn
            self.parent_group = _GroupMeta(name)
            self.commands = {}

        def command(self, sub_name):
            def deco(sub_fn):
                self.commands[sub_name] = sub_fn
                return sub_fn
            return deco

        def __get__(self, obj, objtype=None):
            return self

    _BaseCustomFilter = CustomFilter

    class _FilterNS:
        CustomFilter = _BaseCustomFilter

        @staticmethod
        def command_group(name, **kwargs):
            def deco(fn):
                return _CommandGroupWrapper(fn, name)
            return deco

        @staticmethod
        def llm_tool(*args, **kwargs):
            def deco(fn):
                fn.__is_llm_tool__ = True
                return fn
            return deco

    event_mod.AstrMessageEvent = FakeEvent
    event_mod.MessageChain = FakeMessageChain
    event_mod.filter = _FilterNS

    class Star:
        def __init__(self, context=None, config=None):
            self.context = context
            self.config = config

    class Context:
        pass

    class StarTools:
        _dir = Path(data_dir)

        @classmethod
        def get_data_dir(cls, plugin_name=None):
            return Path(cls._dir)

    star_mod.Star = Star
    star_mod.Context = Context
    star_mod.StarTools = StarTools

    sys.modules["astrbot"] = astrbot_mod
    sys.modules["astrbot.api"] = api_mod
    sys.modules["astrbot.api.event"] = event_mod
    sys.modules["astrbot.api.star"] = star_mod
    return False


def load_plugin_module(data_dir: Path):
    ensure_astrbot_importable(data_dir)
    return importlib.import_module("astrbot_plugin_jingjing_ledger.main")
