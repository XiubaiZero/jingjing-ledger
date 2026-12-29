"""Benchmark calculation, cross-week/cross-month boundaries, daily report and pagination tests (4F)."""
import datetime
import sys
import unittest
from pathlib import Path

_TESTS_DIR = str(Path(__file__).resolve().parent)
if _TESTS_DIR not in sys.path:
    sys.path.insert(0, _TESTS_DIR)

import _helpers  # noqa: F401
from astrbot_plugin_jingjing_ledger.ledger_report import (
    compute_stats,
    period_bounds,
    render_categories,
    render_daily_report,
    render_details,
    render_summary,
)


def make_row(eid, kind, amount_fen, day="2026-12-21", platform="wechat", cat=0, status="confirmed", op="upsert", parent=""):
    return {
        "id": eid,
        "rev": 1,
        "op": op,
        "entry": None
        if op != "upsert"
        else {
            "platform": platform,
            "kind": kind,
            "amount_fen": amount_fen,
            "currency": "CNY",
            "transaction_date": day,
            "category": cat,
            "status": status,
            "parent": parent,
        },
    }


class LedgerReportBenchmarkTest(unittest.TestCase):
    def _benchmark_rows(self):
        return [
            make_row("b1", "income", 10000, "2026-12-21", "wechat", 1),
            make_row("b2", "expense", 1850, "2026-12-21", "wechat", 0),
            make_row("b3", "expense", 2000, "2026-12-21", "wechat", 2),
            make_row("b4", "expense", 1600, "2026-12-21", "alipay", 1),
            make_row("b5", "refund", 500, "2026-12-21", "wechat", 0, parent="b2"),
        ]

    def test_benchmark_5_entries_edit_and_void(self):
        d = datetime.date(2026, 12, 21)
        rows = self._benchmark_rows()

        st = compute_stats(rows, d, d)
        self.assertEqual(st.count, 5)
        self.assertEqual(st.income, 10000)
        self.assertEqual(st.expense, 5450)
        self.assertEqual(st.refund, 500)
        self.assertEqual(st.net, 5050)
        self.assertEqual(st.platform_expense, {"wechat": 3850, "alipay": 1600})
        self.assertEqual(st.category_expense, {"餐饮": 1850, "购物": 2000, "交通": 1600})

        report_text = render_daily_report(
            d,
            rows,
            {"last_reconciled_at": "2026-12-21T23:58:00+08:00", "last_received_at": "2026-12-21T23:57:00+08:00"},
        )
        self.assertIn("🐳 大肥鱼 · 12 月 21 日资金日报", report_text)
        self.assertIn("收入 ¥100.00　支出 ¥54.50　到账退款 ¥5.00", report_text)
        self.assertIn("净流入 ¥50.50", report_text)
        self.assertIn("微信支出 ¥38.50　支付宝支出 ¥16.00", report_text)
        self.assertIn("购物 ¥20.00　餐饮 ¥18.50　交通 ¥16.00", report_text)
        self.assertIn("已同步 5 笔 · 最近核对 23:58", report_text)

        rows[1]["entry"]["amount_fen"] = 1805
        st2 = compute_stats(rows, d, d)
        self.assertEqual(st2.count, 5)
        self.assertEqual(st2.expense, 5405)
        self.assertEqual(st2.net, 5095)

        rows[3] = make_row("b4", "expense", 1600, "2026-12-21", "alipay", 1, op="void")
        st3 = compute_stats(rows, d, d)
        self.assertEqual(st3.count, 4)
        self.assertEqual(st3.expense, 3805)
        self.assertEqual(st3.net, 6695)

    def test_exclusions_and_cross_year_week_month_boundaries(self):
        rows = [
            make_row("e-mon", "expense", 1000, "2024-12-30", "wechat", 0),
            make_row("e-tue", "expense", 2000, "2024-12-31", "wechat", 0),
            make_row("e-wed", "expense", 3000, "2025-01-01", "alipay", 1),
            make_row("x-transfer", "transfer", 9999, "2024-12-31", "bank", 0),
            make_row("x-draft", "expense", 8888, "2024-12-31", "wechat", 0, status="draft"),
            make_row("x-pending", "expense", 7777, "2024-12-31", "wechat", 0, status="pending"),
            make_row("x-deleted", "expense", 6666, "2024-12-31", "wechat", 0, op="delete"),
        ]
        ws, we = period_bounds("本周", datetime.date(2025, 1, 1))
        self.assertEqual((ws, we), (datetime.date(2024, 12, 30), datetime.date(2025, 1, 1)))
        st_week = compute_stats(rows, ws, we)
        self.assertEqual(st_week.count, 3)
        self.assertEqual(st_week.expense, 6000)
        self.assertEqual(st_week.excluded_transfers, 1)

        ms, me = period_bounds("本月", datetime.date(2025, 1, 1))
        self.assertEqual((ms, me), (datetime.date(2025, 1, 1), datetime.date(2025, 1, 1)))
        st_month = compute_stats(rows, ms, me)
        self.assertEqual(st_month.count, 1)
        self.assertEqual(st_month.expense, 3000)

    def test_empty_day_and_degraded_footer_and_revision_notice(self):
        d = datetime.date(2026, 12, 21)
        empty = render_daily_report(d, [], {"last_reconciled_at": "", "last_received_at": ""})
        self.assertIn("昨日暂无已同步账单", empty)
        self.assertIn("暂无同步记录", empty)
        self.assertIn("不代表当日零消费", empty)

        rows = [make_row("a1", "expense", 1200, "2026-12-21", "wechat", 0)]
        degraded = render_daily_report(
            d,
            rows,
            {"last_reconciled_at": "", "last_received_at": "2026-12-21T22:15:00+08:00"},
            revised_dates=["2026-12-19", "2026-12-20"],
        )
        self.assertIn("已同步 1 笔 · 最近接收 22:15（尚未核对）", degraded)
        self.assertIn("修订提示：2026-12-19、2026-12-20 账单有更新，可发 /记账 补报 YYYY-MM-DD 查看最新统计。", degraded)

    def test_details_and_categories_pagination_and_zero_expense(self):
        d = datetime.date(2026, 12, 21)
        rows = [make_row(f"id-{i:02d}", "expense", 100 * (i + 1), "2026-12-21", "wechat", i % 11) for i in range(13)]
        p1 = render_details(rows, d, page=1, page_size=10)
        self.assertIn("第 1/2 页 · 共 13 条", p1)
        self.assertIn("/记账 明细 2026-12-21 2", p1)
        p2 = render_details(rows, d, page=2, page_size=10)
        self.assertIn("第 2/2 页 · 共 13 条", p2)
        p3 = render_details(rows, d, page=3, page_size=10)
        self.assertIn("页码超出范围", p3)

        c1 = render_categories("本月", d, d, rows, page=1, page_size=10)
        self.assertIn("第 1/2 页 · 共 11 条", c1)
        self.assertIn("已排除内部划转", c1)
        c2 = render_categories("本月", d, d, rows, page=2, page_size=10)
        self.assertIn("第 2/2 页 · 共 11 条", c2)

        inc_only = [make_row("inc1", "income", 5000, "2026-12-21", "wechat", 0)]
        cz = render_categories("本月", d, d, inc_only)
        self.assertIn("支出 ¥0.00", cz)
        self.assertNotIn("%", cz)

        summary = render_summary("今日", d, d, inc_only, {})
        self.assertIn("收入 ¥50.00　支出 ¥0.00", summary)


if __name__ == "__main__":
    unittest.main()
