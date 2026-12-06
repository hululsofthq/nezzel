#!/usr/bin/env bash
# Rebuild app/src/main/assets/adult/domains.txt from the StevenBlack/hosts porn extensions (MIT).
# Precision first (owner, 2026-12-06: block only known adult sites, never general-purpose ones):
#   keep a host when at least 2 of the 5 source lists name it, or when 1 list names it AND the
#   name itself is clearly adult (STRONG below); then add scripts/adult-extra.txt and drop scripts/adult-allow.txt. Same rules as the desktop app.
# Run before a release; needs network.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=app/src/main/assets/adult/domains.txt
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
STRONG='porn|(?<!es|ss|dle)sex(?!ton)|xxx|fuck|nude|naked|hentai|milf|tits|boob|pussy|(?<!pea|hit|wood)cock(?!tail|pit|roach)|(?<!bene|ver)dick(?!ens|son|inson)|anal(?!y|og)|fetish|escort|erotic|slut|whore|bdsm|nsfw|xnxx|horny|fap|xvideo|xham|webcam|camgirl|livecam|shemale|tranny|incest|cuckold|hardcore|blowjob|creampie|bukkake|gangbang|bangbros|brazzers|onlyfans|stripchat|chaturbate|18plus|adultwork|redtube|youporn|tube8|spankbang|xtube|motherless|jav(hd|free|guru|most|hub|bus|library)'
for p in clefspeare13 sinfonietta tiuxo bigdargon brijrajparmar27; do
  curl -fsSL "https://raw.githubusercontent.com/StevenBlack/hosts/master/extensions/porn/$p/hosts" \
    | awk '$1=="0.0.0.0"{print tolower($2)}' | sed 's/^www\.//' | sort -u > "$TMP/$p.dom"
done
cat "$TMP"/*.dom | sort | uniq -c > "$TMP/counts"
{ awk '$1>=2{print $2}' "$TMP/counts"
  awk '$1==1{print $2}' "$TMP/counts" | STRONG="$STRONG" perl -X -ne 'print if /$ENV{STRONG}/i'
  grep -vE '^\s*(#|$)' scripts/adult-extra.txt | tr 'A-Z' 'a-z'
} | grep -E '^[a-z0-9.-]+\.[a-z0-9-]+$' \
  | grep -Fvx -f <(grep -vE '^\s*(#|$)' scripts/adult-allow.txt) | sort -u > "$OUT"
echo "$(wc -l < "$OUT") domains -> $OUT"
