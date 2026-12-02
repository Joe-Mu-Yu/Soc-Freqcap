#!/system/bin/sh
# 开机启动入口，由 App 部署时写到 /data/adb/service.d/socfreqcap_app.sh。
#
# KernelSU / Magisk 会在开机后执行 service.d 里的脚本（root 身份）。这里只做两件事：
#   1) 单实例：App 启动时也会拉同一个 service.sh，两处都跑会变成两个看门狗轮询
#   2) 交给 service.sh —— 它是模块原本的入口，守护、深睡、看门狗、开机满血全在里面
#
# 为什么不用 pid 文件判重：service.sh 自己把整段逻辑丢进 `( ... ) &` 子 shell 后
# 立刻返回，写下来的 pid 是"启动器"的，它一退出 pid 文件就永远指向一个不存在的进程，
# 下次判断必然认为"没在跑"。只能按 cmdline 扫 /proc 认人 —— 和项目里
# ds_alive / alive 是同一套做法。
#
# 为什么不用 flock：Android 的 toybox flock 在 mksh 里拿 `exec 9>file` 打开的 fd
# 会报 "flock: Bad file descriptor"。

M=/data/adb/soc_freqcap/app/modules/soc_freqcap
[ -f "$M/service.sh" ] || exit 0

for p in /proc/[0-9]*; do
  _pid=${p#/proc/}
  [ "$_pid" = "$$" ] && continue
  # 进程随时可能消失，先判可读再读，否则每次开机都刷一行 can't open
  [ -r "$p/cmdline" ] || continue
  _c=$(tr '\0' ' ' < "$p/cmdline" 2>/dev/null)
  case "$_c" in
    *"$M/service.sh"*) exit 0 ;;
  esac
done

exec sh "$M/service.sh"
