#!/usr/bin/env python3
"""Cross-language attachment and real producer package compatibility checks."""
import pathlib
import sys
import tempfile
import zipfile
from smoke import bundle, sha, run

COMMANDS = [["bash", "shell/ai-ring.sh"], ["java", "-jar", "java/target/ai-ring-workflow-0.2.0.jar"],
            ["rust/target/debug/ai-ring-wechat"]]
ATTACHMENTS = ["article.md", "article_copy_offline.html", "cover_editable.html", "facts_sources.json"]


def check_package(work, source, archive):
    digest = sha(archive)
    for i, command in enumerate(COMMANDS):
        name = f"{source}-{i}"
        saved = pathlib.Path(run(command, "ingest", work, name, archive, digest))
        assert (saved / "archive.zip").read_bytes() == archive.read_bytes()
        with zipfile.ZipFile(archive) as z:
            for item in z.namelist():
                assert (saved / item).read_bytes() == z.read(item)
        for reader in COMMANDS:
            run(reader, "verify", work, name, digest)
        optional = [saved / n for n in ATTACHMENTS if (saved / n).exists()]
        if optional:
            optional[0].write_bytes(b"tampered attachment")
            for reader in COMMANDS:
                run(reader, "verify", work, name, digest, ok=False)


with tempfile.TemporaryDirectory(prefix="ai-ring-packages-") as tmp:
    root = pathlib.Path(tmp)
    work = root / "workspace"
    work.mkdir()
    for count in (0, 1, 4):
        archive = root / f"fixture-{count}_FULL.zip"
        bundle(archive, "附件兼容性")
        with zipfile.ZipFile(archive, "a") as z:
            for name in ATTACHMENTS[:count]:
                z.writestr(name, "{}" if name.endswith("json") else "保留附件")
        check_package(work, f"fixture-{count}", archive)
    bad = root / "unknown_FULL.zip"
    bundle(bad, "未知附件")
    with zipfile.ZipFile(bad, "a") as z:
        z.writestr("unknown.txt", "not allowed")
    for i, command in enumerate(COMMANDS):
        run(command, "ingest", work, f"unknown-{i}", bad, sha(bad), ok=False)
    count = 0
    if len(sys.argv) == 2:
        for count, archive in enumerate(sorted(pathlib.Path(sys.argv[1]).glob("*_FULL.zip")), 1):
            check_package(work, f"real-{count}", archive)
    print(f"PASS: six/seven/ten-member fixtures, unknown rejection, attachment tamper detection; {count} real archives across all three languages. No network operations.")
