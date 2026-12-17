#!/system/bin/sh
# 只测真实 FIFO 和事件等待；不操作屏幕、系统闹钟、Doze、应用或真实模块目录。
mod=$(cd "$(dirname "$0")/.." && pwd) || exit 1
tmp=$(mktemp -d) || exit 1
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/run" || exit 1
SOCFREQ_DATA_DIR=$tmp
. "$mod/scripts/deep_sleep.sh" || exit 1
ds_screen_on() { return 1; }
ds_state_write() { :; }
ds_exit() { ds_idle_clear; ds_events_end; ds_active=0; }
ds_tick() { echo '意外等到巡检' >&2; exit 1; }
ds_events_begin || exit 1
[ "$ds_event_ok" = 1 ] && [ -p "$DS_EVENT_FIFO" ] || exit 1
ds_active=1; ds_doze_checked=$(now); ds_doze_next=$((ds_doze_checked+300))
echo stale > "$DS_IDLE_FILE"
printf '?\n' >&8
ds_wait_sec=2; ds_screen_event || exit 1
[ ! -e "$DS_IDLE_FILE" ] && [ "$ds_event_on" = 0 ] || exit 1
echo stale > "$DS_IDLE_FILE"
( sleep 0.1; printf '1\n' >&8 ) &
writer=$!
start=$(now)
ds_active_wait
wait "$writer" || exit 1
[ "$ds_active:$ds_event_ok" = 0:0 ] && [ ! -e "$DS_EVENT_FIFO" ] && [ ! -e "$DS_IDLE_FILE" ] || exit 1
[ $(( $(now)-start )) -lt 3 ] || exit 1
echo '通过：模拟维护撤信号、亮屏打断长等待、退出清理 FIFO'
