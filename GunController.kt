package com.example.lasertag

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Ek weapon ka logic: ammo, reload, fire-rate, spread aur recoil.
 * MainActivity har frame update() call karti hai.
 */
class GunController(context: Context, private val cfg: Config) {

    data class Config(
        val fireRateRpm: Int,
        val magSize: Int,
        val reloadMs: Long,
        val fullAuto: Boolean,
        val baseSpreadPx: Float,
        val spreadPerShotPx: Float,
        val maxSpreadPx: Float,
        val spreadRecoverPerSec: Float,
        val recoilUpPx: Float,
        val recoilSidePx: Float,
        val recoilRecoverPerSec: Float
    )

    /** Shot nikalne par call hota hai: dx, dy = recoil + spread offset (720p-scale px). */
    var onShot: ((Float, Float) -> Unit)? = null

    var ammo: Int = cfg.magSize
        private set
    val magSize: Int get() = cfg.magSize
    var isReloading: Boolean = false
        private set

    /** Crosshair ka offset (up = negative Y). */
    var recoilX = 0f
        private set
    var recoilY = 0f
        private set
    var currentSpread: Float = cfg.baseSpreadPx
        private set

    private val intervalMs: Long = (60000L / max(1, cfg.fireRateRpm)).coerceAtLeast(1L)
    private var triggerHeld = false
    private var lastShotAt = 0L
    private var reloadEndsAt = 0L
    private var lastUpdate = SystemClock.uptimeMillis()

    @Suppress("DEPRECATION")
    private val vibrator: Vibrator? =
        try { context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator } catch (e: Exception) { null }

    fun pressTrigger() {
        triggerHeld = true
        tryFire()
    }

    fun releaseTrigger() {
        triggerHeld = false
    }

    fun reload() {
        if (isReloading || ammo >= cfg.magSize) return
        isReloading = true
        reloadEndsAt = SystemClock.uptimeMillis() + cfg.reloadMs
    }

    /** Naya game shuru hone par: full mag, recoil/spread reset. */
    fun refill() {
        ammo = cfg.magSize
        isReloading = false
        triggerHeld = false
        recoilX = 0f
        recoilY = 0f
        currentSpread = cfg.baseSpreadPx
    }

    fun release() {
        triggerHeld = false
        onShot = null
    }

    /** ~60 FPS par call karo. */
    fun update() {
        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastUpdate) / 1000f).coerceIn(0f, 0.1f)
        lastUpdate = now

        // reload khatam?
        if (isReloading && now >= reloadEndsAt) {
            isReloading = false
            ammo = cfg.magSize
        }

        // recoil wapas centre
        val rec = cfg.recoilRecoverPerSec * dt
        recoilX = towardZero(recoilX, rec)
        recoilY = towardZero(recoilY, rec)

        // spread wapas base
        currentSpread = max(cfg.baseSpreadPx, currentSpread - cfg.spreadRecoverPerSec * dt)

        // full-auto: trigger dabaye rakhne par lagatar fire
        if (cfg.fullAuto && triggerHeld) tryFire()
    }

    private fun tryFire() {
        val now = SystemClock.uptimeMillis()
        if (isReloading) return
        if (ammo <= 0) {
            reload()
            return
        }
        if (now - lastShotAt < intervalMs) return
        lastShotAt = now
        ammo--

        // spread circle ke andar random point
        val angle = Random.nextFloat() * 2f * PI.toFloat()
        val r = sqrt(Random.nextFloat()) * currentSpread
        val shotDx = recoilX + cos(angle) * r
        val shotDy = recoilY + sin(angle) * r

        // recoil kick (upar + thoda side) aur spread badhao
        recoilY = max(-cfg.recoilUpPx * 6f, recoilY - cfg.recoilUpPx)
        val side = (Random.nextFloat() * 2f - 1f) * cfg.recoilSidePx
        recoilX = (recoilX + side).coerceIn(-cfg.recoilSidePx * 6f, cfg.recoilSidePx * 6f)
        currentSpread = min(cfg.maxSpreadPx, currentSpread + cfg.spreadPerShotPx)

        buzz()
        onShot?.invoke(shotDx, shotDy)

        if (ammo <= 0) reload()
    }

    private fun towardZero(v: Float, step: Float): Float = when {
        v > step -> v - step
        v < -step -> v + step
        else -> 0f
    }

    @Suppress("DEPRECATION")
    private fun buzz() {
        try {
            val v = vibrator ?: return
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(15, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                v.vibrate(15)
            }
        } catch (e: Exception) {
            // vibrate permission na ho to ignore
        }
    }
}
