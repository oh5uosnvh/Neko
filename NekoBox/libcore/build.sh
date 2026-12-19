#!/bin/bash
set -euo pipefail

source ./env_java.sh || true
source ../buildScript/init/env_ndk.sh

python3 ../../tools/prepare-gvisor.py
bash ../../tools/prepare-libneko.sh
python3 ../../tools/check-starifly-runtime.py

BUILD=".build"

rm -rf "$BUILD/android" \
  "$BUILD/java" \
  "$BUILD/javac-output" \
  "$BUILD/src"

if [ -z "${GOPATH:-}" ]; then
  GOPATH=$(go env GOPATH)
fi

export GOBIND=gobind-matsuri
# gomobile creates per-ABI temporary modules; force module mode and disable any runner workspace.
# Without this, Go 1.26 can return an empty module graph and gomobile writes a blank go.mod.
export GOWORK=off
export GOFLAGS="${GOFLAGS:+$GOFLAGS }-mod=mod"
export CGO_LDFLAGS="${CGO_LDFLAGS:+$CGO_LDFLAGS }-Wl,-z,max-page-size=16384"
"$GOPATH"/bin/gomobile-matsuri bind -v -target "${1:-android}" -androidapi 21 -cache "$(realpath "$BUILD")" -trimpath -ldflags='-s -w -checklinkname=0 -extldflags=-Wl,-z,max-page-size=16384' -tags='with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,no_tailscale' .
rm -f libcore-sources.jar

proj=../app/libs
mkdir -p "$proj"
cp -f libcore.aar "$proj"
echo ">> install $(realpath "$proj")/libcore.aar"
