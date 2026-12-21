package com.example.lasertag

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface

/**
 * Gyro aiming: phone ghumao to crosshair offset move kare.
 * onAimDelta(dx, dy) raw pixels me deta hai.
 * displayRotation: Surface.ROTATION_0/90/180/270 (screen orientation), taaki landscape me
 * dono directions sahi rahein.
 */
class GyroAim(context: Context) : SensorEventListener {

    var enabled = false
        private set

    /** Pixels per radian. 500-1000 achha range hai. */
    var sensitivity = 700f

    /** 0 = no smoothing, 0.9 = bahut smooth. */
    var smoothing = 0.35f

    var displayRotation = Surface.ROTATION_90

    var onAimDelta: ((dx: Float, dy: Float) -> Unit)? = null

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private var lastTs = 0L
    private var fx = 0f
    private var fy = 0f

    val isAvailable get() = gyro != null

    fun start(): Boolean {
        if (enabled) return true
        if (gyro == null) return false
        lastTs = 0L
        fx = 0f; fy = 0f
        sm.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME)
        enabled = true
        return true
    }

    fun stop() {
        if (!enabled) return
        sm.unregisterListener(this)
        enabled = false
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (lastTs == 0L) { lastTs = e.timestamp; return }
        val dt = (e.timestamp - lastTs) / 1_000_000_000f
        lastTs = e.timestamp

        // Device axes (natural portrait): v0 = x (right), v1 = y (up), rad/s
        var v0 = e.values[0]
        var v1 = e.values[1]
        if (kotlin.math.abs(v0) < 0.01f) v0 = 0f   // deadzone: sensor noise
        if (kotlin.math.abs(v1) < 0.01f) v1 = 0f

        // Phone right turn -> crosshair right, phone upar -> crosshair upar (screen y neeche badhta hai)
        val rawDx: Float
        val rawDy: Float
        when (displayRotation) {
            Surface.ROTATION_0 -> { rawDx = -v1; rawDy = -v0 }
            Surface.ROTATION_90 -> { rawDx = -v0; rawDy = v1 }
            Surface.ROTATION_180 -> { rawDx = v1; rawDy = v0 }
            else -> { rawDx = v0; rawDy = -v1 } // ROTATION_270
        }

        fx = fx * smoothing + rawDx * dt * sensitivity * (1f - smoothing)
        fy = fy * smoothing + rawDy * dt * sensitivity * (1f - smoothing)

        onAimDelta?.invoke(fx, fy)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
