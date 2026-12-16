#!/bin/bash
# 在电脑上运行：bash src/test_alarm_guard.sh。合成快照，只加载生产函数；
# 不使用设备、实际电源节点、真实 Android 命令或实际等待。
mod=$(cd "$(dirname "$0")/.." && pwd) || exit 1
tmp=$(mktemp -d) || exit 1
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/run" || exit 1
SOCFREQ_DATA_DIR=$tmp DS_POWER_DIR=$tmp/power DS_BL=$tmp/bl DS_FB_BLANK=$tmp/blank DS_STATUS=$tmp/status
. "$mod/scripts/deep_sleep.sh" || exit 1
printf 'enable=1\n' > "$DSLEEP_CONF"
echo 1 > "$DS_FB_BLANK"
pass=0; fail=0
check() {
    if [ "$1" = "$2" ]; then pass=$((pass+1))
    else echo "失败：$3，实际 [$1]，期望 [$2]"; fail=$((fail+1)); fi
}
wall=1800000000
now() { printf '%s\n' "$wall"; }
none='Next alarm clock information: none'
head='Next alarm clock information:'
clock='nowRTC=1800000000000=2027-01-15 08:00:00.000 nowELAPSED=12345678'
near='user:10 pendingSend:false time:1800000600000 = 2027-01-15 08:10:00 = +10m0s0ms'
far='user:0 pendingSend:false time:1800072000000'
rc=0; undo=0; echo ACTIVE > "$tmp/deep"
power=mWakefulness=Asleep; battery='status: 3'; display=''; sessions='Media Sessions Stack - 0 sessions:'
# 代替所有外部系统调用。只写临时目录；不能真的解冻进程或调用 appops。
timeout() {
    shift
    echo "$*" >> "$tmp/calls"
    case "$*" in
        'dumpsys alarm') printf '%s\n' "$fixture"; return "$rc" ;;
        'dumpsys power') echo "$power" ;;
        'dumpsys display') echo "$display" ;;
        'dumpsys battery') echo "$battery" ;;
        'dumpsys media_session') echo "$sessions"; return "${media_rc:-0}" ;;
        'dumpsys audio') echo "${audio:-}"; return "${audio_rc:-0}" ;;
        *'deviceidle get deep') [ "${full:-0}" = 0 ] || return 1; cat "$tmp/deep" ;;
        *'deviceidle get force') [ "${full:-0}" = 0 ] || return 1; cat "$tmp/force" 2>/dev/null || echo false ;;
        'dumpsys deviceidle') [ "${full:-0}" = 1 ] || return 1
            printf '  mForceIdle = %s\r\n  mState=%s mLightState=IDLE\r\n' "$(cat "$tmp/force")" "$(cat "$tmp/deep")" ;;
        *'deviceidle unforce') [ "$undo" = 0 ] || return "$undo"; [ "${stuck:-0}" = 1 ] || echo false > "$tmp/force"; return 0 ;;
        *'deviceidle force-idle deep')
            if [ "${noop:-0}" = 1 ] && [ "$1" = cmd ]; then return 0; fi
            echo true > "$tmp/force"; echo "${after-IDLE}" > "$tmp/deep"; return 0 ;;
    esac
}
cmd() { return 1; }; pm() { return 1; }; settings() { return 1; }
ds_sms_pkg() { echo com.example.sms; }
ds_wakes_collect() { :; }
power=$(awk 'BEGIN { print "  mWakefulness=Dozing"; for(i=0;i<3100;i++) printf "%0100d\n",i; print "mWakefulness=3" }')
ds_dumpsys_awake; check "$?" 1 '超过 300 KB 的快照中 Dozing 与数字 3 一致'
for wake in 0 1 2 3; do
    power="mWakefulness=$wake"; ds_dumpsys_awake; got=$?
    case "$wake" in 0|3) want=1 ;; 1|2) want=0 ;; esac
    check "$got" "$want" "数字唤醒状态 $wake"
done
power=mWakefulness=Asleep
scan() { fixture=$2; check "$(ds_alarm_scan 1800000000)" "$1" "$3"; }
scan clear "$none" '明确无下一闹钟'
scan soon "$head
  $far
  $near" '多用户，主用户较远，工作资料临近'
scan soon "$head
  user:0 pendingSend:false time:null
  user 999: 1800001800" '分身、秒、恰好半小时'
scan soon $'Next Alarm Clock Information:\r\n  userId=10 AlarmClockInfo{triggerTime=1800000000000, showIntent=null}\r' '等于当前时间，大小写和回车'
scan soon 'mNextAlarmClockForUser={0=null, 10=AlarmClockInfo{mTriggerTime=1800000300000}}' '映射中的第二个用户'
scan soon 'mNextAlarmClockForUser[999]=1800000300000' '分身下标'
scan future 'Next alarm clock for user 0: 1800001801' '恰好超出窗口'
scan future "$head
  $far" '远期正常时间'
scan unknown "$head
  $far
  user:10 pendingSend:false time:???" '某用户解析失败'
scan unknown "$head
  user:0 pendingSend:true time:null" '变更尚未发送'
scan unknown "$head
  user:0 pendingSend:false time:0" '零时间不能推断无闹钟'
scan unknown "$head
  user:0 pendingSend:false time:1799999999000" '过期时间'
scan unknown "$head
  user:0 time:18000003000" '时间被截断'
scan unknown '' '空输出'
scan unknown "$head" '仅段头'
scan unknown 'Top Alarms: 100 wakeups' '未知快照'
scan unknown "$none
Permission Denial: alarm" '即使开头可识别，尾部报错也不放行'
scan unknown "nowRTC=1700000000000
$none" '墙钟不一致'
rc=124; scan unknown "$none" '超时返回部分结果'
rc=1; scan unknown "$none" '采集失败'
rc=0
for pkg in com.coloros.alarmclock com.android.BBKClock com.vivo.alarmclock com.android.deskclock com.miui.clock com.example.reminder com.android.calendar cn.ticktick.task com.google.android.apps.tasks com.microsoft.todos com.todoist; do
    scan soon "$none
RTC_WAKEUP #1: Alarm{abc type 0 origWhen 1800000400000 whenElapsed 1}
    component=ComponentInfo{$pkg/.Receiver}" "多行关联：$pkg"
done
scan soon "$head
  $far
Pending alarm batches:
RTC_WAKEUP #0: Alarm{abc type 0 origWhen=1800000001 com.example}
  tag=*walarm*:com.example.EVENT_REMINDER" '远期下一闹钟不覆盖待发提醒'
scan soon "$none
RTC_WAKEUP #0: Alarm{abc type 0 origWhen=1800000001 com.example}
  alarmClock=AlarmClockInfo{triggerTime=1800000001000}" '无包名证据的显式 AlarmClock'
scan soon "$none
RTC_WAKEUP #0: Alarm{abc type 0 origWhen ??? com.bbk.alarmclock}" '时钟包时间无法解码'
scan soon "$clock
$none
ELAPSED_WAKEUP #0: Alarm{abc type 2 origWhen 12345679 com.example.reminder}" '开机时间不能当墙钟'
scan clear "$none
ELAPSED #0: Alarm{abc type 3 origWhen 12345679 com.android.alarm.service}
  tag=*walarm*:com.example.clock.BackgroundTask
RTC_WAKEUP #1: Alarm{def type 0 origWhen 1800000100 com.example.alarm}
  component=com.miui.clock.sync/.BackgroundReceiver" '普通命名空间及第三方定时器不能只凭 alarm、clock 命中'
scan clear "$none
RTC_WAKEUP #0: Alarm{abc type 0 origWhen 1800000001 com.taskmanager.task}
  tag=*walarm*:com.example.BackgroundTaskReceiver
  alarmClock=null
RTC_WAKEUP #1: Alarm{abc type 0 origWhen 1800000002 com.android.calendar}
  tag=*walarm*:com.android.calendar.CalendarSyncAdapter
  Top Alarms:
  Alarm{history origWhen=1800000002 com.android.deskclock}" '任务、日历同步与历史榜不冒充提醒'
scan soon "$none
RTC_WAKEUP #0: Alarm{abc type 0 origWhen 1800000100 com.android.calendar}
  tag=CalendarSyncAdapter.EVENT_REMINDER" '维护关键词不能盖过明确提醒'
for provider in android.providers.calendar.intent.CalendarProvider2 coloros.providers.calendar.intent.CalendarProvider2 android.providers.calendar.intent.TaskProvider; do
    periodic="ELAPSED_WAKEUP #1: Alarm{abc type 2 com.android.providers.calendar}
  tag=*walarm*:com.$provider
  window=+4h30m0s0ms repeatInterval=21600000"
    scan clear "$none
$periodic" "宽窗周期维护：$provider"
    scan soon "$none
${periodic/21600000/0}" "同名非周期仍避让：$provider"
done
scan soon "$none
RTC_WAKEUP #1: Alarm{abc type 0 origWhen 1800000100 com.android.providers.calendar}
  tag=*walarm*:com.android.providers.calendar.intent.CalendarProvider2
  window=0 repeatInterval=0" '同名精确日历提醒仍须让路'
refresh='tag=*alarm*:com.google.android.gms.reminders.notification.ACTION_REFRESH_TIME_REMINDERS'
scan clear "$none
RTC #1: Alarm{abc type 1 com.google.android.gms}
  $refresh" '非唤醒提醒刷新不冒充闹钟'
scan soon "$none
RTC_WAKEUP #1: Alarm{abc type 0 com.google.android.gms}
  $refresh" '同名刷新改为唤醒仍避让'
scan soon "$none
RTC #1: Alarm{abc type 1 com.google.android.gms}
  $refresh
  alarmClock=AlarmClockInfo{triggerTime=1800000001000}" '刷新不能盖过明确提醒'
scan soon "$none
RTC_WAKEUP #0: Alarm{abc type 0 origWhen 1800000100 com.android.deskclock}
  tag=*walarm*:com.android.deskclock.Sync.ALARM_FIRED" '明确响铃不被同步关键词掩盖'
# 按数字在前的真实段头构造完整 123 条记录，不用一条记录冒充完整快照。
color="$clock
  $head

  123 pending alarms: "
i=0
while [ "$i" -lt 123 ]; do color="$color
    ELAPSED #$i: Alarm{abc type 3 origWhen 3456789 com.example.taskmanager}"; i=$((i+1)); done
scan ordinary "$color" '空段、墙钟及完整数字段头只允许普通阶段'
proof="$clock
$head
  1 pending alarms:
    ELAPSED #1: Alarm{abcd type 3 origWhen 88888888 whenElapsed 88888888 com.example.sync} uid 10001
      type=ELAPSED origWhen=+1m window=0 flags=0x8
  LazyAlarmStore stats:
  Pending user blocked background alarms:
    none
  Scheduled user wakeups:
    User wakeup store file path: /data/system/alarms/usersWithAlarmClocks.xml
    0 user wakeups scheduled:
  Alarm Stats:"
scan clear "$proof" '完整标志、逐条序号、正常尾段和零用户唤醒共同确认'
scan soon "${proof/0 user/1 user}" '其他用户唤醒不被空标题掩盖'
scan soon "${proof/0x8/0xb}" '陌生包的唤醒标记仍让路'
scan ordinary "${proof/flags=0x8/flags=?}" '标志不可读不强制'
scan ordinary "${proof/ELAPSED #1:/ELAPSED #2:}" '编号有缺口不强制'
scan ordinary "${proof/Alarm Stats:/}" '缺少完整尾段不强制'
scan ordinary "${proof/none/unknown}" '后台阻塞队列不明不强制'
scan unknown "${color%$'\n'*}" '数字段被截断'
scan unknown "${color#*$'\n'}" '缺少系统墙钟的空段'
scan soon "$color
    tag=*walarm*:com.android.calendar.EVENT_REMINDER" '空段后末条提醒仍有效'
fixture=$none
for broken in '' abc 0 9999999999 1800000000000; do
    wall=$broken; ds_alarm_soon force; check "$?" 0 "异常时钟：$broken"
done
wall=1800000000
( awk() { echo clear; return 2; }; ds_alarm_soon force ); check "$?" 0 '解析器异常退出也不放行'
# 正常进入、首次收口、活动期间复查都使用真实状态机，只移动假墙钟。
fixture=$color; ds_screen_off_ts=$((wall-20)); ds_tick
check "$ds_active:$ds_doze_sent" 1:0 '空段只进入普通阶段'
check "$(grep -c '^dsalarm=ordinary' "$STATE_FILE"):$ds_idle" 1:0 '完整空段无空闲信号'
wait_for() { ( ds_screen_event() { echo "$ds_wait_sec"; ds_event_on=0; }; ds_tick() { ds_quit=1; }; ds_active_wait ); }
check "$(wait_for)" 40 '事件等待不能错过首收口'
wall=$((wall+40)); fixture=${color/1800000000000/1800000040000}; ds_tick
check "$ds_active:$ds_doze_sent" 1:0 '即使完整空段也不强制'
fixture="$head
  $far"; wall=$((wall+60)); ds_tick
check "$ds_active:$ds_doze_sent" 1:0 '不能指望挂起期间准时醒来解除 force'
check "$(grep -c '^dsalarm=future' "$STATE_FILE"):$ds_idle" 1:0 '远期只维护名单'
fixture=$none; wall=$((wall+60)); ds_tick
check "$ds_active:$ds_doze_sent" 1:1 '确认没有闹钟才收口'
signal() { [ -e "$DS_IDLE_FILE" ] && echo 1 || echo 0; }
check "$(awk -v p="$$" 'NF==2 && $1==p && $2~/^[0-9]+$/ {ok++} END{print (NR==1 && ok==1)?1:0}' "$DS_IDLE_FILE")" 1 '单行守护 PID 和整数开机秒'
read -r up rest < /proc/uptime; read -r pid stamp < "$DS_IDLE_FILE"
check "$(( ${up%%.*} - stamp < 5 && ${up%%.*} >= stamp ))" 1 '信号时间为开机秒而非墙钟'
echo stale > "$DS_IDLE_FILE"
rm() { case " $* " in *" $DS_IDLE_FILE "*) echo gap > "$tmp/gap" ;; esac; command rm "$@"; }
ds_tick; unset -f rm
check "$(grep -c "^$$ " "$DS_IDLE_FILE"):$([ -f "$tmp/gap" ] && echo gap || echo ok)" 1:ok '活动检查原子续期，中间不删除'
sessions=$'package=com.music\nstate=PlaybackState {state=3, position=12}'; ds_tick
check "$ds_idle:$(signal)" 0:0 '分行在播时撤信号'
sessions='PlaybackState {state=2, position=14}'; ds_tick
check "$ds_idle:$(signal)" 1:1 '确认暂停后恢复'
media_rc=124; ds_tick; media_rc=0
check "$ds_idle:$(signal)" 0:0 '媒体超时的部分输出无效'
stack=$'  Sessions Stack - have 2 sessions:\n      state=PlaybackState {state=PAUSED(2), position=5000, speed=1.0}'
sessions="$stack"; ds_tick; check "$(signal)" 0 '两条媒体会话只拿到一条状态，不能确认'
sessions="$stack"$'\n      state=null'; ds_tick; check "$(signal)" 0 '暂停和 null 混合不能发信号'
audio=$'  players:\n(not logged)  AudioPlaybackConfiguration piid:1 state:idle uid:123\n  AudioPlaybackConfiguration piid:2 state:paused uid:123\n  ducked players piids:\n  player piid:3 event:started'
ds_tick; check "$(signal)" 1 '空会话由完整的播放器清单交叉核对，排除历史记录'
audio_rc=124; ds_tick; check "$(signal)" 0 '音频复核超时不发信号'
audio_rc=0; audio=${audio/paused/started}; ds_tick; check "$(signal)" 0 '真实有声播放器撤回信号'
audio=''
sessions="$stack"$'\n      state=PlaybackState {state=PLAYING(3), position=1}'; ds_tick
check "$(signal)" 0 '另一会话仍在播放'
sessions="$stack"$'\n      state=PlaybackState {state=STOPPED(1), position=1}'
: > "$tmp/calls"; ds_last_media=0; ds_tick
check "$(signal):$(grep -c '^dumpsys media_session' "$tmp/calls")" 1:1 '一加双会话均已停止或暂停，名单与信号共用本轮媒体快照'
sessions=''; ds_tick; check "$ds_idle:$(signal)" 0:0 '空媒体输出未知'
sessions='Media Sessions Stack - 0 sessions:'; ds_tick
ds_doze_next=$((wall+3600)); ds_doze_step=3
check "$(wait_for)" 60 '长阶梯仍每分钟检查提醒'
wall=$((wall+59)); check "$(wait_for)" 1 '只剩一秒不再延后'
( ds_event_ok=0; ds_wait_sec=2; sleep() { echo "$1" > "$tmp/wait"; }; ds_screen_event )
check "$(cat "$tmp/wait")" 2 '事件源不可用也遵守期限'
wall=$((wall+1)); fixture="$head
  $near"; : > "$tmp/calls"
# 只用临时文件模拟旧版 v2 账本，不触碰主机冻结组。
mkdir -p "$tmp/fake/app"; echo 1 > "$tmp/fake/app/cgroup.freeze"
printf 'backend=v2\nroot=%s/fake\ngroup=\n123||com.example|/app\n' "$tmp" > "$DS_FREEZE_LEDGER"
ds_tick
check "$ds_active:$ds_doze_sent:$ds_alarm_wait" 0:0:1 '阶梯尚未到期也立即让路'
check "$(grep -c '^dsalarm=soon' "$STATE_FILE"):$(signal)" 1:0 '临近闹钟写状态并撤信号'
check "$(cat "$tmp/fake/app/cgroup.freeze")" 0 '恢复旧冻结记录'
check "$(grep -c 'deviceidle get deep' "$tmp/calls")" 0 '命中闹钟后先撤请求，不等深层回读'
check "$(grep -c 'deviceidle unforce' "$tmp/calls")" 1 '立即撤销自己的 force'
check "$(grep -c '^dsactive=0' "$STATE_FILE")" 1 '退出写回状态'
ds_tick; check "$(grep -c '^dumpsys alarm' "$tmp/calls")" 1 '等待期间不频繁重复采集'
for deep in ACTIVE IDLE ''; do
    echo "$deep" > "$tmp/deep"
    ds_active=1; ds_doze_sent=1; ds_doze_next=0; ds_alarm_wait=0
    fixture=$none; rc=124; : > "$tmp/calls"; ds_tick; rc=0
    check "$(grep -c 'deviceidle unforce' "$tmp/calls"):$ds_active" 1:0 "状态 $deep 采集超时也撤 force"
    check "$(grep -c 'deviceidle force-idle' "$tmp/calls")" 0 '复查失败不能重新收口'
done
ds_active=1; ds_doze_sent=1; ds_doze_next=0; fixture=''; undo=1; ds_tick
check "$(cat "$DS_SNAP"):$ds_unforce_pending" dozed=1:1 '两路撤销失败保留所有权'
check "$ds_idle:$(signal)" 0:0 '待恢复期间不发信号'
undo=0; ds_tick; check "$ds_unforce_pending" 0 '下一轮重试撤销'
check "$([ -f "$DS_SNAP" ] && echo 有 || echo 无)" 无 '重试成功删除快照'
echo true > "$tmp/force"; : > "$tmp/calls"; ds_doze_once
check "$(grep -c 'force-idle' "$tmp/calls"):$ds_doze_sent" 0:0 '已有外部强制休眠不接管'
stuck=1; ds_active=1; ds_doze_sent=1; ds_exit '模拟假成功'
check "$(cat "$DS_SNAP"):$ds_unforce_pending" dozed=1:1 '解除返回成功但系统仍强制时保留凭据'
stuck=0; ds_tick; check "$ds_unforce_pending" 0 '回读解除成功后才清账'
ds_active=1; ds_doze_sent=1; wall=$((wall-2)); ds_tick
check "$ds_active:$ds_doze_sent" 0:0 '时钟回拨也退出'
# 覆盖系统只有完整 dump、命令假成功、系统维护、回读失败和状态源消失。
fixture=$none; ds_alarm_checked=0; ds_alarm_wait=0; ds_screen_off_ts=$((wall-90)); wall=$((wall+300))
full=1; echo 0 > "$tmp/force"; echo IDLE_MAINTENANCE > "$tmp/deep"; : > "$tmp/calls"
ds_tick; ds_tick
check "$(grep -c 'deviceidle force-idle' "$tmp/calls"):$(signal)" 0:0 '首次遇到维护窗口不压，轻层 IDLE 不算'
echo ACTIVE > "$tmp/deep"; noop=1; wall=$((wall+60)); ds_tick
check "$(grep -c '^dumpsys deviceidle force-idle' "$tmp/calls"):$(signal)" 1:1 'cmd 假成功且明确未强制，兼容路径及完整回读生效'
noop=0; after=ACTIVE; echo ACTIVE > "$tmp/deep"; ds_doze_next=0; ds_tick
check "$(cat "$tmp/force"):$ds_active:$(signal)" false:0:0 '补发后仍 ACTIVE 及时解除'
ds_tick; ds_tick
check "$(cat "$tmp/force"):$ds_active:$(signal)" false:0:0 '首次强制仅 force=true 也撤销'
unset after; ds_tick; ds_tick; check "$(signal)" 1 '完整 dump 恢复后重新确认'
echo UNKNOWN > "$tmp/deep"; ds_tick
check "$(cat "$tmp/force"):$(signal)" false:0 '深层状态未知，轻层 IDLE 不能冒充'
full=0; echo ACTIVE > "$tmp/deep"; ds_tick; ds_tick
power=''; display='mScreenState=OFF'; ds_tick
check "$(signal)" 1 '缺 power 时用 display 复核'
display=''; ds_tick
check "$(cat "$tmp/force"):$(signal)" false:0 '屏幕未知撤回'
power=$'mInteractive=false\nmIsPowered=false'; battery=''; echo ACTIVE > "$tmp/deep"
ds_screen_off_ts=$((wall-90)); ds_tick; ds_tick
check "$(signal)" 1 '电源服务同时提供互动和供电信息'
power='mInteractive=false'; ds_tick
check "$(cat "$tmp/force"):$(signal)" false:0 '供电未知撤回'
battery='status: 3'; echo ACTIVE > "$tmp/deep"; ds_screen_off_ts=$((wall-90)); ds_tick; ds_tick
fixture="$head
  $far"; ds_tick
check "$(cat "$tmp/force"):$(signal):$ds_alarm_status" false:0:future '已强制期间新增远期闹钟也立即让路'
fixture=$none; wall=$((wall+61)); echo ACTIVE > "$tmp/deep"; ds_tick; ds_tick
check "$(signal)" 1 '让路结束后正常重新验证'
echo false > "$tmp/force"; ds_tick
check "$ds_doze_sent:$(signal)" 0:0 '系统自行解除了强制，放弃所有权'
echo true > "$tmp/force"; power='mInteractive=true'; ds_tick
check "$(cat "$tmp/force"):$(signal)" true:0 '随后其他来源的强制不误撤'
echo "闹钟守卫：$pass 项通过，$fail 项失败"
exit "$fail"
