package com.example.lasertag

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.random.Random

/**
 * Realistic gunshot system: fire rate, ammo, reload, recoil, spread, haptics, sound.
 * UI sirf callbacks sunta hai (flash dikhana, ammo text update, hit-test).
 */
class GunController(
    context: Context,
    private val config: Config = Config(),
    soundResId: Int? = null // R.raw.shot (optional). null = no sound
) {
    data class Config(
        val fireRateRpm: Int = 600,        // rounds per minute
        val magSize: Int = 30,
        val reloadMs: Long = 1800,
        val fullAuto: Boolean = true,
        val baseSpreadPx: Float = 6f,      // standing spread
        val spreadPerShotPx: Float = 4f,   // spread badhta hai lagatar firing me
        val maxSpreadPx: Float = 60f,
        val spreadRecoverPerSec: Float = 80f,
        val recoilUpPx: Float = 14f,       // har shot par crosshair upar
        val recoilSidePx: Float = 4f,      // random left/right
        val recoilRecoverPerSec: Float = 120f
    )

    /** dx, dy = final aim offset (pixels) jahan bullet gayi, crosshair centre se. */
    var onShot: ((dx: Float, dy: Float) -> Unit)? = null
    var onAmmoChanged: ((ammo: Int, mag: Int) -> Unit)? = null
    var onReloadStart: (() -> Unit)? = null
    var onReloadEnd: (() -> Unit)? = null
    var onEmpty: (() -> Unit)? = null

    /** Recoil ki wajah se crosshair kitna hila hai (UI me crosshair isse shift karo). */
    var recoilX = 0f; private set
    var recoilY = 0f; private set
    var currentSpread = config.baseSpreadPx; private set

    var ammo = config.magSize; private set
    val magSize: Int get() = config.magSize
    var isReloading = false; private set

    private val handler = Handler(Looper.getMainLooper())
    private val shotIntervalMs = 60_000L / config.fireRateRpm
    private var triggerHeld = false
    private var lastShotAt = 0L
    private var lastTick = System.nanoTime()

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION") context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private var soundPool: SoundPool? = null
    private var soundId = 0

    init {
        if (soundResId != null) {
            soundPool = SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                ).build()
            soundId = soundPool!!.load(context, soundResId, 1)
        }
    }

    private val fireLoop = object : Runnable {
        override fun run() {
            if (!triggerHeld) return
            fireOnce()
            if (config.fullAuto && triggerHeld && !isReloading) {
                handler.postDelayed(this, shotIntervalMs)
            }
        }
    }

    fun pressTrigger() {
        triggerHeld = true
        handler.removeCallbacks(fireLoop)
        handler.post(fireLoop)
    }

    fun releaseTrigger() {
        triggerHeld = false
        handler.removeCallbacks(fireLoop)
    }

    fun reload() {
        if (isReloading || ammo == config.magSize) return
        isReloading = true
        releaseTrigger()
        onReloadStart?.invoke()
        handler.postDelayed({
            ammo = config.magSize
            isReloading = false
            onAmmoChanged?.invoke(ammo, config.magSize)
            onReloadEnd?.invoke()
        }, config.reloadMs)
    }

    /** Respawn / nayi game par magazine turant full. */
    fun refill() {
        ammo = config.magSize
        isReloading = false
        recoilX = 0f; recoilY = 0f
        currentSpread = config.baseSpreadPx
        onAmmoChanged?.invoke(ammo, config.magSize)
    }

    /** Har frame (ya ~60Hz) call karo, recoil/spread wapas normal karne ke liye. */
    fun update() {
        val now = System.nanoTime()
        val dt = ((now - lastTick) / 1_000_000_000f).coerceAtMost(0.1f)
        lastTick = now

        currentSpread = (currentSpread - config.spreadRecoverPerSec * dt)
            .coerceAtLeast(config.baseSpreadPx)

        val rec = config.recoilRecoverPerSec * dt
        recoilY = approachZero(recoilY, rec)
        recoilX = approachZero(recoilX, rec)
    }

    private fun fireOnce() {
        val now = System.currentTimeMillis()
        if (isReloading || now - lastShotAt < shotIntervalMs - 5) return
        if (ammo <= 0) {
            onEmpty?.invoke()
            releaseTrigger()
            reload() // auto reload
            return
        }
        lastShotAt = now
        ammo--

        // spread: random point circle ke andar
        val angle = Random.nextFloat() * (2f * Math.PI.toFloat())
        val radius = Random.nextFloat() * currentSpread
        val dx = recoilX + kotlin.math.cos(angle) * radius
        val dy = recoilY + kotlin.math.sin(angle) * radius

        // recoil: crosshair upar + thoda side
        recoilY -= config.recoilUpPx
        recoilX += (Random.nextFloat() * 2f - 1f) * config.recoilSidePx
        currentSpread = (currentSpread + config.spreadPerShotPx).coerceAtMost(config.maxSpreadPx)

        playFeedback()
        onShot?.invoke(dx, dy)
        onAmmoChanged?.invoke(ammo, config.magSize)
    }

    private fun playFeedback() {
        soundPool?.play(soundId, 1f, 1f, 1, 0, 0.97f + Random.nextFloat() * 0.06f) // halka pitch variation
        vibrator?.let {
            if (Build.VERSION.SDK_INT >= 26) {
                it.vibrate(VibrationEffect.createOneShot(25, 200))
            } else {
                @Suppress("DEPRECATION") it.vibrate(25)
            }
        }
    }

    private fun approachZero(v: Float, step: Float): Float = when {
        v > step -> v - step
        v < -step -> v + step
        else -> 0f
    }

    fun release() {
        releaseTrigger()
        handler.removeCallbacksAndMessages(null)
        soundPool?.release()
        soundPool = null
    }
}
