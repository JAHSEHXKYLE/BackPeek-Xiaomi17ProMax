package com.xiaomieyes.rear

import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's shell-UID UserService (NO ROOT required).
 * Allows launching RearEyesActivity onto Xiaomi 17 Pro Max's secondary rear display (Display 1).
 */
@Keep
class ShellUserService : IRearShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun execCommand(cmd: String?): String {
        if (cmd.isNullOrBlank()) return ""
        return try {
            val proc = ProcessBuilder("sh", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }
            proc.waitFor()
            out.trim()
        } catch (e: Exception) {
            "ERR: ${e.message}"
        }
    }

    override fun detectRearDisplayId(): Int {
        val dump = execCommand("dumpsys display")
        // Look for non-zero LogicalDisplay / DisplayDevice IDs (Xiaomi rear screen is typically Display 1)
        val regex = Regex("""mDisplayId=(\d+)""")
        val foundIds = regex.findAll(dump)
            .mapNotNull { it.groupValues.getOrNull(1)?.toIntOrNull() }
            .filter { it > 0 }
            .distinct()
            .toList()
        return foundIds.firstOrNull() ?: 1
    }

    override fun launchOnDisplay(displayId: Int, component: String?): Boolean {
        if (component.isNullOrBlank()) return false
        // Best-effort wake secondary rear display
        execCommand("input -d $displayId keyevent KEYCODE_WAKEUP")
        val cmd = "am start --display $displayId --activity-clear-top --activity-single-top -n $component"
        val result = execCommand(cmd)
        val failed = result.contains("Error:", ignoreCase = true) ||
            result.contains("Exception", ignoreCase = true) ||
            result.contains("Permission Denial", ignoreCase = true)
        return !failed
    }
}
