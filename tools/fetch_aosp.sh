#!/usr/bin/env bash
# Fetches only the AOSP projects in aosp.lock, each at its exact commit, and
# applies our patches from patches/<project>/.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
dest="${1:-$root/aosp}"
mkdir -p "$dest"
fetch() {
  local project="$1" commit="$2" dir="$dest/${1#platform/}"
  if [ "$(git -C "$dir" rev-parse HEAD 2>/dev/null || true)" = "$commit" ]; then
    echo "ok      $project"; return
  fi
  rm -rf "$dir"; git init -q "$dir"
  git -C "$dir" remote add origin "https://android.googlesource.com/$project"
  for try in 1 2 3; do
    if git -C "$dir" fetch -q --depth 1 origin "$commit"; then
      git -C "$dir" checkout -q FETCH_HEAD
      test "$(git -C "$dir" rev-parse HEAD)" = "$commit"
      echo "fetched $project"; return
    fi
    sleep $((try * 5))
  done
  echo "failed  $project" >&2; return 1
}
pids=()
while read -r project commit; do
  case "$project" in ''|'#'*) continue;; esac
  fetch "$project" "$commit" & pids+=($!)
done < "$root/aosp.lock"
for pid in "${pids[@]}"; do wait "$pid"; done
for patches in "$root"/patches/*/; do
  dir="$dest/$(basename "$patches")"
  git -C "$dir" checkout -q -f HEAD -- .
  git -C "$dir" apply --whitespace=nowarn "$patches"*.patch
  echo "patched $(basename "$patches")"
done
