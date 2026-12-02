# Soc智能限频 · APK 版

把原来的 KernelSU / Magisk 模块做成一个**普通应用**：装 APK、给 root、点开就能用，不刷 zip、不进管理器。

内核没有重写——限频、智能调度、游戏识别、深度睡眠这些仍然是模块里那套 `socfreqd`（C 守护）
和 `api.sh` / `index.html`。这个工程负责的是模块版没有的部分：root 授权、payload 部署、
开机自启、启停与还原，以及一个能装得上、能删得掉的外壳。

## 它和模块版的关系

| | 模块版 | APK 版 |
|---|---|---|
| 安装方式 | 管理器刷 zip + 重启 | 装 APK，首次打开授权 root |
| 守护二进制 | `/data/adb/modules/soc_freqcap/socfreqd` | `/data/adb/soc_freqcap/app/modules/soc_freqcap/socfreqd` |
| 配置与名单 | `/data/adb/soc_freqcap` | **同一个目录**，所以接管时配置不丢 |
| 开机自启 | 模块的 `service.sh` | `/data/adb/service.d/socfreqcap_app.sh` → 同一个 `service.sh` |
| 界面 | 管理器里的 WebUI | 应用内的 WebView（同一个 `index.html`） |

首次启动如果检测到模块版还在跑，会弹窗问你要不要接管：

- **接管**：停掉模块的守护和深睡进程，给模块目录写 `disable`（在管理器里变灰，不删除），
  然后部署自己的 payload 并启动。配置和名单继续用原来的。
- **先不动**：应用不启动守护（两套同时写 sysfs 会互相打架），只停在提示页。

想换回模块版：管理器里重新启用模块、重启，再在应用里点「卸载还原」。

## 构建

依赖：JDK 17、Android SDK（platform 35 + build-tools 34）、NDK（编守护用）。

```powershell
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-17.0.19.10-hotspot"
.\gradlew.bat --offline assembleRelease      # 只打包
.\gradlew.bat --offline exportApk            # 打包 + 导出到 ..\Soc智能限频_V2.5_Beta2.apk
```

`exportApk` 会按 `versionName` 自动拼文件名（空格换下划线）。
桌面显示名固定是「Soc智能限频」，不带版本号——版本只出现在「关于」页和发布出来的文件名里。

payload 不在本仓库里复制第二份：`app/build.gradle` 的 `syncPayload` 会从
`..\Soc智能限频`（模块仓库）同步文件，`buildAppDaemon` 再用 NDK 把 `socfreqd`
**带上 APK 版路径**重编一次。换机器时用 `-PmoduleDir=...` 指定模块目录。

> 为什么必须重编：守护里 `restart` 会 `execl(SF_MODDIR "/socfreqd")`，
> `adapt/<soc>.conf` 兜底、`app_categories.conf` 兜底也都走这个宏。
> 直接拿模块目录里那份二进制，`restart` 会去 exec 一个不存在的路径。
> `tools/build_app_daemon.ps1` 用 `-include` 传路径（不是 `-D`），因为宏值本身
> 要带引号，而 PowerShell 传原生参数会把内层引号吃掉。

签名用 `keystore.properties` 指向的 keystore；没有这个文件时退回 debug 签名，
保证换台机器也能先跑起来。

## 目录与关键实现

```
app/src/main/java/com/mess1on/socfreqcap/
  MainActivity.java   原生外壳：状态条、部署进度、菜单（重部署/日志/还原/关于）
  AssetClient.java    用 https://appassets.local/ 提供 WebUI，并注入桥
  Bridge.java         window.SOC_APP_NATIVE：modRoots + execAsync
  RootShell.java      su 通道（多路径探测、分离 stdout/stderr、超时强杀）
  Payload.java        部署 / 接管 / 启停 / 状态快照
  BootReceiver.java   开机兜底（service.d 没跑时补一次）
app/src/main/assets/app/
  app_install.sh      补齐 set_perm/abort/ui_print 后直接 source 模块的 customize.sh
  app_boot.sh         开机入口（按 cmdline 认人做单实例）
  app_uninstall.sh    还原频率节点、删开机脚本与 payload
app/src/main/res/     图标（tools/make_icon.js 生成，无第三方图形库）
```

几个刻意的选择：

- **WebUI 不重写**。6000 行界面和 8 套 UI 测试是从真机问题里磨出来的，
  重写成原生控件等于把这些坑再踩一遍。原生只做模块版没有的那部分。
- **注入桥而不是改 WebUI 逻辑**。`index.html` 只加了一行：
  有 `SOC_APP.modRoots()` 就用它，没有就退回 `/data/adb/modules`。
  模块版和 APK 版共用同一份文件。
- **部署是原子的**。先在 `.new` 里备齐并校验，再整体换过去；中途失败会回滚。
  `deploy` 加了进程内锁：Activity 重建/连点重试会同时进来两份，互相删对方的目录。
- **不依赖 `su` 在 PATH 里**。KernelSU 的 su_compat 是内核拦 execve，
  拦的是绝对路径；应用 mount namespace 里 `/system/bin/su` 可能 stat 不到。
  `RootShell` 按 `/system/bin/su` → `/system/xbin/su` → `/sbin/su` → `su` 逐个试。

## 已知边界

- **首次授权**：KernelSU 会在第一次调用时弹授权框；如果没弹，去管理器
  「超级用户」里给 `com.mess1on.socfreqcap` 开 ROOT，再点应用里的「重新申请」。
- 应用被「强行停止」后，守护进程仍在跑（它是独立的 root 进程），
  但不会再自动重启看门狗；重新打开应用会补上。
- 还原靠应用内「卸载还原」。**先点还原再卸载应用**——直接卸载 APK 不会跑清理，
  会留下 `/data/adb/soc_freqcap/app` 和开机脚本（它们不会自己启动，但会占空间）。
- 卸载还原失败时（比如节点被别的模块占着），日志在 `/data/adb/soc_freqcap/app/install.log`
  和 `/data/adb/soc_freqcap/service.log`。
- 深睡需要 Android 12+ 的 `cmd deviceidle` 接口；12 以下只做普通 Doze 加速。
