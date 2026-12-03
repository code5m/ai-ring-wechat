#!/usr/bin/env python3
"""Explicit read-only live check. Never invoked by the offline test suite."""
import argparse
import hashlib
import json
import os
import pathlib
import subprocess
import time

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--archive", type=pathlib.Path, required=True)
parser.add_argument("--workspace", type=pathlib.Path, required=True)
parser.add_argument("--keyring", action="store_true", help="Use the existing local BrowserOS WeChat keyring item without writing credentials")
parser.add_argument("--inventory", action="store_true", help="Read every draft page, without creating or updating drafts")
args = parser.parse_args()
environment = os.environ.copy()
if args.keyring:
    import dbus
    bus = dbus.SessionBus()
    service = dbus.Interface(bus.get_object("org.freedesktop.secrets", "/org/freedesktop/secrets"), "org.freedesktop.Secret.Service")
    unlocked, locked = service.SearchItems(dbus.Dictionary({"service":"com.jizhijiandan.mvp", "username":"wechat:official:account-v1"}, signature="ss"))
    if len(unlocked) != 1:
        raise SystemExit("Exactly one unlocked WeChat keyring item is required; no unlock or account mutation attempted")
    _, session = service.OpenSession("plain", dbus.String("", variant_level=1))
    try:
        item = dbus.Interface(bus.get_object("org.freedesktop.secrets", unlocked[0]), "org.freedesktop.Secret.Item")
        account = json.loads(bytes(item.GetSecret(session)[2]).decode())
        environment.update(WECHAT_APP_ID=account["app_id"], WECHAT_APP_SECRET=account["secret"])
    finally:
        dbus.Interface(bus.get_object("org.freedesktop.secrets", session), "org.freedesktop.Secret.Session").Close()
if not environment.get("WECHAT_APP_ID") or not environment.get("WECHAT_APP_SECRET"):
    raise SystemExit("WeChat credentials unavailable; no network operation")
args.workspace.mkdir(parents=True, exist_ok=True, mode=0o700)
archive_hash = hashlib.sha256(args.archive.read_bytes()).hexdigest()
commands = {"shell":["bash","shell/ai-ring.sh"], "java":["java","-jar","java/target/ai-ring-workflow-0.2.0.jar"], "rust":["rust/target/debug/ai-ring-wechat"]}
report = {"archive_sha256_local":archive_hash,"hash_provenance":"local_integrity_only_not_upstream_attestation","write_performed":False,"results":[]}
for language, command in commands.items():
    source = "live-read-check-" + language
    imported = subprocess.run(command+["ingest",str(args.workspace),source,str(args.archive.resolve()),archive_hash],capture_output=True,text=True,timeout=30)
    if imported.returncode:
        report["results"].append({"language":language,"state":"intake_failed"})
        continue
    missing_env = {k:v for k,v in environment.items() if k not in ("WECHAT_APP_ID","WECHAT_APP_SECRET")}
    missing = subprocess.run(command+["wechat-check",str(args.workspace),source,archive_hash],capture_output=True,text=True,env=missing_env,timeout=30)
    assert missing.returncode != 0 and "WECHAT_ACCOUNT_NOT_CONFIGURED" in missing.stderr
    result = subprocess.run(command+["wechat-inventory" if args.inventory else "wechat-check",str(args.workspace),source,archive_hash],capture_output=True,text=True,env=environment,timeout=300)
    for value in (environment["WECHAT_APP_ID"],environment["WECHAT_APP_SECRET"]):
        assert value not in result.stdout + result.stderr, "credential disclosure in command output"
    if result.returncode:
        # Only known error labels are safe to include; never dump provider messages.
        report["results"].append({"language":language,"state":"check_failed","error":result.stderr.strip() if result.stderr.strip().startswith("ERROR: WECHAT_") else "unknown_error"})
        continue
    path = pathlib.Path(result.stdout.strip())
    receipt = json.loads(path.read_text())
    assert receipt["sha256"] == archive_hash and receipt["account"] == "AI响铃" and receipt["write_performed"] is False
    assert receipt["account_sha256"] == hashlib.sha256(environment["WECHAT_APP_ID"].encode()).hexdigest()
    if args.inventory:
        assert receipt["state"] == "wechat-inventory-read" and receipt["duplicate_verdict"] == "not_evaluated"
        assert len(receipt["drafts"]) == receipt["draft_count"]
        assert len({item["media_id"] for item in receipt["drafts"]}) == receipt["draft_count"]
    report["results"].append({"language":language,"state":"passed","draft_count":receipt["draft_count"],"receipt":str(path)})
report_path = args.workspace / ("read-check-"+str(time.time_ns())+".json")
report_path.write_text(json.dumps(report,ensure_ascii=False,indent=2))
print(json.dumps({"report":str(report_path),"results":report["results"],"write_performed":False},ensure_ascii=False))
if any(item["state"]!="passed" for item in report["results"]):
    raise SystemExit(1)
