#!/bin/sh
# Point the site's Android version text and APK size at a release.
# Usage: sh scripts/site-version.sh <version> <apk>   e.g. sh scripts/site-version.sh 0.6.0 path/to/nezzel-0.6.0.apk
# Rewrites in site/**/*.html: the version spans (vtxt), the APK size spans (data-mb + "65.4 MB" / "65,4 Mo"),
# and the SEO block's softwareVersion + dateModified. Fails if any old version or size is left behind.
set -eu
[ $# -eq 2 ] || { echo "usage: $0 <version> <apk>" >&2; exit 2; }
version=$1 apk=$2
case $version in *[!0-9.]*|'') echo "version must look like 0.6.0" >&2; exit 2;; esac
[ -f "$apk" ] || { echo "no APK at $apk" >&2; exit 2; }
cd "$(dirname "$0")/.."
python3 -I - "$version" "$(wc -c < "$apk" | tr -d ' ')" "$(date +%F)" <<'EOF'
import pathlib, re, sys
version, size, today = sys.argv[1], int(sys.argv[2]), sys.argv[3]
mb = f"{size / 1e6:.1f}"
rules = [
    (re.compile(r'(class="ltr num vtxt">)[^<]+(<)'), rf'\g<1>{version}\g<2>'),
    (re.compile(r'(num size" data-mb=")[0-9.]+(">)[0-9]+([.,])[0-9]+(\s(?:MB|Mo)<)'),
     lambda m: f'{m[1]}{mb}{m[2]}{mb.replace(".", m[3])}{m[4]}'),
    (re.compile(r'("softwareVersion":")[^"]+(","dateModified":")[^"]+(")'), rf'\g<1>{version}\g<2>{today}\g<3>'),
]
changed, hits = [], {0: 0, 1: 0, 2: 0}
for path in sorted(pathlib.Path("site").rglob("*.html")):
    text = original = path.read_text(encoding="utf-8")
    for i, (pattern, repl) in enumerate(rules):
        text, n = pattern.subn(repl, text)
        hits[i] += n
    if text != original:
        path.write_text(text, encoding="utf-8")
        changed.append(str(path))
if not all(hits.values()):
    sys.exit(f"a rule matched nothing (version, size, seo): {hits}; the site markup changed, update this script")
print(f"{version}, {mb} MB: {hits[0]} version, {hits[1]} size, {hits[2]} SEO spans; {len(changed)} files changed")
for p in changed: print(" ", p)
EOF
