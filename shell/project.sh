# Independent Shell V2 bridge. jq handles JSON; base64 and zip handle binary assets.
project_export() (
  verify "$1"
  local version="$src/$1" output="$2" stage n
  stage=$(mktemp -d); trap 'rm -rf -- "$stage"' EXIT
  for n in "${names[@]:1}"; do base64 -w0 "$version/$n" > "$stage/$n.b64"; done
  jq -n --rawfile html "$version/article_clean.html" \
    --rawfile cover "$stage/cover_2400x1020.png.b64" \
    --rawfile b1 "$stage/body_1.png.b64" --rawfile b2 "$stage/body_2.png.b64" \
    --rawfile b3 "$stage/body_3.png.b64" --rawfile b4 "$stage/body_4.png.b64" '
    def section($tag): . as $all | ([capture("<"+$tag+"\\b[^>]*>(?<v>.*?)</"+$tag+">";"is").v][0] // $all);
    def decode: gsub("&lt;";"<")|gsub("&gt;";">")|gsub("&quot;";"\"")|gsub("&#39;";"\u0027")|gsub("&amp;";"&");
    ($html | [scan("<meta\\b[^>]*>";"is") | select(test("name=[\"\u0027]ai-ring-project[\"\u0027]";"i")) | capture("content=[\"\u0027](?<v>[^\"\u0027]*)";"i").v | @base64d | fromjson][0] // {}) as $meta |
    ($html | section("body") | section("article")) as $body |
    ([ $b1,$b2,$b3,$b4 ]) as $images |
    (reduce range(1;5) as $i ($body; gsub("(?<before><img\\b[^>]*?\\s+src\\s*=\\s*)[\"\u0027](\\./)?body_"+($i|tostring)+"\\.png[\"\u0027]"; .before+"\"data:image/png;base64,"+$images[$i-1]+"\"";"is"))) as $embedded |
    $meta + {version:2, title:($html | ([capture("<title\\b[^>]*>(?<v>.*?)</title>";"is").v][0] // [capture("<h1\\b[^>]*>(?<v>.*?)</h1>";"is").v][0] // "") | decode), body:$embedded, cover:("data:image/png;base64,"+$cover),account:($meta.account // "AI响铃"),author:($meta.author // "AI响铃"),showCover:($meta.showCover // false)}
  ' > "$stage/project.json"
  (set -o noclobber; cat "$stage/project.json" > "$output") || die 'output exists or cannot be written'
  printf '%s\n' "$output"
)
project_import() (
  local parent="$1" input="$2" stage i
  verify "$parent"; bounded "$input" 67108864
  stage=$(mktemp -d "$src/.project-XXXXXXXX")
  trap 'cleanup; rm -rf -- "$stage"' EXIT
  jq -e 'type=="object" and .version==2 and (.title|type=="string" and test("\\S")) and (.body|type=="string") and (.cover|type=="string")' "$input" >/dev/null || die 'invalid V2 project'
  jq -er '.body | if test("<\\s*(script|iframe|object|embed|form|link|base|style)\\b|\\s(on[a-z]+|srcset)\\s*=";"is") then error("active project content") else . end' "$input" > "$stage/body.html"
  jq -Rs '[scan("<img\\b[^>]*>";"is") | [capture("\\s+src\\s*=\\s*[\"\u0027](?<v>[^\"\u0027]*)[\"\u0027]";"ig").v] | if length==1 then .[0] else error("expected one image src") end] | if length==4 then . else error("expected four images") end' "$stage/body.html" > "$stage/images.json"
  for i in 0 1 2 3 4; do
    if [[ "$i" == 0 ]]; then jq -er '.cover' "$input" > "$stage/data"; else jq -er --argjson i "$((i-1))" '.[$i]' "$stage/images.json" > "$stage/data"; fi
    [[ "$(head -c22 "$stage/data")" == 'data:image/png;base64,' ]] || die 'project images must be embedded PNG'
    tail -c+23 "$stage/data" | base64 -d > "$stage/${names[i+1]}" || die 'invalid image base64'
  done
  jq -c 'del(.body,.cover,.mediaId)' "$input" | base64 -w0 > "$stage/meta"
  jq -n -r --slurpfile p "$input" --rawfile body "$stage/body.html" --slurpfile images "$stage/images.json" --rawfile meta "$stage/meta" '
    ([$body | match("(?<before><img\\b[^>]*?\\s+src\\s*=\\s*)[\"\u0027][^\"\u0027]*[\"\u0027]";"igs")]) as $matches |
    (reduce range(3;-1;-1) as $i ($body; $matches[$i] as $m | .[:$m.offset]+$m.captures[0].string+"\"body_"+(($i+1)|tostring)+".png\""+.[($m.offset+$m.length):])) as $body |
    "<!doctype html><html><head><meta charset=\"utf-8\"><title>"+($p[0].title|@html)+"</title><meta name=\"ai-ring-project\" content=\""+$meta+"\"></head><body><article>"+$body+"</article></body></html>"
  ' > "$stage/article_clean.html"
  (cd "$stage"; zip -q -X revision_FULL.zip "${names[@]}")
  ingest "$stage/revision_FULL.zip" "$(sha "$stage/revision_FULL.zip")" "$parent"
)
