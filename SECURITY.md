# Security Policy / 安全策略

## Architecture & Privacy Guarantees / 架构与隐私保障

1. **100% Local LAN Only / 100% 纯局域网本地运行**
   - All PC ↔ Phone communication runs exclusively over your private Wi-Fi LAN (`TCP 18765` WebSocket/HTTP, `UDP 18766` auto-discovery). Zero external cloud servers, zero telemetry, and zero third-party analytics.
   - 所有电脑与手机通信仅在您的本地局域网内完成，无任何云端中转、数据上报或第三方遥测。

2. **Strict Localhost Control Boundary / 严格的本机控制边界**
   - Sensitive PC management & hook endpoints (`/api/event`, `/api/interaction`, `/api/pending-approval`, `/api/install-hooks`, `/api/override`, `/api/config`, `/api/clear-sessions`, `/api/debug/windows`, and `/ws?role=dashboard`) strictly reject non-loopback (`127.0.0.1` / `::1`) clients with `HTTP 403 Forbidden`.
   - 敏感的本机管理与钩子接口仅允许本机回环地址访问，局域网内其他主机无法读取桌面窗口列表、修改本地钩子或伪造智能体状态。

3. **Optional Shared-Wi-Fi Token Protection / 公共 Wi-Fi 可选令牌鉴权**
   - On untrusted or shared office networks, set `REAR_EYES_TOKEN=<your-secret>` before starting `pc/server.py`. All non-localhost phone API/WebSocket connections will then require matching `X-Rear-Eyes-Token` or `?token=...`.
   - 在共享或办公 Wi-Fi 环境下，可在启动服务端前设置环境变量 `REAR_EYES_TOKEN` 以开启局域网令牌校验。

4. **Strict Shizuku Least-Privilege Allowlist / Shizuku 最小权限白名单**
   - `ShellUserService` (`IRearShellService.aidl`) exposes **no** arbitrary shell command execution API. All display actions (`launchOnDisplay`, `moveTaskToDisplay`, `isPackageForegroundOnDisplay`) are strictly restricted to this app's own package (`com.xiaomieyes.rear`) and secondary display IDs (`1..16`).
   - `ShellUserService` 不暴露任意命令执行接口，所有副屏调度操作严格限定为本应用包名与合法副屏 ID。

5. **Zero Permission-Bypass Automation / 严禁绕过系统授权拦截**
   - `antigravity_hook.py` is strictly observational (`PreInvocation` / `PostToolUse` / `Stop`) and always outputs `{}`.
   - Elevated OS command approval dialogs (`BypassSandbox`) are surfaced as read-only alerts on the phone and **never** auto-approved remotely.

## Reporting a Vulnerability / 漏洞反馈

If you discover a security issue, please open a private security advisory on GitHub rather than posting exploit details publicly.
如发现安全漏洞，请通过 GitHub Security Advisory 联系维护者。
