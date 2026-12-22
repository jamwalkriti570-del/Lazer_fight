package com.example.lasertag

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputFilter
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.random.Random
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private const val MAX_HP = 200

// Game modes
private const val MODE_SOLO = 0   // sab vs sab
private const val MODE_TEAM = 1   // Red vs Blue
private const val MODE_DRONE = 2  // single player: drones ko shoot karo

private val TEAM_RED: Int = Color.rgb(255, 45, 85)
private val TEAM_BLUE: Int = Color.rgb(45, 123, 255)

class Weapon(val name: String, val dmg: Int, val cdMs: Long, val auto: Boolean, val margin: Float)

class Peer(
    var name: String,
    var kills: Int = 0,
    var deaths: Int = 0,
    var lastSeen: Long = 0L,
    var inGame: Boolean = false,
    var team: Int = 0,
    var mode: Int = 0,
)

/** Drone mode ka ek virtual drone. x, y = view ka 0..1 hissa, size = view height ka fraction. */
class Drone(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    var hp: Int,
    val maxHp: Int,
    val size: Float,
    val kind: Int,      // 0 normal, 1 fast, 2 tank
    val speed: Float,
) {
    val phase: Float = Random.nextFloat() * 6.28f
    var hitUntil: Long = 0L
    var deadAt: Long = 0L
    var turnAt: Long = 0L
    var nextShotAt: Long = 0L
    var chargeUntil: Long = 0L
    var tvx = vx           // target velocity (inertia ke liye)
    var tvy = vy
    var falling = false
    var hx = x             // ghar: drone yahin hover karta hai
    var hy = y
    var angle = 0f
    var spin = 0f
}

/** Visual physics: sparks, shells (gravity + bounce), tracers, screen shake. Main thread only. */
class Fx {
    private class Bit(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float,
                      val max: Float, val size: Float, val color: Int, val kind: Int, val text: String = "")
    private val bits = ArrayList<Bit>()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var shake = 0f

    fun clear() { bits.clear(); shake = 0f }

    private fun add(b: Bit) { if (bits.size > 250) bits.removeAt(0); bits.add(b) }

    fun sparks(x: Float, y: Float, n: Int, s: Float, color: Int) {
        repeat(n) {
            val a = Random.nextFloat() * 6.283f
            val v = (150f + Random.nextFloat() * 450f) * s
            add(Bit(x, y, cos(a) * v, sin(a) * v, 0.5f, 0.5f, 4f * s, color, 0))
        }
    }

    fun shell(x: Float, y: Float, s: Float) = add(Bit(x, y, (220f + Random.nextFloat() * 160f) * s,
        -(380f + Random.nextFloat() * 180f) * s, 1.4f, 1.4f, 8f * s, Color.rgb(212, 170, 60), 1))

    /** vx, vy yahan tracer ka end point hai */
    fun tracer(x: Float, y: Float, ex: Float, ey: Float, s: Float) =
        add(Bit(x, y, ex, ey, 0.08f, 0.08f, 4f * s, Color.rgb(255, 230, 140), 2))

    fun label(x: Float, y: Float, t: String, s: Float) =
        add(Bit(x, y, 0f, -90f * s, 0.7f, 0.7f, 34f * s, Color.WHITE, 3, t))
    fun smoke(x: Float, y: Float, s: Float) =
        add(Bit(x, y, 0f, -60f * s, 0.6f, 0.6f, 18f * s, Color.LTGRAY, 4))
    fun ring(x: Float, y: Float, s: Float) =
        add(Bit(x, y, 0f, 0f, 0.35f, 0.35f, 260f * s, Color.rgb(255, 200, 120), 5))

    fun update(dt: Float, h: Float) {
        shake *= exp(-dt * 12f)
        val g = 1400f * h / 720f
        val it = bits.iterator()
        while (it.hasNext()) {
            val b = it.next()
            b.life -= dt
            if (b.life <= 0f) { it.remove(); continue }
            if (b.kind == 2 || b.kind == 5) continue
            if (b.kind >= 3) { b.y += b.vy * dt; continue }
            b.vy += g * dt
            b.vx *= exp(-dt * 1.5f)
            b.x += b.vx * dt
            b.y += b.vy * dt
            val floor = h * 0.95f
            if (b.kind == 1 && b.y > floor) { b.y = floor; b.vy = -b.vy * 0.45f; b.vx *= 0.7f }
        }
    }

    fun draw(c: Canvas) {
        for (b in bits) {
            p.color = b.color
            p.alpha = (255 * (b.life / b.max).coerceIn(0f, 1f)).toInt()
            p.strokeWidth = b.size
            when (b.kind) {
                1 -> c.drawRect(b.x - b.size, b.y - b.size / 2f, b.x + b.size, b.y + b.size / 2f, p)
                2 -> c.drawLine(b.x, b.y, b.vx, b.vy, p)
                3 -> { p.textSize = b.size; c.drawText(b.text, b.x, b.y, p) }
                4 -> { p.alpha = (90 * b.life / b.max).toInt().coerceIn(0, 255)
                       c.drawCircle(b.x, b.y, b.size * (2f - b.life / b.max), p) }
                5 -> { p.style = Paint.Style.STROKE
                       p.strokeWidth = 10f * b.life / b.max
                       c.drawCircle(b.x, b.y, b.size * (1f - b.life / b.max), p)
                       p.style = Paint.Style.FILL }
                else -> c.drawLine(b.x, b.y, b.x - b.vx * 0.025f, b.y - b.vy * 0.025f, p)
            }
        }
    }
}

/** Code se bane sounds (koi file nahi). Ek baar bante hain, isliye lag nahi. */
@Suppress("DEPRECATION")
class Sfx {
    private val rate = 22050
    private fun make(sec: Float, f0: Float, f1: Float, noise: Float): android.media.AudioTrack? = try {
        val n = (rate * sec).toInt()
        var phase = 0f
        var low = 0f
        val data = ShortArray(n) { i ->
            val t = i.toFloat() / n
            phase += 6.283185f * (f0 + (f1 - f0) * t) / rate
            low += (Random.nextFloat() * 2f - 1f - low) * 0.25f
            val v = sin(phase) * (1f - noise) + low * noise * 2f
            (v.coerceIn(-1f, 1f) * (1f - t) * (1f - t) * 22000f).toInt().toShort()
        }
        android.media.AudioTrack(android.media.AudioManager.STREAM_MUSIC, rate,
            android.media.AudioFormat.CHANNEL_OUT_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT,
            n * 2, android.media.AudioTrack.MODE_STATIC).also { it.write(data, 0, n) }
    } catch (_: Exception) { null }

    private val all = arrayOf(
        make(0.12f, 1800f, 300f, 0.15f),  // 0 laser shot
        make(0.25f, 600f, 1400f, 0f),     // 1 kill
        make(0.7f, 110f, 40f, 0.7f),      // 2 blast
        make(0.2f, 220f, 90f, 0.4f),      // 3 hurt
    )
    fun play(i: Int) {
        try { all[i]?.let { it.stop(); it.playbackHeadPosition = 0; it.play() } } catch (_: Exception) {}
    }
    fun release() { all.forEach { it?.release() } }
}

/** Draws crosshair, detected-person box, drones, gun, HP bar, scoreboard and hit effects on top of the camera. */
class Overlay(ctx: Context) : View(ctx) {
    val fx = Fx()
    var nade: android.graphics.PointF? = null
    var camX = 0f   // phone kitna ghuma (px)
    var camY = 0f
    var focal = 1f  // px per radian

    /** Drone ki world position -> screen. 360 degree ghumne par wahi drone wapas dikhta hai. */
    fun screenX(d: Drone): Float {
        val period = 6.283185f * focal
        var rel = d.x * width - camX - width / 2f
        rel -= period * Math.round(rel / period)
        return width / 2f + rel
    }
    fun screenY(d: Drone): Float = d.y * height - camY
    var muzzleX = 0f
    var muzzleY0 = 0f
    var box: RectF? = null
    var imgW = 1
    var imgH = 1
    var onTarget = false
    var hitUntil = 0L
    var flashUntil = 0L
    var fireAt = 0L
    var weapon = 0
    var hp = MAX_HP
    var lines: List<String> = emptyList()
    var msg = ""
    var aimX = 0f          // crosshair offset from centre (view px): gyro + recoil
    var aimY = 0f
    var spreadPx = 0f      // current bullet spread radius (view px)
    var ammo = 0
    var mag = 0
    var reloading = false
    var drones: List<Drone> = emptyList()
    var teamColor: Int = 0  // 0 = no team border
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)

    // colors pehle se bana ke rakhe (har frame parseColor nahi) = smooth
    private val cDark = Color.parseColor("#2B2B33")
    private val cMid = Color.parseColor("#55565F")
    private val cMid2 = Color.parseColor("#3C3D45")
    private val cRed = Color.parseColor("#FF2D55")
    private val cRifle = Color.parseColor("#4A4B54")
    private val cGrip = Color.parseColor("#3A3B44")
    private val cBlack = Color.parseColor("#25262C")
    private val cCyan = Color.parseColor("#00E5FF")
    private val cWood = Color.parseColor("#6B4A2B")
    private val cFlash = Color.parseColor("#FFD54F")
    private val cDroneBody = Color.parseColor("#9AA3B5")
    private val cDroneFast = Color.parseColor("#FFC93C")
    private val cDroneTank = Color.parseColor("#B070FF")
    private val cDroneArm = Color.parseColor("#2A2E3A")
    private val cRotor = Color.argb(90, 200, 220, 255)
    private val cBlade = Color.argb(200, 20, 20, 30)
    private val ovalR = RectF()

    // Pre-rendered 3D pistol (2 frames side by side: normal, slide back). No live 3D = no lag.
    private val pistolBmp: Bitmap? = try {
        val bytes = Base64.decode(PISTOL_WEBP_B64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (e: Exception) {
        null
    }
    // Rifle + Shotgun bhi pre-rendered 3D sprites (2 frames: normal, recoil). Live 3D nahi = lag nahi.
    private fun decodeSprite(b64: String): Bitmap? = try {
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (e: Exception) {
        null
    }
    private val rifleBmp: Bitmap? = decodeSprite(RIFLE_WEBP_B64)
    private val shotBmp: Bitmap? = decodeSprite(SHOTGUN_WEBP_B64)
    private var sprFx = 0f   // sprite ke muzzle ki screen position (flash ke liye)
    private var sprFy = 0f
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val srcR = Rect()
    private val dstR = android.graphics.RectF()

    /** View-centre se (offX, offY) pixel offset ko camera-image coordinates me badalta hai. */
    fun toImagePoint(offX: Float, offY: Float): android.graphics.PointF {
        val w = width.toFloat()
        val h = height.toFloat()
        val k = maxOf(w / imgW, h / imgH)
        val dx = (w - imgW * k) / 2f
        val dy = (h - imgH * k) / 2f
        return android.graphics.PointF((w / 2f + offX - dx) / k, (h / 2f + offY - dy) / k)
    }

    private fun part(c: Canvas, cx: Float, by: Float, s: Float, l: Float, t: Float, r: Float, b: Float, col: Int) {
        p.style = Paint.Style.FILL
        p.color = col
        c.drawRoundRect(cx + l * s, by + t * s, cx + r * s, by + b * s, 6f * s, 6f * s, p)
    }

    /** Sprite (2 frames side by side) bottom-anchored draw karta hai. mx/my = muzzle ka hissa (0..1). */
    private fun drawSprite(c: Canvas, bmp: Bitmap, cx: Float, by: Float, s: Float, now: Long, targetW: Float, mx: Float, my: Float) {
        val half = bmp.width / 2
        val frame = if (now - fireAt < 70) 1 else 0
        srcR.set(frame * half, 0, frame * half + half, bmp.height)
        val ws = targetW * s
        val hs = ws * bmp.height / half
        val top = by + hs * 0.04f - hs
        val left = cx - ws * 0.5f
        dstR.set(left, top, left + ws, top + hs)
        c.drawBitmap(bmp, srcR, dstR, bmpPaint)
        sprFx = left + mx * ws
        sprFy = top + my * hs
    }

    private fun drawGun(c: Canvas, w: Float, h: Float, s: Float, now: Long) {
        val rec = (1f - (now - fireAt) / 140f).coerceIn(0f, 1f)
        val cx = w * 0.62f
        val by = h + rec * 28f * s
        var muzzleY = 0f
        var flashX = cx
        var flashY = 0f
        var flashSet = false
        val pb = pistolBmp
        val rb = rifleBmp
        val sb = shotBmp
        when (weapon) {
            0 -> if (pb != null) { // pistol (3D sprite)
                val half = pb.width / 2
                val frame = if (now - fireAt < 70) 1 else 0
                srcR.set(frame * half, 0, frame * half + half, pb.height)
                val hs = 350f * s
                val ws = hs * half / pb.height
                val top = by + hs * 0.06f - hs
                val left = cx - ws * 0.5f
                dstR.set(left, top, left + ws, top + hs)
                c.drawBitmap(pb, srcR, dstR, bmpPaint)
                flashX = left + 0.069f * ws
                flashY = top + 0.132f * hs
                flashSet = true
            } else { // pistol (fallback drawing)
                part(c, cx, by, s, -34f, -130f, 34f, 0f, cDark)
                part(c, cx, by, s, -48f, -240f, 48f, -125f, cMid)
                part(c, cx, by, s, -30f, -262f, 30f, -240f, cMid2)
                part(c, cx, by, s, -48f, -165f, 48f, -155f, cRed)
                part(c, cx, by, s, -5f, -276f, 5f, -262f, cRed)
                muzzleY = -280f
            }
            1 -> if (rb != null) { // rifle (3D sprite)
                drawSprite(c, rb, cx, by, s, now, 660f, 0.1335f, 0.3568f)
                flashX = sprFx
                flashY = sprFy
                flashSet = true
            } else { // rifle (fallback drawing)
                part(c, cx, by, s, -9f, -350f, 9f, -230f, cDark)
                part(c, cx, by, s, -30f, -240f, 30f, -140f, cRifle)
                part(c, cx, by, s, -46f, -150f, 46f, -30f, cGrip)
                part(c, cx, by, s, -20f, -40f, 20f, 0f, cBlack)
                part(c, cx, by, s, -46f, -105f, 46f, -95f, cCyan)
                part(c, cx, by, s, -6f, -366f, 6f, -350f, cRed)
                muzzleY = -370f
            }
            else -> if (sb != null) { // shotgun (3D sprite)
                drawSprite(c, sb, cx, by, s, now, 720f, 0.1376f, 0.7757f)
                flashX = sprFx
                flashY = sprFy
                flashSet = true
            } else { // shotgun (fallback drawing)
                part(c, cx, by, s, -30f, -340f, -6f, -170f, cDark)
                part(c, cx, by, s, 6f, -340f, 30f, -170f, cDark)
                part(c, cx, by, s, -48f, -215f, 48f, -150f, cWood)
                part(c, cx, by, s, -44f, -150f, 44f, 0f, cGrip)
                part(c, cx, by, s, -5f, -356f, 5f, -340f, cRed)
                muzzleY = -360f
            }
        }
        if (now - fireAt < 70) {
            p.style = Paint.Style.FILL
            p.color = cFlash
            val fy = if (flashSet) flashY else by + (muzzleY - 14f) * s
            muzzleX = flashX
            muzzleY0 = fy
            c.drawCircle(flashX, fy, 30f * s, p)
            p.color = Color.WHITE
            c.drawCircle(flashX, fy, 14f * s, p)
        }
    }

    private fun drawDrones(c: Canvas, w: Float, h: Float, now: Long) {
        val s0 = h / 720f
        for (d in drones) {
            val r = d.size * h * 0.5f
            val cx = screenX(d)
            val cy = screenY(d) + sin(now / 260f + d.phase) * r * 0.12f
            if (cx < -r || cx > w + r || cy < -r || cy > h + r) { // screen ke bahar: kinare par red dot
                if (d.deadAt == 0L) {
                    p.style = Paint.Style.FILL
                    p.color = Color.RED
                    c.drawCircle(cx.coerceIn(16f, w - 16f), cy.coerceIn(16f, h - 16f), 26f * s0, p)
                }
                continue
            }

            if (d.deadAt != 0L) { // explosion
                val t = ((now - d.deadAt) / 300f).coerceIn(0f, 1f)
                p.style = Paint.Style.FILL
                p.color = Color.argb((255 * (1f - t)).toInt(), 255, 170, 40)
                c.drawCircle(cx, cy, r * (0.6f + 1.4f * t), p)
                p.color = Color.argb((200 * (1f - t)).toInt(), 255, 255, 200)
                c.drawCircle(cx, cy, r * (0.3f + 0.8f * t), p)
                continue
            }

            val bodyCol: Int = if (now < d.hitUntil) {
                Color.WHITE
            } else {
                when (d.kind) {
                    1 -> cDroneFast
                    2 -> cDroneTank
                    else -> cDroneBody
                }
            }

            c.save()
            c.rotate(d.angle, cx, cy)

            // arms (X shape)
            val ax = r
            val ay = r * 0.5f
            p.style = Paint.Style.STROKE
            p.strokeWidth = max(3f, r * 0.12f)
            p.color = cDroneArm
            c.drawLine(cx - ax, cy - ay, cx + ax, cy + ay, p)
            c.drawLine(cx - ax, cy + ay, cx + ax, cy - ay, p)

            // 4 spinning rotors
            val rr = r * 0.42f
            for (k in 0 until 4) {
                val rx = if (k % 2 == 0) cx - ax else cx + ax
                val ry = if (k < 2) cy - ay else cy + ay
                ovalR.set(rx - rr, ry - rr * 0.35f, rx + rr, ry + rr * 0.35f)
                p.style = Paint.Style.FILL
                p.color = cRotor
                c.drawOval(ovalR, p)
                val a = now / 18f + k * 1.7f
                p.style = Paint.Style.STROKE
                p.strokeWidth = max(2f, r * 0.05f)
                p.color = cBlade
                c.drawLine(rx - cos(a) * rr, ry - sin(a) * rr * 0.35f, rx + cos(a) * rr, ry + sin(a) * rr * 0.35f, p)
            }

            // body + camera eye
            p.style = Paint.Style.FILL
            p.color = bodyCol
            c.drawCircle(cx, cy, r * 0.4f, p)
            p.color = Color.BLACK
            c.drawCircle(cx, cy + r * 0.05f, r * 0.17f, p)
            val charging = d.chargeUntil != 0L
            p.color = if (charging && (now / 90L) % 2L == 0L) Color.WHITE else Color.RED
            c.drawCircle(cx, cy + r * 0.05f, r * 0.08f, p)

            // attack charge ring (band hota hua)
            if (charging) {
                val f = (1f - (d.chargeUntil - now) / 900f).coerceIn(0f, 1f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = 4f
                p.color = Color.RED
                c.drawCircle(cx, cy, r * (1.3f - 0.4f * f), p)
            }

            // HP bar
            val bw = r * 1.6f
            val byy = cy - r * 1.1f
            p.style = Paint.Style.FILL
            p.color = Color.argb(150, 0, 0, 0)
            c.drawRect(cx - bw / 2f - 2f, byy - 2f, cx + bw / 2f + 2f, byy + 7f, p)
            p.color = Color.GREEN
            val frac = d.hp.coerceAtLeast(0).toFloat() / d.maxHp.toFloat()
            c.drawRect(cx - bw / 2f, byy, cx - bw / 2f + bw * frac, byy + 5f, p)
            c.restore()
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val s = h / 720f
        val now = SystemClock.uptimeMillis()

        c.save()
        val k2 = fx.shake * s
        c.translate((Random.nextFloat() - 0.5f) * k2, (Random.nextFloat() - 0.5f) * k2)
        drawDrones(c, w, h, now)
        fx.draw(c)
        nade?.let {
            p.style = Paint.Style.FILL
            p.color = Color.rgb(70, 130, 60)
            c.drawCircle(it.x, it.y, 22f * s, p)
            p.color = Color.RED
            c.drawCircle(it.x, it.y - 8f * s, 6f * s, p)
        }
        c.restore()

        // crosshair
        val cx = w / 2f
        val cy = h / 2f
        p.style = Paint.Style.STROKE
        p.strokeWidth = 4f
        p.color = if (now < hitUntil) Color.YELLOW else if (onTarget) Color.RED else Color.WHITE
        val hx = cx + aimX
        val hy = cy + aimY
        c.drawCircle(hx, hy, maxOf(36f * s, spreadPx), p)
        c.drawLine(hx - 64f * s, hy, hx - 18f * s, hy, p)
        c.drawLine(hx + 18f * s, hy, hx + 64f * s, hy, p)
        c.drawLine(hx, hy - 64f * s, hx, hy - 18f * s, p)
        c.drawLine(hx, hy + 18f * s, hx, hy + 64f * s, p)

        drawGun(c, w, h, s, now)

        if (now < flashUntil) {
            p.style = Paint.Style.FILL
            p.color = Color.argb(110, 255, 0, 0)
            c.drawRect(0f, 0f, w, h, p)
        }

        // team border
        if (teamColor != 0) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 10f
            p.color = teamColor
            c.drawRect(5f, 5f, w - 5f, h - 5f, p)
        }

        // HP bar (top center)
        val f = (hp / MAX_HP.toFloat()).coerceIn(0f, 1f)
        val bw = 320f * s
        val bl = cx - bw / 2f
        p.style = Paint.Style.FILL
        p.color = Color.argb(150, 0, 0, 0)
        c.drawRoundRect(bl - 4f, 12f * s - 4f, bl + bw + 4f, 40f * s + 4f, 8f, 8f, p)
        p.color = Color.rgb((255 * (1f - f)).toInt(), (255 * f).toInt(), 60)
        c.drawRoundRect(bl, 12f * s, bl + bw * f, 40f * s, 6f, 6f, p)
        tp.style = Paint.Style.FILL
        tp.color = Color.WHITE
        tp.textAlign = Paint.Align.CENTER
        tp.textSize = 26f * s
        tp.setShadowLayer(5f, 0f, 0f, Color.BLACK)
        c.drawText("HP $hp", cx, 34f * s, tp)

        // scoreboard (top left)
        tp.textAlign = Paint.Align.LEFT
        tp.textSize = 30f * s
        var y = 44f * s
        for (l in lines) {
            c.drawText(l, 24f * s, y, tp)
            y += 38f * s
        }

        // ammo (bottom centre)
        tp.textAlign = Paint.Align.CENTER
        tp.textSize = 30f * s
        c.drawText(if (reloading) "RELOADING..." else "AMMO $ammo / $mag", cx, h - 28f * s, tp)

        if (msg.isNotEmpty()) {
            tp.textAlign = Paint.Align.CENTER
            tp.textSize = 40f * s
            c.drawText(msg, cx, h * 0.28f, tp)
        }
    }
}

class MainActivity : ComponentActivity() {
    private val GAME_PORT = 24681
    private val myId = UUID.randomUUID().toString().substring(0, 6)
    private var myName = "Player" + Random.nextInt(10, 99)

    private val weapons = listOf(
        Weapon("Pistol", 25, 450, false, 0.0f),
        Weapon("Rifle", 10, 120, true, 0.05f),
        Weapon("Shotgun", 40, 1000, false, 0.25f),
    )
    private var weapon = 0
    private var hp = MAX_HP
    private var alive = true
    private var kills = 0
    private var deaths = 0
    private var firing = false
    private var nextShot = 0L
    private var msgUntil = 0L
    private var targetId: String? = null
    private var inGame = false

    // modes
    @Volatile private var mode: Int = MODE_SOLO
    private var myTeam = 0
    private val modeBtns = ArrayList<Button>()
    private lateinit var teamBtn: Button
    private lateinit var modeDesc: TextView

    // drone mode
    private val drones = ArrayList<Drone>()
    private var wave = 0
    private var combo = 0
    private var rageUntil = 0L
    private var lastHurtAt = 0L
    private var lastKillAt = 0L
    private var nadeAt = 0L
    private var nadeReadyAt = 0L
    private var nadeCamX = 0f
    private var nadeCamY = 0f
    private val sfx by lazy { Sfx() }
    private var score = 0
    private var waveSpawnAt = 0L

    private lateinit var guns: List<GunController>
    private lateinit var gyro: GyroAim
    private var gyroOn = true
    private var gyroX = 0f
    private var gyroY = 0f
    private var lastFrame = 0L
    private lateinit var gyroBtn: Button

    private val peers = ConcurrentHashMap<String, Peer>()
    private var socket: DatagramSocket? = null
    private val netExec = Executors.newSingleThreadExecutor()
    private val camExec = Executors.newSingleThreadExecutor()
    @Volatile private var running = true

    // person detection + tracking
    @Volatile private var lastBox: RectF? = null
    @Volatile private var lastBoxTime = 0L
    @Volatile private var lastW = 1
    @Volatile private var lastH = 1
    @Volatile private var lastVx = 0f
    @Volatile private var lastVy = 0f
    @Volatile private var analysisGapMs = 90L
    private var lastAnalysis = 0L
    private var trackBox: RectF? = null      // smooth box (main thread)
    private val tmpR = RectF()
    private var cameraProvider: ProcessCameraProvider? = null

    private lateinit var overlay: Overlay
    private lateinit var previewView: PreviewView
    private lateinit var gameRoot: FrameLayout
    private lateinit var lobbyRoot: LinearLayout
    private lateinit var lobbyPlayers: TextView
    private lateinit var nameEdit: EditText
    private lateinit var startBtn: Button
    private lateinit var targetBtn: Button
    private val weaponBtns = ArrayList<Button>()
    private val handler = Handler(Looper.getMainLooper())
    private var tick = 0

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) {
                if (inGame) startCamera()
            } else {
                Toast.makeText(this, "Camera permission is needed", Toast.LENGTH_LONG).show()
            }
        }

    private val detector = PoseDetection.getClient(
        PoseDetectorOptions.Builder().setDetectorMode(PoseDetectorOptions.STREAM_MODE).build()
    )

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun hideBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val ctrl = WindowInsetsControllerCompat(window, window.decorView)
        ctrl.hide(WindowInsetsCompat.Type.systemBars())
        ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun cleanName(s: String): String {
        val n = s.replace("|", "").trim().take(12)
        return if (n.isEmpty()) "Player" else n
    }

    private fun flatBtn(label: String, bg: Int): Button {
        val b = Button(this)
        b.text = label
        b.setTextColor(Color.WHITE)
        b.setBackgroundColor(bg)
        b.textSize = 14f
        b.setPadding(0, 0, 0, 0)
        b.minHeight = 0
        b.minimumHeight = 0
        b.minWidth = 0
        b.minimumWidth = 0
        return b
    }

    private fun fireButton(): Button {
        val b = Button(this)
        b.text = "FIRE"
        b.setTextColor(Color.WHITE)
        b.textSize = 16f
        b.typeface = Typeface.DEFAULT_BOLD
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.OVAL
        bg.setColor(Color.argb(190, 255, 45, 85))
        bg.setStroke(dp(3), Color.WHITE)
        b.background = bg
        b.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    firing = true
                    if (inGame && alive) guns[weapon].pressTrigger()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    firing = false
                    guns[weapon].releaseTrigger()
                }
            }
            true
        }
        return b
    }

    private fun selectWeapon(i: Int) {
        if (::guns.isInitialized) guns[weapon].releaseTrigger()
        weapon = i
        for ((idx, b) in weaponBtns.withIndex()) {
            b.setBackgroundColor(if (idx == i) Color.parseColor("#FF2D55") else Color.argb(170, 20, 24, 40))
        }
    }

    private fun rounded(vararg colors: Int): GradientDrawable {
        val g = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            if (colors.size > 1) colors else intArrayOf(colors[0], colors[0]))
        g.cornerRadius = dp(14).toFloat()
        return g
    }

    private fun logo(b64: String): android.widget.ImageView {
        val v = android.widget.ImageView(this)
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        v.setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        v.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        return v
    }

    /** Opening logo (3.5s) -> loading screen (2.5s) -> lobby. */
    private fun showSplash(root: FrameLayout) {
        val splash = FrameLayout(this)
        splash.setBackgroundColor(Color.WHITE)
        splash.isClickable = true
        val first = logo(LOGO_BOLT_B64)
        first.alpha = 0f
        first.scaleX = 0.5f
        first.scaleY = 0.5f
        splash.addView(first, FrameLayout.LayoutParams(-1, -1))
        root.addView(splash, FrameLayout.LayoutParams(-1, -1))
        first.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(900).start()

        handler.postDelayed({
            splash.removeAllViews()
            splash.addView(logo(LOGO_STUDIO_B64), FrameLayout.LayoutParams(-1, -1).apply {
                setMargins(0, dp(12), 0, dp(56))
            })
            val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            bar.max = 1000
            bar.progressTintList = android.content.res.ColorStateList.valueOf(Color.rgb(255, 160, 0))
            splash.addView(bar, FrameLayout.LayoutParams(dp(320), dp(16), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                setMargins(0, 0, 0, dp(28))
            })
            android.animation.ObjectAnimator.ofInt(bar, "progress", 0, 1000).setDuration(2500).start()
            handler.postDelayed({
                splash.animate().alpha(0f).setDuration(350).withEndAction { root.removeView(splash) }.start()
            }, 2500)
        }, 3500)
    }

    private fun buildLobby(): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        row.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(40, 10, 80), Color.rgb(10, 60, 120), Color.rgb(90, 15, 80)))
        row.setPadding(dp(32), dp(16), dp(32), dp(16))

        val left = LinearLayout(this)
        left.orientation = LinearLayout.VERTICAL
        left.gravity = Gravity.CENTER_VERTICAL

        val title = TextView(this)
        title.text = "⚡ LASER TAG AR"
        title.setTextColor(Color.rgb(255, 214, 0))
        title.textSize = 32f
        title.typeface = Typeface.DEFAULT_BOLD
        left.addView(title, LinearLayout.LayoutParams(-2, -2))

        val sub = TextView(this)
        sub.text = "Same Wi-Fi / hotspot par sab players"
        sub.setTextColor(Color.LTGRAY)
        sub.textSize = 14f
        left.addView(sub, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(4), 0, dp(14)) })

        nameEdit = EditText(this)
        nameEdit.setText(myName)
        nameEdit.hint = "Your name"
        nameEdit.setTextColor(Color.WHITE)
        nameEdit.setHintTextColor(Color.GRAY)
        nameEdit.setSingleLine()
        nameEdit.filters = arrayOf(InputFilter.LengthFilter(12))
        left.addView(nameEdit, LinearLayout.LayoutParams(-1, -2))

        // mode buttons: SOLO / TEAM / DRONE
        val modeRow = LinearLayout(this)
        modeRow.orientation = LinearLayout.HORIZONTAL
        val modeNames = listOf("SOLO", "TEAM", "DRONE")
        for ((i, n) in modeNames.withIndex()) {
            val b = flatBtn(n, Color.argb(170, 40, 48, 80))
            b.setOnClickListener { selectMode(i) }
            modeBtns.add(b)
            modeRow.addView(b, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                setMargins(if (i == 0) 0 else dp(6), 0, 0, 0)
            })
        }
        left.addView(modeRow, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(12), 0, 0) })

        modeDesc = TextView(this)
        modeDesc.setTextColor(Color.LTGRAY)
        modeDesc.textSize = 12f
        left.addView(modeDesc, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(4), 0, 0) })

        teamBtn = flatBtn("TEAM: RED", TEAM_RED)
        teamBtn.setOnClickListener {
            myTeam = 1 - myTeam
            refreshTeamBtn()
        }
        left.addView(teamBtn, LinearLayout.LayoutParams(-1, dp(40)).apply { setMargins(0, dp(8), 0, 0) })

        startBtn = flatBtn("START GAME", Color.parseColor("#FF2D55"))
        startBtn.textSize = 20f
        startBtn.background = rounded(Color.rgb(255, 140, 0), Color.rgb(255, 45, 85))
        startBtn.setOnClickListener { onStartClicked() }
        left.addView(startBtn, LinearLayout.LayoutParams(-1, dp(56)).apply { setMargins(0, dp(14), 0, 0) })

        val right = LinearLayout(this)
        right.orientation = LinearLayout.VERTICAL
        right.gravity = Gravity.CENTER_VERTICAL
        val lbl = TextView(this)
        lbl.text = "PLAYERS"
        lbl.setTextColor(Color.parseColor("#00E5FF"))
        lbl.textSize = 16f
        lbl.typeface = Typeface.DEFAULT_BOLD
        right.addView(logo(LOGO_STUDIO_B64), LinearLayout.LayoutParams(-1, dp(120)))
        right.addView(lbl, LinearLayout.LayoutParams(-2, -2))
        lobbyPlayers = TextView(this)
        lobbyPlayers.setTextColor(Color.WHITE)
        lobbyPlayers.textSize = 18f
        right.addView(lobbyPlayers, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, 0) })
        val credit = TextView(this)
        credit.text = "3D models (CC BY 4.0, sketchfab.com):\nPistol by DJMaesen\nSG553 Assault Rifle by wburton\nShotgun by tinycomputer"
        credit.setTextColor(Color.GRAY)
        credit.textSize = 10f
        right.addView(credit, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(20), 0, 0) })

        // left column scroll hota hai taaki chhote screen par bhi sab dikhe
        val scroll = ScrollView(this)
        scroll.addView(left)
        row.addView(scroll, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(right, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(32), 0, 0, 0) })

        selectMode(MODE_SOLO)
        return row
    }

    private fun refreshTeamBtn() {
        teamBtn.text = if (myTeam == 0) "TEAM: RED" else "TEAM: BLUE"
        teamBtn.background = rounded(if (myTeam == 0) TEAM_RED else TEAM_BLUE)
    }

    private fun selectMode(m: Int) {
        mode = m
        for ((i, b) in modeBtns.withIndex()) {
            b.background = if (i == m) rounded(Color.rgb(255, 45, 85), Color.rgb(180, 40, 220))
                else rounded(Color.argb(110, 255, 255, 255))
        }
        modeDesc.text = when (m) {
            MODE_TEAM -> "Red vs Blue. Apni team ko friendly fire nahi lagti."
            MODE_DRONE -> "Akele khelo: drones ko shoot karo, waves aate rahenge."
            else -> "Sab vs sab. Jo sabse zyada tag kare wo jeete."
        }
        teamBtn.visibility = if (m == MODE_TEAM) View.VISIBLE else View.GONE
        refreshTeamBtn()
        updateLobby()
    }

    private fun buildGameUi(g: FrameLayout) {
        val lf = fireButton()
        g.addView(lf, FrameLayout.LayoutParams(dp(96), dp(96), Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(28), 0, 0, dp(24))
        })
        val rf = fireButton()
        g.addView(rf, FrameLayout.LayoutParams(dp(120), dp(120), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(28), dp(24))
        })

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        for ((i, w) in weapons.withIndex()) {
            val b = flatBtn(w.name, Color.argb(170, 20, 24, 40))
            b.setOnClickListener { selectWeapon(i) }
            weaponBtns.add(b)
            col.addView(b, LinearLayout.LayoutParams(dp(96), dp(40)).apply { setMargins(0, dp(4), 0, 0) })
        }
        g.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(28), 0, 0, dp(130))
        })
        selectWeapon(0)

        targetBtn = flatBtn("Target: -", Color.argb(170, 20, 24, 40))
        targetBtn.setOnClickListener { cycleTarget() }
        g.addView(targetBtn, FrameLayout.LayoutParams(dp(150), dp(44), Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(12), dp(16), 0)
        })

        gyroBtn = flatBtn("Gyro: ON", Color.argb(170, 20, 24, 40))
        gyroBtn.setOnClickListener { toggleGyro() }
        g.addView(gyroBtn, FrameLayout.LayoutParams(dp(150), dp(44), Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(62), dp(16), 0)
        })

        val exitBtn = flatBtn("EXIT", Color.argb(170, 90, 20, 30))
        exitBtn.setOnClickListener { exitGame() }
        g.addView(exitBtn, FrameLayout.LayoutParams(dp(150), dp(44), Gravity.TOP or Gravity.END).apply {
            setMargins(0, dp(112), dp(16), 0)
        })

        val nadeBtn = flatBtn("GRENADE", Color.argb(190, 60, 120, 50))
        nadeBtn.setOnClickListener { throwNade() }
        g.addView(nadeBtn, FrameLayout.LayoutParams(dp(96), dp(44), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(144), dp(160))
        })

        val reloadBtn = flatBtn("RELOAD", Color.argb(170, 20, 24, 40))
        reloadBtn.setOnClickListener { if (inGame && alive) guns[weapon].reload() }
        g.addView(reloadBtn, FrameLayout.LayoutParams(dp(96), dp(44), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(40), dp(160))
        })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        guns = weapons.map { w ->
            GunController(this, gunConfigFor(w)).also { g -> g.onShot = { dx: Float, dy: Float -> onGunShot(dx, dy) } }
        }
        gyro = GyroAim(this)
        gyro.onAimDelta = { dx: Float, dy: Float ->
            if (inGame) {
                overlay.camX += dx
                overlay.camY = (overlay.camY + dy).coerceIn(-overlay.focal * 1.4f, overlay.focal * 1.4f)
            }
        }
        if (Build.VERSION.SDK_INT >= 28) {
            val lp = window.attributes
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = lp
        }

        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        previewView = PreviewView(this)
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        overlay = Overlay(this)
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        gameRoot = FrameLayout(this)
        buildGameUi(gameRoot)
        root.addView(gameRoot, FrameLayout.LayoutParams(-1, -1))
        lobbyRoot = buildLobby()
        root.addView(lobbyRoot, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        showSplash(root)
        hideBars()

        previewView.visibility = View.GONE
        overlay.visibility = View.GONE
        gameRoot.visibility = View.GONE
        lobbyRoot.visibility = View.VISIBLE

        startNet()
        startFrameLoop()
        handler.post(object : Runnable {
            override fun run() {
                loop()
                if (running) handler.postDelayed(this, 50)
            }
        })

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            permLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // ------------------------------------------------------------ lobby
    private fun updateLobby() {
        val sb = StringBuilder()
        sb.append("• ").append(myName).append(" (you)")
        if (mode == MODE_TEAM) sb.append(if (myTeam == 0) " [RED]" else " [BLUE]")
        sb.append("\n")
        for ((_, p) in peers) {
            sb.append("• ").append(p.name)
            if (p.inGame) sb.append(" (playing)")
            if (mode == MODE_TEAM) sb.append(if (p.team == 0) " [RED]" else " [BLUE]")
            sb.append("\n")
        }
        if (peers.isEmpty()) sb.append("\nWaiting for others on the same Wi-Fi...")
        lobbyPlayers.text = sb.toString()
        startBtn.text = if (mode != MODE_DRONE && peers.values.any { it.inGame }) "JOIN GAME" else "START GAME"
    }

    /** Team mode me auto-join par chhoti team chuno (barabar ho to id se). */
    private fun autoTeam(): Int {
        val red = peers.values.count { it.team == 0 }
        val blue = peers.values.count { it.team == 1 }
        if (red != blue) return if (red < blue) 0 else 1
        val ids = ArrayList<String>(peers.keys)
        ids.add(myId)
        val sorted = ids.sorted()
        return sorted.indexOf(myId) % 2
    }

    private fun onStartClicked() {
        myName = cleanName(nameEdit.text.toString())
        if (mode != MODE_DRONE) {
            val live = peers.values.firstOrNull { it.inGame }
            if (live != null) {
                mode = live.mode.coerceIn(0, 2)
                if (mode == MODE_TEAM) myTeam = autoTeam()
            } else {
                repeat(3) { send("START|$myId|$mode") }
            }
        }
        startGame()
    }

    private fun startGame() {
        if (inGame) return
        inGame = true
        hp = MAX_HP
        alive = true
        kills = 0
        deaths = 0
        guns.forEach { it.refill() }
        gyroX = 0f
        gyroY = 0f
        overlay.camX = 0f
        overlay.camY = 0f
        gyroOn = true
        gyroBtn.visibility = View.GONE
        lastBox = null
        trackBox = null
        targetId = null
        drones.clear()
        overlay.fx.clear()
        overlay.nade = null
        nadeAt = 0L
        nadeReadyAt = 0L
        combo = 0
        rageUntil = 0L
        wave = 0
        score = 0
        waveSpawnAt = 0L
        overlay.drones = drones
        overlay.box = null
        overlay.teamColor = if (mode == MODE_TEAM) (if (myTeam == 0) TEAM_RED else TEAM_BLUE) else 0
        targetBtn.visibility = if (mode == MODE_DRONE) View.GONE else View.VISIBLE
        if (!gyro.start()) Toast.makeText(this, "Gyroscope nahi mila", Toast.LENGTH_LONG).show()
        lobbyRoot.visibility = View.GONE
        previewView.visibility = View.VISIBLE
        overlay.visibility = View.VISIBLE
        gameRoot.visibility = View.VISIBLE
        hideBars()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    /** Game se wapas lobby me (mode badalne ke liye). */
    private fun exitGame() {
        if (!inGame) return
        inGame = false
        firing = false
        guns.forEach { it.releaseTrigger() }
        gyro.stop()
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
        }
        drones.clear()
        lastBox = null
        trackBox = null
        overlay.box = null
        overlay.msg = ""
        hp = MAX_HP
        alive = true
        previewView.visibility = View.GONE
        overlay.visibility = View.GONE
        gameRoot.visibility = View.GONE
        lobbyRoot.visibility = View.VISIBLE
        selectMode(mode)
        hideBars()
    }

    // ------------------------------------------------------------ camera + detection
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            cameraProvider = provider
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(android.util.Size(960, 720))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.targetRotation = previewView.display?.rotation ?: Surface.ROTATION_90
            analysis.setAnalyzer(camExec) { proxy ->
                val now = SystemClock.uptimeMillis()
                val media = proxy.image
                // drone mode me detection band; baaki me adaptive gap (phone slow ho to kam load)
                if (media == null || mode == MODE_DRONE || now - lastAnalysis < analysisGapMs) {
                    proxy.close()
                    return@setAnalyzer
                }
                lastAnalysis = now
                val rot = proxy.imageInfo.rotationDegrees
                val w = if (rot == 90 || rot == 270) proxy.height else proxy.width
                val h = if (rot == 90 || rot == 270) proxy.width else proxy.height
                val input = InputImage.fromMediaImage(media, rot)
                detector.process(input)
                    .addOnSuccessListener { pose ->
                        val pts = pose.allPoseLandmarks.filter { it.inFrameLikelihood > 0.2f }
                        if (pts.size >= 3) {
                            val l = pts.minOf { it.position.x }
                            val r = pts.maxOf { it.position.x }
                            val t = pts.minOf { it.position.y }
                            val b = pts.maxOf { it.position.y }
                            val bw = r - l
                            val bh = b - t
                            if (bw > w * 0.02f && bh > h * 0.04f) {
                                // box thoda bada: sir ke upar aur body ke side ka hissa bhi cover ho
                                val nl = max(0f, l - bw * 0.10f)
                                val nr = min(w.toFloat(), r + bw * 0.10f)
                                val nt = max(0f, t - bh * 0.18f)
                                val nb = min(h.toFloat(), b + bh * 0.06f)
                                val tnow = SystemClock.uptimeMillis()
                                val prev = lastBox
                                val dtp = (tnow - lastBoxTime) / 1000f
                                if (prev != null && dtp > 0.02f && dtp < 0.4f) {
                                    val nvx = ((nl + nr) / 2f - prev.centerX()) / dtp
                                    val nvy = ((nt + nb) / 2f - prev.centerY()) / dtp
                                    lastVx = (lastVx * 0.5f + nvx * 0.5f).coerceIn(-w * 1.5f, w * 1.5f)
                                    lastVy = (lastVy * 0.5f + nvy * 0.5f).coerceIn(-h * 1.5f, h * 1.5f)
                                } else {
                                    lastVx = 0f
                                    lastVy = 0f
                                }
                                lastBox = RectF(nl, nt, nr, nb)
                                lastW = w
                                lastH = h
                                lastBoxTime = tnow
                            }
                        }
                    }
                    .addOnCompleteListener {
                        val ms = SystemClock.uptimeMillis() - now
                        analysisGapMs = (ms * 4L / 5L).coerceIn(50L, 120L)
                        proxy.close()
                    }
            }
            provider.unbindAll()
            if (mode == MODE_DRONE) {
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview)
            } else {
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Smooth tracking: detection ~10-15 fps aati hai, box 60 fps par smoothly chalta hai. */
    private fun updateTrack(now: Long, dt: Float) {
        val raw = lastBox
        val age = now - lastBoxTime
        if (raw == null || age > 500L) {
            trackBox = null
            return
        }
        val lead = min(age, 140L) / 1000f
        val tx = raw.centerX() + lastVx * lead
        val ty = raw.centerY() + lastVy * lead
        val tw = raw.width()
        val th = raw.height()
        val cur = trackBox
        if (cur == null) {
            trackBox = RectF(tx - tw / 2f, ty - th / 2f, tx + tw / 2f, ty + th / 2f)
        } else {
            val a = 1f - exp(-dt * 20f)
            val cx = cur.centerX() + (tx - cur.centerX()) * a
            val cy = cur.centerY() + (ty - cur.centerY()) * a
            val cw = cur.width() + (tw - cur.width()) * a
            val ch = cur.height() + (th - cur.height()) * a
            cur.set(cx - cw / 2f, cy - ch / 2f, cx + cw / 2f, cy + ch / 2f)
        }
    }

    /** Overlay ko box + "target par hai ya nahi" batata hai (har frame). */
    private fun syncBox() {
        val b = trackBox
        if (mode == MODE_DRONE) {
            overlay.box = null
            val px = overlay.width / 2f + overlay.aimX
            val py = overlay.height / 2f + overlay.aimY
            val g = guns[weapon]
            overlay.onTarget = assist(g.recoilX, g.recoilY) != null
            return
        }
        if (b == null) {
            overlay.box = null
            overlay.onTarget = false
            return
        }
        overlay.box = b
        overlay.imgW = lastW
        overlay.imgH = lastH
        tmpR.set(b)
        val m = weapons[weapon].margin
        tmpR.inset(-tmpR.width() * m, -tmpR.height() * m)
        val pt = overlay.toImagePoint(overlay.aimX, overlay.aimY)
        overlay.onTarget = tmpR.contains(pt.x, pt.y) ||
            assist(guns[weapon].recoilX, guns[weapon].recoilY) != null
    }

    // ------------------------------------------------------------ game logic
    private fun say(t: String) {
        overlay.msg = t
        msgUntil = SystemClock.uptimeMillis() + 2500
    }

    @Suppress("DEPRECATION")
    private fun vibrate(ms: Long) {
        val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        else v.vibrate(ms)
    }

    /** Jin players par goli chala sakte hain (team mode me sirf dushman team). */
    private fun targetIds(): List<String> {
        val out = ArrayList<String>()
        for ((id, p) in peers) {
            if (mode == MODE_TEAM && p.team == myTeam) continue
            out.add(id)
        }
        return out.sorted()
    }

    private fun cycleTarget() {
        val ids = targetIds()
        if (ids.isEmpty()) {
            say(if (mode == MODE_TEAM) "No enemies found" else "No other players found")
            return
        }
        val i = ids.indexOf(targetId)
        targetId = ids[(i + 1) % ids.size]
    }

    private fun gunConfigFor(w: Weapon): GunController.Config {
        val rpm = (60000L / w.cdMs).toInt().coerceAtLeast(1)
        return when (w.name) {
            "Pistol" -> GunController.Config(
                fireRateRpm = rpm, magSize = 12, reloadMs = 1400, fullAuto = w.auto,
                baseSpreadPx = 1.8f, spreadPerShotPx = 3.6f, maxSpreadPx = 18.0f, spreadRecoverPerSec = 60f,
                recoilUpPx = 13.2f, recoilSidePx = 3.0f, recoilRecoverPerSec = 110f
            )
            "Rifle" -> GunController.Config(
                fireRateRpm = rpm, magSize = 30, reloadMs = 2000, fullAuto = w.auto,
                baseSpreadPx = 3.0f, spreadPerShotPx = 1.8f, maxSpreadPx = 27.0f, spreadRecoverPerSec = 70f,
                recoilUpPx = 5.4f, recoilSidePx = 3.0f, recoilRecoverPerSec = 90f
            )
            else -> GunController.Config( // Shotgun
                fireRateRpm = rpm, magSize = 6, reloadMs = 2600, fullAuto = w.auto,
                baseSpreadPx = 10.8f, spreadPerShotPx = 6.0f, maxSpreadPx = 30.0f, spreadRecoverPerSec = 60f,
                recoilUpPx = 24.0f, recoilSidePx = 6.0f, recoilRecoverPerSec = 100f
            )
        }
    }

    /** Crosshair ke paas target ho to uski position (720p-scale offset), warna null. */
    private fun assist(ox: Float, oy: Float): android.graphics.PointF? {
        val w = overlay.width.toFloat()
        val h = overlay.height.toFloat()
        val sc = h / 720f
        if (sc <= 0f) return null
        var best: android.graphics.PointF? = null
        var bestD = Float.MAX_VALUE
        fun check(sx: Float, sy: Float, radius: Float) {
            val tx = (sx - w / 2f) / sc
            val ty = (sy - h / 2f) / sc
            val d = sqrt((tx - ox) * (tx - ox) + (ty - oy) * (ty - oy))
            if (d < radius / sc + 60f && d < bestD) {
                bestD = d
                best = android.graphics.PointF(tx, ty)
            }
        }
        if (mode == MODE_DRONE) {
            for (d in drones) {
                if (d.falling || d.deadAt != 0L) continue
                check(overlay.screenX(d), overlay.screenY(d), d.size * h * 0.5f)
            }
        } else {
            val b = trackBox ?: return null
            val k = maxOf(w / lastW, h / lastH)
            // seene (chest) par aim
            check(b.centerX() * k + (w - lastW * k) / 2f,
                (b.top + b.height() * 0.4f) * k + (h - lastH * k) / 2f, b.width() * k * 0.3f)
        }
        return best
    }

    /** GunController se shot aaya: dx, dy = recoil + spread offset (720p-scale px). */
    private fun onGunShot(dx: Float, dy: Float) {
        if (!inGame || !alive) return
        val now = SystemClock.uptimeMillis()
        val w = weapons[weapon]
        overlay.fireAt = now
        sfx.play(0)
        overlay.fx.smoke(overlay.muzzleX, overlay.muzzleY0, overlay.height / 720f)
        val sc = overlay.height / 720f
        val shotgun = w.name == "Shotgun"
        overlay.fx.shake = if (shotgun) 22f else if (w.auto) 6f else 10f
        overlay.fx.shell(overlay.width * 0.66f, overlay.height * 0.78f, sc)
        val mx = if (overlay.muzzleX > 0f) overlay.muzzleX else overlay.width * 0.55f
        val my = if (overlay.muzzleY0 > 0f) overlay.muzzleY0 else overlay.height * 0.7f

        var ax = dx
        var ay = dy
        assist(dx, dy)?.let { // 70% target ki taraf kheencho
            ax += (it.x - dx) * 0.7f
            ay += (it.y - dy) * 0.7f
        }
        var total = 0
        var head = false
        val tgt = targetId
        repeat(if (shotgun) 7 else 1) { i ->
            // pehla pellet centre me, baaki circle me bikhre hue
            val ang = Random.nextFloat() * 6.283f
            val rad = if (i == 0) 0f else sqrt(Random.nextFloat()) * 55f
            val ox = ax + cos(ang) * rad
            val oy = ay + sin(ang) * rad
            val dmg = (if (shotgun) w.dmg / 5 else w.dmg) * (if (now < rageUntil) 2 else 1)
            overlay.fx.tracer(mx, my, overlay.width / 2f + gyroX + ox * sc,
                overlay.height / 2f + gyroY + oy * sc, sc)
            if (mode == MODE_DRONE) {
                shootDrones(ox, oy, dmg, now)
            } else {
                val b = trackBox
                if (b != null && tgt != null) {
                    val pt = overlay.toImagePoint(gyroX + ox * sc, gyroY + oy * sc)
                    tmpR.set(b)
                    tmpR.inset(-tmpR.width() * w.margin, -tmpR.height() * w.margin)
                    if (tmpR.contains(pt.x, pt.y)) {
                        val hs = pt.y < b.top + b.height() * 0.25f
                        if (hs) head = true
                        total += if (hs) dmg * 3 / 2 else dmg
                        overlay.fx.sparks(overlay.width / 2f + gyroX + ox * sc,
                            overlay.height / 2f + gyroY + oy * sc, 6, sc, Color.rgb(255, 90, 90))
                    }
                }
            }
        }
        if (total > 0 && tgt != null) {
            overlay.hitUntil = now + 150
            if (head) say("HEADSHOT!")
            send("HIT|$myId|$tgt|$total")
        }
    }

    // ------------------------------------------------------------ drone mode
    private fun shootDrones(dx: Float, dy: Float, dmg: Int, now: Long) {
        val sc = overlay.height / 720f
        val ow = overlay.width.toFloat()
        val oh = overlay.height.toFloat()
        val px = ow / 2f + gyroX + dx * sc
        val py = oh / 2f + gyroY + dy * sc
        val w = weapons[weapon]
        var best: Drone? = null
        var bestD = Float.MAX_VALUE
        for (d in drones) {
            if (d.deadAt != 0L || d.falling) continue
            val r = d.size * oh * 0.5f * 1.15f * (1f + w.margin)
            val ddx = px - overlay.screenX(d)
            val ddy = py - overlay.screenY(d)
            val dist2 = ddx * ddx + ddy * ddy
            if (dist2 <= r * r && dist2 < bestD) {
                best = d
                bestD = dist2
            }
        }
        val d = best ?: return
        d.hp -= dmg
        overlay.fx.label(px, py, "$dmg", oh / 720f)
        // knockback: goli ki disha me dhakka, bhaari drone kam hilta hai
        val mass = if (d.kind == 2) 3f else 1f
        val imp = dmg / 25f / mass
        d.vx += ((overlay.screenX(d) - px) / (d.size * oh)) * 0.5f * imp
        d.vy += ((overlay.screenY(d) - py) / (d.size * oh)) * 0.5f * imp - 0.12f * imp
        overlay.fx.sparks(px, py, 8, oh / 720f, Color.rgb(255, 200, 80))
        d.hitUntil = now + 120
        overlay.hitUntil = now + 150
        if (d.hp <= 0) {
            killDrone(d, now)
        }
    }

    private fun killDrone(d: Drone, now: Long) {
        d.falling = true
        d.chargeUntil = 0L
        d.spin = (if (Random.nextBoolean()) 1f else -1f) * (240f + Random.nextFloat() * 300f)
        kills++
        combo = if (now - lastKillAt < 4000L) combo + 1 else 1
        lastKillAt = now
        val base = when (d.kind) {
            1 -> 15
            2 -> 30
            else -> 10
        }
        score += base * min(combo, 5)
        if (combo >= 2) say("COMBO x${min(combo, 5)}!")
        if (combo == 3) {
            rageUntil = now + 8000L
            say("🔥 RAGE MODE! 2x DAMAGE")
        }
        if (combo % 5 == 0) {
            hp = min(MAX_HP, hp + 20)
            say("KILL STREAK! +20 HP")
        }
        val prefs = getSharedPreferences("game", Context.MODE_PRIVATE)
        if (score > prefs.getInt("best", 0)) prefs.edit().putInt("best", score).apply()
        sfx.play(1)
        vibrate(25)
    }

    // ------------------------------------------------------------ sound + grenade
    private fun throwNade() {
        val now = SystemClock.uptimeMillis()
        if (!inGame || !alive || nadeAt != 0L) return
        if (now < nadeReadyAt) {
            say("Grenade ${(nadeReadyAt - now) / 1000 + 1}s mein")
            return
        }
        nadeAt = now
        nadeReadyAt = now + 8000L
        nadeCamX = overlay.camX
        nadeCamY = overlay.camY
    }

    /** Parabola arc; jahan phenka wahi duniya mein phatega. */
    private fun updateNade(now: Long) {
        if (nadeAt == 0L) return
        val w = overlay.width.toFloat()
        val h = overlay.height.toFloat()
        val t = ((now - nadeAt) / 900f).coerceAtMost(1f)
        val tx = w / 2f + nadeCamX - overlay.camX
        val ty = h / 2f + nadeCamY - overlay.camY
        overlay.nade = android.graphics.PointF(w * 0.65f + (tx - w * 0.65f) * t,
            h + (ty - h) * t - sin(t * PI.toFloat()) * h * 0.35f)
        if (t < 1f) return
        nadeAt = 0L
        overlay.nade = null
        overlay.fx.sparks(tx, ty, 80, h / 720f, Color.rgb(255, 150, 30))
        overlay.fx.shake = 40f
        sfx.play(2)
        overlay.fx.ring(tx, ty, h / 720f)
        vibrate(150)
        val radius = h * 0.35f
        if (mode == MODE_DRONE) {
            for (d in drones) {
                if (d.falling || d.deadAt != 0L) continue
                val ex = overlay.screenX(d) - tx
                val ey = overlay.screenY(d) - ty
                if (ex * ex + ey * ey > radius * radius) continue
                d.hp -= 60
                d.hitUntil = now + 150
                d.vx += ex / h
                d.vy += ey / h - 0.2f
                if (d.hp <= 0) killDrone(d, now)
            }
        } else {
            val b = trackBox ?: return
            val tgt = targetId ?: return
            val pt = overlay.toImagePoint(tx - w / 2f, ty - h / 2f)
            val reach = max(b.width(), b.height()) * 0.6f
            if (abs(pt.x - b.centerX()) < reach && abs(pt.y - b.centerY()) < reach) {
                overlay.hitUntil = now + 250
                send("HIT|$myId|$tgt|50")
            }
        }
    }

    private fun spawnWave(now: Long) {
        val n = (2 + wave).coerceAtMost(7)
        for (i in 0 until n) {
            val kind: Int = when {
                wave >= 3 && i % 4 == 3 -> 2
                wave >= 2 && i % 3 == 2 -> 1
                else -> 0
            }
            val base = (0.10f + 0.015f * wave).coerceAtMost(0.30f)
            val spd: Float = when (kind) {
                1 -> base * 1.7f
                2 -> base * 0.6f
                else -> base
            }
            val hpv: Int = when (kind) {
                1 -> 20
                2 -> 90
                else -> 40
            }
            val sz: Float = when (kind) {
                1 -> 0.12f
                2 -> 0.20f
                else -> 0.15f
            }
            val ang = Random.nextFloat() * 2f * PI.toFloat()
            val d = Drone(
                -0.5f + Random.nextFloat() * 2.0f,
                0.22f + Random.nextFloat() * 0.45f,
                cos(ang) * spd,
                sin(ang) * spd * 0.6f,
                hpv, hpv, sz, kind, spd
            )
            d.turnAt = now + 800L + Random.nextLong(0L, 1500L)
            d.nextShotAt = now + 2500L + Random.nextLong(0L, 2500L)
            drones.add(d)
        }
        if (wave % 5 == 0) { // boss drone
            val boss = Drone(0.5f, 0.4f, 0.08f, 0.04f, 300, 300, 0.32f, 2, 0.08f)
            boss.nextShotAt = now + 3000L
            boss.turnAt = now + 2000L
            drones.add(boss)
            say("BOSS DRONE!")
        }
        val w = max(1, overlay.width).toFloat()
        val h = max(1, overlay.height).toFloat()
        val fresh = drones.filter { !it.falling && it.deadAt == 0L }
        for ((i, d) in fresh.withIndex()) {
            d.hx = overlay.camX / w + 0.12f + 0.76f * (i + 0.5f) / fresh.size
            d.hy = overlay.camY / h + if (i % 2 == 0) 0.36f else 0.56f
            d.x = d.hx
            d.y = d.hy
            d.vx = 0f
            d.vy = 0f
        }
        hp = min(MAX_HP, hp + 25)
        guns.forEach { it.refill() }
    }

    private fun hurtPlayer(dmg: Int, now: Long) {
        if (!alive) return
        hp -= dmg
        vibrate(60)
        sfx.play(3)
        overlay.flashUntil = now + 250
        if (hp <= 0) {
            hp = 0
            alive = false
            deaths++
            guns.forEach { it.releaseTrigger() }
            val best = getSharedPreferences("game", Context.MODE_PRIVATE).getInt("best", 0)
            say("GAME OVER  Score $score  Best $best")
            handler.postDelayed({
                if (!inGame) return@postDelayed
                drones.clear()
                wave = 0
                score = 0
                waveSpawnAt = 0L
                hp = MAX_HP
                alive = true
                guns.forEach { it.refill() }
            }, 3500)
        }
    }

    private fun updateDrones(dt: Float, now: Long) {
        var living = 0
        for (d in drones) {
            if (d.deadAt != 0L) continue
            if (d.falling) { // gravity se girega, zameen par phatega
                d.vy += 1.6f * dt
                d.x += d.vx * dt
                d.y += d.vy * dt
                d.angle += d.spin * dt
                if (d.y >= d.hy + 0.45f) {
                    d.falling = false
                    d.deadAt = now
                    sfx.play(2)
                    overlay.fx.ring(overlay.screenX(d), overlay.screenY(d), overlay.height / 720f)
                    overlay.fx.sparks(overlay.screenX(d), overlay.screenY(d), 30,
                        overlay.height / 720f, Color.rgb(255, 160, 40))
                    overlay.fx.shake = 18f
                    vibrate(40)
                }
                continue
            }
            living++
            val steer = 1f - exp(-dt * 3f)
            d.vx += (d.tvx - d.vx) * steer
            d.vy += (d.tvy - d.vy) * steer
            for (o in drones) { // drones ek dusre se door rahein
                if (o === d || o.falling || o.deadAt != 0L) continue
                val ex = d.x - o.x
                val ey = d.y - o.y
                val dist = sqrt(ex * ex + ey * ey)
                if (dist > 0.001f && dist < 0.14f) {
                    d.vx += ex / dist * (0.14f - dist) * 6f * dt
                    d.vy += ey / dist * (0.14f - dist) * 6f * dt
                }
            }
            d.x += d.vx * dt
            d.y += d.vy * dt
            d.tvx = (d.hx - d.x) * 2f
            d.tvy = (d.hy - d.y) * 2f
            if (alive) {
                if (d.chargeUntil == 0L) {
                    if (now >= d.nextShotAt) d.chargeUntil = now + 900L
                } else if (now >= d.chargeUntil) {
                    d.chargeUntil = 0L
                    d.nextShotAt = now + max(1200L, 3600L - wave * 250L) + Random.nextLong(0L, 1500L)
                    lastHurtAt = now
                    hurtPlayer(min(12, 4 + wave), now)
                }
            } else {
                d.chargeUntil = 0L
            }
        }
        drones.removeAll { it.deadAt != 0L && now - it.deadAt > 300L }

        if (living == 0 && alive) {
            if (waveSpawnAt == 0L) {
                waveSpawnAt = now + 1800L
                say("WAVE ${wave + 1}")
            } else if (now >= waveSpawnAt) {
                wave++
                waveSpawnAt = 0L
                spawnWave(now)
            }
        }
    }

    private fun toggleGyro() {
        gyroOn = !gyroOn
        if (gyroOn) {
            if (!gyro.start()) {
                gyroOn = false
                Toast.makeText(this, "Gyroscope sensor nahi mila", Toast.LENGTH_SHORT).show()
            }
        } else {
            gyro.stop()
            gyroX = 0f
            gyroY = 0f
        }
        gyroBtn.text = if (gyroOn) "Gyro: ON" else "Gyro: OFF"
    }

    @Suppress("DEPRECATION")
    private fun displayRotation(): Int = windowManager.defaultDisplay.rotation

    /** ~60 FPS: recoil/spread recover, gyro recenter, tracking/drones, crosshair redraw. */
    private fun startFrameLoop() {
        lastFrame = SystemClock.uptimeMillis()
        handler.post(object : Runnable {
            override fun run() {
                if (inGame) {
                    val now = SystemClock.uptimeMillis()
                    val dt = ((now - lastFrame) / 1000f).coerceIn(0f, 0.1f)
                    lastFrame = now
                    guns.forEach { it.update() }
                    gyro.displayRotation = displayRotation()
                    // ~65 degree camera field of view ke hisaab se
                    overlay.focal = max(1f, overlay.width * 0.78f)
                    gyro.sensitivity = overlay.focal
                    // crosshair dheere centre ki taraf wapas aaye
                    val back = 80f * dt
                    gyroX = if (gyroX > back) gyroX - back else if (gyroX < -back) gyroX + back else 0f
                    gyroY = if (gyroY > back) gyroY - back else if (gyroY < -back) gyroY + back else 0f
                    if (mode == MODE_DRONE) updateDrones(dt, now) else updateTrack(now, dt)
                    overlay.fx.update(dt, overlay.height.toFloat())
                    updateNade(now)
                    syncAim()
                    syncBox()
                }
                if (running) handler.postDelayed(this, 16)
            }
        })
    }

    private fun syncAim() {
        val sc = overlay.height / 720f
        val g = guns[weapon]
        overlay.aimX = gyroX + g.recoilX * sc
        overlay.aimY = gyroY + g.recoilY * sc
        overlay.spreadPx = g.currentSpread * sc
        overlay.ammo = g.ammo
        overlay.mag = g.magSize
        overlay.reloading = g.isReloading
        overlay.invalidate()
    }

    override fun onPause() {
        gyro.stop()
        guns.forEach { it.releaseTrigger() }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (inGame && gyroOn) gyro.start()
    }

    private fun tag(t: Int): String = if (t == 0) "[R]" else "[B]"

    private fun loop() {
        val now = SystemClock.uptimeMillis()
        tick++
        if (tick % 20 == 0) {
            if (!inGame) myName = cleanName(nameEdit.text.toString())
            val flag = if (inGame && mode != MODE_DRONE) 1 else 0
            send("HI|$myId|$myName|$flag|$myTeam|$mode")
        }
        peers.entries.removeIf { now - it.value.lastSeen > 6000 }

        if (!inGame) {
            if (tick % 10 == 0) updateLobby()
            return
        }

        val lines = ArrayList<String>()
        if (mode == MODE_DRONE) {
            lines.add("SCORE $score")
            lines.add("WAVE $wave")
            lines.add("Kills $kills")
        } else {
            if (targetId == null || !targetIds().contains(targetId!!)) targetId = targetIds().firstOrNull()
            if (mode == MODE_TEAM) {
                var rk = if (myTeam == 0) kills else 0
                var bk = if (myTeam == 1) kills else 0
                for ((_, p) in peers) {
                    if (p.team == 0) rk += p.kills else bk += p.kills
                }
                lines.add("RED $rk   BLUE $bk")
                lines.add("${tag(myTeam)} $myName  $kills / $deaths")
                for ((_, p) in peers) lines.add("${tag(p.team)} ${p.name}  ${p.kills} / ${p.deaths}")
            } else {
                lines.add("$myName  $kills / $deaths")
                for ((_, p) in peers) lines.add("${p.name}  ${p.kills} / ${p.deaths}")
            }
            if (peers.isEmpty()) lines.add("Waiting for players...")
            targetBtn.text = "Target: " + (targetId?.let { peers[it]?.name } ?: "-")
        }
        if (tick % 20 == 0 && alive && hp < MAX_HP && now - lastHurtAt > 5000L) hp = min(MAX_HP, hp + 8)
        overlay.lines = lines
        overlay.hp = hp
        overlay.weapon = weapon
        if (now > msgUntil) overlay.msg = ""
    }

    private fun handle(s: String) {
        val p = s.split("|")
        if (p.size < 2) return
        val now = SystemClock.uptimeMillis()
        when (p[0]) {
            "HI" -> {
                if (p.size < 3 || p[1] == myId) return
                val peer = peers.getOrPut(p[1]) { Peer(p[2]) }
                peer.name = p[2]
                peer.lastSeen = now
                peer.inGame = p.getOrNull(3) == "1"
                peer.team = (p.getOrNull(4)?.toIntOrNull() ?: 0).coerceIn(0, 1)
                peer.mode = (p.getOrNull(5)?.toIntOrNull() ?: 0).coerceIn(0, 2)
            }
            "START" -> {
                if (p[1] == myId) return
                if (!inGame && mode != MODE_DRONE) {
                    mode = (p.getOrNull(2)?.toIntOrNull() ?: MODE_SOLO).coerceIn(0, 1)
                    if (mode == MODE_TEAM) myTeam = autoTeam()
                    startGame()
                }
            }
            "HIT" -> {
                if (!inGame || mode == MODE_DRONE || p.size < 4 || p[2] != myId || !alive) return
                if (mode == MODE_TEAM) {
                    val st = peers[p[1]]?.team
                    if (st != null && st == myTeam) return
                }
                lastHurtAt = now
                hp -= p[3].toIntOrNull() ?: 0
                vibrate(80)
                overlay.flashUntil = now + 300
                if (hp <= 0) {
                    hp = 0
                    alive = false
                    guns.forEach { it.releaseTrigger() }
                    deaths++
                    val killer = p[1]
                    peers[killer]?.let { it.kills++ }
                    send("DEAD|$myId|$killer")
                    say("You got tagged! Respawning...")
                    handler.postDelayed({
                        if (!inGame) return@postDelayed
                        hp = MAX_HP
                        alive = true
                        guns.forEach { it.refill() }
                        say("Go!")
                    }, 3000)
                }
            }
            "DEAD" -> {
                if (!inGame || mode == MODE_DRONE || p.size < 3 || p[1] == myId) return
                peers[p[1]]?.let { it.deaths++ }
                if (p[2] == myId) {
                    kills++
                    say("You tagged ${peers[p[1]]?.name ?: "someone"}!")
                } else {
                    peers[p[2]]?.let { it.kills++ }
                }
            }
        }
    }

    // ------------------------------------------------------------ network (UDP broadcast on same Wi-Fi)
    private fun broadcastTargets(): List<InetAddress> {
        val list = ArrayList<InetAddress>()
        try {
            val ifs = java.net.NetworkInterface.getNetworkInterfaces()
            while (ifs != null && ifs.hasMoreElements()) {
                val ni = ifs.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) {
                    val b = ia.broadcast
                    if (b != null && !list.contains(b)) list.add(b)
                }
            }
        } catch (_: Exception) {
        }
        try {
            val g = InetAddress.getByName("255.255.255.255")
            if (!list.contains(g)) list.add(g)
        } catch (_: Exception) {
        }
        return list
    }

    private fun send(msg: String) {
        netExec.execute {
            val d = msg.toByteArray()
            for (addr in broadcastTargets()) {
                try {
                    socket?.send(DatagramPacket(d, d.size, addr, GAME_PORT))
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun startNet() {
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifi.createMulticastLock("lasertag").apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) {
        }
        try {
            socket = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(GAME_PORT))
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Network error: ${e.message}", Toast.LENGTH_LONG).show()
            return
        }
        Thread {
            val buf = ByteArray(512)
            while (running) {
                try {
                    val pk = DatagramPacket(buf, buf.size)
                    socket!!.receive(pk)
                    val s = String(pk.data, 0, pk.length)
                    runOnUiThread { handle(s) }
                } catch (e: Exception) {
                    if (!running) break
                }
            }
        }.start()
    }

    override fun onDestroy() {
        running = false
        gyro.stop()
        guns.forEach { it.release() }
        try { socket?.close() } catch (_: Exception) {}
        sfx.release()
        detector.close()
        super.onDestroy()
    }
}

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

    private var recoilVx = 0f
    private var recoilVy = 0f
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
        recoilVx = 0f
        recoilVy = 0f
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
        // spring-damper: gun jhatke ke baad natural tareeke se settle hoti hai
        val k = cfg.recoilRecoverPerSec * 1.3f
        val damp = 1.6f * sqrt(k)
        var left = dt
        while (left > 0f) {
            val step = min(left, 0.008f)
            recoilVx += (-k * recoilX - damp * recoilVx) * step
            recoilVy += (-k * recoilY - damp * recoilVy) * step
            recoilX += recoilVx * step
            recoilY += recoilVy * step
            left -= step
        }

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

private const val PISTOL_WEBP_B64 =
    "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"

private const val RIFLE_WEBP_B64 =
    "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"

private const val SHOTGUN_WEBP_B64 =
    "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"

private const val LOGO_BOLT_B64 =
    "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"

private const val LOGO_STUDIO_B64 =
    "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"
