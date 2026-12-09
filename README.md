<div align="center">

<img src="./docs/images/logo.svg" width="96" height="96" alt="BackPeek Logo" />

# 👀 背屏盯盯 · BackPeek

**AI 在电脑上干活，小米背屏帮你盯！**  
*专为 **小米 17 Pro Max（妙享背屏 / HyperOS 3 / Android 16）** 打造的免 Root、同 Wi-Fi AI 智能体伴侣系统*

<!-- Language Switcher / 中英文一键手动切换 -->
<p>
  <a href="./README.md"><img src="https://img.shields.io/badge/语言-简体中文_(当前)-111827?style=for-the-badge&logo=googletranslate&logoColor=white" alt="简体中文"/></a>
  <a href="./README_EN.md"><img src="https://img.shields.io/badge/Language-English-2563EB?style=for-the-badge&logo=googletranslate&logoColor=white" alt="English"/></a>
</p>

<!-- Badges -->
<p>
  <img src="https://img.shields.io/badge/Device-Xiaomi_17_Pro_Max_(976×596)-FF6900?style=flat-square&logo=xiaomi&logoColor=white" alt="Xiaomi 17 Pro Max"/>
  <img src="https://img.shields.io/badge/OS-HyperOS_3_%2F_Android_16-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 16"/>
  <img src="https://img.shields.io/badge/Root-No_Root_Required-10B981?style=flat-square&logo=shield&logoColor=white" alt="No Root"/>
  <img src="https://img.shields.io/badge/Agents-Antigravity_%26_Codex-6366F1?style=flat-square&logo=openai&logoColor=white" alt="Antigravity & Codex"/>
  <img src="https://img.shields.io/badge/Python-3.10%2B-3776AB?style=flat-square&logo=python&logoColor=white" alt="Python 3.10+"/>
  <img src="https://img.shields.io/badge/Kotlin-Android_SDK_35-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin"/>
  <a href="./SECURITY.md"><img src="https://img.shields.io/badge/Network-100%25_Local_LAN-0EA5E9?style=flat-square&logo=wifi&logoColor=white" alt="Local LAN"/></a>
  <a href="./LICENSE"><img src="https://img.shields.io/badge/License-MIT-F59E0B?style=flat-square" alt="MIT License"/></a>
</p>

<p>
  <a href="#-项目的作用是什么">✨ 核心作用</a> •
  <a href="#-背屏四态表情与视觉体验">🎭 四态表情</a> •
  <a href="#-项目的底层原理是什么">🧠 底层原理</a> •
  <a href="#-如何安装与使用">🚀 快速上手</a> •
  <a href="#-安全与隐私设计">🛡️ 安全架构</a> •
  <a href="#-常见问题排查">❓ 常见问题</a>
</p>

<br/>

<img src="./docs/images/hero-banner.jpg" width="92%" alt="BackPeek Hero Banner on Xiaomi 17 Pro Max Rear AMOLED Display" />

</div>

---

## ✨ 项目的作用是什么

当你用 **Antigravity** 或 **OpenAI Codex** 编写代码、排查 Bug 或执行长任务时，经常会遇到两个痛点：
1. **离开电脑或切屏时不知道 AI 干完了没有**，只能反复切回 IDE 盯进度；
2. **AI 中途弹出提问或选项等待人工确认**，如果没及时看到，智能体就会一直卡在原地干等。

**背屏盯盯（BackPeek）** 将你桌面上翻转朝上的 **小米 17 Pro Max 妙享背屏（`976 × 596` AMOLED）** 变成一只极简、灵动、免 Root 的 AI 情绪伴侣，并打通了 **手机端远程查看完整提问 + 一键确认直发电脑端智能体** 的双向闭环：

<div align="center">
  <img src="./docs/images/ecosystem-flow.jpg" width="90%" alt="BackPeek PC and Phone Bidirectional LAN Ecosystem" />
</div>

### 🌟 核心能力一览

| 图标 | 核心功能 | 解决什么问题 |
| :---: | :--- | :--- |
| 👀 | **纯黑 OLED 极简四态小眼睛** | 手机倒扣放桌上，余光一瞥即可感知 **待机 / 工作中 / 疑问等待 / 任务完成**，息屏状态下背屏独立常亮且防烧屏微移。 |
| 🧩 | **多智能体并发 Logo 同屏** | Antigravity、Codex 或多个会话同时忙碌时，背屏与超级岛**同屏展示全部活跃智能体 Logo**（最多 4 枚 + `+N` 溢出角标），绝不漏显。 |
| ❓ | **全来源完整提问捕获与队列翻页** | 监听 Antigravity（2.0 / IDE / CLI / 子智能体）与 Codex（Desktop / CLI）的全部交互弹窗与对话提问，自动回读 `transcript_full.jsonl`（支持高达 **16,000 字**无截断展示），多智能体并发提问进入有序队列支持 `< 上一条 \| 下一条 >` 翻页查看。 |
| 📲 | **手机端确认直发 & 恢复思考校验** | 手机 App 自动弹出高对比回复窗（支持点选选项防误触确认、自定义回复及通知栏快捷回复），通过 Windows UI Automation 精准点击电脑端选项或定位聊天输入框提交，并在 **6 秒内监测智能体是否恢复思考**，未恢复自动提示补按回车。 |
| ⚡ | **电脑手动回复秒清疑问态** | 当你在电脑上直接回复了 AI 弹窗，PC 监听器在毫秒级自动清除手机背屏 `?` 表情、关闭手机弹窗并撤销横幅通知；手机迟到的重复点击自动跳过，绝不打断正在思考的智能体。 |
| 🏝️ | **小米超级岛 + Android 16 实时更新** | 支持 HyperOS 3 超级岛与原生 Live Updates 实时胶囊，动态呈现忙碌智能体矢量图标与待回复条数。 |
| 📳 | **X 轴线性马达硬件振感** | 任务完成触发 **3 连清脆庆祝振感**，智能体提问触发 **2 连轻敲提醒**，静音办公也不错过关键节点。 |
| 🔋 | **背面遮挡自动休眠（不熄主屏）** | 读取背面接近传感器，手机正面朝上平放桌面或放入口袋时自动黑屏省电并释放背屏独立锁，**绝不误熄正面主屏**，翻回即亮。 |
| 🎛️ | **1:1 镜头区避让校准控制台** | PC 端内置暗夜毛玻璃控制台，实时调节双眼偏移、缩放、间距、亮度、旋转与 Logo 角落位置，所见即所得毫秒同步手机背屏。 |

---

## 🎭 背屏四态表情与视觉体验

<div align="center">
  <img src="./docs/images/moods-showcase.jpg" width="90%" alt="BackPeek Four Expression States on Rear OLED Screen" />
</div>

| 状态 (`mood`) | 背屏视觉表现 | 触发时机 | 附加联动 |
| :--- | :--- | :--- | :--- |
| 🤍 **`idle` 常态待机** | 纯黑 `#000000` 背景上仅保留两只柔和呼吸的纯白胶囊双眼，自然眨眼与随机环顾 | 所有 AI 会话均空闲 | 无任何多余文字或角标，极致极简 OLED 省电 |
| 💙 **`working` 工作中** | 专注微眯双眸快速扫视 + 右上角 3 点思考波浪 + 左上角活跃智能体纯白矢量 Logo | Antigravity / Codex 开始推理或调用工具 | 超级岛显示忙碌图标与计时，支持多智能体并发多 Logo |
| 💛 **`needs_action` 疑问等待** | 好奇歪头（`6.5°`）+ 左大右眯不对称双眸 + 右上角律动纯白圆角 **`?`** | `ask_question`、`request_user_input`、对话提问或延迟授权弹窗 | 线性马达 **2 连敲击** + 手机自动弹出完整回复窗 + 通知栏快捷回复 |
| 💚 **`completed` 任务完成** | 弹跳月牙笑眼 **`^ ^`** + 四枚纯白四角星闪烁（默认持续 7 秒后优雅回落常态） | 所有忙碌会话结束且无待回复问题 | 线性马达 **3 连庆祝振感** + 超级岛绿色完成提示 |

---

## 🧠 项目的底层原理是什么

整个系统分为 **PC 端无侵入监听与投递引擎**、**本地同 Wi-Fi 双向网关**、**Android 免 Root 副屏与交互客户端** 三大部分，100% 运行在本地局域网内，无任何云端依赖：

<div align="center">
  <img src="./docs/images/architecture.svg" width="96%" alt="BackPeek System Architecture Diagram" />
</div>

### 1. 📡 双智能体无侵入监听原理（零延迟 + 防旧日志重放）

- **Antigravity 监听（双通道协同）**：
  - **生命周期钩子（`pc/antigravity_hook.py`）**：写入 `~/.gemini/config/hooks.json` 的只读观察钩子（`PreInvocation` / `PostToolUse` / `Stop`），毫秒级上报状态且始终返回 `{}`，绝不拦截工具执行。
  - **多根目录实时日志尾随（`pc/antigravity_watcher.py`）**：同时监听 `~/.gemini/antigravity/brain`、`antigravity-ide/brain`、`antigravity-cli/brain` 下的 `transcript.jsonl`；启动时全量索引已有字节偏移并校验 90 秒时间戳防旧日志误报。当紧凑日志存在 `truncated_fields` 时，自动回读同目录 `transcript_full.jsonl` 补全完整提问正文；对沙盒外命令（`BypassSandbox`）采用 `2.2s` 延迟触发机制——已配置自动放行时静默取消，真正停留在弹窗等待手动确认时才提醒手机。
- **OpenAI Codex 监听（`pc/codex_watcher.py`）**：
  - 结合 `watchdog` 文件事件与 NTFS 高可靠尾随轮询监听 `~/.codex/sessions/**/*.jsonl`。
  - 精准提取 `session_meta` 中的工作区名称 `sessionLabel`、多题问答与选项 `description`；追踪每个 `request_user_input` 的 `call_id`，并行无关工具返回时不误清，收到匹配 `function_call_output`、`user_message`、`task_started`、`reasoning` 或无新提问的 `task_complete` 时立即清除疑问态。

### 2. 💬 手机直回与电脑手动回复秒清闭环原理

<div align="center">
  <img src="./docs/images/reply-pipeline.svg" width="96%" alt="BackPeek Bidirectional Question and Direct Reply Pipeline" />
</div>

```mermaid
sequenceDiagram
    autonumber
    participant AI as Antigravity / Codex
    participant PC as pc/server.py (:18765)
    participant UIA as reply_bridge.py + uia_reply.ps1
    participant Phone as 小米 17 Pro Max (BackPeek App)

    AI->>PC: 发出 ask_question / request_user_input (完整正文 + 选项)
    PC->>Phone: WebSocket 推送 mood=needs_action & pendingInteractions 队列
    Phone-->>Phone: 背屏切换 "?" 歪头表情 + LRA 双连振 + 弹出完整回复窗

    alt 路径 A：用户在手机端确认并发送回复
        Phone->>PC: WS reply { interactionId, text, optionIndex }
        PC->>UIA: 校验未在 PC 端答复 → DPI 对齐聚焦窗口 → UIA FindAll 点选/粘贴提交
        UIA-->>PC: 返回真实投递结果 (delivered=true/false)
        PC->>Phone: 推送即时回执，并后台监听目标会话恢复活动 (最长 6s)
        AI->>PC: 收到回复并恢复思考 (PostToolUse / user_message / reasoning)
        PC->>Phone: 推送绿色回执 ✓ 智能体已收到回复并开始思考
    else 路径 B：用户在电脑端直接手动回复
        AI->>PC: 捕获 USER_INPUT / GENERIC(A1:) / user_message
        PC->>Phone: <100ms 清除队列，背屏恢复 working，手机自动关闭弹窗
    end
```

- **精准窗口定位与 DPI 对齐**：`reply_bridge.py` 与 `uia_reply.ps1` 同步开启 Windows **Per-Monitor V2 DPI 感知**，避免高分缩放屏坐标偏移；按进程名 + 窗口标题 + 工作区 `sessionLabel` 智能评分，同时兼容桌面客户端（Antigravity / Codex / ChatGPT / VS Code / Cursor）与终端 CLI（Windows Terminal / PowerShell）。
- **Windows UI Automation 原生检索**：使用 `AutomationElement.FindAll(TreeScope.Descendants, ...)` 毫秒级穿透深层 Electron DOM——针对交互选择窗直接点选对应选项及 `Submit/提交` 按钮；针对对话提问定位底部聊天输入框（显式排除代码编辑器与搜索框），通过剪贴板粘贴绕过中文输入法干扰并在粘贴后自动还原用户原剪贴板内容。

### 3. 📱 小米 17 Pro Max 免 Root 妙享背屏控制原理

- **官方多屏声明 + Shizuku 零 Root 调度**：`RearEyesActivity` 在 `AndroidManifest.xml` 声明 `miui.rear.policy=1` 及独立 `singleInstance` + `taskAffinity`，通过 `DisplayManager` 精准识别 `976 × 596` 物理副屏（`Display 1`）；搭配免 Root 无线调试激活的 **Shizuku**，使用 `am start --display 1` / `am display move-stack` 直投背屏。
- **主屏息屏、背屏独立常亮**：`RearKeepAliveService` 绑定运行在 Shizuku 进程中的 `ShellUserService`，通过 `IDisplayManager` 核验 Display 1 属于独立 `displayGroupId` 后，经 `IPowerManager.acquireWakeLock(..., displayId=1)` 申请**仅作用于背屏的独立唤醒锁**，主屏锁屏熄灭后背屏仍保持 60fps 流畅渲染。
- **不误熄主屏的背面遮挡保护**：`BackProximityGuard` 优先绑定支持 `ON_CHANGE` 的背面接近传感器；当手机正面朝上放置桌面或遮挡背屏时，绝不发送会连带熄灭主屏的全局 `KEYCODE_SLEEP`，而是仅对 Display 1 施加纯黑 OLED 暂停渲染 + `BRIGHTNESS_OVERRIDE_OFF` + 释放 Display 1 独立锁，由澎湃 OS 原生副屏超时休眠背屏，正面主屏丝毫不受影响。

---

## 🚀 如何安装与使用

### 📋 环境准备

| 端 | 最低要求 | 说明 |
| :--- | :--- | :--- |
| 💻 **电脑端 (PC)** | Windows 10 / 11 + Python 3.10+ | 需与手机连接同一 Wi-Fi 局域网，支持 Antigravity 与 OpenAI Codex |
| 📱 **手机端 (Phone)** | 小米 17 Pro Max（或 17 Pro）HyperOS 3 / Android 16 | 免 Root、免 USB 数据线，需安装 [Shizuku](https://shizuku.rikka.app/) 并通过系统“无线调试”激活 |

### 🛠️ 五步快速上手

#### 第 1 步：克隆仓库并安装 PC 端依赖

```bash
git clone https://github.com/JAHSEHXKYLE/BackPeek-Xiaomi17ProMax.git
cd BackPeek-Xiaomi17ProMax
pip install -r pc/requirements.txt
```

#### 第 2 步：启动 PC 端桌面监控服务

直接双击项目根目录的 **[`start_pc_monitor.bat`](./start_pc_monitor.bat)**（⚠️ **请直接在 Windows 桌面双击运行**，以便服务端拥有桌面交互会话权限，支持手机端直发回复）：

- 脚本会自动清理占用 `18765` 端口的旧进程、定位已安装 `aiohttp` 的 Python 环境并自动打开本机 1:1 控制台 `http://127.0.0.1:18765`。
- 首次使用时，在控制台点击 **「一键安装 Antigravity 全局钩子」**（或手动执行 `python pc/install_hooks.py`），Codex 日志目录 `~/.codex/sessions` 会自动监听无需配置。

#### 第 3 步：同 Wi-Fi 下载安装手机端 App（背屏盯盯）

确保手机与电脑连在**同一个 Wi-Fi** 下，在小米手机浏览器打开 PC 控制台提示的局域网下载链接（例如 `http://192.168.x.x:18765/download/app.apk`），下载并安装 **`背屏盯盯 (BackPeek)`**。

> 💡 如需自行从源码编译 APK，安装 JDK 17 + Android SDK 35 + Gradle 8.x 后直接双击 [`build_apk.bat`](./build_apk.bat) 即可生成 `dist/BackPeek-Xiaomi17ProMax.apk`。

#### 第 4 步：免 Root 激活并授权 Shizuku

1. 在手机安装并打开 **Shizuku** → 按指引开启系统「开发者选项 → 无线调试」完成配对并启动 Shizuku。
2. 打开手机端 **背屏盯盯** App → 点击 **「授权 Shizuku」** 并授予通知权限（用于超级岛与弹窗横幅）。
3. 手机会自动通过 UDP `18766` 发现并连上电脑（也可手动输入电脑局域网 IP 连接）。

#### 第 5 步：一键投送背屏并按需校准

1. 在手机 App 点击 **「投送到背屏 (Display 1)」**，翻转手机即可看到纯白灵动小眼睛亮起！（也可以在下拉控制中心添加 **「背屏盯盯」快捷磁贴** 一键投屏）。
2. 打开电脑端 `http://127.0.0.1:18765` 控制台，实时拖动滑块微调双眼位置、大小、亮度及软件 Logo 摆放，避开摄像头模组。
3. **退出手势**：在背屏快速**连点三下**即可退出小眼睛，或在 App 内点「关闭守护并恢复原背屏」。

---

## 🛡️ 安全与隐私设计

本项目严格遵循**最小权限**与**零云端隐私**原则（完整条款详见 [`SECURITY.md`](./SECURITY.md)）：

- 🔒 **100% 纯本地局域网**：零云端服务器、零遥测上报、零第三方 SDK 追踪。
- 🧱 **管理与钩子接口仅限本机（`127.0.0.1`）**：`/api/event`、`/api/interaction`、`/api/install-hooks`、`/api/config`、`/api/override`、`/api/clear-sessions`、`/api/debug/windows` 与控制台 WebSocket 对非回环地址一律返回 `403 Forbidden`。
- 🔑 **共享 Wi-Fi 可选令牌鉴权**：在公司/公共 Wi-Fi 使用时，启动前设置环境变量 `REAR_EYES_TOKEN=你的密钥`，即可对所有手机局域网请求开启恒定时间比对校验。
- 🛡️ **Shizuku 严苛白名单**：`ShellUserService` 不暴露任何任意命令执行接口，仅允许针对本应用包名（`com.xiaomieyes.rear`）和合法副屏 ID（`1..16`）执行投屏、独立唤醒锁与恢复操作。
- 🚫 **绝不绕过系统权限弹窗**：`antigravity_hook.py` 始终只读观察并输出 `{}`；涉及沙盒外命令授权（`BypassSandbox`）仅做手机端只读提醒，严禁远程自动点击允许。

---

## 📂 项目目录结构

```text
BackPeek-Xiaomi17ProMax/
├── start_pc_monitor.bat          # Windows 一键启动桌面监控服务（自动清旧端口 & 定位 Python）
├── build_apk.bat                 # Android Debug APK 一键自动探测编译脚本
├── LICENSE                       # MIT 开源协议
├── SECURITY.md                   # 双语安全与隐私策略说明
├── README.md / README_EN.md      # 简体中文 / English 双向切换文档
├── docs/images/                  # 宣传主图、四态表情图、生态场景图与矢量架构图
├── dist/                         # 预编译好的 BackPeek-Xiaomi17ProMax.apk（Wi-Fi OTA 直接下载）
├── pc/
│   ├── server.py                 # aiohttp 局域网核心网关、状态机、多问题队列与安全鉴权
│   ├── antigravity_hook.py       # Antigravity 零侵入只读生命周期钩子脚本
│   ├── antigravity_watcher.py    # Antigravity 多产品 transcript / transcript_full 实时尾随器
│   ├── codex_watcher.py          # OpenAI Codex 会话 JSONL 尾随器（防历史重放 + call_id 追踪）
│   ├── reply_bridge.py           # Win32 DPI 对齐窗口定位、剪贴板保护与投递桥接引擎
│   ├── uia_reply.ps1             # Windows UI Automation 原生 FindAll 选项点选与输入框聚焦脚本
│   ├── install_hooks.py          # Antigravity 全局 hooks.json 一键安全合并安装/卸载工具
│   ├── requirements.txt          # Python 依赖（aiohttp, watchdog）
│   └── web/                      # 1:1 OLED 暗夜控制台 (index.html) & 独立网页小眼睛 (eyes.html)
└── android/                      # Kotlin + Android SDK 35 (Android 16) 客户端工程
    └── app/src/main/
        ├── aidl/.../IRearShellService.aidl        # 最小权限 Shizuku 副屏控制 AIDL
        └── java/com/xiaomieyes/rear/
            ├── MainActivity.kt                    # 主屏控制页 + 完整全文多问题队列确认弹窗
            ├── RearEyesActivity.kt                # 背屏 Display 1 纯黑全屏宿主 Activity
            ├── RearEyesView.kt                    # 60fps 纯白矢量四态表情 + 多智能体 Logo 渲染引擎
            ├── RearKeepAliveService.kt            # 独立背屏常亮守护 + Wi-Fi/CPU 锁屏保活服务
            ├── ShellUserService.kt                # Shizuku 进程内副屏唤醒锁与严格白名单控制器
            ├── BackProximityGuard.kt              # 背面接近传感器防烧屏黑屏保护（不误熄主屏）
            ├── SuperIslandController.kt           # 小米超级岛 & Android 16 实时更新胶囊控制器
            ├── HapticFeedbackHelper.kt            # X 轴线性马达波形振感引擎
            ├── LanClient.kt                       # UDP 自动发现 + WebSocket 断线重连客户端
            └── InteractionReplyReceiver.kt        # 通知栏横幅 RemoteInput 快捷回复接收器
```

---

## ❓ 常见问题排查

<details>
<summary><b>Q1：手机端提示“未检测到已打开的 Antigravity / Codex 桌面窗口”怎么办？</b></summary>

1. 请确保 PC 监控服务是**在 Windows 桌面直接双击 `start_pc_monitor.bat`** 启动的（而非运行在 IDE 后台非交互终端或系统服务中），启动黑框中应显示 `桌面交互权限: 已就绪`。
2. 确保目标 Antigravity / Codex / 终端窗口已打开且电脑未处于锁屏状态；如投递后 6 秒未检测到智能体恢复思考，手机弹窗会自动出现 **「仅补按回车 / 提交」** 按钮防止重复粘贴。
</details>

<details>
<summary><b>Q2：手机搜不到电脑或无法连接 WebSocket？</b></summary>

1. 确认手机和电脑处于**同一路由器局域网（非访客隔离 Wi-Fi）**，且电脑未开启全局 TUN 代理拦截局域网网段。
2. 首次启动若弹出 Windows 防火墙提示，请勾选 **“专用网络”** 并点击允许（放行 `TCP 18765` 与 `UDP 18766`）。
3. 若路由器屏蔽了 UDP 广播，可在手机 App 底部手动填入控制台顶部显示的局域网 IP 与端口 `18765`。
</details>

<details>
<summary><b>Q3：如何卸载 Antigravity 全局钩子或恢复小米原厂背屏？</b></summary>

- **卸载钩子**：执行 `python pc/install_hooks.py uninstall` 即可无痕从 `~/.gemini/config/hooks.json` 中移除本项目的监听项，不影响其他自定义钩子。
- **恢复原厂背屏**：在手机 App 点击 **「关闭守护并恢复原背屏」**，或在背屏快速三击退出即可瞬间恢复小米原厂妙享背屏。
</details>

---

## 📄 开源协议

本项目基于 [MIT License](./LICENSE) 开源，欢迎提 Issue、PR 或 Star 支持！

<div align="center">
  <sub>Made with ❤️ for Xiaomi 17 Pro Max &amp; AI Coding Agent Builders · <a href="./README_EN.md">Switch to English →</a></sub>
</div>
