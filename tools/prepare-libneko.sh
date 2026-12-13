#!/usr/bin/env bash
# Verify the vendored module used by every target. Never rewrite a developer's tree.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd -P)
source "$root/NekoBox/buildScript/lib/core/get_source_env.sh"
source_repo=${LIBNEKO_GIT_SOURCE:-https://github.com/starifly/libneko.git}
export GIT_NO_REPLACE_OBJECTS=1 GOWORK=off
scratch=$(mktemp -d)
trap 'rm -rf -- "$scratch"' EXIT
up=$scratch/upstream
src=$root/libneko
git init -q "$up"
git -C "$up" fetch -q --no-tags --depth=1 "$source_repo" "$COMMIT_LIBNEKO"
git -C "$up" checkout -q --detach FETCH_HEAD
[[ $(git -C "$up" rev-parse HEAD) == "$COMMIT_LIBNEKO" ]]

# These files are the reviewed App overlay: URLTest, bounded logging, protect
# socket lifecycle, platform signatures, and their tests. All other files
# (including Windows-specific code) must come unchanged from the pinned tree.
overlay=(speedtest/{speedtest.go,speedtest_test.go,release_test.go}
         neko_log/{log.go,log_test.go}
         protect_server/{protect_server_linux.go,protect_server_other.go,protect_server_linux_test.go})
for path in "${overlay[@]}"; do cp "$src/$path" "$up/$path"; done
git -C "$up" add -- "${overlay[@]}"
expected=$(git -C "$up" write-tree)
if [[ $expected != 345d2c3a6dc88d1c09484e6454ba4e6a9f918e85 ]]; then
  echo "Unreviewed libneko overlay tree: $expected" >&2
  exit 1
fi
# Use a fresh index so comparison hashes the actual build inputs, including
# ignored files, without reading or changing the developer's Git index.
(
  cd "$src"
  export GIT_DIR="$up/.git" GIT_WORK_TREE="$src" GIT_INDEX_FILE="$scratch/actual.index"
  git add -f -A -- .
  git diff --cached --exit-code --stat "$expected" --
)

cd "$root/NekoBox/libcore"
module=$(go list -mod=readonly -m -f '{{.Dir}}' github.com/matsuridayo/libneko)
[[ $(cd "$module" && pwd -P) == "$(cd "$src" && pwd -P)" ]]
cd "$src"
go test -mod=readonly -count=1 ./speedtest
printf 'Verified starifly/libneko %s + App overlay, tree %s\n' "$COMMIT_LIBNEKO" "$expected"
