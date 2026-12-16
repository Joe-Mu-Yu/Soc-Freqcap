#!/bin/bash
# 看门狗 liveness 判据的自检。
#
# 不能用 [ ! -f socfreqd.lock ] 判断"没在跑"：
# 守护被 kill -9 时不走 cleanup，锁文件会残留，看门狗就永远不拉起。
# 这里把三种状态各造一遍，确认 alive() 的判断正确。

pass=0; fail=0
ok(){ if [ "$2" = "$3" ]; then echo "  ok   $1"; pass=$((pass+1));
     else echo "  FAIL $1: got=[$2] want=[$3]"; fail=$((fail+1)); fi; }

SRC=$(cd "$(dirname "$0")" && pwd) || exit 1
MOD=$(dirname "$SRC")
TMP=$(mktemp -d) || exit 1
trap 'rm -rf "$TMP"' EXIT
cd "$TMP" || exit 1

# 从 service.sh 抽真实函数，避免测试手抄一份实现后假绿。
awk '/^alive\(\)/ { f = 1 } f { print } f && /^}/ { exit }' \
  "$MOD/service.sh" > alive.sh
# shellcheck disable=SC1091
. ./alive.sh

echo "== 三种状态 =="

# /proc 是 Linux 内核接口。在 Windows 的 Git Bash 下不存在，
# 那时只能验证纯 shell 分支（有 /proc 的判断会走 -d 的假值）。
HAVE_PROC=0
[ -r /proc/self/comm ] && HAVE_PROC=1

# 1) 守护活着
cp /bin/sleep ./socfreqd 2>/dev/null || cp "$(command -v sleep)" ./socfreqd
./socfreqd 30 &
REAL=$!
sleep 0.3
LOCK="./lock"
echo "$REAL" > "$LOCK"
if [ "$HAVE_PROC" = "1" ] && kill -0 "$REAL" 2>/dev/null; then
  if alive; then ok "运行中" 1 1; else ok "运行中" 0 1; fi
else
  # Android 的 sleep 是 toybox 多合一，改名为 socfreqd 后 argv0 不认识；
  # 造不出 comm=socfreqd 的进程时跳过，不把台架限制当成产品失败。
  echo "  skip 运行中（本机造不出 comm=socfreqd 的临时进程）"
fi

# 2) 守护已死，锁文件残留（kill -9 的真实情形）
kill -9 "$REAL" 2>/dev/null
wait "$REAL" 2>/dev/null
sleep 0.3
[ -f "$LOCK" ] && ok "kill -9 后锁文件确实残留" 1 1 || ok "kill -9 后锁文件确实残留" 0 1
if alive; then ok "残留锁应判为已死" 1 0; else ok "残留锁应判为已死" 0 0; fi

# 3) pid 被系统回收给别的进程（comm 不匹配）
if [ "$HAVE_PROC" = "1" ]; then
  sleep 60 &
  OTHER=$!
  echo "$OTHER" > "$LOCK"
  if alive; then ok "pid 存在但不是守护" 1 0; else ok "pid 存在但不是守护" 0 0; fi
  kill -9 "$OTHER" 2>/dev/null; wait "$OTHER" 2>/dev/null
else
  echo "  skip pid 回收（无 /proc）"
fi

# 4) 锁文件内容是垃圾
echo "not-a-pid" > "$LOCK"
if alive; then ok "垃圾内容判为已死" 1 0; else ok "垃圾内容判为已死" 0 0; fi

# 5) 锁文件为空
: > "$LOCK"
if alive; then ok "空锁文件判为已死" 1 0; else ok "空锁文件判为已死" 0 0; fi

# 6) 没有锁文件
rm -f "$LOCK"
if alive; then ok "无锁文件判为已死" 1 0; else ok "无锁文件判为已死" 0 0; fi

# 7) pid=1 特判（不能把 init 当成守护）
echo "1" > "$LOCK"
if alive; then ok "pid=1 不算守护" 1 0; else ok "pid=1 不算守护" 0 0; fi

# 8) 心跳过期：直接从线上 service.sh 抽 stale()，避免测试手抄一份假绿。
awk '/^stale\(\)/ { f = 1 } f { print } f && /^}/ { exit }' \
  "$MOD/service.sh" > stale.sh
# shellcheck disable=SC1091
. ./stale.sh
mkdir -p run data
HB=run/heartbeat
rm -f "$HB"
if stale; then ok "没有心跳 → 过期" 1 1; else ok "没有心跳 → 过期" 0 1; fi
: > "$HB"
if stale; then ok "刚写的心跳 → 未过期" 1 0; else ok "刚写的心跳 → 未过期" 0 0; fi
touch -t 200001010000 "$HB"
if stale; then ok "20 年前的心跳 → 过期" 1 1; else ok "20 年前的心跳 → 过期" 0 1; fi

# 9) 夜间静默合法长睡不能被看门狗误杀。QUIET_NIGHT_S 最高 1800 秒，
#    心跳 400 秒前属于正常睡眠；关闭夜间静默后阈值必须恢复。
DATA=$TMP/data
cat > "$DATA/socfreq.conf" <<'EOF'
INTERVAL=5
SOFF_INTERVAL=30
IDLE_INTERVAL=60
QUIET_NIGHT=1
QUIET_NIGHT_S=1800
EOF
: > "$HB"
touch -d "@$(( $(date +%s) - 400 ))" "$HB"
if stale; then ok "QUIET_NIGHT_S=1800 时 400 秒心跳不判过期" 1 0
else ok "QUIET_NIGHT_S=1800 时 400 秒心跳不判过期" 0 0; fi
sed -i 's/^QUIET_NIGHT=1$/QUIET_NIGHT=0/' "$DATA/socfreq.conf"
if stale; then ok "关闭夜间静默后 400 秒心跳恢复过期" 1 1
else ok "关闭夜间静默后 400 秒心跳恢复过期" 0 1; fi

# 休眠不推进 CLOCK_MONOTONIC；同一份过期 mtime 要区分休眠和真正卡死。
DAEMON=mock_mono
mock_mono() { [ "$1" = monotonic ] && echo "$mono"; }
alive() { return 0; }
echo 500 > "$HB"
touch -t 200001010000 "$HB"
mono=530
if stale; then ok "深睡不误杀" 1 0; else ok "深睡不误杀" 0 0; fi
mono=1000
if stale; then ok "清醒时心跳卡死仍重启" 1 1; else ok "清醒时心跳卡死仍重启" 0 1; fi

echo
if [ "$fail" -eq 0 ]; then echo "全部通过 ($pass)"; else echo "$fail 项失败 / $pass 项通过"; fi
exit "$fail"