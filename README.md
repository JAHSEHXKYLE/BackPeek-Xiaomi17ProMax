# 小米 17 Pro Max 背屏小眼睛（Antigravity & Codex 状态伴侣）

一款**免 Root、纯同 Wi-Fi 局域网通讯**的 PC + 小米手机联动小工具：PC 端实时监控 **Antigravity** 与 **OpenAI Codex** 的工作状态，通过局域网 WebSocket 同步至小米 17 Pro Max 的 **妙享背屏（Display 1）**。

## 视觉风格（极简纯黑 OLED 白眼）

* **常态（待机）**：纯黑 OLED 背景上**仅显示两只纯白色的可爱眼睛**，无任何多余文字与色彩；自然随机眨眼、轻微呼吸感、偶尔左右张望，内置防烧屏微移。
* **工作中（忙碌）**：眼睛平滑过渡到专注忙碌的阅读/思考神态，伴随极简纯白跃动小思考点。
* **任务完成（庆祝）**：两只眼睛开心弯成 Q 弹的月牙笑眼（`^ ^`），伴随极简白色小星芒闪烁（默认持续 7 秒后柔和平滑回到常态纯白双眼）。

---

## 快速上手（全程免 Root、免数据线传输）

### 第一步：启动 PC 端监控服务

双击根目录的 `start_pc_monitor.bat`，或在终端运行：

```bash
python pc/server.py --open
```

启动后会自动打开 PC 控制台 `http://127.0.0.1:18765`，你可以：
* 实时预览 1:1 背屏动效并手动测试「常态 / 忙碌 / 完成」
* 实时拖动滑块调整背屏眼睛的 **X/Y 偏移、大小、眼距、旋转方向、亮度**（精准避让后置摄像头挖孔）
* 查看 Antigravity 与 Codex 实时事件流
* 在手机浏览器访问控制台提示的局域网地址（例如 `http://192.168.x.x:18765/download/app.apk`）通过 Wi-Fi 直接下载安装 APK

### 第二步：状态监控说明（已自动适配）

1. **Antigravity 监控（零延迟全局钩子）**
   * 已通过 `python pc/install_hooks.py` 注册全局生命周期钩子到 `~/.gemini/config/hooks.json`（`PreInvocation` / `PostToolUse` -> 忙碌，`Stop` -> 完成）。
   * 若 PC 服务未启动，钩子脚本会静默在毫秒级返回 `{}`，不会阻塞或影响 Antigravity 正常使用。
   * 如需卸载钩子：`python pc/install_hooks.py uninstall`
2. **Codex 监控（零配置实时监听）**
   * 服务端自动监听 `~/.codex/sessions/**/*.jsonl` 中的 `task_started`（开始工作）、推理/工具调用与 `task_complete`（任务完成）事件，兼容 Codex 桌面版、CLI 与 IDE 插件。

### 第三步：手机端安装并投送到背屏（免 Root）

1. 确保小米 17 Pro Max 与 PC 连接在**同一个 Wi-Fi** 下。
2. 安装生成的 `dist/XiaomiRearEyes.apk`（可通过手机浏览器访问 PC 控制台 Wi-Fi 下载安装，或直接复制 APK 安装）。
3. 打开手机端 **「背屏小眼睛」** App：
   * App 会通过 **UDP 局域网自动发现** 自动找到电脑并连上 WebSocket（若路由器隔离 UDP 广播，也可手动填入 PC 控制台显示的局域网 IP）。
4. **免 Root 投送到背屏（任选其一，全程无需连电脑数据线）**：
   * **方式 A（推荐，App 内置 Shizuku 无线直投）**：
     1. 手机安装 [Shizuku](https://shizuku.rikka.app/)，在手机「开发者选项 → 无线调试」中直接无线激活 Shizuku（无需电脑）。
     2. 打开「背屏小眼睛」点击「授权 Shizuku」，随后点击 **「投送到背屏 (Display 1)」**，即可一键无线投到背屏！
     3. 还可以在小米下拉控制中心添加 **「背屏小眼睛」** 快捷磁贴，随时一键开启。
   * **方式 B（配合 MiRearScreenSwitcher 等背屏切换器）**：
     * 点击 App 内的 **「全屏打开小眼睛」**，再下拉控制中心点击 MRSS 的“切换至背屏”磁贴即可。
5. **退出背屏界面**：在背屏小眼睛画面上**快速连点三下**即可退出。

---

## 注意事项

* **HyperOS 3 锁屏策略**：较新版本澎湃 OS 3 在锁屏状态下会拦截第三方应用直接拉起背屏，请在手机**已解锁状态**下投送至背屏；进入 `RearEyesActivity` 后会自动保持背屏常亮（`FLAG_KEEP_SCREEN_ON`）。
* **Windows 防火墙**：首次运行 PC 端监控服务时，若 Windows 防火墙弹窗，请勾选允许「专用网络」访问，以便同 Wi-Fi 下的手机连接端口 `18765`（TCP）和 `18766`（UDP）。
