"""AstrBot plugin entry for Jingjing Ledger (v0.2.0-4G).

- Single-owner, private-chat only, read-only queries, no LLM tool registration.
- Fail-closed when owner_id is empty.
- Optional async debounced sync-success private notice (default OFF).
- Backward-compatible with 4D/4E/4F config keys and SQLite v2 schema.
"""
import asyncio
import datetime
import re
import time
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from aiohttp import web
from apscheduler.events import EVENT_JOB_ERROR, EVENT_JOB_MAX_INSTANCES, EVENT_JOB_MISSED
from apscheduler.schedulers.asyncio import AsyncIOScheduler
from astrbot.api import AstrBotConfig, logger
from astrbot.api.event import AstrMessageEvent, filter
from astrbot.api.star import Context, Star, StarTools

from .delivery import Result, owner_ok, send_once, target_ok
from .ledger_report import (
    parse_iso_date,
    period_bounds,
    render_categories,
    render_daily_report,
    render_details,
    render_help,
    render_status,
    render_summary,
    render_sync_notice,
)
from .service import Service, now_bj_iso, validate_port

PLUGIN = "astrbot_plugin_jingjing_ledger"
VALID_MODES = ("disabled", "standalone", "external_hook")


def load_timezone(tz_name: str):
    if not isinstance(tz_name, str) or not tz_name.strip():
        raise ValueError("时区无效")
    name = tz_name.strip()
    try:
        return ZoneInfo(name)
    except ZoneInfoNotFoundError:
        if name == "Asia/Shanghai":
            return datetime.timezone(datetime.timedelta(hours=8), name="Asia/Shanghai")
        raise ValueError("时区无效") from None


def read_cfg(cfg) -> dict:
    """Read structured 4E config while remaining compatible with 4D flat keys."""
    rec = cfg.get("receiver") if isinstance(cfg.get("receiver"), dict) else {}
    own = cfg.get("owner") if isinstance(cfg.get("owner"), dict) else {}
    rep = cfg.get("report") if isinstance(cfg.get("report"), dict) else {}
    ntf = cfg.get("notify") if isinstance(cfg.get("notify"), dict) else {}

    if "enabled" in rec:
        enabled = bool(rec.get("enabled", False))
    else:
        enabled = bool(cfg.get("enable_receiver", False))

    if "port" in rec:
        port_raw = rec.get("port", 18641)
    else:
        port_raw = cfg.get("port", 18641)

    owner_id = str(own.get("owner_id", "") or "").strip()
    target_umo = str(own.get("target_umo", "") or "").strip()

    mode = str(rep.get("mode", "disabled") or "disabled").strip()
    tz_name = str(rep.get("timezone", "Asia/Shanghai") or "Asia/Shanghai").strip()
    push_time = str(rep.get("push_time", "00:07") or "00:07").strip()
    catchup_enabled = bool(rep.get("catchup_enabled", True))

    on_sync_success = bool(ntf.get("on_sync_success", False))
    try:
        win_raw = ntf.get("batch_window_seconds", 3)
        batch_window = 3 if isinstance(win_raw, bool) else int(win_raw)
    except (TypeError, ValueError):
        batch_window = 3
    batch_window = max(1, min(15, batch_window))

    return {
        "receiver_enabled": enabled,
        "port_raw": port_raw,
        "owner_id": owner_id,
        "target_umo": target_umo,
        "mode": mode,
        "timezone": tz_name,
        "push_time": push_time,
        "catchup_enabled": catchup_enabled,
        "notify_on_sync_success": on_sync_success,
        "batch_window_seconds": batch_window,
    }


def monitor_job(event):
    reason = {
        EVENT_JOB_ERROR: "执行异常",
        EVENT_JOB_MISSED: "错过执行时间",
        EVENT_JOB_MAX_INSTANCES: "上次任务尚未结束",
    }.get(event.code, str(event.code))
    logger.error("[鲸鲸记账] 定时任务 %s %s", event.job_id, reason)


class OwnerPrivate(filter.CustomFilter):
    """Fail-closed group guard before AstrBot emits usage or reaches LLM."""

    def __init__(self, cfg):
        super().__init__(False)
        self.cfg = cfg

    def filter(self, event, cfg) -> bool:
        settings = read_cfg(self.cfg)
        owner = settings["owner_id"]
        if not owner_ok(owner):
            return False
        umo = str(event.unified_msg_origin)
        bound = settings["target_umo"]
        return (
            bool(event.is_private_chat())
            and str(event.get_sender_id()) == owner
            and event.get_platform_name() == "aiocqhttp"
            and target_ok(owner, umo)
            and bound in ("", umo)
        )


class JingjingLedger(Star):
    def __init__(self, context: Context, config: AstrBotConfig):
        super().__init__(context, config)
        self.cfg = config
        self.lock = asyncio.Lock()
        self.runner = None
        self.service = None
        self.scheduler = None
        self.catchup_task = None
        self.closed = False
        self.zone = load_timezone("Asia/Shanghai")
        self.receiver_status = "已关闭（默认）"
        self.config_error = ""
        self.retry_delay = 3.0
        self.send_timeout = 35.0
        self.notify_window_override = None
        self._sync_buffer = []
        self._sync_flush_task = None
        self.guard = OwnerPrivate(config)
        self.ledger_group.parent_group.add_custom_filter(self.guard)

    def _now(self) -> datetime.datetime:
        return datetime.datetime.now(self.zone)

    def _today(self) -> datetime.date:
        return self._now().date()

    async def initialize(self):
        self.closed = False
        self.root = StarTools.get_data_dir(PLUGIN)
        self.service = Service(self.root, on_event_committed=self._on_event_committed)
        settings = read_cfg(self.cfg)

        if settings["receiver_enabled"]:
            try:
                port = validate_port(settings["port_raw"])
            except ValueError as exc:
                self.receiver_status = f"配置异常（{exc}）"
                logger.warning("[鲸鲸记账] %s", self.receiver_status)
            else:
                self.runner = web.AppRunner(self.service.app(), access_log=None)
                await self.runner.setup()
                try:
                    await web.TCPSite(self.runner, "127.0.0.1", port, reuse_address=True).start()
                except Exception:
                    await self.terminate()
                    raise
                self.receiver_status = f"运行中（127.0.0.1:{port}）"
                logger.info("[鲸鲸记账] 已启动本机同步接收器 127.0.0.1:%s", port)
        else:
            self.receiver_status = "已关闭"

        self.configure_report()
        if self._should_schedule_catchup():
            self.catchup_task = asyncio.create_task(self._safe_catchup())

    def configure_report(self):
        if self.scheduler:
            self.scheduler.remove_all_jobs()
        self.config_error = ""
        settings = read_cfg(self.cfg)
        mode = settings["mode"]
        if mode not in VALID_MODES:
            self.config_error = f"日报模式无效：{mode}"
            logger.warning("[鲸鲸记账] %s", self.config_error)
            return
        try:
            self.zone = load_timezone(settings["timezone"])
        except ValueError as exc:
            self.config_error = str(exc)
            logger.warning("[鲸鲸记账] %s", self.config_error)
            return
        if not re.fullmatch(r"(?:[01]\d|2[0-3]):[0-5]\d", settings["push_time"]):
            self.config_error = "推送时间格式无效，须为 HH:MM"
            logger.warning("[鲸鲸记账] %s", self.config_error)
            return
        if mode != "standalone":
            return
        if not self._report_target_ready(settings):
            return
        if not self.scheduler:
            self.scheduler = AsyncIOScheduler()
            self.scheduler.add_listener(
                monitor_job,
                EVENT_JOB_ERROR | EVENT_JOB_MISSED | EVENT_JOB_MAX_INSTANCES,
            )
            self.scheduler.start()
        hour, minute = map(int, settings["push_time"].split(":"))
        self.scheduler.add_job(
            self._scheduled_daily_job,
            "cron",
            id="daily_report",
            hour=hour,
            minute=minute,
            timezone=self.zone,
            coalesce=True,
            misfire_grace_time=300,
            max_instances=1,
        )

    def _report_target_ready(self, settings: dict) -> bool:
        return (
            not self.closed
            and not self.config_error
            and target_ok(settings["owner_id"], settings["target_umo"])
        )

    def _should_schedule_catchup(self) -> bool:
        settings = read_cfg(self.cfg)
        return (
            settings["mode"] == "standalone"
            and settings["catchup_enabled"]
            and self._report_target_ready(settings)
        )

    async def _safe_catchup(self):
        try:
            await self.check_catchup()
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            logger.error("[鲸鲸记账] 重启漏报补发异常: %s", type(exc).__name__)

    async def check_catchup(self, now: datetime.datetime = None) -> bool:
        """If standalone + catchup_enabled and past push_time, send yesterday's report once if completely absent."""
        settings = read_cfg(self.cfg)
        if settings["mode"] != "standalone" or not settings["catchup_enabled"]:
            return False
        if not self._report_target_ready(settings):
            return False
        current = now or self._now()
        hour, minute = map(int, settings["push_time"].split(":"))
        scheduled_today = current.replace(hour=hour, minute=minute, second=0, microsecond=0)
        if current < scheduled_today:
            return False
        yesterday = (current.date() - datetime.timedelta(days=1)).isoformat()
        existing = self.service.get_report(settings["owner_id"], yesterday, "daily_auto")
        if existing is not None:
            return False
        res = await self._send_auto_daily_report(yesterday, source="auto")
        return res is not None

    async def _scheduled_daily_job(self):
        try:
            settings = read_cfg(self.cfg)
            if settings["mode"] != "standalone":
                return
            yesterday = (self._today() - datetime.timedelta(days=1)).isoformat()
            await self._send_auto_daily_report(yesterday, source="auto")
        except Exception as exc:
            logger.error("[鲸鲸记账] 自动日报定时任务异常（已隔离）: %s", type(exc).__name__)

    async def run_external_daily_report(self, report_date: str = None) -> dict:
        """Entrypoint reserved for external daily report chains when mode == 'external_hook'."""
        settings = read_cfg(self.cfg)
        if settings["mode"] != "external_hook":
            return {"skipped": True, "reason": "mode_not_external_hook"}
        if not self._report_target_ready(settings):
            return {"skipped": True, "reason": "owner_not_ready"}
        target_day = report_date or (self._today() - datetime.timedelta(days=1)).isoformat()
        res = await self._send_auto_daily_report(target_day, source="external_hook")
        if res is None:
            return {"skipped": True, "reason": "already_reserved_or_sent"}
        return {"skipped": False, "status": res.status, "reason": res.reason, "message_id": res.message_id}

    async def _send_auto_daily_report(self, report_date_str: str, source: str = "auto"):
        async with self.lock:
            settings = read_cfg(self.cfg)
            if not self._report_target_ready(settings):
                return None
            owner = settings["owner_id"]
            target = settings["target_umo"]
            expected_mode = settings["mode"]
            if expected_mode not in ("standalone", "external_hook"):
                return None
            day_obj = parse_iso_date(report_date_str)
            day_digest_val = self.service.day_digest(report_date_str)
            if not self.service.reserve_daily_report(owner, report_date_str, day_digest_val, now_bj_iso()):
                return None
            rows = self.service.list_entries()
            meta = self.service.meta()
            revised = self.service.revised_dates_for_report(owner, report_date_str)
            text = render_daily_report(day_obj, rows, meta, revised_dates=revised, manual=False)
            return await self._deliver_with_retry(
                owner=owner,
                target=target,
                report_date=report_date_str,
                report_type="daily_auto",
                source=source,
                text=text,
                day_digest_val=day_digest_val,
                expected_mode=expected_mode,
            )

    async def _deliver_with_retry(
        self,
        owner: str,
        target: str,
        report_date: str,
        report_type: str,
        source: str,
        text: str,
        day_digest_val: str,
        expected_mode: str = None,
    ) -> Result:
        result = Result("uncertain", "interrupted")
        for attempt in (1, 2):
            if attempt == 2:
                logger.warning("[鲸鲸记账] %s %s 确认未发出，%.1f 秒后仅重试一次", report_date, source, self.retry_delay)
                if self.retry_delay > 0:
                    await asyncio.sleep(self.retry_delay)
                settings = read_cfg(self.cfg)
                if (
                    self.closed
                    or settings["owner_id"] != owner
                    or settings["target_umo"] != target
                    or (expected_mode is not None and settings["mode"] != expected_mode)
                ):
                    logger.warning("[鲸鲸记账] 运行条件变更，取消重试")
                    return result
            started = now_bj_iso()
            row_id = self.service.begin_attempt(report_date, report_type, source, started)
            t0 = time.monotonic()
            result = Result("uncertain", "interrupted")
            try:
                result = await send_once(self.context, owner, target, text, timeout=self.send_timeout)
            finally:
                ms = round((time.monotonic() - t0) * 1000)
                log_fn = logger.info if result.status == "sent" else logger.warning
                log_fn(
                    "[鲸鲸记账] 投递 date=%s type=%s source=%s attempt=%s status=%s reason=%s message_id=%s elapsed_ms=%s",
                    report_date,
                    report_type,
                    source,
                    attempt,
                    result.status,
                    result.reason,
                    result.message_id or "-",
                    ms,
                )
                self.service.end_attempt(
                    row_id,
                    owner,
                    report_date,
                    report_type,
                    result.status,
                    result.reason,
                    result.message_id,
                    ms,
                    now_bj_iso(),
                    day_digest_val=day_digest_val,
                )
            if not result.retryable or attempt == 2:
                return result
        return result

    async def persist_config(self):
        if hasattr(self.cfg, "save_config_async"):
            await self.cfg.save_config_async()
        elif hasattr(self.cfg, "save_config"):
            self.cfg.save_config()

    async def authorized(self, event: AstrMessageEvent, bind: bool = False):
        """Returns (ok, bound_just_now, need_bind_hint)."""
        if self.closed or not self.guard.filter(event, self.cfg):
            return False, False, False
        settings = read_cfg(self.cfg)
        umo = str(event.unified_msg_origin)
        if not settings["target_umo"]:
            if not bind:
                return True, False, True
            async with self.lock:
                settings = read_cfg(self.cfg)
                if not settings["target_umo"]:
                    if "owner" not in self.cfg or not isinstance(self.cfg.get("owner"), dict):
                        self.cfg["owner"] = {"owner_id": settings["owner_id"], "target_umo": umo}
                    else:
                        self.cfg["owner"]["target_umo"] = umo
                    await self.persist_config()
                    self.configure_report()
                    return True, True, False
        return read_cfg(self.cfg)["target_umo"] == umo, False, False

    def _on_event_committed(self, event_info: dict):
        if self.closed:
            return
        settings = read_cfg(self.cfg)
        if not settings["notify_on_sync_success"]:
            return
        if not target_ok(settings["owner_id"], settings["target_umo"]):
            return
        self._sync_buffer.append(event_info)
        delay = (
            float(self.notify_window_override)
            if self.notify_window_override is not None
            else float(settings["batch_window_seconds"])
        )
        if self._sync_flush_task and not self._sync_flush_task.done():
            self._sync_flush_task.cancel()
        try:
            loop = asyncio.get_running_loop()
            self._sync_flush_task = loop.create_task(self._flush_sync_notices(delay))
        except RuntimeError:
            pass

    async def _flush_sync_notices(self, delay: float):
        try:
            if delay > 0:
                await asyncio.sleep(delay)
            if self.closed or not self._sync_buffer:
                return
            batch = list(self._sync_buffer)
            self._sync_buffer.clear()
            settings = read_cfg(self.cfg)
            if not settings["notify_on_sync_success"]:
                return
            owner = settings["owner_id"]
            target = settings["target_umo"]
            if not target_ok(owner, target):
                return
            text = render_sync_notice(batch)
            if not text:
                return
            res = await send_once(self.context, owner, target, text, timeout=self.send_timeout)
            if res.status != "sent":
                logger.warning("[鲸鲸记账] 同步提醒未送达 status=%s reason=%s", res.status, res.reason)
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            logger.warning("[鲸鲸记账] 同步提醒发送异常（已隔离）: %s", type(exc).__name__)

    def _notify_status_text(self, settings: dict) -> str:
        if not settings["notify_on_sync_success"]:
            return "已关闭（默认）"
        return f"已开启（合并窗口 {settings['batch_window_seconds']}s）"

    def _next_run_text(self) -> str:
        settings = read_cfg(self.cfg)
        if self.config_error:
            return f"配置异常（{self.config_error}）"
        if settings["mode"] == "disabled":
            return "未启用"
        if settings["mode"] == "external_hook":
            return "由外部日报链触发"
        if self.scheduler:
            job = self.scheduler.get_job("daily_report")
            if job and job.next_run_time:
                return job.next_run_time.isoformat(timespec="minutes")
        return "等待绑定主人私聊"

    async def _handle_manual_replay(self, day_str: str) -> str:
        if not day_str or not day_str.strip():
            return "请指定日期，例如：/记账 补报 2026-12-21"
        try:
            day_obj = parse_iso_date(day_str)
        except ValueError as exc:
            return str(exc)
        if day_obj > self._today():
            return "不能补报未来日期的账单。"
        settings = read_cfg(self.cfg)
        owner = settings["owner_id"]
        rows = self.service.list_entries()
        meta = self.service.meta()
        text = render_daily_report(day_obj, rows, meta, revised_dates=None, manual=True)
        started = now_bj_iso()
        attempt_id = self.service.begin_attempt(day_obj.isoformat(), "manual_replay", "manual", started)
        self.service.end_attempt(
            attempt_id,
            owner,
            day_obj.isoformat(),
            "manual_replay",
            "sent",
            "command_reply",
            None,
            0,
            now_bj_iso(),
            day_digest_val=self.service.day_digest(day_obj.isoformat()),
        )
        return text

    async def dispatch(self, event: AstrMessageEvent, cmd: str, arg1: str = "", arg2: str = ""):
        ok, bound_just_now, need_bind = await self.authorized(event, bind=(cmd == "状态"))
        if not ok:
            return None
        event.stop_event()
        if cmd == "帮助":
            return render_help()
        if need_bind:
            return "请先私聊发送 /记账 状态 完成主人私聊会话绑定。"
        if cmd == "状态":
            settings = read_cfg(self.cfg)
            return render_status(
                receiver_status=self.receiver_status,
                meta=self.service.meta(),
                mode=settings["mode"],
                next_run=self._next_run_text(),
                last_attempt=self.service.last_attempt(),
                bound_just_now=bound_just_now,
                notify_status=self._notify_status_text(settings),
            )
        today = self._today()
        rows = self.service.list_entries()
        meta = self.service.meta()
        if cmd in ("今日", "昨日", "本周", "本月"):
            start, end = period_bounds(cmd, today)
            return render_summary(cmd, start, end, rows, meta)
        if cmd == "明细":
            a1 = (arg1 or "").strip()
            a2 = (arg2 or "").strip()
            target_date = today
            page = 1
            if a1:
                if a1.isdigit() and not a2:
                    page = int(a1)
                else:
                    try:
                        target_date = parse_iso_date(a1)
                    except ValueError as exc:
                        return str(exc)
                    if target_date > today:
                        return "不能查询未来日期的明细。"
                    if a2:
                        if not a2.isdigit():
                            return "页码须为正整数，例如：/记账 明细 2026-12-21 1"
                        page = int(a2)
            return render_details(rows, target_date, page=page, page_size=10)
        if cmd == "分类":
            scope = (arg1 or "本月").strip()
            if scope not in ("今日", "昨日", "本周", "本月"):
                return "分类范围仅支持：今日、昨日、本周、本月（默认本月）。"
            page = 1
            if arg2 and str(arg2).strip():
                if not str(arg2).strip().isdigit():
                    return "页码须为正整数。"
                page = int(str(arg2).strip())
            start, end = period_bounds(scope, today)
            return render_categories(scope, start, end, rows, page=page, page_size=10)
        if cmd == "补报":
            return await self._handle_manual_replay(arg1)
        return render_help()

    async def terminate(self):
        self.closed = True
        self._sync_buffer.clear()
        if self._sync_flush_task and not self._sync_flush_task.done():
            self._sync_flush_task.cancel()
            try:
                await self._sync_flush_task
            except asyncio.CancelledError:
                pass
            self._sync_flush_task = None
        if self.catchup_task and not self.catchup_task.done():
            self.catchup_task.cancel()
            try:
                await self.catchup_task
            except asyncio.CancelledError:
                pass
            self.catchup_task = None
        guards = getattr(self.ledger_group.parent_group, "custom_filter_list", [])
        if self.guard in guards:
            guards.remove(self.guard)
        if self.scheduler and self.scheduler.running:
            self.scheduler.shutdown(wait=False)
        self.scheduler = None
        if self.runner:
            await self.runner.cleanup()
            self.runner = None
        self.receiver_status = "已停止"

    @filter.command_group("记账")
    def ledger_group(self):
        pass

    @ledger_group.command("今日")
    async def cmd_today(self, event: AstrMessageEvent):
        """今日"""
        result = await self.dispatch(event, "今日")
        if result:
            yield event.plain_result(result)

    @ledger_group.command("昨日")
    async def cmd_yesterday(self, event: AstrMessageEvent):
        """昨日"""
        result = await self.dispatch(event, "昨日")
        if result:
            yield event.plain_result(result)

    @ledger_group.command("本周")
    async def cmd_week(self, event: AstrMessageEvent):
        """本周"""
        result = await self.dispatch(event, "本周")
        if result:
            yield event.plain_result(result)

    @ledger_group.command("本月")
    async def cmd_month(self, event: AstrMessageEvent):
        """本月"""
        result = await self.dispatch(event, "本月")
        if result:
            yield event.plain_result(result)

    @ledger_group.command("明细")
    async def cmd_details(self, event: AstrMessageEvent, arg1: str = "", arg2: str = ""):
        """明细"""
        result = await self.dispatch(event, "明细", arg1, arg2)
        if result:
            yield event.plain_result(result)

    @ledger_group.command("分类")
    async def cmd_categories(self, event: AstrMessageEvent, scope: str = "本月", page: str = "1"):
        """分类"""
        result = await self.dispatch(event, "分类", scope, page)
        if result:
            yield event.plain_result(result)

    @ledger_group.command("状态")
    async def cmd_status(self, event: AstrMessageEvent):
        """状态"""
        result = await self.dispatch(event, "状态")
        if result:
            yield event.plain_result(result)

    @ledger_group.command("补报")
    async def cmd_replay(self, event: AstrMessageEvent, day_str: str = ""):
        """补报"""
        result = await self.dispatch(event, "补报", day_str)
        if result:
            yield event.plain_result(result)

    @ledger_group.command("帮助")
    async def cmd_help(self, event: AstrMessageEvent):
        """帮助"""
        result = await self.dispatch(event, "帮助")
        if result:
            yield event.plain_result(result)
