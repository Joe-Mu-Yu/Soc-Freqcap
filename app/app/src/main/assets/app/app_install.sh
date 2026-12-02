#!/system/bin/sh
# 把模块的安装脚本在「没有管理器」的环境里跑起来。
#
# customize.sh 是给 KernelSU/Magisk 的安装器写的，依赖 set_perm / set_perm_recursive /
# abort / ui_print 这几个由管理器提供的函数。这里补齐它们，然后直接 source 原脚本——
# 不抄一份逻辑到 App 里：装机迁移（配置搬家、名单三方合并、adapt 选择、深睡白名单）
# 只有一份实现，模块升级和 APK 部署走的是同一条路。
#
# 参数 1：payload 根目录（就是 App 解包出来的 module 目录）

M=${1:-}
if [ -z "$M" ] || [ ! -d "$M" ]; then
  echo "E/NOPATH 缺少 payload 目录"
  exit 2
fi

ui_print() { echo "$@"; }

# customize.sh 里的 abort 是"安装失败，停下"；这里必须真的退出，
# 否则后面继续跑会把半套文件当成装好了。
abort() { echo "! $*"; exit 1; }

set_perm() {
  [ -e "$1" ] || return 0
  chown "$2:$3" "$1" 2>/dev/null
  chmod "$4" "$1" 2>/dev/null
  return 0
}

set_perm_recursive() {
  [ -d "$1" ] || return 0
  chown -R "$2:$3" "$1" 2>/dev/null
  find "$1" -type d -exec chmod "$4" {} + 2>/dev/null
  find "$1" -type f -exec chmod "$5" {} + 2>/dev/null
  return 0
}

MODPATH=$M
export MODPATH

# 不设 -e/-u：customize.sh 里大量 [ -f ] 判断和可选变量，
# 打开严格模式会把"正常跳过"当成失败。
. "$M/customize.sh"
