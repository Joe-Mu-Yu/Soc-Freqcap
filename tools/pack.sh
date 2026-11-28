#!/bin/sh
# 在仓库根目录运行：把模块打包成 releases/Soc智能限频_<version>.zip
# 排除 .git* / .github / releases 自身，其余顶层项全部入包（与官方包结构一致）
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
cd "$ROOT"

VER=$(grep -m1 '^version=' module.prop | cut -d= -f2)
[ -n "$VER" ] || { echo "ERROR: version missing in module.prop" >&2; exit 1; }

OUT="$ROOT/releases/Soc智能限频_${VER}.zip"
STAGE=$(mktemp -d)
trap 'rm -rf "$STAGE"' EXIT

for f in *; do
  [ "$f" = "releases" ] && continue
  cp -R "$f" "$STAGE/"
done

(cd "$STAGE" && zip -q -r "$OUT" .)
echo "$OUT"
