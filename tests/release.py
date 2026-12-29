"""Build deterministic distribution archives with --pack, otherwise verify without writing."""
from pathlib import Path
import hashlib
import sys
import re
import zipfile

ROOT = Path(__file__).resolve().parents[1]
APK = "Jingjing-0.2.2.apk"
SOURCE = "Jingjing-0.2.2-source.zip"
BOT = "astrbot_plugin_jingjing_ledger-v0.2.2.zip"
KIT = "jingjing-ledger-0.2.2-deploy-kit.zip"
PUBLISH = (APK, SOURCE, BOT, KIT)
ALLOWED = {".java", ".ps1", ".py", ".json", ".yaml", ".xml", ".md", ".sh", ".conf", ".template", ".example", ".txt"}
PRIVATE = re.compile(rb"(?i)(?:[a-z]:[\\/]+(?:Users|aiTest|GitProject)[\\/]|/ho[m]e/[^/ \n]+/|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----|sk-[0-9a-z_-]{24,}|tskey-auth-[a-z0-9-]{15,}|[0-9]{6}(?:19|20)[0-9]{6}[0-9]{3}[\dx]\b|(?<!\d)1[3-9]\d{9}(?!\d))")


def require(value, message):
    if not value:
        raise ValueError(message)


def inventory():
    groups = {}
    for folder in ("android", "deploy", "plugin", "tests"):
        groups[folder] = []
        for p in sorted((ROOT / folder).rglob("*")):
            if not p.is_file() or "__pycache__" in p.parts:
                continue
            require(not p.is_symlink() and p.suffix in ALLOWED and p.name != ".env", p.name)
            groups[folder].append(p)
    paths = sum(groups.values(), []) + [ROOT / "README.md"]
    return {SOURCE: (ROOT, paths), BOT: (ROOT / "plugin", groups["plugin"]), KIT: (ROOT, groups["deploy"])}


def verify(pack=False):
    for name, (base, paths) in inventory().items():
        items = {p.relative_to(base).as_posix(): p.read_bytes() for p in paths}
        for key, data in items.items():
            require(not PRIVATE.search(data), "Privacy review required: " + key)
            require(not key.endswith(".sh") or b"\r" not in data, key)
        if pack:
            with zipfile.ZipFile(ROOT / name, "w") as z:
                for key, data in items.items():
                    info = zipfile.ZipInfo(key, (2026, 12, 27, 0, 0, 0))
                    info.create_system = 3
                    info.external_attr = (0o100755 if key.endswith(".sh") else 0o100644) << 16
                    z.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED)
        with zipfile.ZipFile(ROOT / name) as z:
            require(z.testzip() is None and z.namelist() == list(items), name)
            for key, data in items.items():
                require(z.read(key) == data, key)
        print("PASS", name, len(items), "files")
    with zipfile.ZipFile(ROOT / APK) as z:
        require(z.testzip() is None, APK)
        for key in z.namelist():
            require(not key.endswith((".p12", ".pass", ".key", ".jks", ".env")), key)
            if key.endswith(".dex"):
                require(not PRIVATE.search(z.read(key)), key)
    old = ROOT.parent / "jingjing-ledger-0.2.1"
    for folder, pattern in (("plugin", "*.py"), ("deploy", "*"), ("android/src", "Archive.java")):
        def files(base):
            return {p.relative_to(base): p.read_bytes() for p in (base / folder).rglob(pattern)
                    if p.is_file() and "__pycache__" not in p.parts}
        previous = files(old)
        require(previous and files(ROOT) == previous, "Unexpected change: " + folder)
    print("PASS plugin Python, deploy and Archive.java identical to 0.2.1")
    sums = "".join(hashlib.sha256((ROOT / p).read_bytes()).hexdigest()+"  "+p+"\n" for p in PUBLISH)
    index = ROOT / "SHA256SUMS.txt"
    if pack:
        index.write_bytes(sums.encode("ascii"))
    require(index.read_bytes() == sums.encode("ascii"), "SHA256SUMS mismatch")
    print("PASS privacy scan, 0 hits")
    print(sums, end="")


if __name__ == "__main__":
    require(sys.argv[1:] in ([], ["--pack"]), "Usage: release.py [--pack]")
    verify("--pack" in sys.argv)
