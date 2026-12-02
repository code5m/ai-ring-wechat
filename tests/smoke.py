#!/usr/bin/env python3
"""Offline fixture test. Run from repository root, pass one or more CLI commands separated by --next."""
import hashlib, pathlib, struct, subprocess, sys, tempfile, zipfile, zlib

def sha(p):
    return hashlib.sha256(p.read_bytes()).hexdigest()

def chunk(t, data):
    return struct.pack(">I", len(data)) + t + data + struct.pack(">I", zlib.crc32(t + data))

def png(w, h):
    raw = (b"\0" + b"\0" * w) * h
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 0, 0, 0, 0)) + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")

def bundle(path, title, wrong=False, traversal=False):
    order = [2,1,3,4] if wrong else [1,2,3,4]
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("article_clean.html", "<h1>"+title+"</h1>"+"".join(f'<img src="body_{i}.png">' for i in order))
        z.writestr("cover_2400x1020.png", png(2400, 1020))
        for i in range(1,5): z.writestr(f"body_{i}.png", png(8,8))
        if traversal: z.writestr("../escape", "bad")

def run(cmd, *args, ok=True):
    p = subprocess.run(cmd + list(map(str,args)), capture_output=True, text=True)
    assert (p.returncode == 0) == ok, (cmd,args,p.returncode,p.stdout,p.stderr)
    return p.stdout.strip()

def main(commands):
    with tempfile.TemporaryDirectory() as tmp:
        root = pathlib.Path(tmp); work = root/"workspace"; work.mkdir()
        a,b,bad,evil = [root/(n+"_FULL.zip") for n in ("a","b","bad","evil")]
        bundle(a,"原稿"); bundle(b,"修订"); bundle(bad,"图序错",True); bundle(evil,"越界",traversal=True)
        for i,cmd in enumerate(commands):
            source=f"x-{i+1}"
            run(cmd,"ingest",work,source,a,"0"*64,ok=False)
            run(cmd,"ingest",work,source,bad,sha(bad),ok=False)
            run(cmd,"ingest",work,source,evil,sha(evil),ok=False)
            p=pathlib.Path(run(cmd,"ingest",work,source,a,sha(a)))
            assert pathlib.Path(run(cmd,"ingest",work,source,a,sha(a)))==p
            q=pathlib.Path(run(cmd,"ingest",work,source,b,sha(b),sha(a)))
            assert p!=q and (p/"archive.zip").read_bytes()==a.read_bytes()
            screenshot=root/"fixture.png"; screenshot.write_bytes(png(8,8))
            evidence=root/"evidence.txt"
            evidence.write_text("sha256="+sha(b)+"\nscreenshot_sha256="+sha(screenshot)+"\n"+"viewport=390\ntitle=pass\nbody=pass\ncover=pass\nimage_order=pass\nlayout=pass\naccount=AI响铃\nauth=pass\nwhitelist=pass\nduplicate=clear\n",encoding="utf-8")
            run(cmd,"gate",work,source,sha(b),evidence,screenshot)
            run(cmd,"gate",work,source,sha(a),evidence,screenshot,ok=False)
            for other in commands:
                run(other,"verify",work,source,sha(a))
                assert pathlib.Path(run(other,"preview",work,source,sha(b)))==q/"preview.html"
            (p/"body_1.png").write_bytes(b"tampered")
            for other in commands: run(other,"verify",work,source,sha(a),ok=False)
            assert not list((work/"01_原包"/source).glob(".stage-*"))
        print("offline fixture tests passed; no live WeChat operations")

if __name__ == "__main__":
    commands=[[]]
    for arg in sys.argv[1:]:
        if arg=="--next": commands.append([])
        else: commands[-1].append(arg)
    if any(not c for c in commands):
        sys.exit("usage: python3 tests/smoke.py bash shell/ai-ring.sh --next java -cp java/out AiRing --next rust/target/debug/ai-ring-wechat")
    main(commands)
