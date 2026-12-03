# Official-account API. Never print upstream errmsg, token or secret.
wechat_request(){
  local route="$1" payload="$2" response="$3" status code
  jq -nr --arg route "$route" --rawfile token "$wechat_stage/token" '"url = "+("https://api.weixin.qq.com/cgi-bin/"+$route+(if $token=="" then "" else "?access_token="+($token|@uri) end)|@json)' > "$wechat_stage/curl.conf"
  local -a body=(); if [[ -n "$payload" ]]; then body=(--header 'Content-Type: application/json' --data-binary "@$payload"); fi
  status=$(curl --disable --config "$wechat_stage/curl.conf" --silent --fail --proto '=https' --max-redirs 0 --connect-timeout 10 --max-time 30 --max-filesize 2097152 "${body[@]}" --output "$response" --write-out '%{http_code}' 2>"$wechat_stage/curl.error") || die 'WECHAT_TRANSPORT_FAILED'
  [[ "$status" == 200 ]] || die 'WECHAT_HTTP_FAILED'; bounded "$response" 2097152
  jq -e 'type=="object" and ((has("errcode")|not) or (.errcode|type=="number" and .==floor))' "$response" >/dev/null 2>/dev/null || die 'WECHAT_RESPONSE_INVALID'
  code=$(jq -r '.errcode // 0' "$response"); [[ "$code" == 0 ]] || die "WECHAT_API_$code"
}
wechat_check() (
  local hash="$1" inventory="${2:-no}" wechat_stage account_hash folder output total offset
  verify "$hash"
  [[ "${WECHAT_APP_ID:-}" =~ ^wx[0-9a-fA-F]{16}$ && "${WECHAT_APP_SECRET:-}" =~ [^[:space:]] ]] || die 'WECHAT_ACCOUNT_NOT_CONFIGURED'
  wechat_stage=$(mktemp -d "$src/.wechat-check-XXXXXXXX"); trap 'rm -rf -- "$wechat_stage"' EXIT
  : > "$wechat_stage/token"
  jq -n '{grant_type:"client_credential",appid:env.WECHAT_APP_ID,secret:env.WECHAT_APP_SECRET,force_refresh:false}' > "$wechat_stage/auth.json"
  wechat_request stable_token "$wechat_stage/auth.json" "$wechat_stage/auth-response.json"
  jq -e '.access_token|type=="string" and test("\\S") and length<4096' "$wechat_stage/auth-response.json" >/dev/null || die 'WECHAT_TOKEN_INVALID'
  jq -jr '.access_token' "$wechat_stage/auth-response.json" > "$wechat_stage/token"
  wechat_request draft/count '' "$wechat_stage/count.json"
  jq -e '.total_count|type=="number" and .>=0 and .==floor' "$wechat_stage/count.json" >/dev/null || die 'WECHAT_COUNT_INVALID'
  wechat_request account/getaccountbasicinfo '' "$wechat_stage/profile.json"
  jq -e '(.nickname // .nick_name)|type=="string" and (gsub("^\\s+|\\s+$";"")|.=="AI响铃" or .=="AI 响铃")' "$wechat_stage/profile.json" >/dev/null || die 'WECHAT_ACCOUNT_MISMATCH_OR_UNCONFIRMED'
  account_hash=$(printf '%s' "$WECHAT_APP_ID" | sha256sum | cut -d ' ' -f1)
  dir "$src/wechat-checks" yes; folder="$src/wechat-checks/$hash"; dir "$folder" yes
  jq -n --arg hash "$hash" --arg accountHash "$account_hash" --slurpfile count "$wechat_stage/count.json" --argjson now "$(date +%s%3N)" \
    '{schema:1,mode:"live",state:"wechat-read-verified",sha256:$hash,account:"AI响铃",account_sha256:$accountHash,draft_count:$count[0].total_count,checked_at:$now,write_performed:false}' > "$wechat_stage/receipt.json"
  if [[ "$inventory" == yes ]]; then
    total=$(jq -r '.total_count' "$wechat_stage/count.json"); ((total<=2000)) || die 'WECHAT_SCAN_LIMIT'
    printf '[]' > "$wechat_stage/items.json"; offset=0
    while ((offset<total)); do
      jq -n --argjson offset "$offset" '{offset:$offset,count:20,no_content:0}' > "$wechat_stage/query.json"
      wechat_request draft/batchget "$wechat_stage/query.json" "$wechat_stage/page.json"
      jq -e --argjson total "$total" --argjson offset "$offset" '.total_count==$total and (.item|type=="array" and length>0 and length<=20) and (.item_count|type=="number") and .item_count==(.item|length) and $offset+.item_count<=$total' "$wechat_stage/page.json" >/dev/null || die 'WECHAT_SCAN_INCOMPLETE_OR_CHANGED'
      jq -e 'all(.item[]; (.media_id|type=="string" and test("\\S")) and (.content.news_item|type=="array" and length>0 and all(.[]; (.title|type=="string") and (.content|type=="string"))))' "$wechat_stage/page.json" >/dev/null || die 'WECHAT_SCAN_ITEM_INVALID'
      jq --slurpfile page "$wechat_stage/page.json" '.+$page[0].item' "$wechat_stage/items.json" > "$wechat_stage/next.json"
      jq -e 'length==(map(.media_id)|unique|length)' "$wechat_stage/next.json" >/dev/null || die 'WECHAT_SCAN_ITEM_INVALID'
      mv "$wechat_stage/next.json" "$wechat_stage/items.json"; offset=$(jq length "$wechat_stage/items.json")
    done
    wechat_request draft/count '' "$wechat_stage/after.json"
    jq -e --argjson total "$total" '.total_count==$total' "$wechat_stage/after.json" >/dev/null || die 'WECHAT_SCAN_INCOMPLETE_OR_CHANGED'
    jq --slurpfile items "$wechat_stage/items.json" '.state="wechat-inventory-read"|.duplicate_verdict="not_evaluated"|.drafts=$items[0]' "$wechat_stage/receipt.json" > "$wechat_stage/final.json"
    mv "$wechat_stage/final.json" "$wechat_stage/receipt.json"
  fi
  output="$folder/check-$(date +%s%N).json"; mv -T -- "$wechat_stage/receipt.json" "$output"; printf '%s\n' "$output"
)
wechat_duplicate_scan() (
  local hash="$1" inventory="$2" project="$3" title url folder output
  verify "$hash"
  jq -e --arg hash "$hash" '.sha256==$hash and .state=="wechat-inventory-read" and (.drafts|type=="array")' "$inventory" >/dev/null || die 'WECHAT_INVENTORY_INVALID'
  title=$(jq -r '.title // ""' "$project" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//'); url=$(jq -r '.sourceUrl // ""' "$project" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')
  jq -n --arg hash "$hash" --arg title "$title" --arg url "$url" --slurpfile inv "$inventory" --arg inventory "$inventory" '
    [ $inv[0].drafts[] as $d | $d.content.news_item[] | select((($title!="" and (.title|gsub("^\\s+|\\s+$";"")==$title)) or ($url!="" and ((.content_source_url//"")|gsub("^\\s+|\\s+$";"")==$url)))) | {media_id:$d.media_id,title:.title,reason:(if ($title!="" and (.title|gsub("^\\s+|\\s+$";"")==$title) and $url!="" and ((.content_source_url//"")|gsub("^\\s+|\\s+$";"")==$url)) then "title_and_source_url" elif ($title!="" and (.title|gsub("^\\s+|\\s+$";"")==$title)) then "title" else "source_url" end)} ] as $m | {schema:1,state:(if ($m|length)==0 then "no-exact-match" else "duplicate-candidates" end),sha256:$hash,scanned_inventory:$inventory,matches:$m,write_performed:false}' > "$src/duplicate-scan.json"
  dir "$src/wechat-checks/$hash" yes; output="$src/wechat-checks/$hash/duplicate-$(date +%s%N).json"; mv -T "$src/duplicate-scan.json" "$output"; printf '%s\n' "$output"
)
wechat_intent() (
  local hash="$1" project="$2" title folder output
  verify "$hash"; title=$(jq -r '.title // ""' "$project"); [[ "$title" =~ [^[:space:]] ]] || die 'WECHAT_DRAFT_INPUT_INVALID'
  folder="$src/wechat-ledger"; dir "$folder" yes; output="$folder/intent-$(date +%s%N).json"
  jq -n --arg hash "$hash" --arg title "$title" --argjson now "$(date +%s%3N)" '{schema:1,state:"pending",sha256:$hash,title:$title,created_at:$now,write_performed:false,outcome_unknown:false}' > "$output"; printf '%s\n' "$output"
)
wechat_create() (
  local hash="$1" project="$2" inventory="$3" duplicate="$4" stage token cover media html i url title version ledger
  verify "$hash"; jq -e --arg h "$hash" --argjson now "$(date +%s%3N)" '.sha256==$h and .state=="wechat-inventory-read" and ($now-.checked_at<=300000)' "$inventory" >/dev/null || die 'WECHAT_WRITE_PREREQUISITES_FAILED'; jq -e --arg h "$hash" '.sha256==$h and .state=="no-exact-match"' "$duplicate" >/dev/null || die 'WECHAT_WRITE_PREREQUISITES_FAILED'
  [[ "${WECHAT_APP_ID:-}" =~ ^wx[0-9a-fA-F]{16}$ && "${WECHAT_APP_SECRET:-}" =~ [^[:space:]] ]] || die 'WECHAT_ACCOUNT_NOT_CONFIGURED'; version="$src/$hash"; stage=$(mktemp -d "$src/.wechat-write-XXXXXXXX"); wechat_stage="$stage"; trap 'rm -rf -- "$stage"' EXIT
  : > "$stage/token"; jq -n '{grant_type:"client_credential",appid:env.WECHAT_APP_ID,secret:env.WECHAT_APP_SECRET}' > "$stage/auth.json"; wechat_request stable_token "$stage/auth.json" "$stage/token.json"; jq -e '.access_token|type=="string" and test("\\S") and length<4096' "$stage/token.json" >/dev/null || die 'WECHAT_TOKEN_INVALID'; jq -jr '.access_token' "$stage/token.json" > "$stage/token"
  token=$(cat "$stage/token"); ffmpeg -loglevel error -y -i "$version/cover_2400x1020.png" -q:v 8 "$stage/cover.jpg" || die 'WECHAT_COVER_CONVERT_FAILED'; curl --disable --silent --fail --proto '=https' --max-redirs 0 --connect-timeout 10 --max-time 60 -F 'media=@'"$stage/cover.jpg" 'https://api.weixin.qq.com/cgi-bin/material/add_material?access_token='"$token"'&type=thumb' > "$stage/cover.json" || die 'WECHAT_UPLOAD_FAILED'; cover=$(jq -er '.media_id|select(type=="string" and test("\\S"))' "$stage/cover.json")
  html=$(cat "$version/article_clean.html"); for i in 1 2 3 4; do curl --disable --silent --fail --proto '=https' --max-redirs 0 --connect-timeout 10 --max-time 60 -F 'media=@'"$version/body_$i.png" 'https://api.weixin.qq.com/cgi-bin/media/uploadimg?access_token='"$token" > "$stage/body$i.json" || die 'WECHAT_UPLOAD_FAILED'; url=$(jq -er '.url|select(startswith("http://") or startswith("https://"))' "$stage/body$i.json"); html=${html//body_$i.png/$url}; done
  title=$(jq -r '.title' "$project")
  dir "$src/wechat-ledger" yes
  ledger="$src/wechat-ledger/write-$(date +%s%N).json"
  jq -n --arg hash "$hash" --arg title "$title" --argjson now "$(date +%s%3N)" '{schema:1,state:"writing",sha256:$hash,title:$title,created_at:$now,write_performed:false,outcome_unknown:true}' > "$ledger"
  jq -n --arg title "$title" --arg content "$html" --arg cover "$cover" --arg author "$(jq -r '.author // "AI响铃"' "$project")" --arg digest "$(jq -r '.summary // ""' "$project")" '{articles:[{article_type:"news",title:$title,author:$author,digest:$digest,content:$content,thumb_media_id:$cover,need_open_comment:0,only_fans_can_comment:0}]}' > "$stage/add.json"
  curl --disable --silent --fail --proto '=https' --max-redirs 0 --connect-timeout 10 --max-time 60 -H 'Content-Type: application/json' --data-binary @"$stage/add.json" 'https://api.weixin.qq.com/cgi-bin/draft/add?access_token='"$token" > "$stage/add-response.json" || die 'WECHAT_DRAFT_OUTCOME_UNKNOWN_NO_AUTO_RETRY'
  media=$(jq -er '.media_id|select(type=="string" and test("\\S"))' "$stage/add-response.json") || die 'WECHAT_DRAFT_MEDIA_ID_MISSING'
  jq -n --arg media "$media" '{media_id:$media}' > "$stage/get.json"
  wechat_request draft/get "$stage/get.json" "$stage/readback.json"
  jq -e --arg title "$title" --arg cover "$cover" '.news_item[0].title==$title and .news_item[0].thumb_media_id==$cover and (.news_item[0].content|type=="string" and length>0)' "$stage/readback.json" >/dev/null || die 'WECHAT_DRAFT_READBACK_MISMATCH'
  jq --arg media "$media" '.state="readback-verified"|.media_id=$media|.write_performed=true|.outcome_unknown=false' "$ledger" > "$stage/ledger.json"
  mv -T -- "$stage/ledger.json" "$ledger"
  printf '%s\n' "$ledger"
)
wechat_recover() (
  local hash="$1" project="$2" media="$3" stage token title now
  verify "$hash"; [[ "${WECHAT_APP_ID:-}" =~ ^wx[0-9a-fA-F]{16}$ && "${WECHAT_APP_SECRET:-}" =~ [^[:space:]] ]] || die 'WECHAT_ACCOUNT_NOT_CONFIGURED'; stage=$(mktemp -d "$src/.wechat-recover-XXXXXXXX"); wechat_stage="$stage"; trap 'rm -rf -- "$stage"' EXIT; : > "$stage/token"
  jq -n '{grant_type:"client_credential",appid:env.WECHAT_APP_ID,secret:env.WECHAT_APP_SECRET}' > "$stage/auth.json"; wechat_request stable_token "$stage/auth.json" "$stage/token.json"; jq -e '.access_token|type=="string" and test("\\S") and length<4096' "$stage/token.json" >/dev/null || die 'WECHAT_TOKEN_INVALID'; jq -jr '.access_token' "$stage/token.json" > "$stage/token"; title=$(jq -r '.title' "$project"); jq -n --arg media "$media" '{media_id:$media}' > "$stage/get.json"; wechat_request draft/get "$stage/get.json" "$stage/readback.json"; jq -e --arg title "$title" '.news_item[0].title==$title and (.news_item[0].content|type=="string" and length>0)' "$stage/readback.json" >/dev/null || die 'WECHAT_DRAFT_READBACK_MISMATCH'; dir "$src/wechat-ledger" yes; now=$(date +%s%3N); jq -n --arg hash "$hash" --arg media "$media" --argjson now "$now" '{schema:1,state:"recovered-readback-verified",sha256:$hash,media_id:$media,created_at:$now,write_performed:true}' > "$src/wechat-ledger/recovery-$now.json"; printf '%s\n' "$src/wechat-ledger/recovery-$now.json"
)
