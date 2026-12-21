package com.example.lasertag

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Sent every time a shot is fired. aimPoints = where each pellet landed on screen (px). */
class ShotEvent(val spec: GunSpec, val aimPoints: List<PointF>)

/**
 * Draws a 3D gun (software projection, no OpenGL, no model files) on top of the camera.
 * Touches pass through to the views below, so keep your own fire/reload buttons.
 */
class GunView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    val physics = GunPhysics(GunModels.RIFLE)

    /** Called on every shot. Use HitScan.hit(...) here, play sound, vibrate, etc. */
    var onShot: ((ShotEvent) -> Unit)? = null

    /** Pixels per degree of aim error. 0 = auto (view height / 60). */
    var pxPerDegree = 0f
    /** Small ammo text at the top-right. */
    var showAmmo = true
    /** Crosshair height as a fraction of the view height. */
    var crosshairY = 0.42f

    private var holding = false
    private var lastNs = 0L
    private var time = 0f
    private var flash = 0f

    private class Tracer(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val color: Int, var life: Float)
    private class Face(val depth: Float, val color: Int) {
        val xs = FloatArray(4)
        val ys = FloatArray(4)
    }

    private val tracers = ArrayList<Tracer>()
    private val faces = ArrayList<Face>()
    private val path = Path()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.argb(150, 0, 0, 0)
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.RIGHT; setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }

    // ---- per-frame transform state (set in prepare()) ----
    private var cP = 1f; private var sP = 0f
    private var cY = 1f; private var sY = 0f
    private var sc = 1f
    private var tY = 0f; private var tZ = 0f
    private var focal = 1f
    private var ox = 0f; private var oy = 0f

    // ------------------------------------------------------------------ public API

    fun pullTrigger() { holding = true; fire() }
    fun releaseTrigger() { holding = false }
    fun reload() = physics.startReload()

    fun setGun(spec: GunSpec) {
        physics.setSpec(spec)
        tracers.clear()
    }

    fun nextGun() {
        val all = GunModels.ALL
        setGun(all[(all.indexOf(physics.spec) + 1) % all.size])
    }

    // ------------------------------------------------------------------ frame loop

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0.016f else min(0.05f, (now - lastNs) / 1_000_000_000f)
        lastNs = now

        step(dt)
        render(canvas)
        postInvalidateOnAnimation()
    }

    private fun step(dt: Float) {
        time += dt
        if (holding && physics.spec.auto) fire()
        physics.update(dt)
        if (flash > 0f) flash -= dt
        val it = tracers.iterator()
        while (it.hasNext()) {
            val t = it.next()
            t.life -= dt
            if (t.life <= 0f) it.remove()
        }
    }

    private fun fire() {
        if (width == 0 || height == 0) return
        if (!physics.tryFire()) return
        val spec = physics.spec

        prepare()
        val m = FloatArray(2)
        muzzleScreen(m)

        val ppd = if (pxPerDegree > 0f) pxPerDegree else height / 60f
        val cx = width / 2f
        val cy = height * crosshairY
        val spreadPx = spec.spread * ppd
        val pts = ArrayList<PointF>(spec.pellets)
        repeat(spec.pellets) {
            val a = Random.nextFloat() * 2f * PI.toFloat()
            val r = sqrt(Random.nextFloat()) * spreadPx
            val pt = PointF(cx + cos(a) * r, cy - physics.pitch * ppd + sin(a) * r)
            pts.add(pt)
            tracers.add(Tracer(m[0], m[1], pt.x, pt.y, spec.bulletColor, TRACER_LIFE))
        }
        flash = FLASH_TIME
        onShot?.invoke(ShotEvent(spec, pts))
    }

    // ------------------------------------------------------------------ 3D math

    private fun prepare() {
        val base = min(width, height).toFloat()
        val dip = if (physics.reloading) sin(PI.toFloat() * physics.reloadProgress) else 0f
        val swayX = sin(time * 1.3f) * 1.2f
        val swayY = sin(time * 2.1f) * 0.8f

        val pitch = Math.toRadians((BASE_PITCH + physics.pitch + swayY - dip * 35f).toDouble()).toFloat()
        val yaw = Math.toRadians((BASE_YAW + swayX + dip * 10f).toDouble()).toFloat()
        cP = cos(pitch); sP = sin(pitch)
        cY = cos(yaw); sY = sin(yaw)

        sc = physics.spec.scale
        tY = -dip * 0.9f + sin(time * 2.1f) * 0.01f
        tZ = -physics.kick
        focal = base * 2.0f
        ox = width * 0.68f
        oy = height * 0.76f
    }

    /** Gun-local point -> camera space. */
    private fun xf(x0: Float, y0: Float, z0: Float, o: FloatArray) {
        val x = x0 * sc; val y = y0 * sc; val z = z0 * sc
        val y1 = y * cP + z * sP          // pitch (positive = muzzle up)
        val z1 = -y * sP + z * cP
        o[0] = x * cY + z1 * sY           // yaw
        o[1] = y1 + tY
        o[2] = -x * sY + z1 * cY + tZ
    }

    /** Rotate a direction (no scale / translation). */
    private fun rot(x: Float, y: Float, z: Float, o: FloatArray) {
        val y1 = y * cP + z * sP
        val z1 = -y * sP + z * cP
        o[0] = x * cY + z1 * sY
        o[1] = y1
        o[2] = -x * sY + z1 * cY
    }

    private fun muzzleScreen(out: FloatArray) {
        val s = physics.spec
        val p = FloatArray(3)
        xf(s.muzzleX, s.muzzleY, s.muzzleZ, p)
        val k = focal / (CAM + p[2])
        out[0] = ox + p[0] * k
        out[1] = oy - p[1] * k
    }

    private fun shade(color: Int, n: FloatArray): Int {
        val b = 0.45f + 0.55f * max(0f, n[0] * LX + n[1] * LY + n[2] * LZ)
        val r = min(255, (Color.red(color) * b).toInt())
        val g = min(255, (Color.green(color) * b).toInt())
        val bl = min(255, (Color.blue(color) * b).toInt())
        return Color.rgb(r, g, bl)
    }

    // ------------------------------------------------------------------ drawing

    private fun render(canvas: Canvas) {
        prepare()
        val spec = physics.spec
        val base = min(width, height).toFloat()

        faces.clear()
        val p = FloatArray(3)
        val c = FloatArray(3)
        val n = FloatArray(3)

        for (part in spec.parts) {
            for (f in 0 until 6) {
                val fn = FACE_N[f]
                rot(fn[0], fn[1], fn[2], n)
                xf(
                    part.cx + fn[0] * part.sx / 2f,
                    part.cy + fn[1] * part.sy / 2f,
                    part.cz + fn[2] * part.sz / 2f,
                    c
                )
                // back-face culling: skip faces turned away from the camera at (0, 0, -CAM)
                val vx = -c[0]; val vy = -c[1]; val vz = -CAM - c[2]
                if (n[0] * vx + n[1] * vy + n[2] * vz <= 0f) continue

                val face = Face(c[2], shade(part.color, n))
                val idx = FACE_IDX[f]
                for (k in 0 until 4) {
                    val i = idx[k]
                    val lx = part.cx + (if ((i and 1) != 0) 0.5f else -0.5f) * part.sx
                    val ly = part.cy + (if (((i shr 1) and 1) != 0) 0.5f else -0.5f) * part.sy
                    val lz = part.cz + (if (((i shr 2) and 1) != 0) 0.5f else -0.5f) * part.sz
                    xf(lx, ly, lz, p)
                    val s = focal / (CAM + p[2])
                    face.xs[k] = ox + p[0] * s
                    face.ys[k] = oy - p[1] * s
                }
                faces.add(face)
            }
        }

        // painter's algorithm: far faces first
        faces.sortByDescending { it.depth }
        for (face in faces) {
            path.reset()
            path.moveTo(face.xs[0], face.ys[0])
            for (k in 1 until 4) path.lineTo(face.xs[k], face.ys[k])
            path.close()
            fill.color = face.color
            canvas.drawPath(path, fill)
            canvas.drawPath(path, edge)
        }

        // tracers
        for (t in tracers) {
            val a = (t.life / TRACER_LIFE).coerceIn(0f, 1f)
            line.color = t.color
            line.alpha = (255 * a).toInt()
            line.strokeWidth = base * 0.006f
            canvas.drawLine(t.x0, t.y0, t.x1, t.y1, line)
        }

        // muzzle flash
        if (flash > 0f) {
            val m = FloatArray(2)
            muzzleScreen(m)
            val k = (flash / FLASH_TIME).coerceIn(0f, 1f)
            val r = base * 0.07f * k
            line.color = Color.argb(220, 255, 220, 120)
            line.strokeWidth = base * 0.01f
            for (i in 0 until 6) {
                val a = time * 30f + i * (PI.toFloat() / 3f)
                canvas.drawLine(m[0], m[1], m[0] + cos(a) * r * 1.8f, m[1] + sin(a) * r * 1.8f, line)
            }
            glow.color = Color.argb(120, 255, 200, 80);  canvas.drawCircle(m[0], m[1], r, glow)
            glow.color = Color.argb(200, 255, 240, 160); canvas.drawCircle(m[0], m[1], r * 0.6f, glow)
            glow.color = Color.WHITE;                    canvas.drawCircle(m[0], m[1], r * 0.3f, glow)
        }

        // ammo text
        if (showAmmo) {
            text.textSize = base * 0.04f
            val label = if (physics.reloading) "RELOADING" else "${physics.ammo} / ${spec.magSize}"
            canvas.drawText("${spec.name}  $label", width - base * 0.04f, base * 0.09f, text)
        }
    }

    companion object {
        private const val CAM = 7f
        private const val BASE_PITCH = 8f
        private const val BASE_YAW = -38f
        private const val TRACER_LIFE = 0.12f
        private const val FLASH_TIME = 0.06f

        // light direction (towards the camera), roughly normalised
        private const val LX = -0.30f
        private const val LY = 0.70f
        private const val LZ = -0.65f

        // box corner i: bit0 = +x, bit1 = +y, bit2 = +z
        private val FACE_IDX = arrayOf(
            intArrayOf(0, 1, 3, 2), intArrayOf(4, 5, 7, 6),
            intArrayOf(0, 2, 6, 4), intArrayOf(1, 3, 7, 5),
            intArrayOf(0, 1, 5, 4), intArrayOf(2, 3, 7, 6)
        )
        private val FACE_N = arrayOf(
            floatArrayOf(0f, 0f, -1f), floatArrayOf(0f, 0f, 1f),
            floatArrayOf(-1f, 0f, 0f), floatArrayOf(1f, 0f, 0f),
            floatArrayOf(0f, -1f, 0f), floatArrayOf(0f, 1f, 0f)
        )
    }
}
