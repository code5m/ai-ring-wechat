# Request files may contain signed URLs. Keep them and curl diagnostics private.
download() (
  local request="$1" stage hash parent origin url_hash receipt version status
  bounded "$request" 65536
  mkdir -- "$src/.download-lock" || die 'download source locked'
  stage=
  trap 'cleanup; if [[ -n "$stage" ]]; then rm -rf -- "$stage"; fi; rmdir -- "$src/.download-lock"' EXIT
  stage=$(mktemp -d "$src/.download-XXXXXXXX")
  head -c65537 -- "$request" > "$stage/request.json"; bounded "$stage/request.json" 65536
  jq -e '
    type=="object" and (.sha256|type=="string" and test("^[0-9a-f]{64}$")) and
    ((has("parent")|not) or (.parent|type=="string" and test("^(-|[0-9a-f]{64})$"))) and
    (.url|type=="string" and test("^https://([A-Za-z0-9.-]+|\\[[0-9a-fA-F:]+\\])(:[0-9]+)?([/?][^#\\\\[:space:][:cntrl:]]*)?$") )
  ' "$stage/request.json" >/dev/null 2>/dev/null || die 'invalid download request (HTTPS URL, SHA-256 and optional parent required)'
  hash=$(jq -r '.sha256' "$stage/request.json"); parent=$(jq -r '.parent // "-"' "$stage/request.json")
  origin=$(jq -r '.url|capture("^(?<v>https://[^/?]+)").v' "$stage/request.json")
  url_hash=$(jq -j '.url' "$stage/request.json" | sha256sum | cut -d ' ' -f1)
  dir "$src/downloads" yes; receipt="$src/downloads/$hash.json"
  if [[ -e "$receipt" || -L "$receipt" ]]; then
    bounded "$receipt" 8192
    jq -e --arg hash "$hash" --arg parent "$parent" '.schema==1 and .state=="downloaded" and .sha256==$hash and .parent==$parent' "$receipt" >/dev/null || die 'download receipt conflict'
    verify "$hash"; [[ "$(cat -- "$src/$hash/parent.txt")" == "$parent" ]] || die 'parent conflict'
    printf '%s\n' "$src/$hash"; exit 0
  fi
  if [[ "$parent" != - ]]; then verify "$parent"; fi
  jq -r '"url = "+(.url|@json)' "$stage/request.json" > "$stage/curl.conf"
  local -a ca=(); if [[ -n "${AIRING_CA_FILE:-}" ]]; then regular "$AIRING_CA_FILE"; ca=(--cacert "$AIRING_CA_FILE"); fi
  status=$(curl --disable --config "$stage/curl.conf" --silent --fail --proto '=https' --max-redirs 0 --connect-timeout 10 --max-time 60 --max-filesize "$limit" --header 'Accept-Encoding: identity' "${ca[@]}" --output "$stage/original_FULL.zip" --write-out '%{http_code}' 2>"$stage/curl.error") || die 'download transport/status/size check failed'
  [[ "$status" == 200 ]] || die 'download requires HTTP 200'
  bounded "$stage/original_FULL.zip" "$limit"
  [[ "$(sha "$stage/original_FULL.zip")" == "$hash" ]] || die 'download SHA-256 mismatch'
  # Keep ingest in this subshell so its lock and staging cleanup remain active.
  ingest "$stage/original_FULL.zip" "$hash" "$parent" > "$stage/version"
  verify "$hash"
  jq -n --arg hash "$hash" --arg parent "$parent" --arg origin "$origin" --arg urlHash "$url_hash" \
    --argjson bytes "$(stat -c%s "$stage/original_FULL.zip")" --argjson now "$(date +%s%3N)" \
    '{schema:1,state:"downloaded",sha256:$hash,parent:$parent,bytes:$bytes,http_status:200,url_sha256:$urlHash,origin:$origin,received_at:$now}' > "$stage/receipt.json"
  mv -T -- "$stage/receipt.json" "$receipt"
  cat "$stage/version"
)
