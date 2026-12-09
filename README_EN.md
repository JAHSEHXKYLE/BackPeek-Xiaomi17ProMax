<div align="center">

<img src="./docs/images/logo.svg" width="96" height="96" alt="BackPeek Logo" />

# 👀 BackPeek · 背屏盯盯

**Let your Xiaomi 17 Pro Max rear display keep an eye on your AI coding agents!**  
*A no-root, 100% local Wi-Fi companion system turning Xiaomi 17 Pro Max's rear AMOLED display (`976 × 596`) into an expressive minimalist AI status buddy with bidirectional phone-to-PC direct reply.*

<!-- Language Switcher -->
<p>
  <a href="./README.md"><img src="https://img.shields.io/badge/语言-简体中文-2563EB?style=for-the-badge&logo=googletranslate&logoColor=white" alt="简体中文"/></a>
  <a href="./README_EN.md"><img src="https://img.shields.io/badge/Language-English_(Current)-111827?style=for-the-badge&logo=googletranslate&logoColor=white" alt="English"/></a>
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
  <a href="#-what-backpeek-does">✨ Features</a> •
  <a href="#-four-expressive-rear-oled-moods">🎭 Expressions</a> •
  <a href="#-how-it-works-architecture--principles">🧠 How It Works</a> •
  <a href="#-quick-start--usage">🚀 Quick Start</a> •
  <a href="#-security--privacy-architecture">🛡️ Security</a> •
  <a href="#-troubleshooting--faq">❓ FAQ</a>
</p>

<br/>

<img src="./docs/images/hero-banner.jpg" width="92%" alt="BackPeek Hero Banner on Xiaomi 17 Pro Max Rear AMOLED Display" />

</div>

---

## ✨ What BackPeek Does

When running autonomous coding agents like **Antigravity** or **OpenAI Codex**, two everyday frustrations constantly break flow:
1. **No ambient glanceability** — you keep alt-tabbing back to check whether a long refactor or build finished;
2. **Silent human-in-the-loop stalls** — an agent pauses mid-task on a question or multiple-choice modal while you step away from your desk.

**BackPeek (`背屏盯盯`)** turns the secondary rear AMOLED screen (`Display 1`, `976 × 596`) of your **Xiaomi 17 Pro Max** into a minimalist, expressive, always-on ambient monitor — and gives you a **full-text multi-agent mobile reply modal** that delivers answers directly back to the waiting desktop window over your private Wi-Fi LAN.

<div align="center">
  <img src="./docs/images/ecosystem-flow.jpg" width="90%" alt="BackPeek PC and Phone Bidirectional LAN Ecosystem" />
</div>

### 🌟 Key Highlights

| Icon | Feature | Why It Matters |
| :---: | :--- | :--- |
| 👀 | **Pure-Black OLED Minimalist Eyes** | Place your phone face-down on your desk; a single glance tells you whether agents are **Idle**, **Working**, **Asking a Question (`?`)**, or **Completed (`^ ^`)** — with Display-1-only always-on and subtle anti-burn-in pixel drift. |
| 🧩 | **Multi-Agent Concurrent Logos** | When Antigravity, Codex, or multiple sessions run simultaneously, both the rear display and Super Island display **every concurrent agent logo** (up to 4 icons + `+N` badge) instead of collapsing to one. |
| ❓ | **Full-Text Multi-Agent Question Queue** | Captures interactive popups and conversational prompts across Antigravity (2.0 / IDE / CLI / Subagents) and Codex (Desktop / CLI). Automatically hydrates `transcript_full.jsonl` up to **16,000 characters** with zero truncation and queues concurrent prompts with a `1 / N` pager. |
| 📲 | **Confirm-to-Send Direct Desktop Delivery** | Auto-pops a dark modal on your phone (with selectable scrollable text, anti-misclick confirm button, and heads-up inline `RemoteInput`). Uses Windows UI Automation to click matching options or focus the chat composer and submit — then verifies agent resumption within **6 seconds** with a 1-tap *Press Enter Only* fallback. |
| ⚡ | **Instant Auto-Clear on PC Manual Reply** | Answer directly on your PC and BackPeek clears the rear `?` expression, dismisses the mobile popup, and cancels notifications within `<100ms`, while ignoring any stale late taps from your phone so agent thinking is never interrupted. |
| 🏝️ | **Xiaomi Super Island & Android 16 Live Updates** | Official HyperOS 3 Focus / Android 16 Promoted Live Updates integration with dynamically composed multi-agent vector icons and pending-question counters. |
| 📳 | **X-Axis Linear Motor Haptics** | Distinct hardware LRA waveforms: crisp **3-beat celebration** on completion and **2-beat knock** when an agent needs your input. |
| 🔋 | **Rear Proximity Cover Auto-Sleep (Main-Screen Safe)** | Uses the rear proximity sensor to pause OLED rendering and release Display 1's wake lock when laid face-up or pocketed — **never sleeping your main Display 0**. |
| 🎛️ | **1:1 OLED Calibration Studio** | Built-in dark-glass PC studio (`http://127.0.0.1:18765`) with live camera-deco safe-zone overlay, real-time sliders for position/scale/gap/brightness/rotation/logo placement, and live event logs. |

---

## 🎭 Four Expressive Rear OLED Moods

<div align="center">
  <img src="./docs/images/moods-showcase.jpg" width="90%" alt="BackPeek Four Expression States on Rear OLED Screen" />
</div>

| State (`mood`) | Rear Display Visuals | Trigger Condition | Companion Effects |
| :--- | :--- | :--- | :--- |
| 🤍 **`idle`** | Only two luminous pure-white pill eyes on `#000000` OLED with organic blinking & subtle gaze drift | All monitored AI sessions are idle | Zero clutter, minimal OLED power draw |
| 💙 **`working`** | Focused slightly squinted eyes scanning + 3 animated typing dots + monochrome white active agent logo(s) | Antigravity or Codex is reasoning / executing tools | Super Island busy capsule with live multi-logo rendering |
| 💛 **`needs_action`** | Curious `6.5°` head tilt + asymmetric wide/squinted eyes + floating pure-white rounded **`?`** | `ask_question`, `request_user_input`, text question, or delayed approval dialog | **2-beat LRA haptic knock** + auto-popping full-text reply modal + heads-up banner |
| 💚 **`completed`** | Bouncing pure-white crescent smiling eyes **`^ ^`** + 4 twinkling sparkles (gracefully returns to `idle` after 7s) | Active turns finish cleanly with no pending questions | **3-beat LRA celebration haptic** + green completion capsule |

---

## 🧠 How It Works (Architecture & Principles)

BackPeek consists of three tightly coordinated layers running **100% locally on your Wi-Fi LAN** with zero cloud servers and zero root privileges:

<div align="center">
  <img src="./docs/images/architecture.svg" width="96%" alt="BackPeek System Architecture Diagram" />
</div>

### 1. 📡 Non-Intrusive Dual-Agent Observation

- **Antigravity (`pc/antigravity_hook.py` + `pc/antigravity_watcher.py`)**:
  - Passive global hooks (`PreInvocation`, `PostToolUse`, `Stop`) in `~/.gemini/config/hooks.json` always return `{}` without blocking or altering tool decisions.
  - Multi-root file watcher tails `transcript.jsonl` across `~/.gemini/antigravity/brain`, `antigravity-ide/brain`, and `antigravity-cli/brain` with full startup offset indexing and a 90-second freshness gate (preventing historical replay). Whenever compact logs contain `truncated_fields`, it automatically hydrates the complete text from sibling `transcript_full.jsonl`. Elevated `BypassSandbox` commands use a `2.2s` delayed alert that cancels silently if auto-allowed.
- **OpenAI Codex (`pc/codex_watcher.py`)**:
  - Combines `watchdog` filesystem events with resilient NTFS tail polling across `~/.codex/sessions/**/*.jsonl`.
  - Extracts workspace folder names (`sessionLabel`), multi-question headers, and option descriptions; tracks `call_id`s of `request_user_input` so parallel tool outputs never prematurely dismiss active questions while real user replies (`function_call_output`, `user_message`, `task_started`, `reasoning`, or clean `task_complete`) clear them immediately.

### 2. 💬 Bidirectional Human-in-the-Loop Delivery Pipeline

<div align="center">
  <img src="./docs/images/reply-pipeline.svg" width="96%" alt="BackPeek Bidirectional Question and Direct Reply Pipeline" />
</div>

```mermaid
sequenceDiagram
    autonumber
    participant AI as Antigravity / Codex
    participant PC as pc/server.py (:18765)
    participant UIA as reply_bridge.py + uia_reply.ps1
    participant Phone as Xiaomi 17 Pro Max (BackPeek App)

    AI->>PC: Emits ask_question / request_user_input (full text + options)
    PC->>Phone: WebSocket push (mood=needs_action & pendingInteractions queue)
    Phone-->>Phone: Rear OLED "?" tilt + 2-beat LRA knock + Full-text reply modal

    alt Path A: User confirms & sends reply from Phone
        Phone->>PC: WS reply { interactionId, text, optionIndex }
        PC->>UIA: Anti-duplicate check → DPI-aware focus verify → UIA FindAll click/paste
        UIA-->>PC: Real delivery result (delivered=true/false)
        PC->>Phone: Immediate delivery ack + 6s background liveness verification
        AI->>PC: Resumes thinking (PostToolUse / user_message / reasoning)
        PC->>Phone: Verified green ack ✓ Agent received reply & resumed
    else Path B: User replies manually on PC
        AI->>PC: Watchers detect USER_INPUT / GENERIC(A1:) / user_message
        PC->>Phone: <100ms queue clear → rear eyes return to working & phone popup closes
    end
```

- **DPI-Aligned Window Matching**: Both `reply_bridge.py` and `uia_reply.ps1` enable Windows **Per-Monitor V2 DPI Awareness** so UIA bounding coordinates match Win32 mouse clicks pixel-for-pixel on scaled monitors. Windows are scored by process name, title, and workspace `sessionLabel` (supporting desktop Electron apps and terminal CLIs while excluding the monitoring dashboard tab).
- **Native UI Automation `FindAll`**: Uses `AutomationElement.FindAll(TreeScope.Descendants, ...)` to locate exact option buttons + Submit buttons inside deep Electron DOMs in tens of milliseconds, or target bottom chat composers (explicitly avoiding Monaco code editors and search inputs) via `CF_UNICODETEXT` clipboard paste (bypassing IME composition) with automatic clipboard backup & restoration.

### 3. 📱 No-Root Xiaomi 17 Pro Max Rear Display Mechanics

- **Multi-Display Opt-In & Shizuku Scheduling**: `RearEyesActivity` declares `miui.rear.policy=1` with isolated `singleInstance` + `taskAffinity`, locates the physical rear panel (`976 × 596` / `904 × 572`) via `DisplayManager`, and launches/migrates onto `Display 1` through wireless-debugging **Shizuku** (`am start --display 1` / `am display move-stack`).
- **Display-1-Only Always-On Wake Lock**: `RearKeepAliveService` binds to `ShellUserService`, verifies Display 1 belongs to an independent `displayGroupId` via `IDisplayManager`, and acquires a Display-1-scoped `SCREEN_BRIGHT_WAKE_LOCK` via `IPowerManager` — keeping the rear eyes alive at 60fps while the front screen locks and sleeps normally.
- **Main-Screen-Safe Cover Sleep**: `BackProximityGuard` monitors the rear `ON_CHANGE` proximity sensor. When covered (phone placed face-up or pocketed), it **never** injects global `KEYCODE_SLEEP` (which would sleep Display 0); instead it switches Display 1 to pure-black OLED pause + `BRIGHTNESS_OVERRIDE_OFF` and releases only Display 1's wake lock.

---

## 🚀 Quick Start & Usage

### 📋 Prerequisites

| Side | Requirements | Notes |
| :--- | :--- | :--- |
| 💻 **PC Host** | Windows 10 / 11 + Python 3.10+ | Must be on the same Wi-Fi LAN as your phone; works with Antigravity & OpenAI Codex |
| 📱 **Android Phone** | Xiaomi 17 Pro Max (or 17 Pro) · HyperOS 3 / Android 16 | No root, no USB cable; install [Shizuku](https://shizuku.rikka.app/) and start it via Wireless Debugging |

### 🛠️ 5-Step Setup

#### Step 1 — Clone & Install Python Dependencies

```bash
git clone https://github.com/JAHSEHXKYLE/BackPeek-Xiaomi17ProMax.git
cd BackPeek-Xiaomi17ProMax
pip install -r pc/requirements.txt
```

#### Step 2 — Launch the Interactive PC Monitor

Double-click **[`start_pc_monitor.bat`](./start_pc_monitor.bat)** directly on your Windows desktop (⚠️ **launch from the interactive desktop** so Windows grants foreground window & UI Automation access for phone-to-PC replies):

- Automatically terminates any stale listener on port `18765`, finds a Python environment with `aiohttp`, and opens the local 1:1 studio at `http://127.0.0.1:18765`.
- Click **Install Antigravity Global Hooks** in the console (or run `python pc/install_hooks.py`). Codex sessions in `~/.codex/sessions` are monitored automatically with zero setup.

#### Step 3 — Install the BackPeek Android App over Wi-Fi

With your phone on the **same Wi-Fi**, open the LAN APK download URL shown in the PC console (e.g. `http://192.168.x.x:18765/download/app.apk`) in your phone browser and install **`BackPeek` (`背屏盯盯`)**.

> 💡 Want to compile from source? With JDK 17, Android SDK 35, and Gradle 8.x installed, simply run [`build_apk.bat`](./build_apk.bat) to generate `dist/BackPeek-Xiaomi17ProMax.apk`.

#### Step 4 — Activate Shizuku & Grant Permissions

1. Open **Shizuku** on your phone → follow the built-in Wireless Debugging pairing steps to start Shizuku (100% no-root, no cable).
2. Open **BackPeek** → tap **Authorize Shizuku** and allow Notification permission (for Super Island & quick-reply banners).
3. The app automatically discovers your PC over `UDP 18766` (or enter your PC LAN IP manually).

#### Step 5 — Project to Rear Display & Calibrate

1. Tap **Project to Rear Screen (Display 1)** (or add the **BackPeek** Quick Settings tile in Control Center) and flip your phone over to see the glowing minimalist eyes!
2. Use the PC studio (`http://127.0.0.1:18765`) to fine-tune eye offset, scale, gap, brightness, rotation, and active agent logo corner placement around the camera deco.
3. **Exit anytime**: Triple-tap the rear screen, or tap **Stop Guard & Restore Xiaomi Rear Screen** in the app.

---

## 🛡️ Security & Privacy Architecture

Designed from day one for **zero cloud exposure** and **strict least privilege** (full details in [`SECURITY.md`](./SECURITY.md)):

- 🔒 **100% Local LAN Only**: Zero external servers, zero telemetry, zero analytics.
- 🧱 **Localhost-Only Admin & Hook Boundary**: `/api/event`, `/api/interaction`, `/api/install-hooks`, `/api/config`, `/api/override`, `/api/clear-sessions`, `/api/debug/windows`, and dashboard WebSockets strictly reject non-loopback (`127.0.0.1` / `::1`) clients with `HTTP 403`.
- 🔑 **Optional Shared-Wi-Fi Token (`REAR_EYES_TOKEN`)**: Set `REAR_EYES_TOKEN=<secret>` on office/shared Wi-Fi networks to enforce constant-time token verification on every LAN phone connection.
- 🛡️ **Strict Shizuku Allowlist**: `ShellUserService` exposes **no** arbitrary shell execution method — every display command is locked strictly to `com.xiaomieyes.rear` and rear display IDs `1..16`.
- 🚫 **Zero Permission-Bypass Automation**: `antigravity_hook.py` is 100% passive (`{}`); elevated OS sandbox-bypass prompts (`BypassSandbox`) are shown as read-only alerts on mobile and never auto-approved remotely.

---

## 📂 Project Structure

```text
BackPeek-Xiaomi17ProMax/
├── start_pc_monitor.bat          # 1-click Windows desktop monitor launcher
├── build_apk.bat                 # Auto-detecting Android Debug APK build script
├── LICENSE                       # MIT License
├── SECURITY.md                   # Bilingual Security & Privacy Policy
├── README.md / README_EN.md      # Chinese / English documentation with 1-click switch
├── docs/images/                  # Hero banner, 4-mood grid, ecosystem visual & SVG diagrams
├── dist/                         # Prebuilt BackPeek-Xiaomi17ProMax.apk for Wi-Fi OTA install
├── pc/
│   ├── server.py                 # aiohttp LAN hub, state machine, question queue & auth guard
│   ├── antigravity_hook.py       # Strictly passive Antigravity lifecycle reporter
│   ├── antigravity_watcher.py    # Multi-root transcript / transcript_full real-time tailer
│   ├── codex_watcher.py          # Codex JSONL tailer (anti-stale replay + call_id tracking)
│   ├── reply_bridge.py           # DPI-aware Win32 window matcher, clipboard guard & bridge
│   ├── uia_reply.ps1             # Native Windows UI Automation FindAll click/composer helper
│   ├── install_hooks.py          # Safe Antigravity hooks.json merge installer / uninstaller
│   ├── requirements.txt          # Python dependencies (aiohttp, watchdog)
│   └── web/                      # 1:1 OLED studio (index.html) & standalone web eyes (eyes.html)
└── android/                      # Kotlin + Android SDK 35 (Android 16) companion app
    └── app/src/main/
        ├── aidl/.../IRearShellService.aidl        # Least-privilege Shizuku AIDL interface
        └── java/com/xiaomieyes/rear/
            ├── MainActivity.kt                    # Companion home + full-text multi-question modal
            ├── RearEyesActivity.kt                # Display 1 pure-black fullscreen host
            ├── RearEyesView.kt                    # 60fps pure-white eyes + multi-logo renderer
            ├── RearKeepAliveService.kt            # Display-1 wake lock & lockscreen Wi-Fi guard
            ├── ShellUserService.kt                # Shizuku allowlisted rear display controller
            ├── BackProximityGuard.kt              # Rear proximity OLED blackout (Display 0 safe)
            ├── SuperIslandController.kt           # HyperOS Super Island & Android 16 Live Updates
            ├── HapticFeedbackHelper.kt            # X-axis LRA linear motor haptic waveforms
            ├── LanClient.kt                       # UDP auto-discovery + WebSocket reconnect client
            └── InteractionReplyReceiver.kt        # Heads-up RemoteInput inline reply receiver
```

---

## ❓ Troubleshooting & FAQ

<details>
<summary><b>Q1: Phone says "Desktop window not detected" when sending a reply?</b></summary>

1. Make sure you started the PC monitor by double-clicking **`start_pc_monitor.bat`** directly on your Windows desktop (not inside a non-interactive background shell). The startup banner should print `桌面交互权限: 已就绪`.
2. Ensure the Antigravity / Codex window is open and your PC is unlocked. If the agent does not resume within 6 seconds, BackPeek keeps the prompt and reveals a 1-tap **Press Enter / Submit Only** button to avoid duplicate pasting.
</details>

<details>
<summary><b>Q2: Phone cannot discover or connect to PC over Wi-Fi?</b></summary>

1. Verify both devices are on the **same Wi-Fi LAN** (AP client isolation disabled) and local subnet traffic is not hijacked by a TUN proxy.
2. Allow Python through Windows Defender Firewall on **Private networks** (`TCP 18765`, `UDP 18766`).
3. If your router blocks UDP broadcast, enter the PC LAN IP shown in the console directly inside the phone app.
</details>

<details>
<summary><b>Q3: How do I uninstall Antigravity hooks or restore Xiaomi's default rear screen?</b></summary>

- **Uninstall hooks**: Run `python pc/install_hooks.py uninstall` to cleanly remove only BackPeek's entry from `~/.gemini/config/hooks.json`.
- **Restore default rear screen**: Tap **Stop Guard & Restore Xiaomi Rear Screen** in the app, or triple-tap the rear display.
</details>

---

## 📄 License

Released under the [MIT License](./LICENSE). Issues, PRs, and Stars are warmly welcome!

<div align="center">
  <sub>Made with ❤️ for Xiaomi 17 Pro Max &amp; AI Coding Agent Builders · <a href="./README.md">切换至简体中文 →</a></sub>
</div>
