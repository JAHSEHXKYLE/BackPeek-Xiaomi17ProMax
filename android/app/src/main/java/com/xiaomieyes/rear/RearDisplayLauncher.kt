package com.xiaomieyes.rear

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

/**
 * Xiaomi 17 Pro / 17 Pro Max no-root rear display controller.
 *
 * Key HyperOS 3 mechanics:
 * 1) RearEyesActivity carries `miui.rear.policy=1` and isolated `singleInstance` + `taskAffinity`
 *    so it never collapses into Display 0's task.
 * 2) Identifies the real rear physical display (976x596 on 17 Pro Max, 904x572 on 17 Pro)
 *    instead of accidentally picking a virtual/cast display.
 * 3) Launches via Shizuku direct shell process (`am start --display <id>`), falling back to
 *    `am display move-stack <taskId> <id>` if HyperOS places it on Display 0, then wakes the rear
 *    display (`input -d <id> keyevent KEYCODE_WAKEUP`) and stops `com.xiaomi.subscreencenter`
 *    from reclaiming the screen on dim.
 * 4) Also attempts native `ActivityOptions.setLaunchDisplayId(rearId)` when Shizuku isn't active.
 */
object RearDisplayLauncher {
    private const val REAR_COMPONENT = "com.xiaomieyes.rear/.RearEyesActivity"
    private const val XIAOMI_REAR_PKG = "com.xiaomi.subscreencenter"
    private val XIAOMI_REAR_LAUNCHERS = listOf(
        "$XIAOMI_REAR_PKG/.SubScreenLauncher",
        "$XIAOMI_REAR_PKG/.subscreenlauncher.SubScreenLauncherActivity",
        "com.xiaomi.mirror/.SubscreenLauncher",
    )

    private val mainHandler = Handler(Looper.getMainLooper())

    private val shizukuNewProcessMethod by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        ).apply { isAccessible = true }
    }

    data class RearDisplayMeta(
        val displayId: Int,
        val width: Int,
        val height: Int,
        val state: Int,
    ) {
        fun stateLabel(): String = when (state) {
            Display.STATE_ON -> "亮屏"
            Display.STATE_OFF -> "熄屏"
            Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND -> "息屏微亮"
            else -> "状态($state)"
        }
    }

    fun isShizukuRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Exception) {
        false
    }

    fun isShizukuReady(): Boolean = try {
        Shizuku.pingBinder() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) {
        false
    }

    @Suppress("DEPRECATION")
    fun findRearDisplay(context: Context): Display? {
        return try {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val others = dm.displays.filter {
                it.displayId != Display.DEFAULT_DISPLAY && (it.flags and Display.FLAG_PRIVATE) == 0
            }
            if (others.isEmpty()) return null

            // Prefer exact Xiaomi 17 Pro Max (976x596) or Xiaomi 17 Pro (904x572) panel
            val exact = others.firstOrNull { d ->
                val m = DisplayMetrics().also { d.getRealMetrics(it) }
                val longSide = maxOf(m.widthPixels, m.heightPixels)
                val shortSide = minOf(m.widthPixels, m.heightPixels)
                (longSide == 976 && shortSide == 596) || (longSide == 904 && shortSide == 572)
            }
            exact ?: others.minByOrNull { it.displayId }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    fun getRearDisplayMeta(context: Context): RearDisplayMeta? {
        val d = findRearDisplay(context) ?: return null
        val m = DisplayMetrics().also { d.getRealMetrics(it) }
        return RearDisplayMeta(d.displayId, m.widthPixels, m.heightPixels, d.state)
    }

    fun launchOnRearScreen(context: Context, onResult: (Boolean, String) -> Unit) {
        val rearId = findRearDisplay(context)?.displayId ?: 1

        if (isShizukuReady()) {
            thread(isDaemon = true, name = "rear-launch-shizuku") {
                // Direct launch onto rear display (supported while unlocked via miui.rear.policy=1)
                val res = runShizukuCmd(
                    "/system/bin/am", "start",
                    "--display", rearId.toString(),
                    "-n", REAR_COMPONENT,
                    "--ez", RearEyesActivity.EXTRA_WANT_REAR, "true",
                )
                if (res.ok) {
                    Thread.sleep(160)
                    wakeRearDisplaySync(rearId)
                    mainHandler.post {
                        onResult(true, "已通过 Shizuku 投送到背屏 (Display $rearId)，请翻转手机查看背屏")
                    }
                } else {
                    // Fallback: launch on main display and move stack onto rear display
                    val fallback = runShizukuCmd(
                        "/system/bin/am", "start",
                        "--display", "0",
                        "-n", REAR_COMPONENT,
                        "--ez", RearEyesActivity.EXTRA_WANT_REAR, "true",
                    )
                    mainHandler.post {
                        if (fallback.ok) {
                            onResult(true, "已尝试经主屏迁移到背屏 (Display $rearId)...")
                        } else {
                            onResult(false, "Shizuku 启动失败：${res.output.ifBlank { fallback.output }}")
                        }
                    }
                }
            }
            return
        }

        // No Shizuku: attempt native multi-display launch leveraging miui.rear.policy=1
        try {
            val intent = Intent(context, RearEyesActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                putExtra(RearEyesActivity.EXTRA_WANT_REAR, true)
                putExtra(RearEyesActivity.EXTRA_ALLOW_MAIN_PREVIEW, false)
            }
            val opts = ActivityOptions.makeBasic().setLaunchDisplayId(rearId)
            context.startActivity(intent, opts.toBundle())
            mainHandler.post {
                onResult(
                    true,
                    "已请求原生投送到背屏 (Display $rearId)。请翻转手机并双击点亮背屏查看；若仍显示在主屏，请安装并无线激活 Shizuku 后点击“授权 Shizuku”。"
                )
            }
        } catch (e: Exception) {
            mainHandler.post {
                onResult(
                    false,
                    "澎湃 OS 拦截了无权限直投（${e.javaClass.simpleName}）：请安装 Shizuku 并通过手机“无线调试”激活（完全免 Root、免数据线），授权后即可一键点亮背屏。"
                )
            }
        }
    }

    /** Called by RearEyesActivity when it landed on Display 0 while wanting Display 1. */
    fun moveTaskToRearAsync(context: Context, taskId: Int, onDone: (Boolean) -> Unit) {
        if (!isShizukuReady()) {
            mainHandler.post { onDone(false) }
            return
        }
        val rearId = findRearDisplay(context)?.displayId ?: 1
        thread(isDaemon = true, name = "rear-move-task") {
            val res = runShizukuCmd("/system/bin/am", "display", "move-stack", taskId.toString(), rearId.toString())
            if (res.ok) {
                Thread.sleep(160)
                wakeRearDisplaySync(rearId)
            }
            mainHandler.post { onDone(res.ok) }
        }
    }

    /** Called once RearEyesActivity is confirmed visible on the rear display. */
    fun onShownOnRearAsync(displayId: Int) {
        if (!isShizukuReady()) return
        thread(isDaemon = true, name = "rear-on-shown") {
            wakeRearDisplaySync(displayId)
            // Prevent Xiaomi's SubScreenLauncher underneath from closing our eyes when rear dims
            val stacks = runShizukuCmd("/system/bin/am", "stack", "list")
            if (stacks.ok && stacks.output.contains(XIAOMI_REAR_PKG)) {
                runShizukuCmd("/system/bin/am", "force-stop", XIAOMI_REAR_PKG)
                Thread.sleep(180)
                wakeRearDisplaySync(displayId)
            }
        }
    }

    fun wakeRearDisplayAsync(context: Context, onResult: ((Boolean, String) -> Unit)? = null) {
        val rearId = findRearDisplay(context)?.displayId ?: 1
        if (!isShizukuReady()) {
            mainHandler.post {
                onResult?.invoke(false, "点亮背屏需要 Shizuku 权限（或直接双击背屏手动点亮）")
            }
            return
        }
        thread(isDaemon = true, name = "rear-wake") {
            val ok = wakeRearDisplaySync(rearId)
            mainHandler.post {
                onResult?.invoke(ok, if (ok) "已发送点亮背屏信号 (Display $rearId)" else "点亮背屏失败")
            }
        }
    }

    fun restoreXiaomiRearAsync(context: Context, onResult: ((Boolean, String) -> Unit)? = null) {
        RearEyesActivity.finishIfRunning()
        val rearId = findRearDisplay(context)?.displayId ?: 1
        if (!isShizukuReady()) {
            mainHandler.post { onResult?.invoke(true, "已关闭背屏小眼睛") }
            return
        }
        thread(isDaemon = true, name = "rear-restore") {
            var restored = false
            for (launcher in XIAOMI_REAR_LAUNCHERS) {
                val r = runShizukuCmd("/system/bin/am", "start", "--display", rearId.toString(), "-n", launcher)
                if (r.ok) {
                    restored = true
                    break
                }
            }
            mainHandler.post {
                onResult?.invoke(restored, if (restored) "已恢复小米原厂背屏" else "已关闭背屏小眼睛")
            }
        }
    }

    private fun wakeRearDisplaySync(displayId: Int): Boolean {
        val r = runShizukuCmd("/system/bin/input", "-d", displayId.toString(), "keyevent", "KEYCODE_WAKEUP")
        return r.ok
    }

    data class CmdResult(val ok: Boolean, val output: String)

    private fun runShizukuCmd(vararg args: String): CmdResult {
        if (!isShizukuReady()) return CmdResult(false, "Shizuku 未就绪")
        return try {
            val proc = shizukuNewProcessMethod.invoke(null, arrayOf(*args), null, null) as Process
            val outBytes = ByteArrayOutputStream()
            val errBytes = ByteArrayOutputStream()
            val tOut = thread(isDaemon = true) {
                try { proc.inputStream.copyTo(outBytes) } catch (_: Exception) {}
            }
            val tErr = thread(isDaemon = true) {
                try { proc.errorStream.copyTo(errBytes) } catch (_: Exception) {}
            }
            var code = -1
            val waiter = thread(isDaemon = true) {
                try { code = proc.waitFor() } catch (_: Exception) {}
            }
            waiter.join(5000)
            if (waiter.isAlive) {
                try { proc.destroy() } catch (_: Exception) {}
                return CmdResult(false, "命令执行超时")
            }
            tOut.join(400)
            tErr.join(400)
            val combined = (outBytes.toString("UTF-8") + "\n" + errBytes.toString("UTF-8")).trim()
            val hasErr = combined.lines().any {
                it.startsWith("Error", ignoreCase = true) ||
                    it.contains("SecurityException", ignoreCase = true) ||
                    it.contains("Permission Denial", ignoreCase = true)
            }
            CmdResult(code == 0 && !hasErr, combined)
        } catch (e: Exception) {
            CmdResult(false, e.cause?.message ?: e.message ?: "exec error")
        }
    }
}
