#!/usr/bin/env python3
"""Online consistent SQLite backup tool for Jingjing Ledger (v0.2.0-4F).

Uses Python standard library `sqlite3.Connection.backup()` (compatible with both
DELETE and WAL journal modes), verifies every snapshot via `PRAGMA integrity_check`,
atomically moves it into place with `0o600` permissions on POSIX, and ONLY rotates
oldest backups after the new snapshot passes verification.
"""
import argparse
import datetime
import os
import secrets
import sqlite3
import sys
from contextlib import closing
from pathlib import Path

DEFAULT_SOURCE = "/root/dafeiyu/data/plugin_data/astrbot_plugin_jingjing_ledger/ledger.sqlite"


def verify_sqlite(path: Path) -> tuple[bool, str]:
    """Run PRAGMA integrity_check on a SQLite file in read-only mode."""
    p = Path(path)
    if not p.is_file():
        return False, f"file_not_found: {p}"
    uri = p.resolve().as_uri() + "?mode=ro"
    try:
        with closing(sqlite3.connect(uri, uri=True, timeout=5.0)) as conn:
            rows = conn.execute("PRAGMA integrity_check").fetchall()
        if rows == [("ok",)]:
            return True, "ok"
        return False, "; ".join(str(r[0]) for r in rows) or "empty_result"
    except sqlite3.Error as exc:
        return False, f"sqlite_error: {exc}"


def _list_backups(dest_dir: Path, prefix: str) -> list[Path]:
    items = [
        p
        for p in dest_dir.iterdir()
        if p.is_file() and p.name.startswith(prefix) and p.name.endswith(".sqlite")
    ]
    items.sort(key=lambda p: (p.name, p.stat().st_mtime_ns), reverse=True)
    return items


def backup_sqlite(
    source: Path,
    dest_dir: Path | None,
    keep: int = 7,
    prefix: str = "ledger-",
    dry_run: bool = False,
    verify_only: bool = False,
) -> dict:
    src = Path(source)
    if not src.is_file():
        raise FileNotFoundError(f"Source SQLite database not found: {src}")

    if verify_only:
        ok, detail = verify_sqlite(src)
        return {
            "mode": "verify_only",
            "source": str(src),
            "ok": ok,
            "integrity": detail,
        }

    if dest_dir is None:
        raise ValueError("--dest-dir is required unless --verify-only is specified")
    if keep < 1:
        raise ValueError("--keep must be >= 1")

    dst_dir = Path(dest_dir)
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    final_name = f"{prefix}{stamp}.sqlite"
    final_path = dst_dir / final_name

    if dry_run:
        existing = _list_backups(dst_dir, prefix) if dst_dir.is_dir() else []
        would_prune = [str(p) for p in existing[keep - 1 :]] if len(existing) >= keep else []
        return {
            "mode": "dry_run",
            "source": str(src),
            "target": str(final_path),
            "keep": keep,
            "would_prune": would_prune,
            "ok": True,
        }

    os.makedirs(dst_dir, exist_ok=True)
    tmp_path = dst_dir / f".{final_name}.tmp.{os.getpid()}.{secrets.token_hex(4)}"

    try:
        src_uri = src.resolve().as_uri() + "?mode=ro"
        with closing(sqlite3.connect(src_uri, uri=True, timeout=10.0)) as src_conn:
            with closing(sqlite3.connect(tmp_path, timeout=10.0)) as dst_conn:
                src_conn.backup(dst_conn, pages=64, sleep=0.01)

        ok, detail = verify_sqlite(tmp_path)
        if not ok:
            raise RuntimeError(f"Backup snapshot failed integrity_check: {detail}")

        os.replace(tmp_path, final_path)
        if os.name == "posix":
            os.chmod(final_path, 0o600)
    except Exception:
        try:
            if tmp_path.exists():
                tmp_path.unlink()
        except OSError:
            pass
        raise

    pruned = []
    backups = _list_backups(dst_dir, prefix)
    for old in backups[keep:]:
        try:
            old.unlink()
            pruned.append(str(old))
        except OSError:
            pass

    return {
        "mode": "backup",
        "source": str(src),
        "target": str(final_path),
        "integrity": "ok",
        "size_bytes": final_path.stat().st_size,
        "kept": len(backups[:keep]),
        "pruned": pruned,
        "ok": True,
    }


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(
        description="Online consistent SQLite backup & verification for Jingjing Ledger (v0.2.0-4F)."
    )
    parser.add_argument("--source", default=DEFAULT_SOURCE, help="Source ledger.sqlite path")
    parser.add_argument("--dest-dir", default=None, help="Backup destination directory")
    parser.add_argument("--keep", type=int, default=7, help="Number of verified backups to keep (default: 7)")
    parser.add_argument("--prefix", default="ledger-", help="Backup filename prefix (default: ledger-)")
    parser.add_argument("--dry-run", action="store_true", help="Print planned actions without modifying files")
    parser.add_argument("--verify-only", action="store_true", help="Only run PRAGMA integrity_check on source")
    args = parser.parse_args(argv)

    try:
        result = backup_sqlite(
            source=Path(args.source),
            dest_dir=Path(args.dest_dir) if args.dest_dir else None,
            keep=args.keep,
            prefix=args.prefix,
            dry_run=args.dry_run,
            verify_only=args.verify_only,
        )
    except Exception as exc:
        print(f"BACKUP_FAIL: {exc}", file=sys.stderr)
        return 2

    if not result.get("ok"):
        print(f"VERIFY_FAIL: {result.get('integrity', 'unknown')}", file=sys.stderr)
        return 3

    if result["mode"] == "verify_only":
        print(f"VERIFY_OK: {result['source']} (integrity_check=ok)")
    elif result["mode"] == "dry_run":
        print(f"DRY_RUN: source={result['source']} target={result['target']} keep={result['keep']} would_prune={len(result['would_prune'])}")
    else:
        print(
            f"BACKUP_OK: target={result['target']} size={result['size_bytes']} "
            f"integrity=ok kept={result['kept']} pruned={len(result['pruned'])}"
        )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
