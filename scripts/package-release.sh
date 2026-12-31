#!/usr/bin/env bash
# D-06 最终交付打包脚本（默认仅干跑校验；传入版本号才生成 zip）
# 用法：
#   bash scripts/package-release.sh --dry-run     # 只校验交付清单并打印文件清单，不生成 zip
#   bash scripts/package-release.sh v1.0           # 生成 dist/bnb-java-v1.0.zip
# 注意：最终 v1.0 标签、压缩包与视频应在 D-05 录屏完成后由项目负责人执行；脚本不会创建 git tag。
set -euo pipefail
cd "$(dirname "$0")/.."

DRY_RUN=0
VERSION="v1.0"
if [ "${1:-}" = "--dry-run" ]; then
  DRY_RUN=1
elif [ -n "${1:-}" ]; then
  VERSION="$1"
fi

ROLLBACK_DIR="$(pwd)"
STAGE_PARENT="dist"
STAGE="$STAGE_PARENT/bnb-java-$VERSION"

# 1. 必备交付物检查
REQUIRED=(README.md .gitignore src test scripts docs video/README.md music/summer_limited.wav)
for item in "${REQUIRED[@]}"; do
  if [ ! -e "$item" ]; then
    echo "[错误] 缺少交付物：$item"
    exit 1
  fi
done

# 2. 严禁入库/打包的路径检查（仅检查已纳入版本库/非忽略文件；.gitignore 中的 IDE 产物打包时排除）
FORBIDDEN_FOUND="$(git ls-files 2>/dev/null | grep -E '(^|/)(out|out-test|\.idea)/|\.iml$' || true)"
if [ -n "$FORBIDDEN_FOUND" ]; then
  echo "[错误] 版本库中包含不应提交的构建/IDE 文件："
  echo "$FORBIDDEN_FOUND"
  exit 1
fi

if [ -d .idea ] || ls *.iml >/dev/null 2>&1; then
  echo "[提示] 仓库根目录存在 IDE 配置（.idea/ 或 *.iml，已被 .gitignore 排除），打包时将自动排除。"
fi

# 3. 组装临时暂存目录并排除不应交付的文件
rm -rf "$STAGE"
mkdir -p "$STAGE"
cp -R README.md .gitignore src test scripts docs video music "$STAGE"/

find "$STAGE" \( -name '*.class' -o -name '*.jar' -o -name '*.iml' -o -name '*.tmp' \
  -o -name '~$*' -o -name 'Thumbs.db' -o -name 'desktop.ini' -o -name '.DS_Store' \) -type f -delete
find "$STAGE" -type d \( -name 'out' -o -name 'out-test' -o -name '.idea' -o -name '.vscode' \
  -o -name '__pycache__' -o -name 'dist' -o -name 'logs' \) -prune -exec rm -rf {} +

# 4. 校验排除结果
LEFTOVER="$(find "$STAGE" \( -name '*.class' -o -name '*.iml' -o -name '*.tmp' -o -name '~$*' \) -print)"
if [ -n "$LEFTOVER" ]; then
  echo "[错误] 暂存目录仍包含禁止交付的文件："
  echo "$LEFTOVER"
  rm -rf "$STAGE"
  exit 1
fi
if [ ! -f "$STAGE/video/README.md" ]; then
  echo "[错误] 缺少 video/README.md 占位"
  rm -rf "$STAGE"
  exit 1
fi
if [ ! -f "$STAGE/music/summer_limited.wav" ]; then
  echo "[错误] 缺少背景音乐资源 music/summer_limited.wav"
  rm -rf "$STAGE"
  exit 1
fi

FILE_COUNT="$(find "$STAGE" -type f | wc -l | tr -d ' ')"
echo "[信息] 交付物清单校验通过，共 $FILE_COUNT 个文件（暂存目录：$STAGE）"
if [ "$DRY_RUN" = "1" ]; then
  echo "[DRY-RUN] 以下为将进入交付包的文件清单（未生成 zip）："
  find "$STAGE" -type f | sed "s#^$STAGE/##" | sort
  rm -rf "$STAGE"
  rmdir "$STAGE_PARENT" 2>/dev/null || true
  echo "[DRY-RUN] 校验完成；未创建 zip、未创建 git tag。"
  exit 0
fi

# 5. 生成 zip（用 JDK jar 工具，无需第三方 zip 命令）
mkdir -p "$STAGE_PARENT"
ZIP_PATH="$STAGE_PARENT/bnb-java-$VERSION.zip"
if ! command -v jar >/dev/null 2>&1; then
  echo "[错误] 未找到 jar 命令（需要 JDK 17+）"
  rm -rf "$STAGE"
  exit 1
fi
rm -f "$ZIP_PATH"
jar cfM "$ZIP_PATH" -C "$STAGE" .
rm -rf "$STAGE"
echo "[完成] 已生成交付包：$ZIP_PATH"
echo "[提示] 本脚本不创建 git tag；请负责人确认后再执行 git tag -a $VERSION 与 git push。"
