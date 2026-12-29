#!/bin/bash
# Builds libtim3tether.so (core/tether, the hotspot datapath) for each ABI into libs/<abi>/.
#   NDK_HOME=... ABIS="arm64-v8a armeabi-v7a x86_64" bash compile-tether.sh
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")"
[ -d "${NDK_HOME:-}" ] || { echo "NDK_HOME is not set"; exit 1; }
ABIS="${ABIS:-arm64-v8a armeabi-v7a}"
BIN=$(echo "$NDK_HOME"/toolchains/llvm/prebuilt/*/bin)
for abi in $ABIS; do
  case $abi in
    arm64-v8a)   goarch=arm64; goarm=;  cc=aarch64-linux-android24-clang;;
    armeabi-v7a) goarch=arm;   goarm=7; cc=armv7a-linux-androideabi24-clang;;
    x86_64)      goarch=amd64; goarm=;  cc=x86_64-linux-android24-clang;;
    *) echo "unknown ABI $abi"; exit 1;;
  esac
  mkdir -p "libs/$abi"
  (cd core/tether && CGO_ENABLED=1 GOOS=android GOARCH=$goarch GOARM=$goarm CC="$BIN/$cc" \
    go build -trimpath -buildmode=c-shared \
      -ldflags "-s -w -buildid= -extldflags '-Wl,-soname,libtim3tether.so -Wl,-z,max-page-size=16384 -Wl,--build-id=none'" \
      -o "$OLDPWD/libs/$abi/libtim3tether.so" ./jni)
  rm -f "libs/$abi/libtim3tether.h"
  ls -la "libs/$abi/libtim3tether.so"
done
