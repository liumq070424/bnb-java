#!/usr/bin/env bash
# 一键编译：src/ -> out/，test/ -> out-test/（需要 JDK 17+）
set -euo pipefail
cd "$(dirname "$0")/.."

if ! command -v javac >/dev/null 2>&1; then
  echo "[错误] 未找到 javac，请安装 JDK 17 或更高版本并配置 PATH。"
  exit 1
fi

VER="$(javac -version 2>&1 | awk '{print $2}')"
MAJOR="${VER%%.*}"
if [ "$MAJOR" = "1" ] || [ "${MAJOR:-0}" -lt 17 ]; then
  echo "[错误] 需要 JDK 17 或更高版本，当前 javac 版本为 ${VER}。"
  exit 1
fi

rm -rf out out-test
mkdir -p out out-test

echo "编译源码 -> out/ ..."
find src -name '*.java' -print0 | xargs -0 javac --release 17 -encoding UTF-8 -d out
echo "编译测试 -> out-test/ ..."
find test -name '*.java' -print0 | xargs -0 javac --release 17 -encoding UTF-8 -cp out -d out-test

echo "[完成] 编译成功（JDK ${VER}）：源码 -> out/ ，测试 -> out-test/"
