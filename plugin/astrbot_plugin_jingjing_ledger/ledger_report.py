"""Pure deterministic ledger calculation, query rendering and daily financial report."""
import datetime
import math
from dataclasses import dataclass, field

PLATFORM_ORDER = ("wechat", "alipay", "bank", "cash", "other")
PLATFORM_NAMES = {
    "wechat": "微信支付",
    "alipay": "支付宝",
    "bank": "银行卡",
    "cash": "现金",
    "other": "其他",
}
PLATFORM_SHORT = {
    "wechat": "微信",
    "alipay": "支付宝",
    "bank": "银行卡",
    "cash": "现金",
    "other": "其他",
}
KIND_NAMES = {
    "expense": "支出",
    "income": "收入",
    "refund": "退款",
    "transfer": "内部划转",
}
STATUS_NAMES = {
    "confirmed": "已入账",
    "draft": "草稿",
    "pending": "待结算",
    "void": "已撤销",
}
CATS = {
    "expense": (
        "餐饮",
        "交通",
        "购物",
        "学习",
        "娱乐",
        "生活缴费",
        "医疗",
        "数码",
        "软件与订阅",
        "云服务器与 API",
        "其他支出",
    ),
    "income": ("工资", "兼职", "生活费", "奖学金", "红包", "其他收入"),
    "refund": ("原单退款",),
    "transfer": ("内部划转",),
}
REPORT_STATES = {
    "sent": "已送达（接口受理）",
    "pending": "发送中或中断",
    "failed": "发送失败",
    "uncertain": "状态待核实（已禁自动重发）",
}
MODE_NAMES = {
    "disabled": "已关闭（disabled）",
    "standalone": "独立定时（standalone）",
    "external_hook": "外部挂载（external_hook）",
}


def category_name(kind: str, cat_idx: int) -> str:
    names = CATS.get(kind, ())
    if isinstance(cat_idx, int) and 0 <= cat_idx < len(names):
        return names[cat_idx]
    return f"分类#{cat_idx}"


def money_plain(fen: int) -> str:
    val = abs(int(fen))
    return f"{val // 100}.{val % 100:02d}"


def fmt_yuan(fen: int) -> str:
    val = int(fen)
    return f"-¥{money_plain(val)}" if val < 0 else f"¥{money_plain(val)}"


def period_bounds(scope: str, today: datetime.date):
    if scope == "今日":
        return today, today
    if scope == "昨日":
        y = today - datetime.timedelta(days=1)
        return y, y
    if scope == "本周":
        start = today - datetime.timedelta(days=today.weekday())
        return start, today
    if scope == "本月":
        start = today.replace(day=1)
        return start, today
    raise ValueError(f"不支持的统计范围：{scope}")


def parse_iso_date(text: str) -> datetime.date:
    try:
        d = datetime.date.fromisoformat(text.strip())
    except (ValueError, AttributeError) as exc:
        raise ValueError("日期格式错误，请使用 YYYY-MM-DD（如 2026-12-21）") from exc
    if d.isoformat() != text.strip():
        raise ValueError("日期格式错误，请使用 YYYY-MM-DD（如 2026-12-21）")
    return d


@dataclass
class Stats:
    income: int = 0
    expense: int = 0
    refund: int = 0
    count: int = 0
    excluded_transfers: int = 0
    platform_expense: dict = field(default_factory=dict)
    category_expense: dict = field(default_factory=dict)

    @property
    def net(self) -> int:
        return self.income + self.refund - self.expense


def compute_stats(rows: list, start: datetime.date, end: datetime.date) -> Stats:
    s = Stats()
    start_s, end_s = start.isoformat(), end.isoformat()
    for row in rows:
        if row.get("op") != "upsert":
            continue
        e = row.get("entry")
        if not isinstance(e, dict) or e.get("status") != "confirmed":
            continue
        tdate = e.get("transaction_date", "")
        if not (start_s <= tdate <= end_s):
            continue
        kind = e.get("kind")
        if kind == "transfer":
            s.excluded_transfers += 1
            continue
        amt = int(e["amount_fen"])
        if kind == "expense":
            s.expense += amt
            s.count += 1
            plat = e["platform"]
            s.platform_expense[plat] = s.platform_expense.get(plat, 0) + amt
            cname = category_name("expense", e["category"])
            s.category_expense[cname] = s.category_expense.get(cname, 0) + amt
        elif kind == "income":
            s.income += amt
            s.count += 1
        elif kind == "refund":
            s.refund += amt
            s.count += 1
    return s


def _sorted_platforms(platform_expense: dict) -> list:
    order_map = {k: i for i, k in enumerate(PLATFORM_ORDER)}
    return sorted(
        platform_expense.items(),
        key=lambda kv: (-kv[1], order_map.get(kv[0], 99)),
    )


def _sorted_categories(category_expense: dict) -> list:
    idx_map = {name: i for i, name in enumerate(CATS["expense"])}
    return sorted(
        category_expense.items(),
        key=lambda kv: (-kv[1], idx_map.get(kv[0], 999), kv[0]),
    )


def _hhmm(iso_str: str) -> str:
    if not iso_str or len(iso_str) < 16:
        return ""
    return iso_str[11:16]


def _short_ts(iso_str: str) -> str:
    if not iso_str:
        return "暂无"
    return iso_str[:16].replace("T", " ")


def render_summary(scope: str, start: datetime.date, end: datetime.date, rows: list, meta: dict) -> str:
    st = compute_stats(rows, start, end)
    span_text = start.isoformat() if start == end else f"{start.isoformat()} 至 {end.isoformat()}"
    lines = [f"🐳 鲸鲸记账 · {scope}统计（{span_text}）"]
    if st.count == 0:
        lines.append("本时段暂无已同步有效账单")
        if st.excluded_transfers > 0:
            lines.append(f"说明：另有 {st.excluded_transfers} 笔内部划转已按口径排除")
        lines.append("仅含已同步记录，不代表本时段零消费。")
        return "\n".join(lines)
    lines.append(f"收入 {fmt_yuan(st.income)}　支出 {fmt_yuan(st.expense)}　到账退款 {fmt_yuan(st.refund)}")
    lines.append(f"净流入 {fmt_yuan(st.net)}")
    if st.platform_expense:
        plat_parts = [f"{PLATFORM_SHORT.get(k, k)}支出 {fmt_yuan(v)}" for k, v in _sorted_platforms(st.platform_expense)]
        lines.append("　".join(plat_parts))
    if st.category_expense:
        cat_parts = [f"{k} {fmt_yuan(v)}" for k, v in _sorted_categories(st.category_expense)]
        lines.append("　".join(cat_parts))
    rec_hhmm = _hhmm(meta.get("last_reconciled_at", ""))
    rcv_hhmm = _hhmm(meta.get("last_received_at", ""))
    if rec_hhmm:
        tail = f"已同步 {st.count} 笔 · 最近核对 {rec_hhmm}"
    elif rcv_hhmm:
        tail = f"已同步 {st.count} 笔 · 最近接收 {rcv_hhmm}（尚未核对）"
    else:
        tail = f"已同步 {st.count} 笔 · 尚未核对"
    lines.append(tail)
    lines.append("统计口径：北京时间、周一为周首，已排除内部划转。")
    return "\n".join(lines)


def render_details(rows: list, target_date: datetime.date, page: int = 1, page_size: int = 10) -> str:
    day_s = target_date.isoformat()
    matched = []
    for row in rows:
        if row.get("op") != "upsert":
            continue
        e = row.get("entry")
        if not isinstance(e, dict) or e.get("status") != "confirmed":
            continue
        if e.get("transaction_date") == day_s:
            matched.append((row["id"], e))
    matched.sort(key=lambda item: item[0])
    total = len(matched)
    if total == 0:
        return (
            f"🐳 鲸鲸记账 · {day_s} 明细（第 0/0 页 · 共 0 条）\n"
            "当日暂无已同步记录。\n"
            "说明：仅展示脱敏字段（不含备注、商户姓名、订单号）。"
        )
    pages = math.ceil(total / page_size)
    if page < 1 or page > pages:
        return f"页码超出范围（请求第 {page} 页，共 {pages} 页 · {total} 条）。请输入 1–{pages}。"
    lo = (page - 1) * page_size
    chunk = matched[lo : lo + page_size]
    lines = [f"🐳 鲸鲸记账 · {day_s} 明细（第 {page}/{pages} 页 · 共 {total} 条）"]
    has_transfer = False
    for idx, (_, e) in enumerate(chunk, lo + 1):
        kind = e["kind"]
        if kind == "transfer":
            has_transfer = True
        sign = "-" if kind == "expense" else "" if kind == "transfer" else "+"
        plat = PLATFORM_NAMES.get(e["platform"], e["platform"])
        kname = KIND_NAMES.get(kind, kind)
        cname = category_name(kind, e["category"])
        stname = STATUS_NAMES.get(e["status"], e["status"])
        lines.append(f"{idx}. {day_s} | {plat} | {kname} | {sign}¥{money_plain(e['amount_fen'])} | {cname} | {stname}")
    note = "说明：仅展示脱敏副本字段（不含备注、商户姓名、订单号）。"
    if has_transfer:
        note += "内部划转不计入收支汇总。"
    lines.append(note)
    if page < pages:
        lines.append(f"查看更多请发：/记账 明细 {day_s} {page + 1}")
    return "\n".join(lines)


def render_categories(scope: str, start: datetime.date, end: datetime.date, rows: list, page: int = 1, page_size: int = 10) -> str:
    st = compute_stats(rows, start, end)
    span_text = start.isoformat() if start == end else f"{start.isoformat()} 至 {end.isoformat()}"
    items = _sorted_categories(st.category_expense)
    total = len(items)
    if st.expense == 0 or total == 0:
        return (
            f"🐳 鲸鲸记账 · {scope}分类支出（{span_text} · 第 0/0 页 · 共 0 条）\n"
            "本时段支出 ¥0.00，暂无分类占比数据。\n"
            "说明：仅统计已同步确认支出，已排除内部划转。"
        )
    pages = math.ceil(total / page_size)
    if page < 1 or page > pages:
        return f"页码超出范围（请求第 {page} 页，共 {pages} 页 · {total} 条分类）。请输入 1–{pages}。"
    lo = (page - 1) * page_size
    chunk = items[lo : lo + page_size]
    lines = [
        f"🐳 鲸鲸记账 · {scope}分类支出（{span_text} · 第 {page}/{pages} 页 · 共 {total} 条）",
        f"总支出 {fmt_yuan(st.expense)}",
    ]
    for idx, (cname, amt) in enumerate(chunk, lo + 1):
        pct = 100.0 * amt / st.expense
        lines.append(f"{idx}. {cname}　{fmt_yuan(amt)}（{pct:.1f}%）")
    lines.append("说明：按支出金额降序，已排除内部划转。")
    return "\n".join(lines)


def render_daily_report(
    report_date: datetime.date,
    rows: list,
    meta: dict,
    revised_dates: list = None,
    manual: bool = False,
) -> str:
    st = compute_stats(rows, report_date, report_date)
    header = f"🐳 大肥鱼 · {report_date.month} 月 {report_date.day} 日资金日报"
    rec_hhmm = _hhmm(meta.get("last_reconciled_at", ""))
    rcv_hhmm = _hhmm(meta.get("last_received_at", ""))
    lines = [header]
    if st.count == 0:
        lines.append("当日暂无已同步账单" if manual else "昨日暂无已同步账单")
        if rec_hhmm:
            lines.append(f"最近核对 {rec_hhmm}")
        elif rcv_hhmm:
            lines.append(f"最近接收 {rcv_hhmm}（尚未核对）")
        else:
            lines.append("暂无同步记录")
        lines.append("仅含已同步记录，不代表当日零消费。")
    else:
        lines.append(f"收入 {fmt_yuan(st.income)}　支出 {fmt_yuan(st.expense)}　到账退款 {fmt_yuan(st.refund)}")
        lines.append(f"净流入 {fmt_yuan(st.net)}")
        if st.platform_expense:
            plat_parts = [f"{PLATFORM_SHORT.get(k, k)}支出 {fmt_yuan(v)}" for k, v in _sorted_platforms(st.platform_expense)]
            lines.append("　".join(plat_parts))
        if st.category_expense:
            cat_parts = [f"{k} {fmt_yuan(v)}" for k, v in _sorted_categories(st.category_expense)]
            lines.append("　".join(cat_parts))
        if rec_hhmm:
            lines.append(f"已同步 {st.count} 笔 · 最近核对 {rec_hhmm}")
        elif rcv_hhmm:
            lines.append(f"已同步 {st.count} 笔 · 最近接收 {rcv_hhmm}（尚未核对）")
        else:
            lines.append(f"已同步 {st.count} 笔 · 尚未核对")
        lines.append("仅含已同步记录，迟到或更正的账单可能更新本报告。")
    if revised_dates:
        joined = "、".join(revised_dates)
        lines.append(f"修订提示：{joined} 账单有更新，可发 /记账 补报 YYYY-MM-DD 查看最新统计。")
    return "\n".join(lines)


def render_sync_notice(events: list) -> str:
    """Render sanitized private sync notification (zero notes/merchant/order_id)."""
    if not events:
        return ""
    if len(events) == 1:
        ev = events[0]
        op = ev.get("operation", "")
        e = ev.get("entry")
        if op == "upsert" and isinstance(e, dict):
            kname = KIND_NAMES.get(e.get("kind", ""), str(e.get("kind", "")))
            cname = category_name(e.get("kind", ""), e.get("category", -1))
            amt = fmt_yuan(int(e["amount_fen"]))
            tdate = e.get("transaction_date", "")
            return f"🐳 鲸鲸已同步：{kname} {amt} · {cname} · {tdate}"
        if op == "void":
            return "🐳 鲸鲸已同步：撤销 1 笔账单副本"
        return "🐳 鲸鲸已同步：清除 1 笔账单副本"
    upserts = sum(1 for ev in events if ev.get("operation") == "upsert")
    removals = len(events) - upserts
    return f"🐳 鲸鲸已批量同步 {len(events)} 笔账单（入账/更新 {upserts} 笔 · 撤销/删除 {removals} 笔）"


def render_status(
    receiver_status: str,
    meta: dict,
    mode: str,
    next_run: str,
    last_attempt: dict,
    bound_just_now: bool = False,
    notify_status: str = "已关闭（默认）",
) -> str:
    book = meta.get("book", "")
    book_short = book[:8] if book else "未初始化"
    lines = ["🐳 鲸鲸记账 · 运行状态"]
    if bound_just_now:
        lines.append("已绑定当前主人私聊会话。")
    lines.append(f"接收器：{receiver_status}")
    lines.append(f"账本标识：{book_short}")
    lines.append(f"最近接收：{_short_ts(meta.get('last_received_at', ''))}")
    lines.append(f"最近核对：{_short_ts(meta.get('last_reconciled_at', ''))}")
    lines.append(f"日报模式：{MODE_NAMES.get(mode, mode)} · 下次触发：{next_run}")
    lines.append(f"同步提醒：{notify_status}")
    if last_attempt:
        src = "自动" if last_attempt["source"] == "auto" else "手动补报" if last_attempt["source"] == "manual" else last_attempt["source"]
        st_text = REPORT_STATES.get(last_attempt["status"], last_attempt["status"])
        detail = f"最近日报：{last_attempt['report_date']}（{src}）· {st_text}"
        if last_attempt.get("reason"):
            detail += f" · {last_attempt['reason']}"
        if last_attempt.get("elapsed_ms") is not None:
            detail += f" · {last_attempt['elapsed_ms']} ms"
        if last_attempt.get("message_id"):
            detail += f" · 消息ID {last_attempt['message_id']}"
        lines.append(detail)
    else:
        lines.append("最近日报：暂无投递记录")
    lines.append("口径说明：服务端无法得知手机端尚未发送的待同步笔数；汇总已排除内部划转。")
    lines.append("同步策略：只读脱敏副本（不含备注/商户/订单号）｜未进通用大模型")
    return "\n".join(lines)


def render_help() -> str:
    return (
        "🐳 鲸鲸记账 · 主人私聊只读指令\n"
        "/记账 今日｜昨日｜本周｜本月\n"
        "/记账 明细 [YYYY-MM-DD] [页码]\n"
        "/记账 分类 [今日|昨日|本周|本月]\n"
        "/记账 补报 YYYY-MM-DD\n"
        "/记账 状态｜帮助\n"
        "边界说明：手机是唯一主账本，QQ 端仅只读查账，不支持聊天记账、改账、撤销或删除；数据不进入通用大模型。"
    )
