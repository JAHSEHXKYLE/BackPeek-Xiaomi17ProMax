# 小米 17 Pro Max 背屏小眼睛（Antigravity & Codex 智能体状态伴侣）

> 专为 **小米 17 Pro Max（HyperOS 3 / Android 16，妙享背屏 `976 × 596`）** 打造的 **免 Root、免数据线、同 Wi-Fi 局域网实时联动** PC + Android 伴侣系统。  
> 实时监控电脑端 **Antigravity** 与 **OpenAI Codex** 的运行状态与多智能体并发任务，在手机背屏以极简纯黑 OLED 小眼睛呈现情绪动态，联动小米超级岛、X 轴线性马达振感提示，并支持在手机端直接查看与回复需要人工确认的智能体请求。

---

## 核心特性

### 1. 极简纯黑 OLED 动态小眼睛（`Display 1` 专属适配）
- **常态待机（`idle`）**：纯黑 OLED（`#000000`）背景上**仅保留两只纯白色圆润大眼睛**，无任何多余文字与色块；具备自然随机眨眼、呼吸起伏、偶尔张望以及 OLED 防烧屏像素微移。
- **工作中（`working`）**：眼睛平滑切换为专注扫视的忙碌神态，伴随极简纯白跃动思考点。
- **任务完成（`completed`）**：双眼弯成 Q 弹的开心月牙笑眼（`^ ^`）并绽放纯白星芒（默认持续 7 秒后平滑回到常态）。
- **需要人工操作（`needs_action`）**：好奇歪头 + 大小好奇眼 + 右上方纯白圆润悬浮问号 `?` 动画，第一时间提醒用户反馈。
- **自动避让后置镜头**：自动读取系统 `display.cutout` 挖孔安全区，并支持 PC 控制台 1:1 实时拖动校准偏移、缩放、眼距、旋转方向与亮度。

### 2. 多智能体并行 Logo 显示（背屏 + 小米超级岛）
- **多实例并发追踪**：同时监控 Antigravity（支持多对话窗口与子智能体并发）与 OpenAI Codex（支持多会话并行），不再合并去重为单个图标。
- **背屏动态徽标**：采用纯白矢量品牌 Logo（`Antigravity` / `Codex`），工作时按需并排显示最多 4 个活跃智能体图标（5 个及以上自动附带 `+N` 角标），支持 4 角预设与 X/Y/缩放自由自定义，且自动钳制安全区边界防止被边缘裁切；空闲时柔和平滑淡出，回归极简双眼。
- **小米超级岛 & Android 16 实时更新胶囊**：严格遵循官方 Android 16 Promoted Ongoing Notifications（`POST_PROMOTED_NOTIFICATIONS` / `setRequestPromotedOngoing` / `setShortCriticalText`）与小米官方焦点协议（`miui.focus.param`），单开显示对应品牌图标，多开自动动态合成多 Logo 状态栏小图标与 `160×160` 超级岛徽标，空闲自动撤岛。

### 3. 息屏独立常亮守护 & 背面遮挡自动熄屏保护（仅背屏）
- **主屏息屏后背屏独立常亮**：基于 Shizuku Shell UserService 向 `IPowerManager` 申请 `Display 1` 作用域的 `SCREEN_BRIGHT_WAKE_LOCK`，搭配前台服务 Wi-Fi/CPU 保活，实现主屏正常锁屏休眠而背屏持续动态同步。
- **仅背屏遮挡保护**：监听小米 17 Pro Max 背面专属接近传感器（`tcs3760_sec_back Proximity Back Sensor`），扣放桌面或放入口袋遮挡背面 1.2 秒后，立即暂停背屏渲染切纯黑、仅将背屏窗口亮度设为 `BRIGHTNESS_OVERRIDE_OFF` 并释放 `Display 1` 唤醒锁，**绝不影响正面主屏幕正常使用**；移开遮挡瞬间自动亮起恢复。

### 4. 智能体人工介入捕获 & 手机端自动弹窗及时回复
- **自动检测需人工操作场景**：
  - **Antigravity**：通过 `PreToolUse`（匹配 `ask_question`）钩子捕获交互提问与选项，并在 `Stop` 时解析末条 `PLANNER_RESPONSE` 识别确认类询问与编号/字母选项。
  - **Codex**：实时解析 `request_user_input` / `ask_user` 工具调用与 `task_complete` 末条消息。
- **手机端自动弹窗 + 后台横幅直回**：
  - App 在前台时自动弹出暗夜琥珀描边**模态回复弹窗**，展示提问智能体 Logo、完整问题内容、自动提取的一键选项按钮与自定义回复输入框；
  - App 在后台时弹出高优先级顶部浮动通知横幅，支持 **Android `RemoteInput` 直接回复**与首个选项一键点选，点击横幅直达完整回复弹窗。
- **PC 端自动投递**：`pc/reply_bridge.py` 经 Win32 API 自动聚焦对应的 Antigravity / Codex 窗口并写入剪贴板粘贴发送（若未找到目标窗口，则安全回退至电脑剪贴板并在手机端返回明确回执）。

### 5. X 轴线性马达硬件振感提示
- 针对小米 17 Pro Max 旗舰 X 轴线性马达（LRA）调校短脉冲高振幅波形：
  - **任务完成**：三连清脆庆祝振感（`da - da - DUM!`）；
  - **需要人工操作**：双连轻叩提醒（`knock - knock!`）。
- 采用 `VibratorManager` + `CombinedVibration` + `VibrationAttributes.USAGE_ALARM` 通道，稳定穿透 HyperOS 静音、勿扰与通知限流，并在 App 内提供开关与 **「试振一下」** 按钮。

### 6. PC 端现代化 1:1 实时控制台
- 左侧吸顶（Sticky）1:1 仿真小米 17 Pro Max 镜头 Deco 背屏预览，支持状态模式分段调试与 6 宫格多智能体 Logo 一键模拟（`Antigravity` / `Codex` / `AGY + Codex` / `AGY ×2` / `Codex ×2` / `3智能体并发`）。
- 右侧双 Tab 校准工作台（**眼睛外观** / **软件 Logo**）、待处理人工操作提示卡、双智能体监听计数、同 Wi-Fi APK 下载入口与彩色实时事件流。

---

## 系统架构与目录结构

```mermaid
flowchart LR
    AGY["Antigravity 全局钩子<br/>hooks.json -> antigravity_hook.py"] -->|HTTP 127.0.0.1:18765| SRV["PC 监控服务端<br/>pc/server.py (v1.6.0)"]
    CDX["OpenAI Codex 会话日志<br/>~/.codex/sessions/**/*.jsonl"] -->|codex_watcher.py<br/>时间戳防旧日志重放| SRV
    WEB["PC 1:1 控制台<br/>http://127.0.0.1:18765"] <-->|HTTP + WS| SRV
    SRV <-->|"同 Wi-Fi LAN<br/>UDP 18766 自动发现<br/>WS 18765 实时同步"| APP["Xiaomi 17 Pro Max<br/>Android 客户端 (v1.6.0)"]
    APP -->|手机回复| BRG["reply_bridge.py<br/>Win32 窗口聚焦 & 粘贴发送"]
    BRG --> AGY
    BRG --> CDX
    APP --> REAR["Display 1 妙享背屏<br/>RearEyesActivity + RearEyesView"]
    APP --> ISLAND["小米超级岛 / Android 16 实时更新<br/>SuperIslandController"]
    APP --> GUARD["Shizuku 独立常亮 & 背面防误触<br/>RearKeepAliveService + BackProximityGuard"]
    APP --> HAPTIC["X 轴线性马达<br/>HapticFeedbackHelper"]
```

```text
Xiaomi17promax/
├── start_pc_monitor.bat            # Windows 一键启动脚本（自动清理 18765 端口旧进程并打开控制台）
├── build_apk.bat                   # Windows 一键编译 Android Debug APK 并导出至 dist/
├── dist/
│   └── XiaomiRearEyes.apk          # 预编译好的 Android 客户端安装包（v1.6.0）
├── pc/
│   ├── server.py                   # aiohttp HTTP/WebSocket 服务端 + UDP 局域网广播发现（v1.6.0）
│   ├── antigravity_hook.py         # Antigravity 生命周期与 ask_question 极速钩子上报器
│   ├── install_hooks.py            # 自动注册/卸载 ~/.gemini/config/hooks.json
│   ├── codex_watcher.py            # Codex JSONL 实时监听（全量偏移索引 + 90s 时间戳防历史重放）
│   ├── reply_bridge.py             # 人工介入启发式识别 + Win32 桌面窗口回复投递引擎
│   ├── config.json                 # 背屏眼睛与 Logo 校准参数持久化配置
│   ├── requirements.txt            # Python 依赖清单（aiohttp, watchdog）
│   └── web/
│       ├── index.html              # PC 端 1:1 控制台页面
│       └── eyes.html               # 浏览器全屏纯黑 OLED 眼睛预览页
└── android/
    └── app/
        ├── build.gradle.kts        # Android 构建配置（minSdk 29, targetSdk 35, v1.6.0）
        └── src/main/
            ├── AndroidManifest.xml
            ├── aidl/com/xiaomieyes/rear/IRearShellService.aidl
            ├── res/drawable/       # Antigravity / Codex 纯白矢量 Logo 与控制中心磁贴图标
            └── java/com/xiaomieyes/rear/
                ├── MainActivity.kt          # 主屏伴侣页（预览、远程回复卡片、背屏控制、各项开关与多开测试）
                ├── RearEyesActivity.kt      # Display 1 专属全屏纯黑 Activity（miui.rear.policy=1）
                ├── RearEyesView.kt          # 高帧率纯黑 OLED 眼睛与多智能体 Logo 渲染器
                ├── RearDisplayLauncher.kt   # 免 Root 物理背屏识别与 Shizuku 投送/恢复原背屏控制器
                ├── RearKeepAliveService.kt  # 前台守护服务（Display 1 独立常亮锁 + Wi-Fi 保活 + 遮挡联动）
                ├── ShellUserService.kt      # Shizuku Shell 权限服务（独立唤醒锁、仅副屏点亮与栈管理）
                ├── BackProximityGuard.kt    # 背面接近传感器遮挡保护（1.2s 防抖，仅熄背屏）
                ├── SuperIslandController.kt # 小米超级岛 & Android 16 实时更新多 Logo 控制器
                ├── HapticFeedbackHelper.kt  # X 轴线性马达硬件振感引擎
                ├── InteractionReplyReceiver.kt # 后台高优先级横幅通知内联直回与选项点击广播接收器
                ├── LanClient.kt             # UDP 自动发现 + WebSocket 断线重连 + 远程回复客户端
                ├── RearEyesTileService.kt   # 下拉控制中心快捷磁贴
                ├── EyeModels.kt             # 状态与配置数据模型
                └── RearSettings.kt          # 本地开关设置持久化
```

---

## 快速上手（全程免 Root、免数据线）

### 1. 安装 PC 依赖并启动监控服务
需要 **Python 3.10+**（Windows 推荐）：

```bash
pip install -r pc/requirements.txt
```

安装 Antigravity 全局钩子（首次运行一次即可）：

```bash
python pc/install_hooks.py
# 如需卸载：python pc/install_hooks.py uninstall
```

随后直接双击根目录的 **[start_pc_monitor.bat](start_pc_monitor.bat)**（或终端运行 `python pc/server.py --open`）：
- 脚本会自动检测并清理占住 `18765` 端口的旧版监控进程，再拉起最新服务端并自动打开控制台 **`http://127.0.0.1:18765`**。
- Codex 监控无需额外配置，启动后即自动监听 `~/.codex/sessions/**/*.jsonl`。

### 2. 手机 Wi-Fi 安装 APK 并连接电脑
1. 确保小米 17 Pro Max 与电脑处于**同一 Wi-Fi 局域网**。
2. 在手机浏览器访问 PC 控制台显示的下载地址（例如 `http://192.168.x.x:18765/download/app.apk`），直接通过 Wi-Fi 下载并安装 **`XiaomiRearEyes.apk`**（也可以直接安装仓库中的 `dist/XiaomiRearEyes.apk`）。
3. 打开手机端 **「背屏小眼睛」** App：
   - App 会通过 **UDP 18766 自动发现** 自动连上电脑 WebSocket；若路由器隔离了局域网广播，可在 App 底部手动填写 PC 局域网 IP 与端口 `18765`。

### 3. 免 Root 投送到小米 17 Pro Max 背屏
1. 手机安装 [Shizuku](https://shizuku.rikka.app/zh-hans/download/)，在手机 **「设置 → 开发者选项 → 无线调试」** 中完成无线激活（全程无需插数据线、无需 Root）。
2. 回到 **「背屏小眼睛」** 点击 **「立即授权 Shizuku」**。
3. 点击 **「投送到背屏 (Display 1)」**，翻转手机即可看到纯黑 OLED 小眼睛在背屏实时运行；此时可直接按电源键锁屏，背屏仍会保持独立常亮动态同步。
4. 也可在系统下拉控制中心添加 **「背屏小眼睛」** 快捷磁贴随时一键投送；在背屏画面**快速连点三下**即可退出并恢复小米原厂背屏。

### 4. 开启小米超级岛 / 实时更新与权限建议
- 授予 App **通知权限**（`POST_NOTIFICATIONS`）；在 App 中点击 **「开启系统“实时更新 / 通知”权限」**，开启 Android 16 **实时更新（Promoted Ongoing）** 开关。
- 建议在小米系统 **「应用信息 → 省电策略」** 中将该 App 与 Shizuku 均设为 **「无限制」**，避免锁屏后被系统冻结导致 WebSocket 断流。

---

## 从源码自行编译 Android APK

本地需要 **JDK 17**、**Android SDK 35** 与 **Gradle 8.11.1**：

```bash
cd android
gradle assembleDebug --no-daemon
```

编译产物位于 `android/app/build/outputs/apk/debug/app-debug.apk`。Windows 环境也可按需修改 [build_apk.bat](build_apk.bat) 中的本地 JDK/SDK/Gradle 路径后一键构建并同步复制到 `dist/XiaomiRearEyes.apk`。

---

## HTTP & WebSocket 接口速查

| 接口 | 方法 | 说明 |
| --- | --- | --- |
| `/` | `GET` | PC 端 1:1 控制台页面（`Cache-Control: no-store`） |
| `/eyes` | `GET` | 纯黑 OLED 全屏眼睛预览页 |
| `/api/state` | `GET` | 获取完整快照（版本号、情绪、并发来源 `displaySources`、活跃计数、已连手机、配置、事件流） |
| `/api/event` | `POST` | 上报智能体事件：`{"source":"antigravity\|codex","event":"working\|completed\|idle\|needs_action","sessionId":"...","detail":"...","message":"..."}` |
| `/api/interaction` | `POST` | 推送需要人工介入的提问与选项至手机回复卡片 |
| `/api/reply` | `POST` | 接收手机回复并经 `reply_bridge.py` 投递至桌面对应智能体窗口 |
| `/api/dismiss-interaction` | `POST` | 忽略当前待处理人工介入提示 |
| `/api/clear-sessions` | `POST` | 一键清空残留活跃会话并恢复空闲态 |
| `/api/override` | `POST` | 手动测试覆盖：`{"mood":"auto\|idle\|working\|completed","source":"antigravity\|codex\|both\|agy2\|codex2\|multi","sources":[...]}` |
| `/api/config` | `POST` | 实时更新眼睛偏移/大小/亮度/旋转与 Logo 位置/缩放配置 |
| `/download/app.apk` | `GET` | 同 Wi-Fi 直接下载最新 `XiaomiRearEyes.apk` |
| `/ws?role=phone\|dashboard` | `WS` | 手机端与 PC 控制台实时双向 WebSocket 通道 |

---

## 常见问题

- **Windows 防火墙拦截导致手机搜不到电脑**：首次启动服务端时请在防火墙弹窗勾选允许 **「专用网络」**，或放行入站 TCP `18765` 与 UDP `18766`。
- **手机端没有看到实时同步的多 Logo 或旧行为未更新**：请确认 PC 端已重新运行 `start_pc_monitor.bat`（控制台左上角版本号显示 **`v1.6.0`**），且手机已覆盖安装最新 `dist/XiaomiRearEyes.apk`（**`v1.6.0`**）。
- **关于小米超级岛白名单**：本项目严格使用 Android 16 官方实时更新 API 与小米公开焦点协议字段，不采用任何破坏系统进程网络或绕过权限校验的 Hack；若系统未对侧载包放行小米焦点白名单，会自动平滑走 Android 16 原生实时更新胶囊并同样展示多智能体 Logo。
- **Codex 会话误报防护**：`codex_watcher.py` 启动时会索引 `~/.codex/sessions` 下全部历史 `.jsonl` 偏移量，并校验每条 JSONL 的 ISO-8601 UTC 时间戳（自动忽略超过 90 秒的历史事件），即使 Codex 批量刷新几个月前的旧会话配置也不会误判为工作中。

---

## 版本演进记录

- **v1.6.0**：新增背屏小眼睛极简纯白「疑问表情」（歪头 + 大小好奇眼 + 右上方纯白悬浮问号 `?`，同步适配 PC 1:1 预览与 `/eyes`）；手机端 App 新增智能体提问时**自动弹出暗夜模态回复弹窗**（展示选项列表 + 自由输入框），后台同步支持高优先级横幅通知 `RemoteInput` 直接回复与一键选项；PC 端修复带问题结束发言被覆盖成笑眼的缺陷并新增编号/字母选项自动提取。
- **v1.5.3（PC 服务端 & 控制台）**：彻底重构 PC 端 1:1 控制台布局（左侧吸顶 Deco 预览 + 6 宫格矢量 Logo 来源测试胶囊 + 右侧双 Tab 校准工作台）；修复测试 Logo 来源切换与浏览器缓存问题；修复 Codex 刷新历史会话元数据导致的误报；`start_pc_monitor.bat` 支持自动结束旧端口进程热重启。
- **v1.5.1（Android 客户端）**：修复背面遮挡保护误熄正面主屏问题（移除 `KEYCODE_SLEEP`，严格仅熄背屏 `Display 1`）；重写 X 轴线性马达振动通道（`VibratorManager` + `USAGE_ALARM` + 强振波形）修复试振无感问题；升级背屏与小米超级岛多智能体并行 Logo 显示（含 `setSmallIcon` 动态多 Logo 合成与边界防裁切）。
- **v1.5.0**：新增人工操作自动捕获与手机端远程回复智能体（Antigravity + Codex + Win32 桌面投递）、小米超级岛忙碌智能体 Logo、任务完成线性马达振动提醒。
- **v1.4.0**：接入小米超级岛与 Android 16 实时更新胶囊状态显示。
- **v1.3.0**：新增背屏运行中软件纯白矢量 Logo（Antigravity / Codex）及位置、大小实时自定义。
- **v1.2.0**：新增主屏息屏后背屏独立常亮守护（`Display 1` 作用域唤醒锁）与背面接近传感器遮挡自动熄屏保护。
- **v1.0.0 – v1.1.0**：完成 PC 监控守护服务、Antigravity 钩子、Codex 监听、UDP 自动发现、WebSocket 联动及 Xiaomi 17 Pro Max HyperOS 3 免 Root 背屏直投（`miui.rear.policy=1` + 镜头挖孔自动避让）。
