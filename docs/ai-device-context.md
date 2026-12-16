# SOC 智能限频 · 设备感知 AI

- 入口：**功能 → AI 调节**。与「智能设置」「限频策略」并列的二级页，不再挂在任何一种模式下面。
- 所显示并可调的模式来自 `socfreqd ai-active-mode`。它核对已运行进程的可执行文件身份、状态文件进程号、亮屏和新鲜度；写入前还要确认该模式与当前配置一致。停用、未运行、正在切换或模块版本旧，均不向云端请求，也不写入。预览生成和确认时是独立检查。
- 整机智能档：按 Kin-Daemon `611231f` 和 Kin `8696d37` 的三项学习偏好调节。`FSM_BATTERY_BIAS` 为 0–1000，单次最多变化 500；`FSM_LEARN_PROGRESS=-1` 为自动，其余为 0–1000 的历史权重；`FSM_LEARN_RATE=0` 暂停新学习。偏好不改变历史观测，不改变模式、最低频或调度器。只有六态包络和学习均启用、守护确认已加载配置时才可写入。
- 本机问答不上传，合并时优先保留明确回答。预览携带的配置指纹只在本机使用。确认后先回读文件，再由守护状态确认热重载。智能整机、固定限频和单应用均免登录，按安装随机标识共享额度，不读硬件序列号。
- 整机限频档：只允许本机实有 CPU 簇与可控 GPU 的上限值。它们存成 `AI_CAP_<key>=原手动值:新上限`，固定模式才读；不改智能模式依赖的公共 CPU/GPU 手动基线。手动修改基础值时覆盖不再匹配；设置页手动编辑该项时清理相应 AI 覆盖。
- 指定应用：从已安装的本机第三方 App 选择目标，切到它前台约 10 秒，后回来确认。采样要求窗口焦点匹配，主进程和 starttime 前后相同；整机 CPU/GPU 利用率与目标主进程占整机 CPU 的比例分别标记。仅目标包名对应的档位可写，两个模式分别保存在 `ai_app_caps.conf`、`ai_app_caps_cap.conf`。它们只提供额外上限，优先级低于游戏交还、人工豁免、已有更低的上限及硬件下限。切走目标或切模式不应用旧档。
- 发给服务端的数据：手机型号、SoC、Android API、系统可见 RAM、已读到的 CPU 簇/硬件频点/实测上限、GPU 型号和能力、当前配置、负载/温度/电量，按需附带确属目标的 KTU 帧提交速率。目标包名只进自有服务用于校验和幂等，不发给模型；模型只看到分类、档位和读取的数据。不发应用列表、序列号、日志。
- 设备及应用参数使用模式对应的提示词、结构化 JSON 和独立白名单。旧客户端账号接口保留兼容。新版按安装实例每日 3 条有效建议、全站每日 100 万 Token（北京时间）。

## 构建及验证

```sh
sh tools/build_ai_app_caps.sh /tmp/soc-ctx-build
make -C native/ktufps OUT=/tmp/soc-ctx-build test
python3 tools/package_ktu_preview.py --probe /tmp/soc-ctx-build/ktufps --daemon /tmp/soc-ctx-build/socfreqd --out /tmp/soc-context.zip
python3 -B -m unittest discover -s server -v
sh src/test_ai_context.sh
sh src/test_ai_apply.sh
NODE_PATH=/path/to/node_modules node src/test_cloud_ui.js
(cd app && ./gradlew -PsocPreview=true -PsocApiBase=https://soc.example.org/socfreq/v1 :app:assembleRelease)
```

守护为同 Beta9 源重编（ARM64 musl, 静态，16 KiB），仓库的上游 ELF 作为对照保留，不能代替新版。脚本和 APK 都只对新模块开放完整调节。新版 App 可覆盖此前预览版，与官方 App 同时存在；模块仍为 `soc_freqcap`，没有内置 APK 或 OTA。未在真机安装模块、启动新版守护或实际改频。真机验证是临时文件下只读硬件上下文和无运行守护/错误目标拒绝，其他写入/模式切换在宿主夹具验证。

后端默认绑定 `127.0.0.1:8338`。自托管、HTTPS 转发和客户端构建地址见[通用部署说明](../server/README.md)。此仓库不包含线上部署配置或凭据。
