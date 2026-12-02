package com.xiaomieyes.rear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import androidx.core.app.NotificationCompat
import rikka.shizuku.Shizuku

/**
 * Persistent foreground guard service enabling:
 * 1) Independent Rear-Only Always-On (Display 1 stays lit & animated while main Display 0 sleeps/locks).
 * 2) Rear Proximity Cover Auto-Sleep (covering the rear screen/camera zone sleeps Display 1 to save power
 *    and protect OLED, uncovering wakes Display 1 right back up).
 * 3) Lockscreen Wi-Fi/CPU keepalive so Antigravity & Codex LAN WebSocket updates never stall during Doze.
 */
class RearKeepAliveService : Service() {

    companion object {
        const val ACTION_START = "com.xiaomieyes.rear.KEEPALIVE_START"
        const val ACTION_REFRESH = "com.xiaomieyes.rear.KEEPALIVE_REFRESH"
        const val ACTION_STOP_AND_RESTORE = "com.xiaomieyes.rear.KEEPALIVE_STOP_RESTORE"
        const val ACTION_STOP_ONLY = "com.xiaomieyes.rear.KEEPALIVE_STOP_ONLY"

        private const val CHANNEL_ID = "rear_eyes_guard"
        private const val NOTIF_ID = 2026
        private const val REAR_COMPONENT = "com.xiaomieyes.rear/.RearEyesActivity"

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        @Volatile
        var isRearWakeLockHeld: Boolean = false
            private set

        @Volatile
        var isBackCurrentlyCovered: Boolean = false
            private set

        fun startOrRefresh(context: Context) {
            val intent = Intent(context, RearKeepAliveService::class.java).apply {
                action = if (isServiceRunning) ACTION_REFRESH else ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopAndRestore(context: Context) {
            if (!isServiceRunning) {
                RearDisplayLauncher.restoreXiaomiRearAsync(context)
                return
            }
            val intent = Intent(context, RearKeepAliveService::class.java).apply {
                action = ACTION_STOP_AND_RESTORE
            }
            context.startService(intent)
        }

        fun stopOnly(context: Context) {
            if (!isServiceRunning) return
            val intent = Intent(context, RearKeepAliveService::class.java).apply {
                action = ACTION_STOP_ONLY
            }
            context.startService(intent)
        }
    }

    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler
    private lateinit var displayManager: DisplayManager
    private lateinit var proximityGuard: BackProximityGuard

    private val wakeLockOwnerToken = Binder()
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var shellService: IRearShellService? = null

    @Volatile
    private var destroyed = false

    private var rearDisplayId = 1
    private var receiverRegistered = false
    private var displayListenerRegistered = false
    private var lastWakeAt = 0L
    private var wakeFailures = 0
    private var nextLockAttemptAt = 0L
    private var lastRelaunchAt = 0L

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(packageName, ShellUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("rear_guard_shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val shellConn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            worker.post {
                if (destroyed) return@post
                shellService = IRearShellService.Stub.asInterface(binder)
                isRearWakeLockHeld = false
                nextLockAttemptAt = 0L
                reconcile()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            worker.post {
                shellService = null
                isRearWakeLockHeld = false
                nextLockAttemptAt = 0L
                if (!destroyed) {
                    worker.postDelayed({ bindShellIfReady() }, 1500L)
                }
            }
        }
    }

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        worker.post {
            if (!destroyed) bindShellIfReady()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (destroyed) return
            // Main display turned off / started dreaming: HyperOS may briefly turn Display 1 off too.
            // Schedule two quick checks so Display 1 wakes right back up while Display 0 stays dark.
            worker.postDelayed(reconcileTask, 80L)
            worker.postDelayed(reconcileTask, 320L)
            worker.postDelayed(reconcileTask, 900L)
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            if (displayId == rearDisplayId) worker.post(reconcileTask)
        }

        override fun onDisplayRemoved(displayId: Int) {}

        override fun onDisplayChanged(displayId: Int) {
            if (displayId == rearDisplayId || displayId == Display.DEFAULT_DISPLAY) {
                worker.postDelayed(reconcileTask, 90L)
            }
        }
    }

    private val reconcileTask = Runnable { reconcile() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        destroyed = false

        workerThread = HandlerThread("rear-keepalive-worker").apply { start() }
        worker = Handler(workerThread.looper)
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        rearDisplayId = RearDisplayLauncher.findRearDisplay(this)?.displayId ?: 1

        proximityGuard = BackProximityGuard(this) { covered ->
            isBackCurrentlyCovered = covered
            worker.post { handleCoverChange(covered) }
        }

        createNotificationChannel()
        promoteForeground(buildStatusSubtitle())

        acquireNetworkKeepAlive()
        LanClient.ensureStarted(this)

        registerReceivers()
        try {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
        } catch (_: Exception) {
        }
        worker.post { bindShellIfReady() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_AND_RESTORE -> {
                worker.post {
                    releaseRearWakeLockSync()
                    RearEyesActivity.finishIfRunning()
                    try {
                        shellService?.restoreXiaomiSubScreen(rearDisplayId)
                    } catch (_: Exception) {
                    }
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_STOP_ONLY -> {
                worker.post {
                    releaseRearWakeLockSync()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
        }

        promoteForeground(buildStatusSubtitle())
        updateProximityMonitoring()
        worker.post {
            bindShellIfReady()
            reconcile()
        }
        return START_STICKY
    }

    private fun updateProximityMonitoring() {
        val coverEnabled = RearSettings.isCoverProtectEnabled(this)
        if (coverEnabled) {
            proximityGuard.start()
        } else {
            proximityGuard.stop()
            if (isBackCurrentlyCovered) {
                isBackCurrentlyCovered = false
                worker.post { handleCoverChange(false) }
            }
        }
    }

    private fun handleCoverChange(covered: Boolean) {
        if (destroyed) return
        val svc = shellService
        val alwaysOn = RearSettings.isAlwaysOnEnabled(this)

        if (covered) {
            // Back screen covered (phone laid face-up on table or in pocket):
            // Strictly affect ONLY Display 1 — NEVER send KEYCODE_SLEEP (which sleeps main Display 0!).
            // 1) Pure-black OLED pause + BRIGHTNESS_OVERRIDE_OFF + clear FLAG_KEEP_SCREEN_ON on Display 1
            // 2) Release Display-1-scoped SCREEN_BRIGHT_WAKE_LOCK so HyperOS natively sleeps Display 1 alone
            RearEyesActivity.setCoverBlackout(true)
            releaseRearWakeLockSync()
            promoteForeground(buildStatusSubtitle())
        } else {
            // Uncovered: restore Display 1 brightness & animation, re-acquire Display 1 wake lock,
            // and wake ONLY Display 1 without disturbing Display 0.
            RearEyesActivity.setCoverBlackout(false)
            if (alwaysOn && svc != null) {
                try {
                    isRearWakeLockHeld = svc.setRearWakeLock(wakeLockOwnerToken, rearDisplayId, true)
                } catch (_: Exception) {
                }
                try {
                    svc.wakeDisplay(rearDisplayId)
                    lastWakeAt = SystemClock.elapsedRealtime()
                } catch (_: Exception) {
                }
            }
            promoteForeground(buildStatusSubtitle())
            worker.postDelayed(reconcileTask, 250L)
        }
    }

    private fun reconcile() {
        worker.removeCallbacks(reconcileTask)
        if (destroyed) return

        val alwaysOn = RearSettings.isAlwaysOnEnabled(this)
        val coverProtect = RearSettings.isCoverProtectEnabled(this)
        if (!alwaysOn && !coverProtect) {
            releaseRearWakeLockSync()
            stopSelf()
            return
        }

        rearDisplayId = RearDisplayLauncher.findRearDisplay(this)?.displayId ?: rearDisplayId
        val svc = shellService
        val covered = coverProtect && isBackCurrentlyCovered

        if (covered || !alwaysOn) {
            if (covered) {
                RearEyesActivity.setCoverBlackout(true)
            }
            if (isRearWakeLockHeld) releaseRearWakeLockSync()
            promoteForeground(buildStatusSubtitle())
            worker.postDelayed(reconcileTask, 12_000L)
            return
        }

        // Always-On active & back is NOT covered
        RearEyesActivity.setCoverBlackout(false)

        val now = SystemClock.elapsedRealtime()
        if (svc == null) {
            bindShellIfReady()
            promoteForeground(buildStatusSubtitle())
            worker.postDelayed(reconcileTask, 5_000L)
            return
        }

        // 1) Ensure Display-1-only SCREEN_BRIGHT_WAKE_LOCK is held
        if (!isRearWakeLockHeld && now >= nextLockAttemptAt) {
            val acquired = try {
                svc.setRearWakeLock(wakeLockOwnerToken, rearDisplayId, true)
            } catch (_: Exception) {
                false
            }
            isRearWakeLockHeld = acquired
            nextLockAttemptAt = now + if (acquired) 0L else 12_000L
            if (acquired) {
                try {
                    svc.wakeDisplay(rearDisplayId)
                    lastWakeAt = now
                } catch (_: Exception) {
                }
            }
        }

        // 2) Ensure RearEyesActivity hasn't been closed by HyperOS on lock
        if (!RearEyesActivity.isRunningOnRear && now - lastRelaunchAt > 4_000L) {
            val alreadyForeground = try {
                svc.isPackageForegroundOnDisplay(rearDisplayId, packageName)
            } catch (_: Exception) {
                false
            }
            if (!alreadyForeground) {
                lastRelaunchAt = now
                try {
                    val launched = svc.launchOnDisplay(rearDisplayId, REAR_COMPONENT)
                    if (!launched) {
                        // Locked fallback: start on Display 0 and RearEyesActivity auto moves stack to Display 1
                        svc.launchOnDisplay(0, REAR_COMPONENT)
                    }
                    svc.stopXiaomiSubScreenIfUnder()
                } catch (_: Exception) {
                }
            }
        }

        // 3) Check if Display 1 fell asleep and wake ONLY Display 1
        val interactive = try {
            svc.isDisplayInteractive(rearDisplayId)
        } catch (_: Exception) {
            -1
        }
        val rearDisplay = displayManager.getDisplay(rearDisplayId)
        val rearAsleep = interactive == 0 ||
            (interactive < 0 && rearDisplay != null && rearDisplay.state != Display.STATE_ON)

        if (rearAsleep && now - lastWakeAt >= (800L shl wakeFailures.coerceAtMost(4))) {
            val ok = try {
                svc.wakeDisplay(rearDisplayId)
            } catch (_: Exception) {
                false
            }
            lastWakeAt = SystemClock.elapsedRealtime()
            wakeFailures = if (ok) 0 else (wakeFailures + 1).coerceAtMost(4)
        } else if (!rearAsleep) {
            wakeFailures = 0
        }

        promoteForeground(buildStatusSubtitle())
        worker.postDelayed(reconcileTask, if (rearAsleep) 1500L else 12_000L)
    }

    private fun bindShellIfReady() {
        if (destroyed || shellService != null) return
        if (!RearDisplayLauncher.isShizukuReady()) return
        try {
            Shizuku.bindUserService(userServiceArgs, shellConn)
        } catch (_: Exception) {
        }
    }

    private fun releaseRearWakeLockSync() {
        val svc = shellService
        if (svc != null && isRearWakeLockHeld) {
            try {
                svc.setRearWakeLock(wakeLockOwnerToken, rearDisplayId, false)
            } catch (_: Exception) {
            }
        }
        isRearWakeLockHeld = false
    }

    private fun acquireNetworkKeepAlive() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RearEyes::LanKeepAlive").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "RearEyes::WifiKeepAlive").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseNetworkKeepAlive() {
        try {
            if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        cpuWakeLock = null
        wifiLock = null
    }

    private fun registerReceivers() {
        if (!displayListenerRegistered) {
            displayManager.registerDisplayListener(displayListener, worker)
            displayListenerRegistered = true
        }
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_DREAMING_STARTED)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, filter, null, worker, RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenReceiver, filter, null, worker)
            }
            receiverRegistered = true
        }
    }

    private fun unregisterReceivers() {
        if (displayListenerRegistered) {
            try { displayManager.unregisterDisplayListener(displayListener) } catch (_: Exception) {}
            displayListenerRegistered = false
        }
        if (receiverRegistered) {
            try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "背屏小眼睛常亮守护",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "保持小米背屏在主屏熄屏后独立常亮与局域网实时联动"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildStatusSubtitle(): String {
        val alwaysOn = RearSettings.isAlwaysOnEnabled(this)
        val cover = RearSettings.isCoverProtectEnabled(this)
        return when {
            cover && isBackCurrentlyCovered -> "检测到背面被遮挡 · 背屏已暂停熄屏省电"
            alwaysOn && isRearWakeLockHeld -> "独立常亮锁已生效（主屏可熄屏）" + if (cover) " · 遮挡护屏中" else ""
            alwaysOn && !RearDisplayLauncher.isShizukuReady() -> "等待 Shizuku 授权以启用独立常亮锁"
            alwaysOn -> "正在绑定背屏独立电源守护..."
            cover -> "背面遮挡自动熄屏保护运行中"
            else -> "背屏守护服务运行中"
        }
    }

    private fun promoteForeground(subtitle: String) {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, RearKeepAliveService::class.java).apply { action = ACTION_STOP_AND_RESTORE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("背屏小眼睛守护中")
            .setContentText(subtitle)
            .setSmallIcon(R.drawable.ic_tile_eyes)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, "关闭并恢复原背屏", stopIntent)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            try {
                getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notif)
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        destroyed = true
        isServiceRunning = false
        isBackCurrentlyCovered = false
        proximityGuard.stop()
        unregisterReceivers()
        worker.removeCallbacksAndMessages(null)
        try {
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
        } catch (_: Exception) {
        }
        releaseRearWakeLockSync()
        try {
            Shizuku.unbindUserService(userServiceArgs, shellConn, true)
        } catch (_: Exception) {
        }
        shellService = null
        releaseNetworkKeepAlive()
        workerThread.quitSafely()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
