"""4G.1 backup_ledger.py tests, Route A bootstrap & full Nginx-IP audits, LF checks & SHA256/4D-4G immutability."""
import hashlib
import importlib.util
import json
import re
import shutil
import sqlite3
import subprocess
import sys
import threading
import time
import unittest
import zipfile
from contextlib import closing
from pathlib import Path

_TESTS_DIR = str(Path(__file__).resolve().parent)
if _TESTS_DIR not in sys.path:
    sys.path.insert(0, _TESTS_DIR)

import yaml

from _helpers import (
    APK_PATH_4G,
    DEPLOY_DIR,
    DEPLOY_ZIP_4G,
    ROOT_4G,
    SOURCE_ZIP_4G,
    SafeTempDir,
    ZIP_PATH_4G,
)

BACKUP_SCRIPT = DEPLOY_DIR / "scripts" / "backup_ledger.py"
EXPECTED_4D_APK_SHA256 = "ebb709f069c641e96a4a0043664419197069170dc981985dd654af4c53813428"
EXPECTED_4E_APK_SHA256 = "934a7e3db5679881dcbdcd01dde4ed790b0fa936c7f08569c379f406dc158411"
EXPECTED_4F_PLUGIN_SHA256 = "12e7ae661685a5b6fc9e121221e77023b9c1332e82b8a718c75501b5cf768f0d"
EXPECTED_4F_DEPLOY_SHA256 = "a76006b8d2bca3b568b891569e99cc5291e814e5192c16f3b2e594e03ae9d0e7"
EXPECTED_4G_APK_SHA256 = "e7b0a6d333b60cf5865f3fd49d80f8008f1264e044add8f8f389390afbb2640b"
EXPECTED_4G_PLUGIN_SHA256 = "1379170aa8a97f9bf0dffd187b80b45fce37956b9fee196add4bc4266c6496cf"


def _load_backup_module():
    spec = importlib.util.spec_from_file_location("backup_ledger_4g1", BACKUP_SCRIPT)
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def _create_ledger_db(path: Path, count: int = 10, wal: bool = False):
    with closing(sqlite3.connect(path)) as db, db:
        if wal:
            db.execute("PRAGMA journal_mode=WAL")
        db.executescript(
            """
            CREATE TABLE IF NOT EXISTS config(k TEXT PRIMARY KEY, v TEXT);
            CREATE TABLE IF NOT EXISTS events(id TEXT PRIMARY KEY, hash TEXT);
            CREATE TABLE IF NOT EXISTS entries(id TEXT PRIMARY KEY, rev INTEGER, op TEXT, data TEXT);
            INSERT OR REPLACE INTO config VALUES('book', '0123456789abcdef0123456789abcdef');
            """
        )
        for i in range(count):
            db.execute(
                "INSERT OR REPLACE INTO entries VALUES(?,?,?,?)",
                (f"e-{i:04d}", 1, "upsert", json.dumps({"amount_fen": 100 + i, "kind": "expense"})),
            )


class BackupLedger4G1Test(unittest.TestCase):
    def setUp(self):
        self.mod = _load_backup_module()

    def test_concurrent_online_backup_delete_and_wal_modes(self):
        for wal_mode in (False, True):
            with SafeTempDir("jj4g1-bkp-") as tmp:
                src = Path(tmp) / "ledger.sqlite"
                dst = Path(tmp) / "backups"
                _create_ledger_db(src, count=20, wal=wal_mode)
                stop_evt = threading.Event()
                writer_errors = []

                def writer():
                    i = 100
                    try:
                        while not stop_evt.is_set() and i < 200:
                            with closing(sqlite3.connect(src, timeout=5.0)) as conn, conn:
                                conn.execute(
                                    "INSERT OR REPLACE INTO entries VALUES(?,?,?,?)",
                                    (f"live-{i}", 1, "upsert", json.dumps({"amount_fen": i, "kind": "expense"})),
                                )
                            i += 1
                            time.sleep(0.002)
                    except Exception as exc:
                        writer_errors.append(exc)

                t = threading.Thread(target=writer, daemon=True)
                t.start()
                try:
                    time.sleep(0.01)
                    res = self.mod.backup_sqlite(src, dst, keep=7)
                finally:
                    stop_evt.set()
                    t.join(timeout=5)

                self.assertEqual(writer_errors, [])
                self.assertTrue(res["ok"])
                ok, detail = self.mod.verify_sqlite(Path(res["target"]))
                self.assertTrue(ok, detail)

    def test_missing_or_corrupted_source_preserves_existing_backups(self):
        with SafeTempDir("jj4g1-err-") as tmp:
            dst = Path(tmp) / "backups"
            src = Path(tmp) / "ledger.sqlite"
            _create_ledger_db(src, count=5)
            r1 = self.mod.backup_sqlite(src, dst, keep=3)
            self.assertTrue(Path(r1["target"]).is_file())
            self.assertNotEqual(self.mod.main(["--source", str(Path(tmp) / "missing.sqlite"), "--dest-dir", str(dst)]), 0)
            self.assertTrue(Path(r1["target"]).is_file())
            corrupt = Path(tmp) / "corrupt.sqlite"
            corrupt.write_bytes(b"BROKEN_DB" * 50)
            self.assertNotEqual(self.mod.main(["--source", str(corrupt), "--dest-dir", str(dst)]), 0)
            self.assertTrue(Path(r1["target"]).is_file())
            self.assertEqual(list(dst.glob("*.tmp*")), [])
            self.assertEqual(self.mod.main(["--source", str(src), "--verify-only"]), 0)
            self.assertNotEqual(self.mod.main(["--source", str(corrupt), "--verify-only"]), 0)

    def test_rotation_keep_3_and_dry_run(self):
        with SafeTempDir("jj4g1-rot-") as tmp:
            src = Path(tmp) / "ledger.sqlite"
            dst = Path(tmp) / "backups"
            _create_ledger_db(src, count=3)
            self.assertTrue(self.mod.backup_sqlite(src, dst, keep=3, dry_run=True)["ok"])
            self.assertFalse(dst.exists())
            created = []
            for _ in range(5):
                r = self.mod.backup_sqlite(src, dst, keep=3)
                created.append(Path(r["target"]).name)
                time.sleep(0.01)
            remaining = sorted(p.name for p in dst.glob("ledger-*.sqlite"))
            self.assertEqual(remaining, sorted(created[-3:]))


class RouteAAndDeployAudit4G1Test(unittest.TestCase):
    def test_route_a_bootstrap_and_full_nginx_ip_sidecar_security_audit(self):
        ip_dir = DEPLOY_DIR / "nginx-ip-sidecar"

        # 1. BUG-4G-02: Bootstrap 80-only template audit
        boot_path = ip_dir / "nginx.bootstrap.conf.template"
        self.assertTrue(boot_path.is_file(), "Missing nginx.bootstrap.conf.template")
        boot = boot_path.read_text("utf-8")
        boot_non_comment = "\n".join(ln for ln in boot.splitlines() if not ln.lstrip().startswith("#"))
        self.assertIn("listen 80 default_server;", boot_non_comment)
        self.assertIn('server_name <PUBLIC_IP> "";', boot_non_comment)
        self.assertIn('if ($host != "<PUBLIC_IP>")', boot_non_comment)
        self.assertIn("location ^~ /.well-known/acme-challenge/", boot_non_comment)
        self.assertIn("limit_except GET HEAD", boot_non_comment)
        self.assertIn("return 444;", boot_non_comment)
        self.assertNotIn("443", boot_non_comment)
        self.assertNotIn("ssl_certificate", boot_non_comment)
        self.assertNotIn("6185", boot)
        self.assertNotIn("ssl_reject_handshake", boot)

        # 2. Full 80+443 Route A template audit
        conf = (ip_dir / "nginx.conf.template").read_text("utf-8")
        non_comment = "\n".join(ln for ln in conf.splitlines() if not ln.lstrip().startswith("#"))
        self.assertNotIn("ssl_reject_handshake", non_comment)
        self.assertNotIn("ssl_reject_handshake on", conf)
        self.assertIn("listen 80 default_server;", conf)
        self.assertIn("location ^~ /.well-known/acme-challenge/", conf)
        self.assertIn("listen 443 ssl default_server;", conf)
        self.assertIn('server_name <PUBLIC_IP> "";', conf)
        self.assertIn('if ($host != "<PUBLIC_IP>")', conf)
        for p in ("/v1/pair", "/v1/entries/events", "/v1/reconciliation", "/v1/entries/manifest"):
            self.assertIn(f"location = {p}", conf)
        self.assertIn("worker_processes 1;", conf)
        self.assertIn("worker_connections 512;", conf)
        self.assertIn("rate=6r/m", conf)
        self.assertIn("rate=60r/m", conf)
        self.assertIn("limit_conn ledger_conn 10;", conf)
        self.assertIn("client_max_body_size 8k;", conf)
        self.assertIn("proxy_request_buffering off;", conf)
        self.assertIn("proxy_buffering off;", conf)
        self.assertIn("proxy_set_header Authorization $http_authorization;", conf)
        self.assertIn("proxy_set_header X-Real-IP $remote_addr;", conf)
        self.assertIn("TLSv1.2 TLSv1.3", conf)
        self.assertIn("ip.fullchain.cer", conf)
        self.assertNotIn("6185", conf)
        m = re.search(r"log_format\s+ledger_safe\s+([^;]+);", conf)
        self.assertIsNotNone(m)
        for forbidden in ("$http_authorization", "$request_body", "$args"):
            self.assertNotIn(forbidden, m.group(1))

        # 3. cert_renew_ip.sh --bootstrap flow audit
        renew = (ip_dir / "cert_renew_ip.sh").read_text("utf-8")
        self.assertIn("--bootstrap", renew)
        self.assertIn("nginx.bootstrap.conf.template", renew)
        self.assertIn("nginx.conf.template", renew)
        self.assertIn("docker compose -f", renew)
        self.assertIn("--cert-profile shortlived", renew)
        self.assertIn("--days 3", renew)
        self.assertIn("--webroot", renew)
        self.assertIn("--fullchain-file", renew)
        self.assertIn("nginx -t", renew)
        self.assertIn("nginx -s reload", renew)
        self.assertIn("/v1/reconciliation", renew)

        chk = (ip_dir / "check_cert_expiry.sh").read_text("utf-8")
        self.assertIn("172800", chk)
        self.assertIn("-checkend", chk)

        caddy = (ip_dir / "Caddyfile.shortlived.example").read_text("utf-8")
        self.assertIn("profile shortlived", caddy)
        self.assertIn("disable_http_challenge", caddy)

    def test_tailscale_and_domain_nginx_templates_preserved(self):
        ts_compose = yaml.safe_load((DEPLOY_DIR / "tailscale-sidecar" / "compose.yaml").read_text("utf-8"))
        svc = ts_compose["services"]["ledger-tailscale"]
        self.assertEqual(svc["mem_limit"], "128m")
        self.assertIn("TS_USERSPACE=true", svc["environment"])
        self.assertIn("TS_EXTRA_ARGS=--accept-dns=false", svc["environment"])
        serve_txt = (DEPLOY_DIR / "tailscale-sidecar" / "config" / "serve.json").read_text("utf-8")
        self.assertIn("http://127.0.0.1:18641", serve_txt)
        self.assertNotIn("6185", serve_txt)

        dom_conf = (DEPLOY_DIR / "nginx-sidecar" / "nginx.conf").read_text("utf-8")
        self.assertIn("ssl_reject_handshake on;", dom_conf)
        self.assertNotIn("6185", dom_conf)

    def test_all_shell_scripts_lf_only_and_safe(self):
        bash_bin = shutil.which("bash")
        usable_bash = None
        if bash_bin:
            if subprocess.run([bash_bin, "-c", "exit 0"], capture_output=True).returncode == 0:
                usable_bash = bash_bin

        sh_files = [
            DEPLOY_DIR / "nginx-ip-sidecar" / "cert_renew_ip.sh",
            DEPLOY_DIR / "nginx-ip-sidecar" / "check_cert_expiry.sh",
            DEPLOY_DIR / "scripts" / "verify_4g_health.sh",
            DEPLOY_DIR / "scripts" / "rollback_4g.sh",
        ]
        for p in sh_files:
            raw = p.read_bytes()
            self.assertNotIn(b"\r\n", raw, f"{p.name} must use Unix LF only")
            txt = raw.decode("utf-8")
            self.assertTrue(txt.startswith("#!/usr/bin/env bash"), f"{p.name} missing shebang")
            self.assertNotRegex(txt, r"rm\s+-rf|unlink|DROP\s+TABLE")
            self.assertNotRegex(txt, r"sk-[A-Za-z0-9]{20,}|tskey-auth-[a-zA-Z0-9]{10,}")
            non_c = "\n".join(ln.strip() for ln in txt.splitlines() if ln.strip() and not ln.strip().startswith("#"))
            self.assertEqual(len(re.findall(r"(?m)^if\b", non_c)), len(re.findall(r"(?m)^fi\b", non_c)), p.name)
            self.assertEqual(len(re.findall(r"(?m)^case\b", non_c)), len(re.findall(r"(?m)^esac\b", non_c)), p.name)
            self.assertEqual(len(re.findall(r"(?m)^for\b", non_c)), len(re.findall(r"(?m)^done\b", non_c)), p.name)
            if usable_bash:
                proc = subprocess.run([usable_bash, "-n", str(p)], capture_output=True, text=True)
                self.assertEqual(proc.returncode, 0, proc.stderr)

    def test_sha256sums_deliverables_and_4d_4e_4f_4g_immutability(self):
        sums = ROOT_4G / "SHA256SUMS.txt"
        entries = {}
        for ln in sums.read_text("utf-8").splitlines():
            if ln.strip():
                h, fn = re.split(r"\s+", ln.strip(), maxsplit=1)
                entries[fn] = h
        self.assertEqual(
            set(entries.keys()),
            {ZIP_PATH_4G.name, DEPLOY_ZIP_4G.name, SOURCE_ZIP_4G.name, APK_PATH_4G.name},
        )
        for fn, expected in entries.items():
            actual = hashlib.sha256((ROOT_4G / fn).read_bytes()).hexdigest()
            self.assertEqual(actual, expected, f"SHA256 mismatch for {fn}")

        # Verify 4D, 4E, 4F, 4G original deliverables are 100% untouched
        checks = [
            (ROOT_4G.parent / "jingjing-ledger-0.2.0-4D" / "Jingjing-0.2.0-4D.apk", EXPECTED_4D_APK_SHA256),
            (ROOT_4G.parent / "jingjing-ledger-0.2.0-4E" / "Jingjing-0.2.0-4E.apk", EXPECTED_4E_APK_SHA256),
            (ROOT_4G.parent / "jingjing-ledger-0.2.0-4F" / "astrbot_plugin_jingjing_ledger-v0.2.0-4F.zip", EXPECTED_4F_PLUGIN_SHA256),
            (ROOT_4G.parent / "jingjing-ledger-0.2.0-4F" / "jingjing-ledger-4F-deploy-kit.zip", EXPECTED_4F_DEPLOY_SHA256),
            (ROOT_4G.parent / "jingjing-ledger-0.2.0-4G" / "Jingjing-0.2.0-4G.apk", EXPECTED_4G_APK_SHA256),
            (ROOT_4G.parent / "jingjing-ledger-0.2.0-4G" / "astrbot_plugin_jingjing_ledger-v0.2.0-4G.zip", EXPECTED_4G_PLUGIN_SHA256),
        ]
        for path, exp in checks:
            self.assertTrue(path.is_file(),path.name)
            self.assertEqual(hashlib.sha256(path.read_bytes()).hexdigest(), exp, f"Baseline modified: {path}")

        for z in (ZIP_PATH_4G, DEPLOY_ZIP_4G, SOURCE_ZIP_4G):
            with zipfile.ZipFile(z, "r") as zf:
                for n in zf.namelist():
                    self.assertNotIn("__pycache__", n)
                    self.assertFalse(n.endswith(".pyc"))
                    self.assertFalse(n.endswith("/.env"))
                    self.assertFalse(n.endswith(".p12"))
                    self.assertFalse(n.endswith(".pass"))


if __name__ == "__main__":
    unittest.main()
