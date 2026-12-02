#!/system/bin/sh
# 还原并移除 App 部署的全部内容。
#
# 参数 1：keep = 保留 /data/adb/soc_freqcap 里的配置与名单；purge = 一并删掉。
#
# 顺序不能反：先停看门狗，再停深睡，最后才让守护做 uninstall。
# 反过来的话看门狗会在几百毫秒内把守护重新拉起来，nodes.saved 刚还原又被写回去。
#
# 三条硬规矩（都是真机上踩出来的）：
#   1) 开头 exec </dev/null。这个脚本由 su -c 拉起，stdin 是管道；万一某个命令
#      去读 stdin，整个还原会永远停在 pipe_read 上（第一版就是这么卡住的）。
#   2) 不用管道。`socfreqd uninstall | tail` 在子进程异常退出时会一直等管道，
#      改成写文件再读。
#   3) 读 /proc/<pid>/cmdline 前先判可读。/proc 里的进程随时会消失，
#      不判的话每次还原都会刷一屏 "can't open .../cmdline"。

exec </dev/null

M=/data/adb/soc_freqcap/app/modules/soc_freqcap
D=/data/adb/soc_freqcap
BOOT=/data/adb/service.d/socfreqcap_app.sh
LOG=$D/app/uninstall.log
MODE=${1:-keep}

mkdir -p "$D/app" 2>/dev/null

# 按 cmdline 匹配杀进程：pid 文件可能是陈旧的，cmdline 不会骗人
# 用法：kill_matching <模式> [signal]
kill_matching() {
  _pat=$1
  _sig=${2:-}
  for _p in /proc/[0-9]*; do
    _pid=${_p#/proc/}
    [ "$_pid" = "$$" ] && continue
    [ -r "$_p/cmdline" ] || continue
    _c=$(tr '\0' ' ' < "$_p/cmdline" 2>/dev/null)
    case "$_c" in
      *"$_pat"*) [ -n "$_sig" ] && kill "$_sig" "$_pid" 2>/dev/null
                 [ -z "$_sig" ] && kill "$_pid" 2>/dev/null ;;
    esac
  done
  return 0
}

echo "== 停止看门狗 =="
kill_matching "$M/service.sh"
sleep 1
kill_matching "$M/service.sh" -9

echo "== 停止深睡守护 =="
_dsp=$(cat "$D/run/dsleep.pid" 2>/dev/null)
case "$_dsp" in
  ''|*[!0-9]*) ;;
  *) kill "$_dsp" 2>/dev/null ;;
esac
kill_matching "$M/scripts/deep_sleep.sh"
sleep 1
# TERM 可能被阻塞中的 logcat 挡住（trap 要等当前命令返回），补一次 -9
kill_matching "$M/scripts/deep_sleep.sh" -9
sleep 1

echo "== 还原频率节点 =="
if [ -x "$M/socfreqd" ]; then
  "$M/socfreqd" uninstall > "$LOG" 2>&1
  tail -n 3 "$LOG" 2>/dev/null
else
  echo "  （守护不存在，跳过）"
fi

echo "== 移除开机脚本与 payload =="
rm -f "$BOOT"
rm -rf /data/adb/soc_freqcap/app
# pause 是"用户手动停止"的标记，卸载后留着会让下次安装起不来
rm -f "$D/pause"

if [ "$MODE" = "purge" ]; then
  echo "== 清除配置与名单 =="
  rm -rf "$D"
else
  echo "== 保留配置：$D =="
fi

echo "OK 已还原"
