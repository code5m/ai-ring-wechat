#!/usr/bin/env bash
set -euo pipefail
export LC_ALL=C
umask 077
limit=33554432
names=(article_clean.html cover_2400x1020.png body_1.png body_2.png body_3.png body_4.png)
attachments=(article.md article_copy_offline.html cover_editable.html facts_sources.json)
asset_names(){ local folder="$1" n; printf '%s\n' "${names[@]}"; for n in "${attachments[@]}"; do [[ ! -e "$folder/$n" ]] || printf '%s\n' "$n"; done; }
die(){ printf 'ERROR: %s\n' "$*" >&2; exit 1; }
digest(){ [[ "$1" =~ ^[0-9a-f]{64}$ ]] || die 'invalid SHA-256'; }
regular(){ [[ -f "$1" && ! -L "$1" ]] || die "missing/non-regular file: $1"; }
bounded(){ regular "$1"; [[ "$(stat -c %s -- "$1")" -le "$2" ]] || die 'size limit exceeded'; }
sha(){ sha256sum < "$1" | cut -d ' ' -f 1; }
dir(){ if [[ "$2" == yes && ! -e "$1" && ! -L "$1" ]]; then mkdir -- "$1" || [[ -d "$1" ]]; fi; [[ -d "$1" && ! -L "$1" ]] || die "missing/unsafe directory: $1"; }
source_dir(){ [[ "$2" =~ ^[a-z][a-z0-9-]{0,40}$ ]] || die 'invalid source ID'; root=$(realpath -e -- "$1"); dir "$root/01_原包" "$3"; src="$root/01_原包/$2"; dir "$src" "$3"; }
preview(){ cat <<'HTML'
<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>AI响铃 · 390px 本地预览</title><style>body{margin:0;background:#eee;font-family:sans-serif}main{width:390px;max-width:100%;margin:auto;background:#fff}img{width:100%;display:block}iframe{width:100%;height:1200px;border:0}p{padding:12px;font-size:13px}</style><main><p>本地预览 · 请检查全文、标题、封面、图序和横向溢出；此页面不是微信读回证据。</p><img src="cover_2400x1020.png" alt="封面"><iframe sandbox="" referrerpolicy="no-referrer" src="article_clean.html" title="正文预览"></iframe></main></html>
HTML
}
manifest(){ local n; for n in "$@"; do printf '%s  %s\n' "$(sha "$n")" "$(basename -- "$n")"; done; }
cleanup(){ if [[ -n "$tmp" ]]; then rm -rf -- "$tmp"; fi; if [[ -n "$lock" ]]; then rmdir -- "$lock"; fi; }
tmp=; lock=
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
unpack(){
  local a="$1" out="$2" n remain=$limit size i=0 width height tags line image
  local -a entries png fields
  bounded "$a" "$limit"
  # All names are fixed and flat. Never let unzip select destination paths.
  unzip -Z1 "$a" > "$out/.names" || die 'invalid ZIP'
  mapfile -t entries < "$out/.names"
  [[ "${#entries[@]}" -ge 6 && "${#entries[@]}" -le 10 ]] || die 'expected six required assets and supported attachments'
  [[ "$(printf '%s\n' "${entries[@]}" | sort | uniq -d)" == '' ]] || die 'duplicate ZIP members'
  for n in "${entries[@]}"; do
    case "$n" in article_clean.html|cover_2400x1020.png|body_[1-4].png|article.md|article_copy_offline.html|cover_editable.html|facts_sources.json) ;; *) die 'unexpected ZIP member';; esac
  done
  for n in "${names[@]}"; do printf '%s\n' "${entries[@]}" | grep -Fxq -- "$n" || die 'missing ZIP member'; done
  rm -- "$out/.names"
  for n in "${entries[@]}"; do
    unzip -p "$a" "$n" | head -c "$((remain+1))" > "$out/$n" || die 'ZIP CRC/extraction/size failure'
    size=$(stat -c %s -- "$out/$n"); [[ "$size" -le "$remain" ]] || die 'uncompressed size limit'; remain=$((remain-size))
    if [[ "$n" == *.png ]]; then
      [[ "$size" -ge 33 ]] || die 'invalid PNG length'
      read -ra png <<< "$(od -An -v -tu1 -N24 -- "$out/$n" | tr '\n' ' ')"
      [[ "$(od -An -v -tx1 -N16 -- "$out/$n" | tr -d ' \n')" == 89504e470d0a1a0a0000000d49484452 ]] || die 'invalid PNG signature/IHDR'
      width=$((png[16]*16777216+png[17]*65536+png[18]*256+png[19])); height=$((png[20]*16777216+png[21]*65536+png[22]*256+png[23]))
      [[ "$width" -gt 0 && "$height" -gt 0 && "$width" -le 2147483647 && "$height" -le 2147483647 ]] || die 'invalid PNG dimensions'
      if [[ "$n" == cover_2400x1020.png ]]; then [[ "$width" -eq 2400 && "$height" -eq 1020 ]] || die 'invalid cover dimensions'; fi
    fi
  done
  iconv -f UTF-8 -t UTF-8 "$out/article_clean.html" >/dev/null || die 'invalid UTF-8'
  tags=$(tr '\r\n' '  ' < "$out/article_clean.html" | grep -oiE '<img[[:space:]][^>]*>' || true)
  while IFS= read -r line; do
    [[ -n "$line" ]] || continue
    i=$((i+1)); [[ "$i" -le 4 ]] || die 'too many body images'
    image=$(printf '%s\n' "$line" | grep -oiE '[[:space:]]src[[:space:]]*=[[:space:]]*("[^"]*"|'\''[^'\'']*'\'')' || true)
    [[ "$(printf '%s\n' "$image" | wc -l)" -eq 1 ]] || die 'duplicate img src'
    image=$(printf '%s\n' "$image" | sed -E "s/^[[:space:]]*[sS][rR][cC][[:space:]]*=[[:space:]]*['\"](.*)['\"]$/\1/")
    [[ "$image" == "body_$i.png" || "$image" == "./body_$i.png" ]] || die 'incorrect body image order'
  done <<< "$tags"
  [[ "$i" -eq 4 ]] || die 'expected four body images'
}
verify(){
  local h="$1" v="$src/$1" n prev check
  digest "$h"; dir "$v" no; bounded "$v/archive.zip" "$limit"; [[ "$(sha "$v/archive.zip")" == "$h" ]] || die 'archive SHA-256 mismatch'
  check=$(mktemp -d); (
    trap 'rm -rf -- "$check"' EXIT
    unpack "$v/archive.zip" "$check"
    local -a assets; mapfile -t assets < <(asset_names "$check")
    for n in "${assets[@]}"; do bounded "$v/$n" "$limit"; cmp -s -- "$v/$n" "$check/$n" || die "asset mismatch: $n"; done
    bounded "$v/manifest.sha256" 4096; (cd "$check"; manifest "${assets[@]}") | cmp -s - "$v/manifest.sha256" || die 'manifest mismatch'
    bounded "$v/preview.html" 8192; preview | cmp -s - "$v/preview.html" || die 'preview mismatch'
    bounded "$v/parent.txt" 128; prev=$(cat -- "$v/parent.txt"); printf '%s\n' "$prev" | cmp -s - "$v/parent.txt" || die 'invalid lineage'
    if [[ "$prev" != - ]]; then digest "$prev"; [[ "$prev" != "$h" ]] || die 'self parent'; dir "$src/$prev" no; fi
  )
}
ingest(){
  local input="$1" h="$2" previous="$3" v="$src/$2"
  digest "$h"; [[ "$input" == *_FULL.zip ]] || die 'expected _FULL.zip'
  [[ "$previous" != "$h" ]] || die 'self parent'; if [[ "$previous" != - ]]; then verify "$previous"; fi
  mkdir -- "$src/.lock" || die 'source locked'; lock="$src/.lock"
  bounded "$input" "$limit"; [[ "$(sha "$input")" == "$h" ]] || die 'input SHA-256 mismatch'
  if [[ -e "$v" || -L "$v" ]]; then verify "$h"; [[ "$(cat -- "$v/parent.txt")" == "$previous" ]] || die 'parent conflict'; printf '%s\n' "$v"; return; fi
  tmp=$(mktemp -d "$src/.stage-XXXXXXXX")
  head -c "$((limit+1))" -- "$input" > "$tmp/archive.zip"; bounded "$tmp/archive.zip" "$limit"; [[ "$(sha "$tmp/archive.zip")" == "$h" ]] || die 'input changed during copy'
  unpack "$tmp/archive.zip" "$tmp"
  local -a assets; mapfile -t assets < <(asset_names "$tmp")
  (cd "$tmp"; manifest "${assets[@]}" > manifest.sha256)
  printf '%s\n' "$previous" > "$tmp/parent.txt"; preview > "$tmp/preview.html"
  [[ ! -e "$v" && ! -L "$v" ]] || die 'destination exists'
  mv -T -- "$tmp" "$v"; tmp=; printf '%s\n' "$v"
}
gate(){
  local h="$1" evidence="$2" screenshot="$3"
  verify "$h"; bounded "$evidence" 8192; bounded "$screenshot" "$limit"
  { printf '%s\n' "sha256=$h" "screenshot_sha256=$(sha "$screenshot")" 'viewport=390' 'title=pass' 'body=pass' 'cover=pass' 'image_order=pass' 'layout=pass' 'account=AI响铃' 'auth=pass' 'whitelist=pass' 'duplicate=clear'; } | sort | cmp -s - <(sort -- "$evidence") || die 'evidence missing, stale or inconsistent'
  printf '%s\n' 'EVIDENCE_VALID_ONLY: external assertions checked; no WeChat write/readback'
}
source "$(dirname -- "${BASH_SOURCE[0]}")/project.sh"
source "$(dirname -- "${BASH_SOURCE[0]}")/download.sh"
source "$(dirname -- "${BASH_SOURCE[0]}")/wechat.sh"
[[ "$#" -ge 4 ]] || die 'usage: ingest ROOT SOURCE ZIP SHA [PARENT_SHA] | verify/preview ROOT SOURCE SHA | gate ROOT SOURCE SHA EVIDENCE SCREENSHOT'
case "$1" in
  wechat-check) [[ "$#" -eq 4 ]] || die 'wechat-check ROOT SOURCE SHA'; source_dir "$2" "$3" no; wechat_check "$4";;
  wechat-inventory) [[ "$#" -eq 4 ]] || die 'wechat-inventory ROOT SOURCE SHA'; source_dir "$2" "$3" no; wechat_check "$4" yes;;
  wechat-duplicate-scan) [[ "$#" -eq 6 ]] || die 'wechat-duplicate-scan ROOT SOURCE SHA INVENTORY PROJECT'; source_dir "$2" "$3" no; wechat_duplicate_scan "$4" "$5" "$6";;
  wechat-intent) [[ "$#" -eq 5 ]] || die 'wechat-intent ROOT SOURCE SHA PROJECT'; source_dir "$2" "$3" no; wechat_intent "$4" "$5";;
  wechat-create) [[ "$#" -eq 7 ]] || die 'wechat-create ROOT SOURCE SHA PROJECT INVENTORY DUPLICATE'; source_dir "$2" "$3" no; wechat_create "$4" "$5" "$6" "$7";;
  wechat-recover) [[ "$#" -eq 6 ]] || die 'wechat-recover ROOT SOURCE SHA PROJECT MEDIA_ID'; source_dir "$2" "$3" no; wechat_recover "$4" "$5" "$6";;
  download) [[ "$#" -eq 4 ]] || die 'download ROOT SOURCE REQUEST.json'; source_dir "$2" "$3" yes; download "$4";;
  project-export|project-import) [[ "$#" -eq 5 ]] || die 'invalid project arguments'; source_dir "$2" "$3" no; if [[ "$1" == project-export ]]; then project_export "$4" "$5"; else project_import "$4" "$5"; fi;;
  ingest) [[ "$#" -eq 5 || "$#" -eq 6 ]] || die 'invalid ingest arguments'; source_dir "$2" "$3" yes; previous=-; if [[ "$#" -eq 6 ]]; then previous="$6"; fi; ingest "$4" "$5" "$previous";;
  verify|preview) [[ "$#" -eq 4 ]] || die 'invalid arguments'; source_dir "$2" "$3" no; verify "$4"; if [[ "$1" == preview ]]; then printf '%s\n' "$src/$4/preview.html"; else printf 'VERIFIED %s\n' "$src/$4"; fi;;
  gate) [[ "$#" -eq 6 ]] || die 'invalid gate arguments'; source_dir "$2" "$3" no; gate "$4" "$5" "$6";;
  *) die 'unknown command';;
esac
