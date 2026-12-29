"""Offline tests. Bash stubs are installed before sourcing any deployment code."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import unittest

ROOT = Path(__file__).resolve().parent.parent
DEPLOY = ROOT / "deploy"
REPAIR = DEPLOY / "scripts/repair_route_a.sh"
VERIFY = DEPLOY / "scripts/verify_v021_health.sh"
BASH = os.environ.get("LEDGER_BASH") or shutil.which("bash")
STUBS = r"""
set -eu
export PUBLIC_IP=192.0.2.1 LEDGER_DB=README.md CERT_FILE=missing.synthetic
export ROUTE_A_COMPOSE=deploy/nginx-ip-sidecar/compose.yaml TS_COMPOSE=deploy/tailscale-sidecar/compose.yaml
export ID=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
docker() {
    echo "DOCKER $*" >&2
    case "$*" in
        *NetworkMode*) echo "container:${MODE:-$ID}" ;;
        *State.Running*) echo "${RUNNING:-true}" ;;
        *inspect*) echo "$ID" ;;
        *compose*) echo "RECREATE $*" ;;
        *exec*) echo "EXEC $*" ; return 0 ;;
        *) return 0 ;;
    esac
}
curl() { echo "CURL $*" >&2; echo "${HTTP:-401}"; }
sleep() { :; }
ss() { echo ":443 "; }
timeout() {
    [[ "$1" == 60 ]] || return 1
    if [[ "${NOT_READY:-0}" == 1 ]]; then return 124; fi
    shift
    "$@"
}
export -f docker curl sleep ss timeout
file=$1
shift
source "$file" "$@"
"""


class Deploy021(unittest.TestCase):
    def invoke(self, file, *args, **env):
        return subprocess.run([BASH, "--noprofile", "--norc", "-c", STUBS, "_",
                               file.relative_to(ROOT).as_posix(), *args],
                              cwd=ROOT, env={**os.environ, **env}, text=True,
                              encoding="utf-8", errors="replace", capture_output=True, timeout=15)

    def test_scripts_safe_lf_and_dry_run(self):
        for file in DEPLOY.rglob("*.sh"):
            with self.subTest(file=file.name):
                raw = file.read_bytes()
                self.assertNotIn(b"\r", raw)
                self.assertTrue(raw.startswith(b"#!/usr/bin/env bash\n"))
                self.assertNotRegex(raw.decode(), r"(?im)^\s*(?:rm|unlink|truncate|shred|drop\s+table)\b")
                self.assertNotRegex(raw.decode(), r"docker compose[^\n]*\brestart\b")
                subprocess.run([BASH, "-n", file.relative_to(ROOT).as_posix()], cwd=ROOT, check=True)
                for flags in ([], ["--dry-run"]):
                    p = self.invoke(file, *flags)
                    self.assertEqual(p.returncode, 0, p.stderr)
                    self.assertIn("DRY-RUN", p.stdout)
                    self.assertNotRegex(p.stderr, "DOCKER|CURL")

    def test_repair_exec_and_optional_ts(self):
        for ts in ("0", "1"):
            p = self.invoke(REPAIR, "--execute", TS_ENABLED=ts)
            self.assertEqual(p.returncode, 0, p.stderr)
            self.assertEqual(p.stdout.count("up -d --force-recreate --pull never"), 1 + int(ts))
            self.assertIn("local443=401", p.stdout)
            self.assertIn("192.0.2.1:443:127.0.0.1:443", p.stderr)
            self.assertLess(p.stdout.index("status == 401"), p.stdout.index("RECREATE"))
            self.assertIn("HostConfig.NetworkMode", p.stderr)

    def test_wait_timeout_and_bad_arguments(self):
        for arg in ("--execute", "--unknown"):
            p = self.invoke(REPAIR, arg, NOT_READY="1")
            self.assertNotEqual(p.returncode, 0)
            self.assertNotIn("RECREATE", p.stdout)

    def test_repair_rejects_wrong_http_or_network(self):
        for env in (dict(HTTP="200"), dict(HTTP="502"), dict(MODE="b"*64)):
            p = self.invoke(REPAIR, "--execute", **env)
            self.assertNotEqual(p.returncode, 0)
            self.assertNotIn("ROUTE_A_OK", p.stdout)

    def test_health_six_checks(self):
        p = self.invoke(VERIFY, "--execute", LEDGER_ROUTE="both")
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertEqual(len(re.findall(r"\[\d/6\]", p.stdout)), 6)
        self.assertEqual(p.stdout.count("NETWORK_OK"), 2)
        self.assertIn("HostConfig.NetworkMode", p.stderr)
        self.assertIn("{{.Id}} dafeiyu-video-astrbot-1", p.stderr)
        self.assertNotIn("RECREATE", p.stdout)

    def test_stopped_or_stale_fails_closed(self):
        for env in (dict(RUNNING="false"), dict(MODE="a"*12), dict(MODE="b"*64)):
            self.assertNotEqual(self.invoke(VERIFY, "--execute", **env).returncode, 0)

    def test_local_data_and_manifest_boundaries(self):
        src = ROOT / "android/src"
        sync = (src / "Sync.java").read_text("utf8")
        db = (src / "Books.java").read_text("utf8")
        self.assertNotRegex(sync, r"balance_anchor|BalanceAnchor|anchor_fen|r\.note|put\(\"hash\",r\.hash")
        self.assertNotIn("Sync.", db[db.index("BalanceAnchor balance()"):db.index("void restore")])
        self.assertNotIn("ALTER TABLE", db)
        self.assertIn("Intent.ACTION_OPEN_DOCUMENT", (src / "WechatUI.java").read_text("utf8"))
        old = ROOT.parent / "jingjing-ledger-0.2.0-4G.1"
        def permissions(base):
            return re.findall(r'<uses-permission android:name="([^"]+)"', (base / "android/AndroidManifest.xml").read_text("utf8"))
        self.assertEqual(permissions(ROOT), permissions(old))
        self.assertEqual(len(permissions(ROOT)), 6)
        for f in (ROOT / "plugin").rglob("*.py"):
            self.assertNotIn("@filter.llm_tool", f.read_text("utf8"))
