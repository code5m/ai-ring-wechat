#!/usr/bin/env python3
"""Read-only comparison of saved WeChat draft inventory against local source assets."""
import argparse
import hashlib
import io
import json
import re
import urllib.parse
import urllib.request
from html.parser import HTMLParser
from pathlib import Path
from PIL import Image, ImageChops, ImageStat

class BodyText(HTMLParser):
    def __init__(self):
        super().__init__()
        self.parts = []
        self.skip = 0
    def handle_starttag(self, tag, attrs):
        if tag in ("head", "title"):
            self.skip += 1
    def handle_endtag(self, tag):
        if tag in ("head", "title") and self.skip:
            self.skip -= 1
    def handle_data(self, data):
        if not self.skip:
            self.parts.append(data)
    def normalized(self, markup):
        self.feed(markup)
        return " ".join("".join(self.parts).split())

def fetch_image(url):
    parsed = urllib.parse.urlparse(url.replace("http://", "https://", 1))
    if parsed.scheme != "https" or not parsed.hostname or not (parsed.hostname == "qpic.cn" or parsed.hostname.endswith(".qpic.cn")):
        raise ValueError("unexpected image host")
    request = urllib.request.Request(parsed.geturl(), headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(request, timeout=20) as response:
        payload = response.read(5_000_001)
    if len(payload) > 5_000_000:
        raise ValueError("image too large")
    return Image.open(io.BytesIO(payload)).convert("RGB")

def difference(first, second):
    a = first.resize((128, 72)).convert("RGB")
    b = second.resize((128, 72)).convert("RGB")
    return round(sum(ImageStat.Stat(ImageChops.difference(a, b)).mean) / 3, 2)

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--inventory", type=Path, required=True)
parser.add_argument("--version", type=Path, required=True)
parser.add_argument("--media-id", action="append", required=True)
parser.add_argument("--output", type=Path, required=True)
args = parser.parse_args()
inventory = json.loads(args.inventory.read_text())
if inventory.get("state") != "wechat-inventory-read" or inventory.get("sha256") != args.version.name:
    raise SystemExit("inventory/version mismatch")
source_html = (args.version / "article_clean.html").read_text()
source_text = BodyText().normalized(source_html)
sources = [Image.open(args.version / f"body_{i}.png").convert("RGB") for i in range(1, 5)]
cover = Image.open(args.version / "cover_2400x1020.png").convert("RGB")
report = {"schema": 1, "source_sha256": args.version.name, "inventory_sha256": hashlib.sha256(args.inventory.read_bytes()).hexdigest(), "drafts": []}
for media_id in args.media_id:
    matches = [item for item in inventory["drafts"] if item["media_id"] == media_id]
    if len(matches) != 1 or len(matches[0]["content"]["news_item"]) != 1:
        raise SystemExit("draft missing or ambiguous")
    article = matches[0]["content"]["news_item"][0]
    image_urls = re.findall(r'<img[^>]+src=["\']([^"\']+)', article["content"])
    if len(image_urls) != 4 or not article.get("thumb_url"):
        raise SystemExit("image or cover missing")
    images = [fetch_image(url) for url in image_urls]
    matrix = [[difference(source, remote) for remote in images] for source in sources]
    positions = [min(range(4), key=lambda j: matrix[i][j]) + 1 for i in range(4)]
    text_match = BodyText().normalized(article["content"]) == source_text
    cover_difference = difference(cover, fetch_image(article["thumb_url"]))
    passed = text_match and positions == [1, 2, 3, 4] and all(matrix[i][i] < 1 for i in range(4)) and cover_difference < 10
    report["drafts"].append({"media_id": media_id, "title": article["title"], "text_exact_match": text_match, "image_order": positions, "image_diagonal_difference": [matrix[i][i] for i in range(4)], "cover_difference": cover_difference, "thumb_media_id_present": bool(article.get("thumb_media_id")), "passed": passed})
args.output.parent.mkdir(parents=True, exist_ok=True)
args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2))
print(json.dumps({"output": str(args.output), "passed": all(item["passed"] for item in report["drafts"]), "drafts": len(report["drafts"])}, ensure_ascii=False))
if not all(item["passed"] for item in report["drafts"]):
    raise SystemExit(1)
