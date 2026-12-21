package com.example.lasertag

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface

/**
 * Gyroscope se crosshair hilata hai. Phone ghumao -> onAimDelta(dx, dy) (view px).
 */
class GyroAim(context: Context) : SensorEventListener {

    /** Crosshair ko kitna hilana hai (px). */
    var onAimDelta: ((Float, Float) -> Unit)? = null

    /** MainActivity har frame set karti hai (Surface.ROTATION_*). */
    var displayRotation: Int = Surface.ROTATION_0

    /** Pixels per radian. Zyada = tez crosshair. */
    var sensitivity: Float = 700f

    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyro: Sensor? = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private var running = false
    private var lastTs = 0L

    /** Sensor chalu karo. Gyroscope na ho to false. */
    fun start(): Boolean {
        val s = gyro ?: return false
        if (running) return true
        lastTs = 0L
        running = sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        return running
    }

    fun stop() {
        if (!running) return
        sm.unregisterListener(this)
        running = false
        lastTs = 0L
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (lastTs == 0L) {
            lastTs = e.timestamp
            return
        }
        val dt = ((e.timestamp - lastTs) * 1e-9f).coerceIn(0f, 0.1f)
        lastTs = e.timestamp

        val wx = e.values[0]
        val wy = e.values[1]

        // device axes ko screen axes me badlo (display rotation ke hisaab se)
        val sx: Float
        val sy: Float
        when (displayRotation) {
            Surface.ROTATION_90 -> { sx = -wy; sy = wx }
            Surface.ROTATION_180 -> { sx = -wx; sy = -wy }
            Surface.ROTATION_270 -> { sx = wy; sy = -wx }
            else -> { sx = wx; sy = wy }
        }

        // left mudo -> crosshair left, upar dekho -> crosshair up
        val dx = -sy * dt * sensitivity
        val dy = sx * dt * sensitivity
        onAimDelta?.invoke(dx, dy)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
