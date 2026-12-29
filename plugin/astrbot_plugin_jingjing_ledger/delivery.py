"""Reliable single-send QQ private delivery (v0.2.0-4E).

Never falls back or auto-retries after touching the transport on uncertain outcomes.
"""
import asyncio
import re
from dataclasses import dataclass

try:
    from aiocqhttp.exceptions import ActionFailed, ApiNotAvailable
except ImportError:  # pragma: no cover - lightweight test fallback
    class ActionFailed(Exception):
        def __init__(self, result=None):
            super().__init__("ActionFailed")
            self.result = result or {}

    class ApiNotAvailable(Exception):
        pass


try:
    from astrbot.api.event import MessageChain
except ImportError:  # pragma: no cover - lightweight test fallback
    MessageChain = None


def owner_ok(owner: str) -> bool:
    return isinstance(owner, str) and bool(re.fullmatch(r"[1-9][0-9]{4,19}", owner))


def target_ok(owner: str, umo: str) -> bool:
    return (
        owner_ok(owner)
        and isinstance(umo, str)
        and bool(re.fullmatch(r"[^:\s]+:FriendMessage:" + re.escape(owner), umo))
    )


@dataclass(frozen=True)
class Result:
    status: str
    reason: str
    message_id: str | None = None
    retryable: bool = False


def _is_exc(exc: Exception, cls, name: str) -> bool:
    return isinstance(exc, cls) or type(exc).__name__ == name


async def send_once(context, owner: str, umo: str, text: str, timeout: float = 35.0) -> Result:
    if not target_ok(owner, umo):
        return Result("failed", "invalid_target")
    lookup = getattr(context, "get_platform_inst", None)
    try:
        if lookup:
            platform = lookup(umo.split(":", 1)[0])
            if platform is None:
                return Result("failed", "no_platform", retryable=True)
            if platform.meta().name != "aiocqhttp":
                return Result("failed", "wrong_platform")
            if hasattr(platform, "get_client"):
                client = platform.get_client()
                try:
                    data = await asyncio.wait_for(
                        client.send_private_msg(
                            user_id=int(owner),
                            message=[{"type": "text", "data": {"text": text}}],
                        ),
                        timeout,
                    )
                except Exception as exc:
                    if _is_exc(exc, ApiNotAvailable, "ApiNotAvailable"):
                        return Result("failed", "api_unavailable", retryable=True)
                    if _is_exc(exc, ActionFailed, "ActionFailed"):
                        res = getattr(exc, "result", None) or {}
                        code = res.get("retcode") if isinstance(res, dict) else None
                        return Result(
                            "uncertain",
                            f"action_failed_{code}" if type(code) is int else "action_failed",
                        )
                    return Result("uncertain", type(exc).__name__)
                mid = data.get("message_id") if isinstance(data, dict) else None
                if (
                    type(mid) in (str, int)
                    and 0 < len(str(mid)) <= 24
                    and str(mid).removeprefix("-").isdigit()
                    and int(mid) != 0
                ):
                    return Result("sent", "onebot_accepted", str(mid))
                return Result("uncertain", "missing_id")
        chain = MessageChain().message(text) if MessageChain is not None else text
        ok = await asyncio.wait_for(context.send_message(umo, chain), timeout)
        if ok is False:
            return Result("failed", "no_platform", retryable=True)
        if ok is True:
            return Result("sent", "framework_accepted")
        return Result("uncertain", "unknown_response")
    except Exception as exc:
        return Result("uncertain", type(exc).__name__)
