package com.xiaomieyes.rear

import android.os.Binder
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.os.WorkSource
import android.view.InputEvent
import android.view.KeyEvent
import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Field
import java.lang.reflect.Method
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's shell-UID UserService (NO ROOT required).
 *
 * Provides:
 * 1) Display-1-scoped SCREEN_BRIGHT_WAKE_LOCK via IPowerManager (keeps ONLY rear screen lit
 *    while main front Display 0 sleeps normally).
 * 2) Display-targeted KEYCODE_WAKEUP / KEYCODE_SLEEP via InputManager.injectInputEvent
 *    (wakes or sleeps ONLY Display 1 without disturbing Display 0).
 * 3) Activity launch / move-stack / Xiaomi SubScreenLauncher guard.
 */
@Keep
class ShellUserService : IRearShellService.Stub() {

    companion object {
        private const val OWN_PACKAGE = "com.xiaomieyes.rear"
        private const val OWN_REAR_COMPONENT = "com.xiaomieyes.rear/.RearEyesActivity"
        private const val XIAOMI_REAR_PKG = "com.xiaomi.subscreencenter"
        private val XIAOMI_REAR_LAUNCHERS = listOf(
            "$XIAOMI_REAR_PKG/.SubScreenLauncher",
            "$XIAOMI_REAR_PKG/.subscreenlauncher.SubScreenLauncherActivity",
            "com.xiaomi.mirror/.SubscreenLauncher",
        )
    }

    private var powerManager: Any? = null
    private var acquireWakeLockMethod: Method? = null
    private var releaseWakeLockMethod: Method? = null
    private var isDisplayInteractiveMethod: Method? = null

    private var displayManager: Any? = null
    private var getDisplayInfoMethod: Method? = null
    private var displayGroupIdField: Field? = null

    private var wakeOwner: IBinder? = null
    private var wakeToken: IBinder? = null
    private var wakeDeath: IBinder.DeathRecipient? = null

    init {
        initPowerReflection()
    }

    private fun initPowerReflection() {
        try {
            val sm = Class.forName("android.os.ServiceManager")
            val getService = sm.getMethod("getService", String::class.java)
            val powerBinder = getService.invoke(null, "power") as? IBinder
            val displayBinder = getService.invoke(null, "display") as? IBinder

            if (powerBinder != null) {
                val powerApi = Class.forName("android.os.IPowerManager")
                val powerStub = Class.forName("android.os.IPowerManager\$Stub")
                powerManager = powerStub.getMethod("asInterface", IBinder::class.java).invoke(null, powerBinder)
                val callbackClass = Class.forName("android.os.IWakeLockCallback")
                acquireWakeLockMethod = powerApi.getMethod(
                    "acquireWakeLock",
                    IBinder::class.java,
                    Int::class.javaPrimitiveType,
                    String::class.java,
                    String::class.java,
                    WorkSource::class.java,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    callbackClass,
                )
                releaseWakeLockMethod = powerApi.getMethod(
                    "releaseWakeLock",
                    IBinder::class.java,
                    Int::class.javaPrimitiveType,
                )
                isDisplayInteractiveMethod = try {
                    powerApi.getMethod("isDisplayInteractive", Int::class.javaPrimitiveType)
                } catch (_: NoSuchMethodException) {
                    null
                }
            }

            if (displayBinder != null) {
                val displayApi = Class.forName("android.hardware.display.IDisplayManager")
                val displayStub = Class.forName("android.hardware.display.IDisplayManager\$Stub")
                displayManager = displayStub.getMethod("asInterface", IBinder::class.java).invoke(null, displayBinder)
                getDisplayInfoMethod = displayApi.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
                displayGroupIdField = Class.forName("android.view.DisplayInfo").getField("displayGroupId")
            }
        } catch (_: Exception) {
            // Reflection fallback handled gracefully when methods are null
        }
    }

    private fun hasIndependentRearGroup(displayId: Int): Boolean {
        val dm = displayManager ?: return false
        val getInfo = getDisplayInfoMethod ?: return false
        val groupField = displayGroupIdField ?: return false
        return try {
            val primary = getInfo.invoke(dm, 0) ?: return false
            val rear = getInfo.invoke(dm, displayId) ?: return false
            val pGroup = groupField.getInt(primary)
            val rGroup = groupField.getInt(rear)
            pGroup >= 0 && rGroup >= 0 && pGroup != rGroup
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    override fun setRearWakeLock(owner: IBinder?, displayId: Int, hold: Boolean): Boolean {
        if (owner == null || displayId <= 0) return false
        if (!hold) {
            if (wakeOwner != null && wakeOwner != owner) return false
            return releaseWakeLockLocked()
        }
        if (wakeToken != null && owner == wakeOwner) return true
        if (!releaseWakeLockLocked()) return false

        val pm = powerManager ?: return false
        val acquire = acquireWakeLockMethod ?: return false
        return try {
            if (!hasIndependentRearGroup(displayId)) return false
            val newToken = Binder()
            val death = IBinder.DeathRecipient {
                synchronized(this@ShellUserService) {
                    if (owner == wakeOwner) releaseWakeLockLocked()
                }
            }
            owner.linkToDeath(death, 0)
            try {
                @Suppress("DEPRECATION")
                acquire.invoke(
                    pm,
                    newToken,
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK,
                    "RearEyes::rear-only-screen",
                    "com.android.shell",
                    null,
                    null,
                    displayId,
                    null,
                )
            } catch (e: Exception) {
                try { releaseWakeLockMethod?.invoke(pm, newToken, 0) } catch (_: Exception) {}
                try { owner.unlinkToDeath(death, 0) } catch (_: Exception) {}
                return false
            }
            wakeOwner = owner
            wakeToken = newToken
            wakeDeath = death
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun releaseWakeLockLocked(): Boolean {
        val tok = wakeToken ?: return true
        val pm = powerManager
        return try {
            if (pm != null) releaseWakeLockMethod?.invoke(pm, tok, 0)
            val o = wakeOwner
            val d = wakeDeath
            if (o != null && d != null) {
                try { o.unlinkToDeath(d, 0) } catch (_: Exception) {}
            }
            wakeOwner = null
            wakeToken = null
            wakeDeath = null
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun destroy() {
        synchronized(this) { releaseWakeLockLocked() }
        exitProcess(0)
    }

    private fun isValidRearDisplayId(displayId: Int): Boolean = displayId in 1..16

    private fun runProc(vararg args: String): Pair<Boolean, String> {
        return try {
            val proc = ProcessBuilder(*args)
                .redirectErrorStream(true)
                .start()
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }.trim()
            val code = proc.waitFor()
            val hasErr = out.lines().any {
                it.startsWith("Error", ignoreCase = true) ||
                    it.contains("SecurityException", ignoreCase = true) ||
                    it.contains("Permission Denial", ignoreCase = true)
            }
            (code == 0 && !hasErr) to out
        } catch (e: Exception) {
            false to "ERR: ${e.message}"
        }
    }

    override fun detectRearDisplayId(): Int {
        val (_, dump) = runProc("/system/bin/dumpsys", "display")
        val regex = Regex("""mDisplayId=(\d+)""")
        val foundIds = regex.findAll(dump)
            .mapNotNull { it.groupValues.getOrNull(1)?.toIntOrNull() }
            .filter { it > 0 }
            .distinct()
            .toList()
        return foundIds.firstOrNull() ?: 1
    }

    override fun launchOnDisplay(displayId: Int, component: String?): Boolean {
        if (!isValidRearDisplayId(displayId) || component != OWN_REAR_COMPONENT) return false
        val (ok, _) = runProc(
            "/system/bin/am", "start",
            "--display", displayId.toString(),
            "-n", OWN_REAR_COMPONENT,
            "--ez", "want_rear", "true",
        )
        return ok
    }

    override fun moveTaskToDisplay(taskId: Int, displayId: Int): Boolean {
        if (taskId <= 0 || !isValidRearDisplayId(displayId)) return false
        val (ok, _) = runProc(
            "/system/bin/am", "display", "move-stack",
            taskId.toString(), displayId.toString(),
        )
        return ok
    }

    override fun wakeDisplay(displayId: Int): Boolean {
        if (!isValidRearDisplayId(displayId)) return false
        if (injectDisplayKey(displayId, KeyEvent.KEYCODE_WAKEUP)) return true
        return runProc("/system/bin/input", "-d", displayId.toString(), "keyevent", "KEYCODE_WAKEUP").first
    }

    override fun sleepDisplay(displayId: Int): Boolean {
        // IMPORTANT: Do NOT inject KEYCODE_SLEEP! On Android / HyperOS 3, KEYCODE_SLEEP is
        // intercepted globally by PhoneWindowManager and sleeps the main front screen (Display 0)
        // too. Instead, only release our Display-1-scoped wake lock and let the pure-black
        // BRIGHTNESS_OVERRIDE_OFF window + HyperOS's native subscreen timeout sleep Display 1 alone.
        if (!isValidRearDisplayId(displayId)) return false
        synchronized(this) {
            releaseWakeLockLocked()
        }
        return true
    }

    private fun injectDisplayKey(displayId: Int, keyCode: Int): Boolean {
        return try {
            val managerClass = Class.forName("android.hardware.input.InputManager")
            val manager = managerClass.getMethod("getInstance").invoke(null)
            val inject = managerClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            val setDisplay = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            val now = SystemClock.uptimeMillis()
            val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
            val up = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
            setDisplay.invoke(down, displayId)
            setDisplay.invoke(up, displayId)
            val ok1 = (inject.invoke(manager, down, 2) as? Boolean) == true
            val ok2 = (inject.invoke(manager, up, 2) as? Boolean) == true
            ok1 && ok2
        } catch (_: Exception) {
            false
        }
    }

    override fun isDisplayInteractive(displayId: Int): Int {
        val pm = powerManager ?: return -1
        val query = isDisplayInteractiveMethod ?: return -1
        return try {
            if (query.invoke(pm, displayId) == true) 1 else 0
        } catch (_: Exception) {
            -1
        }
    }

    override fun isPackageForegroundOnDisplay(displayId: Int, packageName: String?): Boolean {
        if (!isValidRearDisplayId(displayId) || packageName != OWN_PACKAGE) return false
        val (ok, out) = runProc("/system/bin/am", "stack", "list")
        if (!ok) return false
        var inDisplay = false
        for (line in out.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("RootTask") || trimmed.startsWith("Stack")) {
                inDisplay = trimmed.contains("displayId=$displayId") || trimmed.contains("displayId=$displayId ")
            } else if (inDisplay && trimmed.startsWith("taskId=")) {
                // First task listed under this display's top visible root task
                if (trimmed.contains(OWN_PACKAGE)) return true
            }
        }
        return false
    }

    override fun stopXiaomiSubScreenIfUnder(): Boolean {
        val (ok, out) = runProc("/system/bin/am", "stack", "list")
        if (ok && out.contains(XIAOMI_REAR_PKG)) {
            return runProc("/system/bin/am", "force-stop", XIAOMI_REAR_PKG).first
        }
        return true
    }

    override fun restoreXiaomiSubScreen(displayId: Int): Boolean {
        if (!isValidRearDisplayId(displayId)) return false
        for (launcher in XIAOMI_REAR_LAUNCHERS) {
            val (ok, _) = runProc("/system/bin/am", "start", "--display", displayId.toString(), "-n", launcher)
            if (ok) return true
        }
        return false
    }
}
