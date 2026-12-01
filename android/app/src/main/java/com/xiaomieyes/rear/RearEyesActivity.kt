package com.xiaomieyes.rear

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.lang.ref.WeakReference

/**
 * Pure pitch-black fullscreen activity rendered on Xiaomi 17 Pro Max rear display (Display 1).
 * Strictly displays ONLY the minimalist cute white eyes — zero text, zero borders, zero clutter.
 * Automatically reads `display.cutout` to avoid the rear camera lenses.
 * Triple-tap anywhere to exit cleanly.
 */
class RearEyesActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_WANT_REAR = "want_rear"
        const val EXTRA_ALLOW_MAIN_PREVIEW = "allow_main_preview"

        @Volatile
        private var currentRef: WeakReference<RearEyesActivity>? = null

        @Volatile
        var isRunningOnRear: Boolean = false
            private set

        fun finishIfRunning() {
            currentRef?.get()?.finish()
        }
    }

    private lateinit var eyesView: RearEyesView
    private var tapCount = 0
    private var lastTapMs = 0L
    private var moveAttempted = false

    private val stateListener: (ConnectionState) -> Unit = { st ->
        eyesView.setMood(st.mood)
        eyesView.setEyeConfig(st.config)
        applyScreenBrightness(st.config.brightness)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentRef = WeakReference(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        eyesView = RearEyesView(this)
        setContentView(eyesView)
        enterImmersiveMode()
        applyRearCutoutSafeArea()

        LanClient.ensureStarted(this)
        handleDisplayPlacement()
    }

    private fun handleDisplayPlacement() {
        val currentDisplayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.displayId ?: Display.DEFAULT_DISPLAY
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay?.displayId ?: Display.DEFAULT_DISPLAY
        }

        if (currentDisplayId != Display.DEFAULT_DISPLAY) {
            isRunningOnRear = true
            RearDisplayLauncher.onShownOnRearAsync(currentDisplayId)
            return
        }

        isRunningOnRear = false
        val wantRear = intent.getBooleanExtra(EXTRA_WANT_REAR, false)
        val allowMainPreview = intent.getBooleanExtra(EXTRA_ALLOW_MAIN_PREVIEW, true)

        if (wantRear && !moveAttempted) {
            moveAttempted = true
            if (RearDisplayLauncher.isShizukuReady()) {
                // HyperOS placed us on Display 0; move our isolated task stack to Display 1
                RearDisplayLauncher.moveTaskToRearAsync(this, taskId) { ok ->
                    if (!ok && !allowMainPreview) {
                        Toast.makeText(
                            applicationContext,
                            "迁移到背屏失败，请保持手机解锁状态并确认 Shizuku 正常运行",
                            Toast.LENGTH_LONG
                        ).show()
                        finish()
                    }
                }
            } else if (!allowMainPreview) {
                Toast.makeText(
                    applicationContext,
                    "澎湃 OS 未允许无权限直投到背屏：请安装 Shizuku（无线调试免 Root 激活）后重试，或点“主屏全屏预览”配合背屏切换器使用",
                    Toast.LENGTH_LONG
                ).show()
                finish()
            }
        }
    }

    private fun applyRearCutoutSafeArea() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val d = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else {
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay
            }
            val cutout = d?.cutout
            if (cutout != null) {
                eyesView.setSafeCutoutInsets(
                    cutout.safeInsetLeft,
                    cutout.safeInsetTop,
                    cutout.safeInsetRight,
                    cutout.safeInsetBottom,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        LanClient.addListener(stateListener)
    }

    override fun onStop() {
        LanClient.removeListener(stateListener)
        super.onStop()
    }

    override fun onDestroy() {
        if (currentRef?.get() === this) {
            currentRef = null
            isRunningOnRear = false
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            enterImmersiveMode()
            applyRearCutoutSafeArea()
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (ev?.action == MotionEvent.ACTION_DOWN) {
            val now = SystemClock.uptimeMillis()
            if (now - lastTapMs <= 420L) {
                tapCount++
            } else {
                tapCount = 1
            }
            lastTapMs = now
            if (tapCount >= 3) {
                tapCount = 0
                if (isRunningOnRear) {
                    RearDisplayLauncher.restoreXiaomiRearAsync(this)
                }
                finish()
                return true
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun enterImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun applyScreenBrightness(brightness: Float) {
        val target = brightness.coerceIn(0.08f, 1.0f)
        val lp = window.attributes
        if (kotlin.math.abs(lp.screenBrightness - target) > 0.02f) {
            lp.screenBrightness = target
            window.attributes = lp
        }
    }
}
