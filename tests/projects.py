#!/usr/bin/env python3
"""V2 bridge roundtrip across actual current Java, Rust and Shell artifacts."""
import json
import pathlib
import tempfile
from smoke import bundle, run, sha
COMMANDS = [["bash", "shell/ai-ring.sh"], ["java", "-jar", "java/target/ai-ring-workflow-0.2.0.jar"],
            ["rust/target/debug/ai-ring-wechat"]]

with tempfile.TemporaryDirectory() as directory:
    root = pathlib.Path(directory)
    archive = root / "original_FULL.zip"
    bundle(archive, "中文 &amp; 标题")
    for writer_id, writer in enumerate(COMMANDS):
        source = f"project-{writer_id}"
        original = pathlib.Path(run(writer, "ingest", root, source, archive, sha(archive)))
        exported = root / f"export-{writer_id}.json"
        run(writer, "project-export", root, source, sha(archive), exported)
        project = json.loads(exported.read_text())
        assert project["title"] == "中文 & 标题", project["title"]
        assert project["body"].count("data:image/png;base64,") == 4
        run(writer, "project-export", root, source, sha(archive), exported, ok=False)
        project.update(title="修订 <测试> & 中文", summary="摘要", author="作者", baseFont=18, mediaId="stale")
        exported.write_text(json.dumps(project, ensure_ascii=False))
        for importer_id, importer in enumerate(COMMANDS):
            revision = pathlib.Path(run(importer, "project-import", root, source, sha(archive), exported))
            assert revision.name != sha(archive)
            assert (revision / "parent.txt").read_text().strip() == sha(archive)
            assert (original / "archive.zip").read_bytes() == archive.read_bytes()
            for reader_id, reader in enumerate(COMMANDS):
                run(reader, "verify", root, source, revision.name)
                result = root / f"roundtrip-{writer_id}-{importer_id}-{reader_id}.json"
                run(reader, "project-export", root, source, revision.name, result)
                restored = json.loads(result.read_text())
                for field in ("title", "summary", "author", "baseFont", "cover"):
                    assert restored[field] == project[field], (field, restored[field])
                assert "mediaId" not in restored
                assert restored["body"].count("data:image/png;base64,") == 4
            assert not list(original.parent.glob(".project-*"))
            assert not (original.parent / ".lock").exists()
        for bad_body in ("<p>no images</p>", project["body"] + "<script>alert(1)</script>", project["body"].replace("data:image/png;base64,", "https://invalid/")):
            bad = root / "invalid.json"
            bad.write_text(json.dumps(dict(project, body=bad_body)))
            for importer in COMMANDS:
                run(importer, "project-import", root, source, sha(archive), bad, ok=False)
    print("PASS: 27 cross-language V2 roundtrips; original/parent/metadata/images; invalid content and overwrite rejection")
