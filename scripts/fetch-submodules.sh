#!/usr/bin/env bash
# Fetch every git submodule declared in .gitmodules (shallow) on CI.
set -euo pipefail

python3 - <<'PY' > /tmp/gap_submodules.txt
import configparser
c = configparser.ConfigParser()
c.read('.gitmodules')
for sec in c.sections():
    path = c.get(sec, 'path', fallback='').strip()
    url = c.get(sec, 'url', fallback='').strip()
    branch = c.get(sec, 'branch', fallback='').strip()
    if path and url:
        print(f'{path}\t{url}\t{branch}')
PY

while IFS=$'\t' read -r path url branch; do
    [ -z "$path" ] && continue
    echo "==> $path"
    if [ -n "$branch" ]; then
        git clone --depth 1 --branch "$branch" "$url" "$path" \
          || git clone --depth 1 "$url" "$path"
    else
        git clone --depth 1 "$url" "$path"
    fi

    sha=$(awk -F '\t' -v p="$path" '$1 == p { print $2 }' scripts/submodule-commits.txt || true)
    if [ -n "$sha" ]; then
        echo "    locking $path at $sha"
        git -C "$path" fetch -q --depth 1 origin "$sha"
        git -C "$path" checkout -q --detach "$sha"
    fi
done < /tmp/gap_submodules.txt
