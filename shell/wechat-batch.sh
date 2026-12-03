#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
[[ $# -eq 4 ]] || { echo 'usage: wechat-batch.sh ROOT SOURCE SHA PROJECT.json' >&2; exit 2; }
root=$1; source_id=$2; sha=$3; project=$4
source_dir="$root/01_原包/$source_id"; ledger="$source_dir/wechat-ledger"; mkdir -p "$ledger"
lock="$ledger/.batch.lock"
if ! mkdir "$lock" 2>/dev/null; then echo 'ERROR: WECHAT_BATCH_ALREADY_RUNNING' >&2; exit 1; fi
cleanup(){ rmdir "$lock" 2>/dev/null || true; }
trap cleanup EXIT
batch_id="$(date +%s%3N)-$$"; event="$ledger/event-$batch_id.json"
jq -n --arg id "$batch_id" --arg sha "$sha" --argjson now "$(date +%s%3N)" '{schema:1,event:"batch-start",batch_id:$id,sha256:$sha,state:"running",started_at:$now,write_performed:false}' > "$event"
if ! inventory=$(bash shell/ai-ring.sh wechat-inventory "$root" "$source_id" "$sha"); then jq '.state="failed"|.event="batch-failed"' "$event" > "$event.tmp" && mv "$event.tmp" "$event"; exit 1; fi
printf '%s\n' "$inventory" > "$ledger/batch-$batch_id.inventory"
jq --arg path "$inventory" '.state="read-complete"|.inventory=$path|.event="batch-complete"|.completed_at=now|.write_performed=false' "$event" > "$event.tmp" && mv "$event.tmp" "$event"
printf '%s\n' "$event"
