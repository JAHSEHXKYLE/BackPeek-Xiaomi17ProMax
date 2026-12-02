package com.xiaomieyes.rear

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Tactile X-axis linear motor (LRA) haptic engine tuned for Xiaomi 17 Pro Max (HyperOS 3 / Android 16).
 *
 * Key HyperOS 3 reliability fixes:
 * 1) Uses VibrationAttributes.USAGE_ALARM (via VibratorManager.vibrate(CombinedVibration, attrs))
 *    instead of USAGE_NOTIFICATION, because HyperOS silently drops USAGE_NOTIFICATION whenever
 *    Silent Mode, DND, notification-vibration-off, or the 15s notification anti-spam throttle is active.
 * 2) Uses crisp full-amplitude LRA transient waveforms instead of fragile PRIMITIVE_QUICK_RISE
 *    compositions that some Xiaomi RichTap HAL builds silently ignore or scale down to zero.
 */
object HapticFeedbackHelper {

    data class HapticResult(
        val triggered: Boolean,
        val detail: String,
    )

    private fun getVibratorManager(context: Context): VibratorManager? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }

    private fun getVibrator(context: Context): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getVibratorManager(context)
                val def = vm?.defaultVibrator
                if (def != null && def.hasVibrator()) return def
            }
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } catch (_: Exception) {
            null
        }
    }

    /** Crisp 3-beat celebratory X-axis LRA rhythm when an AI task completes (da - da - DUM!). */
    fun vibrateTaskCompleted(context: Context, force: Boolean = false): HapticResult {
        if (!force && !RearSettings.isHapticsEnabled(context)) {
            return HapticResult(false, "线性马达振动开关未开启")
        }
        val vibrator = getVibrator(context)
        if (vibrator == null || !vibrator.hasVibrator()) {
            return HapticResult(false, "未检测到可用的振动马达硬件")
        }

        val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && vibrator.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(
                longArrayOf(0, 42, 72, 62, 78, 108),
                intArrayOf(0, 220, 0, 255, 0, 255),
                -1,
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            VibrationEffect.createWaveform(longArrayOf(0, 48, 72, 68, 78, 115), -1)
        } else {
            null
        }

        return playEffect(context, vibrator, effect, "任务完成三连线性振感")
    }

    /** Distinct crisp 2-knock X-axis LRA alert when an agent requires human confirmation/reply. */
    fun vibrateNeedsAction(context: Context, force: Boolean = false): HapticResult {
        if (!force && !RearSettings.isHapticsEnabled(context)) {
            return HapticResult(false, "线性马达振动开关未开启")
        }
        val vibrator = getVibrator(context)
        if (vibrator == null || !vibrator.hasVibrator()) {
            return HapticResult(false, "未检测到可用的振动马达硬件")
        }

        val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && vibrator.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(
                longArrayOf(0, 58, 115, 68),
                intArrayOf(0, 240, 0, 255),
                -1,
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            VibrationEffect.createWaveform(longArrayOf(0, 62, 115, 72), -1)
        } else {
            null
        }

        return playEffect(context, vibrator, effect, "人工操作双连敲击振感")
    }

    private fun playEffect(
        context: Context,
        vibrator: Vibrator,
        effect: VibrationEffect?,
        label: String,
    ): HapticResult {
        if (effect == null) {
            return HapticResult(false, "当前系统不支持 VibrationEffect")
        }
        var lastError: String? = null

        // Primary path (Android 12+ / HyperOS 3): VibratorManager + CombinedVibration + USAGE_ALARM
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getVibratorManager(context)
            if (vm != null && vm.vibratorIds.isNotEmpty()) {
                try {
                    vm.cancel()
                    val attrs = VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_ALARM)
                        .build()
                    vm.vibrate(CombinedVibration.createParallel(effect), attrs)
                    return HapticResult(true, "已触发$label")
                } catch (e: Exception) {
                    lastError = e.message ?: e.javaClass.simpleName
                }
            }
        }

        // Secondary path (Android 13+): direct Vibrator + USAGE_ALARM
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                vibrator.cancel()
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_ALARM)
                    .build()
                vibrator.vibrate(effect, attrs)
                return HapticResult(true, "已触发$label")
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
            }
        }

        // Legacy fallback (Android 10-12 or OEM Vibrator quirk): AudioAttributes.USAGE_ALARM
        return try {
            vibrator.cancel()
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, audioAttrs)
            HapticResult(true, "已触发$label")
        } catch (e: Exception) {
            val err = e.message ?: e.javaClass.simpleName
            HapticResult(false, "触发振动失败：${lastError ?: err}")
        }
    }
}
