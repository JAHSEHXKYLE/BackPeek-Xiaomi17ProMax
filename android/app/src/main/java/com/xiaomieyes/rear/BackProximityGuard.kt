package com.xiaomieyes.rear

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper

/**
 * Watches Xiaomi 17 Pro Max's dedicated rear proximity sensor
 * (e.g. "tcs3760_sec_back Proximity Back Sensor", located right beside the rear screen/camera island).
 *
 * - Completely separate from the front earpiece proximity sensor.
 * - Works without extra permissions, even while the main screen is locked/off.
 * - Debounces covering by 1.2s to ignore brief accidental hand passes; uncovers immediately.
 */
class BackProximityGuard(
    context: Context,
    private val onCoverStateChanged: (covered: Boolean) -> Unit,
) : SensorEventListener {

    companion object {
        private const val COVER_DEBOUNCE_MS = 1200L

        fun findRearProximitySensor(context: Context): Sensor? {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return null
            val all = sm.getSensorList(Sensor.TYPE_ALL)
            // Exact Xiaomi 17 Pro / Pro Max back sensor match first, preferring on-change wake-up sensor
            val exactCandidates = all.filter { s ->
                val n = s.name.lowercase()
                (n.contains("proximity") || s.type == Sensor.TYPE_PROXIMITY) &&
                    (n.contains("back") || n.contains("rear"))
            }
            val exact = exactCandidates.firstOrNull {
                it.reportingMode == Sensor.REPORTING_MODE_ON_CHANGE && it.isWakeUpSensor
            } ?: exactCandidates.firstOrNull {
                it.reportingMode == Sensor.REPORTING_MODE_ON_CHANGE
            } ?: exactCandidates.firstOrNull()
            if (exact != null) return exact

            // Secondary match: TYPE_PROXIMITY with sec/sub naming (never front proximity)
            return all.firstOrNull { s ->
                val n = s.name.lowercase()
                s.type == Sensor.TYPE_PROXIMITY && (n.contains("sec") || n.contains("sub"))
            }
        }
    }

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    val sensor: Sensor? = findRearProximitySensor(context)
    private val handler = Handler(Looper.getMainLooper())

    private var registered = false
    private var rawCovered = false
    private var reportedCovered = false

    private val confirmCoverRunnable = Runnable {
        if (registered && rawCovered && !reportedCovered) {
            reportedCovered = true
            onCoverStateChanged(true)
        }
    }

    fun start(): Boolean {
        if (registered) return true
        val s = sensor ?: return false
        val sm = sensorManager ?: return false
        rawCovered = false
        reportedCovered = false
        registered = sm.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL, handler)
        return registered
    }

    fun stop() {
        handler.removeCallbacks(confirmCoverRunnable)
        if (registered) {
            registered = false
            try {
                sensorManager?.unregisterListener(this)
            } catch (_: Exception) {
            }
        }
        rawCovered = false
        reportedCovered = false
    }

    fun isCoveredNow(): Boolean = reportedCovered

    override fun onSensorChanged(event: SensorEvent) {
        if (!registered || event.values.isEmpty()) return
        val maxRange = event.sensor.maximumRange
        val covered = if (maxRange > 0f) {
            event.values[0] < maxRange * 0.5f
        } else {
            event.values[0] <= 0.01f
        }
        if (covered == rawCovered) return
        rawCovered = covered

        if (covered) {
            handler.removeCallbacks(confirmCoverRunnable)
            handler.postDelayed(confirmCoverRunnable, COVER_DEBOUNCE_MS)
        } else {
            handler.removeCallbacks(confirmCoverRunnable)
            if (reportedCovered) {
                reportedCovered = false
                onCoverStateChanged(false)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
