#!/bin/sh
# Checks that a published release reaches everyone: GitHub release, in-app update manifest, the site's
# download button, the update path from older versions, and the version shown on the site.
# Usage: sh scripts/release-check.sh <version>   (after the manifest is uploaded and the site is pushed)
# Prints one line per check; exits 1 if any fails. Downloads the APK once (~65 MB).
set -u
[ $# -eq 1 ] || { echo "usage: $0 <version>" >&2; exit 2; }
v=$1 site=https://nezzel.hululsoft.mr repo=hululsofthq/nezzel
cd "$(dirname "$0")/.."
tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
fails=0
ok() { echo "ok    $1"; }
bad() { echo "FAIL  $1"; fails=$((fails + 1)); }

# 1. GitHub: the release is Latest and carries every asset users and the app need.
latest=$(gh release view --repo "$repo" --json tagName -q .tagName 2>/dev/null)
[ "$latest" = "v$v" ] && ok "GitHub latest release is v$v" || bad "GitHub latest release is '$latest', not v$v"
assets=$(gh release view "v$v" --repo "$repo" --json assets -q '.assets[].name' 2>/dev/null)
for a in "nezzel-$v.apk" nezzel-update.json SHA256SUMS SOURCES.md "nezzel-$v-source.tar.gz"; do
  echo "$assets" | grep -qx "$a" && ok "asset $a" || bad "asset $a missing"
done

# 2. Manifest (what the app reads): version, code and the APK checksum everyone must match.
curl -fsL "https://github.com/$repo/releases/latest/download/nezzel-update.json" -o "$tmp/m.json" || bad "manifest not downloadable"
read -r mv mcode msha mname <<EOF
$(python3 -I -c 'import json,sys; m=json.load(open(sys.argv[1])); print(m["version"], m["versionCode"], m["apk"]["sha256"], m["apk"]["name"])' "$tmp/m.json" 2>/dev/null)
EOF
[ "${mv:-}" = "$v" ] && ok "manifest is $v (versionCode $mcode)" || bad "manifest version '${mv:-none}'"
sums=$(gh release download "v$v" --repo "$repo" -p SHA256SUMS -O - 2>/dev/null | awk -v n="nezzel-$v.apk" '$2==n || $2=="*"n {print $1}')
[ -n "${msha:-}" ] && [ "$sums" = "$msha" ] && ok "manifest checksum = SHA256SUMS" || bad "manifest checksum differs from SHA256SUMS"

# 3. Site download button: same file, byte for byte.
name=$(curl -sI "$site/download" | tr -d '\r' | sed -n 's/^content-disposition:.*filename="\{0,1\}\([^";]*\)"\{0,1\}.*/\1/ip')
[ "$name" = "${mname:-}" ] && ok "site /download serves $name" || bad "site /download serves '$name', manifest says '${mname:-}'"
curl -fsL "$site/download" -o "$tmp/site.apk" && dsha=$(shasum -a 256 "$tmp/site.apk" | cut -d' ' -f1)
[ "${dsha:-}" = "${msha:-x}" ] && ok "site APK checksum matches" || bad "site APK checksum differs"

# 4. Older versions: each previous release's update check lands on this manifest.
for t in $(git tag -l 'v[0-9]*' --sort=-v:refname | grep -vx "v$v" | head -4); do
  code=$(( $(git rev-list --count "$t") + 400 ))
  got=$(curl -fsL "$site/update/$code" | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["version"])' 2>/dev/null)
  [ "$got" = "$v" ] && ok "update from $t ($code) offers $v" || bad "update from $t ($code) offers '$got'"
done
# Apps up to 0.5.10 download from the old repo name; the redirect must keep working.
curl -fsIL -o /dev/null "https://github.com/ahmed-abdat/nezzel/releases/download/v$v/nezzel-$v.apk" \
  && ok "old repo download link redirects" || bad "old repo download link broken"

# 5. Site text: every page shows this version and no other.
for p in / /en/ /fr/ /thanks/ /en/thanks/ /fr/thanks/; do
  shown=$(curl -fsL "$site$p?check=$(date +%s)" | grep -o 'vtxt">[^<]*' | sed 's/vtxt">//' | sort -u | tr '\n' ' ')
  [ "$shown" = "$v " ] && ok "site $p shows $v" || bad "site $p shows '$shown'"
done

[ "$fails" -eq 0 ] && echo "ALL OK: $v reaches everyone" || echo "$fails check(s) failed"
[ "$fails" -eq 0 ]
