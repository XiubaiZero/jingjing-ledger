"""Single-owner ledger receiver and SQLite storage (v0.2.0-4E).

Only bind on 127.0.0.1 behind a trusted HTTPS reverse proxy.
Backward compatible with 4D ledger.sqlite and 4-endpoint sync protocol.
"""
import asyncio
import datetime
import hashlib
import json
import re
import secrets
import sqlite3
import time
from contextlib import closing
from pathlib import Path
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from aiohttp import web

try:
    SHANGHAI = ZoneInfo("Asia/Shanghai")
except ZoneInfoNotFoundError:
    SHANGHAI = datetime.timezone(datetime.timedelta(hours=8), name="Asia/Shanghai")

ENTRY_FIELDS = frozenset("platform kind amount_fen currency transaction_date category status parent".split())
EVENT_FIELDS = frozenset("event_id entry_id revision operation entry".split())


def sha(s: str) -> str:
    return hashlib.sha256(s.encode("utf-8")).hexdigest()


def now_bj_iso() -> str:
    return datetime.datetime.now(SHANGHAI).isoformat(timespec="microseconds")


def validate_port(port) -> int:
    if isinstance(port, bool):
        raise ValueError("端口配置无效，须为 1024–65535 整数")
    try:
        value = int(port)
    except (TypeError, ValueError) as exc:
        raise ValueError("端口配置无效，须为 1024–65535 整数") from exc
    if not (1024 <= value <= 65535):
        raise ValueError("端口超出允许范围（1024–65535）")
    return value


def require(ok, status=400):
    if not ok:
        raise {
            400: web.HTTPBadRequest,
            401: web.HTTPUnauthorized,
            409: web.HTTPConflict,
            429: web.HTTPTooManyRequests,
        }[status]()


def ident(x) -> bool:
    return type(x) is str and bool(re.fullmatch(r"[a-zA-Z0-9_-]{1,64}", x))


def validate(d):
    require(type(d) is dict and set(d) == EVENT_FIELDS)
    require(ident(d["event_id"]) and ident(d["entry_id"]))
    require(type(d["revision"]) is int and 0 < d["revision"] < 2**31)
    e = d["entry"]
    if d["operation"] in ("delete", "void"):
        require(e is None)
        return
    require(d["operation"] == "upsert" and type(e) is dict and set(e) == ENTRY_FIELDS)
    require(
        e["currency"] == "CNY"
        and e["status"] == "confirmed"
        and type(e["amount_fen"]) is int
        and 0 < e["amount_fen"] < 10**14
    )
    require(
        e["kind"] in ("expense", "income", "refund", "transfer")
        and e["platform"] in ("wechat", "alipay", "bank", "cash", "other")
    )
    require(type(e["category"]) is int and 0 <= e["category"] < 100)
    require(
        type(e["transaction_date"]) is str
        and datetime.date.fromisoformat(e["transaction_date"]).isoformat() == e["transaction_date"]
    )
    require((ident(e["parent"]) and e["parent"] != d["entry_id"]) if e["kind"] == "refund" else e["parent"] == "")


def digest(e) -> str:
    if not e:
        return "-"
    return sha("|".join(str(e[k]) for k in "platform kind amount_fen transaction_date category parent".split()))


class Service:
    MAX_FAIL_BUCKETS = 256

    def __init__(self, root, on_event_committed=None):
        self.root = Path(root)
        self.root.mkdir(parents=True, exist_ok=True)
        self.path = self.root / "ledger.sqlite"
        self.fail = {}
        self.on_event_committed = on_event_committed
        with closing(self.connect()) as db, db:
            db.executescript(
                """
                CREATE TABLE IF NOT EXISTS config(k TEXT PRIMARY KEY, v TEXT);
                CREATE TABLE IF NOT EXISTS events(id TEXT PRIMARY KEY, hash TEXT);
                CREATE TABLE IF NOT EXISTS entries(id TEXT PRIMARY KEY, rev INTEGER, op TEXT, data TEXT);
                CREATE TABLE IF NOT EXISTS revisions(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    book TEXT NOT NULL,
                    entry_id TEXT NOT NULL,
                    rev INTEGER NOT NULL,
                    op TEXT NOT NULL,
                    affected_date TEXT NOT NULL,
                    recorded_at TEXT NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_revisions_book_date
                    ON revisions(book, affected_date, recorded_at);
                CREATE TABLE IF NOT EXISTS reports(
                    book TEXT NOT NULL,
                    owner_id TEXT NOT NULL,
                    report_date TEXT NOT NULL,
                    report_type TEXT NOT NULL,
                    status TEXT NOT NULL,
                    digest TEXT NOT NULL,
                    message_id TEXT,
                    reason TEXT,
                    updated_at TEXT NOT NULL,
                    PRIMARY KEY (book, owner_id, report_date, report_type)
                );
                CREATE TABLE IF NOT EXISTS report_attempts(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    book TEXT NOT NULL,
                    report_date TEXT NOT NULL,
                    report_type TEXT NOT NULL,
                    source TEXT NOT NULL,
                    started TEXT NOT NULL,
                    status TEXT NOT NULL,
                    reason TEXT,
                    message_id TEXT,
                    elapsed_ms INTEGER
                );
                CREATE INDEX IF NOT EXISTS idx_report_attempts_book_date
                    ON report_attempts(book, report_date, id);
                """
            )
            db.execute("INSERT OR IGNORE INTO config VALUES('book',?)", (secrets.token_hex(16),))

    def connect(self):
        return sqlite3.connect(self.path, timeout=4)

    def admin(self, action: str) -> str:
        with closing(self.connect()) as db, db:
            db.execute("DELETE FROM config WHERE k IN ('pin','expires')")
            if action == "revoke":
                db.execute("DELETE FROM config WHERE k='token'")
                return "revoked"
            code = secrets.token_urlsafe(18)
            db.executemany(
                "INSERT INTO config VALUES(?,?)",
                [("pin", sha(code)), ("expires", str(time.time() + 300))],
            )
            return code

    def meta(self) -> dict:
        with closing(self.connect()) as db:
            cfg = dict(db.execute("SELECT k, v FROM config WHERE k IN ('book','last_received_at','last_reconciled_at')"))
        return {
            "book": cfg.get("book", ""),
            "last_received_at": cfg.get("last_received_at", ""),
            "last_reconciled_at": cfg.get("last_reconciled_at", ""),
        }

    def book_id(self) -> str:
        return self.meta()["book"]

    def list_entries(self) -> list:
        rows = []
        with closing(self.connect()) as db:
            for key, rev, op, data in db.execute("SELECT id, rev, op, data FROM entries ORDER BY id"):
                rows.append({"id": key, "rev": rev, "op": op, "entry": json.loads(data)})
        return rows

    def day_digest(self, day_str: str) -> str:
        lines = []
        with closing(self.connect()) as db:
            for key, rev, op, data in db.execute("SELECT id, rev, op, data FROM entries ORDER BY id"):
                e = json.loads(data)
                if e and e.get("transaction_date") == day_str:
                    lines.append(f"{key}|{rev}|{op}|{digest(e)}")
        return sha("\n".join(lines))

    def reserve_daily_report(self, owner_id: str, report_date: str, day_digest_val: str, now_iso: str) -> bool:
        book = self.book_id()
        with closing(self.connect()) as db, db:
            cur = db.execute(
                """
                INSERT OR IGNORE INTO reports(
                    book, owner_id, report_date, report_type, status, digest, message_id, reason, updated_at
                ) VALUES(?,?,?,'daily_auto','pending',?,NULL,'pending',?)
                """,
                (book, owner_id, report_date, day_digest_val, now_iso),
            )
            return cur.rowcount == 1

    def get_report(self, owner_id: str, report_date: str, report_type: str = "daily_auto"):
        book = self.book_id()
        with closing(self.connect()) as db:
            cur = db.execute(
                """
                SELECT book, owner_id, report_date, report_type, status, digest, message_id, reason, updated_at
                FROM reports WHERE book=? AND owner_id=? AND report_date=? AND report_type=?
                """,
                (book, owner_id, report_date, report_type),
            )
            row = cur.fetchone()
            return dict(zip((c[0] for c in cur.description), row)) if row else None

    def begin_attempt(self, report_date: str, report_type: str, source: str, started: str) -> int:
        book = self.book_id()
        with closing(self.connect()) as db, db:
            cur = db.execute(
                """
                INSERT INTO report_attempts(book, report_date, report_type, source, started, status)
                VALUES(?,?,?,?,?,'pending')
                """,
                (book, report_date, report_type, source, started),
            )
            return cur.lastrowid

    def end_attempt(
        self,
        attempt_id: int,
        owner_id: str,
        report_date: str,
        report_type: str,
        status: str,
        reason: str,
        message_id,
        elapsed_ms: int,
        now_iso: str,
        day_digest_val: str = "",
    ):
        book = self.book_id()
        with closing(self.connect()) as db, db:
            db.execute(
                """
                UPDATE report_attempts
                SET status=?, reason=?, message_id=?, elapsed_ms=?
                WHERE id=? AND book=?
                """,
                (status, reason, message_id, elapsed_ms, attempt_id, book),
            )
            if report_type == "daily_auto":
                db.execute(
                    """
                    UPDATE reports
                    SET status=?, message_id=?, reason=?, updated_at=?
                    WHERE book=? AND owner_id=? AND report_date=? AND report_type='daily_auto'
                      AND (status IN ('pending','failed') OR ?='sent')
                    """,
                    (status, message_id, reason, now_iso, book, owner_id, report_date, status),
                )
            else:
                db.execute(
                    """
                    INSERT OR REPLACE INTO reports(
                        book, owner_id, report_date, report_type, status, digest, message_id, reason, updated_at
                    ) VALUES(?,?,?,?,?,?,?,?,?)
                    """,
                    (book, owner_id, report_date, report_type, status, day_digest_val, message_id, reason, now_iso),
                )

    def last_attempt(self, report_date: str = None):
        book = self.book_id()
        with closing(self.connect()) as db:
            if report_date:
                cur = db.execute(
                    """
                    SELECT id, book, report_date, report_type, source, started, status, reason, message_id, elapsed_ms
                    FROM report_attempts WHERE book=? AND report_date=? ORDER BY id DESC LIMIT 1
                    """,
                    (book, report_date),
                )
            else:
                cur = db.execute(
                    """
                    SELECT id, book, report_date, report_type, source, started, status, reason, message_id, elapsed_ms
                    FROM report_attempts WHERE book=? ORDER BY id DESC LIMIT 1
                    """,
                    (book,),
                )
            row = cur.fetchone()
            return dict(zip((c[0] for c in cur.description), row)) if row else None

    def revised_dates_for_report(self, owner_id: str, current_report_date: str) -> list:
        """Find previously auto-reported dates changed after the latest auto report."""
        book = self.book_id()
        with closing(self.connect()) as db:
            prev_reports = list(
                db.execute(
                    """
                    SELECT report_date, digest, updated_at
                    FROM reports
                    WHERE book=? AND owner_id=? AND report_type='daily_auto'
                      AND status IN ('sent', 'uncertain')
                      AND report_date < ?
                    ORDER BY report_date ASC
                    """,
                    (book, owner_id, current_report_date),
                )
            )
            if not prev_reports:
                return []
            latest_report_ts = max(r[2] for r in prev_reports)
            revised = []
            for rdate, old_digest, r_updated_at in prev_reports:
                cutoff = latest_report_ts if latest_report_ts >= r_updated_at else r_updated_at
                has_new_rev = db.execute(
                    """
                    SELECT 1 FROM revisions
                    WHERE book=? AND affected_date=? AND recorded_at > ?
                    LIMIT 1
                    """,
                    (book, rdate, cutoff),
                ).fetchone()
                if not has_new_rev:
                    continue
                if self.day_digest(rdate) != old_digest:
                    revised.append(rdate)
            return revised

    def process(self, path, auth, d):
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            cfg = dict(db.execute("SELECT * FROM config"))
            book = cfg["book"]
            if path == "pair":
                require(type(d) is dict and set(d) == {"code"} and type(d["code"]) is str)
                require(
                    float(cfg.get("expires", 0)) > time.time()
                    and secrets.compare_digest(sha(d["code"]), cfg.get("pin", "")),
                    401,
                )
                token = secrets.token_urlsafe(32)
                db.execute("DELETE FROM config WHERE k IN ('pin','expires')")
                db.execute("INSERT OR REPLACE INTO config VALUES('token',?)", (sha(token),))
                return dict(book=book, token=token)
            require(
                auth.startswith("Bearer ")
                and secrets.compare_digest(sha(auth[7:]), cfg.get("token", "")),
                401,
            )
            now_iso = now_bj_iso()
            if path == "entries/events":
                validate(d)
                eid, key, rev, op, e = [d[k] for k in ("event_id", "entry_id", "revision", "operation", "entry")]
                h = sha(json.dumps(d, sort_keys=True))
                prior = db.execute("SELECT hash FROM events WHERE id=?", (eid,)).fetchone()
                old = db.execute("SELECT rev,op,data FROM entries WHERE id=?", (key,)).fetchone()
                if prior:
                    require(prior[0] == h, 409)
                else:
                    data = json.dumps(e, sort_keys=True)
                    require(not old or old[0] < rev or old == (rev, op, data), 409)
                    old_entry = json.loads(old[2]) if old and old[2] else None
                    db.execute("INSERT OR REPLACE INTO entries VALUES(?,?,?,?)", (key, rev, op, data))
                    db.execute("INSERT INTO events VALUES(?,?)", (eid, h))
                    rows = {i: json.loads(v) for i, v in db.execute("SELECT id,data FROM entries WHERE op='upsert'")}
                    totals = {}
                    for r in rows.values():
                        if r["kind"] == "refund":
                            p = r["parent"]
                            totals[p] = totals.get(p, 0) + r["amount_fen"]
                            require(p in rows and rows[p]["kind"] == "expense" and totals[p] <= rows[p]["amount_fen"], 409)
                    affected_dates = set()
                    if e and "transaction_date" in e:
                        affected_dates.add(e["transaction_date"])
                    if old_entry and "transaction_date" in old_entry:
                        affected_dates.add(old_entry["transaction_date"])
                    if not affected_dates:
                        prev_date = db.execute(
                            "SELECT affected_date FROM revisions WHERE book=? AND entry_id=? ORDER BY id DESC LIMIT 1",
                            (book, key),
                        ).fetchone()
                        if prev_date:
                            affected_dates.add(prev_date[0])
                    for adate in sorted(affected_dates):
                        db.execute(
                            """
                            INSERT INTO revisions(book, entry_id, rev, op, affected_date, recorded_at)
                            VALUES(?,?,?,?,?,?)
                            """,
                            (book, key, rev, op, adate, now_iso),
                        )
                    db.execute("INSERT OR REPLACE INTO config VALUES('last_received_at',?)", (now_iso,))
                    return dict(
                        book=book,
                        event_id=eid,
                        entry_id=key,
                        revision=rev,
                        status="committed",
                        _newly_committed=True,
                        _op=op,
                        _entry=e,
                    )
                return dict(book=book, event_id=eid, entry_id=key, revision=rev, status="committed")
            start, end = d.get("start", "1900-01-01"), d.get("end", "9999-12-31")
            require(datetime.date.fromisoformat(start) <= datetime.date.fromisoformat(end))
            out = []
            totals = dict(expense=0, income=0, refund=0, count=0)
            for key, rev, op, data in db.execute("SELECT * FROM entries ORDER BY id"):
                e = json.loads(data)
                if e and not start <= e["transaction_date"] <= end:
                    continue
                if e and e["kind"] != "transfer":
                    totals[e["kind"]] += e["amount_fen"]
                    totals["count"] += 1
                out.append(f"{key}|{rev}|{op}|{digest(e)}")
            if path == "entries/manifest":
                pos = int(d.get("offset", "0"))
                require(0 <= pos <= 2147483647)
                return dict(book=book, rows=out[pos : pos + 100], more=len(out) > pos + 100)
            db.execute("INSERT OR REPLACE INTO config VALUES('last_reconciled_at',?)", (now_iso,))
            return dict(
                book=book,
                version=1,
                digest=sha("\n".join(out)),
                net=totals["income"] + totals["refund"] - totals["expense"],
                **totals,
            )

    @staticmethod
    def _client_ip(req) -> str:
        peer = (getattr(req, "remote", None) or "").strip()
        if not peer and getattr(req, "transport", None) is not None:
            info = req.transport.get_extra_info("peername")
            if isinstance(info, tuple) and info:
                peer = str(info[0])
        if peer in ("127.0.0.1", "::1", "localhost"):
            xri = (req.headers.get("X-Real-IP", "") or "").strip()
            if xri and len(xri) <= 64 and not any(ch.isspace() for ch in xri):
                return xri
        return peer or "unknown"

    def _record_pair_failure(self, ip: str, now: float):
        cutoff = now - 60.0
        bucket = [x for x in self.fail.get(ip, []) if x > cutoff]
        bucket.append(now)
        self.fail[ip] = bucket
        if len(self.fail) > self.MAX_FAIL_BUCKETS:
            for k in list(self.fail):
                fresh = [x for x in self.fail[k] if x > cutoff]
                if fresh:
                    self.fail[k] = fresh
                else:
                    self.fail.pop(k, None)
            while len(self.fail) > self.MAX_FAIL_BUCKETS:
                oldest = min(self.fail.items(), key=lambda kv: max(kv[1]) if kv[1] else 0.0)[0]
                if oldest == ip and len(self.fail) > 1:
                    candidates = [k for k in self.fail if k != ip]
                    oldest = min(candidates, key=lambda k: max(self.fail[k]) if self.fail[k] else 0.0)
                self.fail.pop(oldest, None)

    def app(self):
        app = web.Application(client_max_size=8192)

        async def handle(req):
            path = req.path[4:]
            client_ip = self._client_ip(req) if path == "pair" else ""
            if path == "pair":
                now = time.monotonic()
                cutoff = now - 60.0
                bucket = [x for x in self.fail.get(client_ip, []) if x > cutoff]
                if bucket:
                    self.fail[client_ip] = bucket
                else:
                    self.fail.pop(client_ip, None)
                require(len(bucket) < 6, 429)
            try:
                d = await req.json() if req.method == "POST" else dict(req.query)
                result = await asyncio.to_thread(self.process, path, req.headers.get("Authorization", ""), d)
                newly = bool(result.pop("_newly_committed", False))
                op = result.pop("_op", None)
                entry = result.pop("_entry", None)
                if newly and self.on_event_committed is not None:
                    try:
                        self.on_event_committed(
                            {
                                "entry_id": result.get("entry_id"),
                                "revision": result.get("revision"),
                                "operation": op,
                                "entry": entry,
                            }
                        )
                    except Exception:
                        pass
                return web.json_response(result, headers={"Cache-Control": "no-store"})
            except web.HTTPTooManyRequests:
                raise
            except web.HTTPException:
                if path == "pair":
                    self._record_pair_failure(client_ip, time.monotonic())
                raise
            except (KeyError, ValueError, TypeError, OverflowError, RecursionError):
                if path == "pair":
                    self._record_pair_failure(client_ip, time.monotonic())
                raise web.HTTPBadRequest()

        for path in ("pair", "entries/events", "reconciliation", "entries/manifest"):
            app.router.add_route("POST" if path in ("pair", "entries/events") else "GET", "/v1/" + path, handle)
        return app


if __name__ == "__main__":
    import argparse

    p = argparse.ArgumentParser()
    p.add_argument("action", choices=["pair", "revoke", "serve"])
    p.add_argument("data_dir")
    p.add_argument("--port", type=int, default=18641)
    a = p.parse_args()
    srv = Service(a.data_dir)
    if a.action == "serve":
        port = validate_port(a.port)
        web.run_app(srv.app(), host="127.0.0.1", port=port, access_log=None)
    else:
        print(srv.admin(a.action))
