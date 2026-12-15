#!/usr/bin/env bash
# 开发态轻量一键脚本：秒级编译并启动独立 macOS 桌面桥接，不打包 DMG、不触发 ad-hoc 重签名。
set -euo pipefail

MACOS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT="/tmp/jobapply-desktop-bridge-dev"

BUILD_ONLY=0
PASS_ARGS=()
for arg in "$@"; do
  if [[ "$arg" == "--build-only" ]]; then
    BUILD_ONLY=1
  else
    PASS_ARGS+=("$arg")
  fi
done

swiftc -O -target arm64-apple-macos13.0 \
  -framework AppKit -framework CoreGraphics -framework ApplicationServices \
  "$MACOS_DIR/desktop-bridge-dev.swift" \
  "$MACOS_DIR/JobApply/DesktopBridge.swift" \
  "$MACOS_DIR/JobApply/DesktopWindow.swift" \
  "$MACOS_DIR/JobApply/DesktopCapture.swift" \
  "$MACOS_DIR/JobApply/DesktopInput.swift" \
  -o "$OUT"

if [[ "$BUILD_ONLY" -eq 1 ]]; then
  echo "开发态桌面桥接编译完成: $OUT"
  exit 0
fi

exec "$OUT" "${PASS_ARGS[@]}"
