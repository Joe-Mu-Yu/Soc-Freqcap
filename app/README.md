# Soc 智能限频 · Prism 7（26011）

## 动效强度

「设置 → 外观 → 动效强度」可选轻柔、均衡（默认）和灵动。点选后当页预览，无需重启。继续尊重旧版的动效开关和系统动画设置。

- 底栏改为一颗可拖动的玻璃胶囊，轻微拉伸后收回；连续点击从当前帧转向，不超出目标。文字和图标保持原位。
- 均衡档下，切换标签时内容沿切换方向移动 6dp，详情页进退 11dp，面板上滑 18dp。界面标题、壁纸和底栏不跟着页面上下移动。刷新按钮使用四分之一圈的短反馈。
- 保留上一版的滚动惯性隔离和首帧位置恢复。轮询与普通刷新不重新播放导航转场。

适配 [V2.6 Beta4](https://github.com/Mess1on/Soc-Freqcap/tree/1fc2716eab760121cf2246c8144dfe5f59f70aca) 模块的 Kotlin 原生控制台。Android Views 与 Canvas 绘制菜单、曲线、底部面板和液态玻璃导航，不载入 HTML，不需要 WebView 或 JavaScript 桥。旧版模块目录中的 `webroot/api.sh` 只是一个兼容的后端路径。

| 方形 | 圆形 |
|:--:|:--:|
| <img src="artwork/C3-Soc-square.svg" width="104" alt="Soc 方形图标"> | <img src="artwork/C3-Soc-round.svg" width="104" alt="Soc 圆形图标"> |

## 试用

- 预览版 `com.mess1on.socfreqcap.prism` 与原版共存。首次使用显示只读示例。点击右上角刷新或主卡片上的「只读预览」，确认后才申请 Root。连接失败时显示错误，打开 App 不会直接启动或恢复守护。
- 连接后两个客户端操作的是**同一份模块配置**。请避免并发修改；卸载预览版不会撤销已写入的参数。「设置 → 守护与配置」支持导出手动参数，不含各类独立名单和 AI 覆盖。预览版的无障碍服务禁用，避免两个服务同时工作。
- 「概览」显示实时最高核频率、最近 40 个有效样本和各域上限的节点读回。上限不是实时频率。支持浅色、深色、三种强调色和关闭玻璃效果。
- 「策略」管理固定限频、六态智能、线程分配、内核调优、FAS 和场景上限。「应用」管理应用场景与深睡白名单。功能是否生效以模块、设备能力和运行状态为准。
- AI 调节免登录，沿用安装随机标识，每天 3 次有效建议，北京时间零点重置。采样、发送前核对和写入确认是独立操作。底层仍由已安装的模块负责调度；APK 不包含安装器、守护或 OTA。

## 自定义背景（Prism 5）

进入「设置 → 自定义背景」或「外观 → 自定义背景」，通过系统选择器打开本机图片。选择「页面背景」「仅首页主卡」或「页面和首页主卡」，调节图片不透明度、模糊、卡片不透明度及取景位置。松开滑杆更新预览，点「应用背景」保存。返回可放弃更改；「恢复默认背景」只清除本应用内的副本。

选图不要求 Root、全盘存储或相册权限，预览模式同样可用。图片限 32 MiB，按设备内存缩放后存入应用私有、不参与备份的目录，不上传给 AI，不改动相册原图或系统壁纸。动态图片只取静态画面。主卡文字保留深色衬底；液态玻璃开启时底栏采样本应用的背景与滚动内容。

## 构建

服务器使用 JDK 17、Android SDK 36、Build Tools 35、Gradle 8.13、AGP 8.13.2、Kotlin 2.1.0。无需 NDK。在当前目录执行（Windows 用 `gradlew.bat`）：

```sh
sh gradlew --no-daemon -PsocPreview=true :app:testReleaseUnitTest :app:assembleRelease
```

产物为 `app/build/outputs/apk/release/app-release.apk`。检查 `apksigner verify --verbose --print-certs`、`zipalign -c 4`、`aapt2 dump badging`。预览版使用构建环境的测试签名；只有同一签名才能覆盖已安装的预览包。正式包不传 `socPreview`，保持 `com.mess1on.socfreqcap`，仅从本地 `keystore.properties` 读取既有签名设置，缺失时生成未签名的 Release。请勿提交签名材料。可用 `-PsocApiBase=` 禁用云服务。

## 桌面图标

此版使用 C3 芯片与手工轮廓字样 **Soc**（`#1559DA` / `#FFFFFF`）。`artwork/` 中的两张 SVG 是源稿；五档 PNG、自适应前景/背景、单色层已提交，正常编译不需要重新绘制。需要重新导出资源时，在 Windows 构建机执行：

```powershell
powershell.exe -NoProfile -STA -File .\tools\Render-SocIcon.ps1
```

旧系统使用方形和圆形位图。Android 8+ 由桌面选择遮罩，Android 13+ 可使用主题单色层。旧网页和网页测试不再是本客户端的构建输入或验收依据。

Copyright © 2026 梦笙 Mess1on & Ktwo。许可沿用 [LICENSE](../LICENSE) 及 [NOTICE.md](../NOTICE.md)。
