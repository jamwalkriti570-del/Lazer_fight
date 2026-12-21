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
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class Weapon(val name: String, val dmg: Int, val cdMs: Long, val auto: Boolean, val margin: Float)

class Peer(
    var name: String,
    var kills: Int = 0,
    var deaths: Int = 0,
    var lastSeen: Long = 0L,
    var inGame: Boolean = false,
)

/** Draws crosshair, detected-person box, gun, HP bar, scoreboard and hit effects on top of the camera. */
class Overlay(ctx: Context) : View(ctx) {
    var box: RectF? = null
    var imgW = 1
    var imgH = 1
    var onTarget = false
    var hitUntil = 0L
    var flashUntil = 0L
    var fireAt = 0L
    var weapon = 0
    var hp = 100
    var lines: List<String> = emptyList()
    var msg = ""
    var aimX = 0f          // crosshair offset from centre (view px): gyro + recoil
    var aimY = 0f
    var spreadPx = 0f      // current bullet spread radius (view px)
    var ammo = 0
    var mag = 0
    var reloading = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)

    // Pre-rendered 3D pistol (2 frames side by side: normal, slide back). No live 3D = no lag.
    private val pistolBmp: Bitmap? = try {
        val bytes = Base64.decode(PISTOL_WEBP_B64, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (e: Exception) {
        null
    }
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

    private fun drawGun(c: Canvas, w: Float, h: Float, s: Float, now: Long) {
        val rec = (1f - (now - fireAt) / 140f).coerceIn(0f, 1f)
        val cx = w * 0.62f
        val by = h + rec * 28f * s
        var muzzleY = 0f
        var flashX = cx
        var flashY = 0f
        var flashSet = false
        val pb = pistolBmp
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
                part(c, cx, by, s, -34f, -130f, 34f, 0f, Color.parseColor("#2B2B33"))
                part(c, cx, by, s, -48f, -240f, 48f, -125f, Color.parseColor("#55565F"))
                part(c, cx, by, s, -30f, -262f, 30f, -240f, Color.parseColor("#3C3D45"))
                part(c, cx, by, s, -48f, -165f, 48f, -155f, Color.parseColor("#FF2D55"))
                part(c, cx, by, s, -5f, -276f, 5f, -262f, Color.parseColor("#FF2D55"))
                muzzleY = -280f
            }
            1 -> { // rifle
                part(c, cx, by, s, -9f, -350f, 9f, -230f, Color.parseColor("#2B2B33"))
                part(c, cx, by, s, -30f, -240f, 30f, -140f, Color.parseColor("#4A4B54"))
                part(c, cx, by, s, -46f, -150f, 46f, -30f, Color.parseColor("#3A3B44"))
                part(c, cx, by, s, -20f, -40f, 20f, 0f, Color.parseColor("#25262C"))
                part(c, cx, by, s, -46f, -105f, 46f, -95f, Color.parseColor("#00E5FF"))
                part(c, cx, by, s, -6f, -366f, 6f, -350f, Color.parseColor("#FF2D55"))
                muzzleY = -370f
            }
            else -> { // shotgun
                part(c, cx, by, s, -30f, -340f, -6f, -170f, Color.parseColor("#2B2B33"))
                part(c, cx, by, s, 6f, -340f, 30f, -170f, Color.parseColor("#2B2B33"))
                part(c, cx, by, s, -48f, -215f, 48f, -150f, Color.parseColor("#6B4A2B"))
                part(c, cx, by, s, -44f, -150f, 44f, 0f, Color.parseColor("#3A3B44"))
                part(c, cx, by, s, -5f, -356f, 5f, -340f, Color.parseColor("#FF2D55"))
                muzzleY = -360f
            }
        }
        if (now - fireAt < 70) {
            p.style = Paint.Style.FILL
            p.color = Color.parseColor("#FFD54F")
            val fy = if (flashSet) flashY else by + (muzzleY - 14f) * s
            c.drawCircle(flashX, fy, 30f * s, p)
            p.color = Color.parseColor("#FFFFFF")
            c.drawCircle(flashX, fy, 14f * s, p)
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val s = h / 720f
        val now = SystemClock.uptimeMillis()

        box?.let { b ->
            // camera image is shown with "fill center": scale and crop to the view
            val k = maxOf(w / imgW, h / imgH)
            val dx = (w - imgW * k) / 2f
            val dy = (h - imgH * k) / 2f
            p.style = Paint.Style.STROKE
            p.strokeWidth = 5f
            p.color = if (onTarget) Color.GREEN else Color.YELLOW
            c.drawRect(b.left * k + dx, b.top * k + dy, b.right * k + dx, b.bottom * k + dy, p)
        }

        // crosshair
        val cx = w / 2f
        val cy = h / 2f
        p.style = Paint.Style.STROKE
        p.strokeWidth = 4f
        p.color = if (now < hitUntil) Color.RED else Color.WHITE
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

        // HP bar (top center)
        val f = (hp / 100f).coerceIn(0f, 1f)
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
    private var hp = 100
    private var alive = true
    private var kills = 0
    private var deaths = 0
    private var firing = false
    private var nextShot = 0L
    private var msgUntil = 0L
    private var targetId: String? = null
    private var inGame = false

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

    @Volatile private var lastBox: RectF? = null
    @Volatile private var lastBoxTime = 0L
    @Volatile private var lastW = 1
    @Volatile private var lastH = 1
    private var lastAnalysis = 0L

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

    private fun buildLobby(): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        row.setBackgroundColor(Color.parseColor("#0B0F1A"))
        row.setPadding(dp(32), dp(16), dp(32), dp(16))

        val left = LinearLayout(this)
        left.orientation = LinearLayout.VERTICAL
        left.gravity = Gravity.CENTER_VERTICAL

        val title = TextView(this)
        title.text = "LASER TAG AR"
        title.setTextColor(Color.parseColor("#00E5FF"))
        title.textSize = 30f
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

        startBtn = flatBtn("START GAME", Color.parseColor("#FF2D55"))
        startBtn.textSize = 18f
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
        right.addView(lbl, LinearLayout.LayoutParams(-2, -2))
        lobbyPlayers = TextView(this)
        lobbyPlayers.setTextColor(Color.WHITE)
        lobbyPlayers.textSize = 18f
        right.addView(lobbyPlayers, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, 0) })
        val credit = TextView(this)
        credit.text = "Pistol 3D model: \"Pistol\" by DJMaesen (CC BY 4.0), sketchfab.com"
        credit.setTextColor(Color.GRAY)
        credit.textSize = 10f
        right.addView(credit, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(20), 0, 0) })

        row.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(right, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(32), 0, 0, 0) })
        return row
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
            if (inGame && alive) {
                val limX = overlay.width * 0.3f
                val limY = overlay.height * 0.3f
                gyroX = (gyroX + dx).coerceIn(-limX, limX)
                gyroY = (gyroY + dy).coerceIn(-limY, limY)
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
        sb.append("• ").append(myName).append(" (you)\n")
        for ((_, p) in peers) {
            sb.append("• ").append(p.name)
            if (p.inGame) sb.append(" (playing)")
            sb.append("\n")
        }
        if (peers.isEmpty()) sb.append("\nWaiting for others on the same Wi-Fi...")
        lobbyPlayers.text = sb.toString()
        startBtn.text = if (peers.values.any { it.inGame }) "JOIN GAME" else "START GAME"
    }

    private fun onStartClicked() {
        myName = cleanName(nameEdit.text.toString())
        if (peers.values.none { it.inGame }) {
            repeat(3) { send("START|$myId") }
        }
        startGame()
    }

    private fun startGame() {
        if (inGame) return
        inGame = true
        hp = 100
        alive = true
        kills = 0
        deaths = 0
        guns.forEach { it.refill() }
        gyroX = 0f
        gyroY = 0f
        if (gyroOn) gyro.start()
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

    // ------------------------------------------------------------ camera + detection
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.targetRotation = previewView.display?.rotation ?: Surface.ROTATION_90
            analysis.setAnalyzer(camExec) { proxy ->
                val now = SystemClock.uptimeMillis()
                val media = proxy.image
                if (media == null || now - lastAnalysis < 120) {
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
                        val pts = pose.allPoseLandmarks.filter { it.inFrameLikelihood > 0.5f }
                        if (pts.size >= 5) {
                            val l = pts.minOf { it.position.x }
                            val r = pts.maxOf { it.position.x }
                            val t = pts.minOf { it.position.y }
                            val b = pts.maxOf { it.position.y }
                            lastBox = RectF(l, t, r, b)
                            lastW = w
                            lastH = h
                            lastBoxTime = SystemClock.uptimeMillis()
                        } else {
                            lastBox = null
                        }
                    }
                    .addOnCompleteListener { proxy.close() }
            }
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }, ContextCompat.getMainExecutor(this))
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

    private fun cycleTarget() {
        val ids = peers.keys.sorted()
        if (ids.isEmpty()) {
            say("No other players found")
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
                baseSpreadPx = 3f, spreadPerShotPx = 6f, maxSpreadPx = 30f, spreadRecoverPerSec = 60f,
                recoilUpPx = 22f, recoilSidePx = 5f, recoilRecoverPerSec = 110f
            )
            "Rifle" -> GunController.Config(
                fireRateRpm = rpm, magSize = 30, reloadMs = 2000, fullAuto = w.auto,
                baseSpreadPx = 5f, spreadPerShotPx = 3f, maxSpreadPx = 45f, spreadRecoverPerSec = 70f,
                recoilUpPx = 9f, recoilSidePx = 5f, recoilRecoverPerSec = 90f
            )
            else -> GunController.Config( // Shotgun
                fireRateRpm = rpm, magSize = 6, reloadMs = 2600, fullAuto = w.auto,
                baseSpreadPx = 18f, spreadPerShotPx = 10f, maxSpreadPx = 50f, spreadRecoverPerSec = 60f,
                recoilUpPx = 40f, recoilSidePx = 10f, recoilRecoverPerSec = 100f
            )
        }
    }

    /** GunController se shot aaya: dx, dy = recoil + spread offset (720p-scale px). */
    private fun onGunShot(dx: Float, dy: Float) {
        if (!inGame || !alive) return
        val now = SystemClock.uptimeMillis()
        val w = weapons[weapon]
        overlay.fireAt = now
        val b = lastBox
        val tgt = targetId
        if (b != null && tgt != null && now - lastBoxTime < 500) {
            val sc = overlay.height / 720f
            val pt = overlay.toImagePoint(gyroX + dx * sc, gyroY + dy * sc)
            val r = RectF(b)
            r.inset(-r.width() * w.margin, -r.height() * w.margin)
            if (r.contains(pt.x, pt.y)) {
                overlay.hitUntil = now + 150
                send("HIT|$myId|$tgt|${w.dmg}")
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

    /** ~60 FPS: recoil/spread recover, gyro recenter, crosshair redraw. */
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
                    // crosshair dheere centre ki taraf wapas aaye
                    val back = 80f * dt
                    gyroX = if (gyroX > back) gyroX - back else if (gyroX < -back) gyroX + back else 0f
                    gyroY = if (gyroY > back) gyroY - back else if (gyroY < -back) gyroY + back else 0f
                    syncAim()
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

    private fun loop() {
        val now = SystemClock.uptimeMillis()
        tick++
        if (tick % 20 == 0) {
            if (!inGame) myName = cleanName(nameEdit.text.toString())
            send("HI|$myId|$myName|${if (inGame) 1 else 0}")
        }
        peers.entries.removeIf { now - it.value.lastSeen > 6000 }

        if (!inGame) {
            if (tick % 10 == 0) updateLobby()
            return
        }

        if (targetId == null || !peers.containsKey(targetId!!)) targetId = peers.keys.sorted().firstOrNull()

        val b = lastBox
        if (b != null && now - lastBoxTime < 500) {
            overlay.box = b
            overlay.imgW = lastW
            overlay.imgH = lastH
            val r = RectF(b)
            val m = weapons[weapon].margin
            r.inset(-r.width() * m, -r.height() * m)
            val pt = overlay.toImagePoint(overlay.aimX, overlay.aimY)
            overlay.onTarget = r.contains(pt.x, pt.y)
        } else {
            overlay.box = null
            overlay.onTarget = false
        }

        val lines = ArrayList<String>()
        lines.add("$myName  $kills / $deaths")
        for ((_, p) in peers) lines.add("${p.name}  ${p.kills} / ${p.deaths}")
        if (peers.isEmpty()) lines.add("Waiting for players...")
        overlay.lines = lines
        overlay.hp = hp
        overlay.weapon = weapon
        if (now > msgUntil) overlay.msg = ""
        targetBtn.text = "Target: " + (targetId?.let { peers[it]?.name } ?: "-")
        overlay.invalidate()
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
            }
            "START" -> {
                if (p[1] == myId) return
                if (!inGame) startGame()
            }
            "HIT" -> {
                if (!inGame || p.size < 4 || p[2] != myId || !alive) return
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
                        hp = 100
                        alive = true
                        guns.forEach { it.refill() }
                        say("Go!")
                    }, 3000)
                }
            }
            "DEAD" -> {
                if (!inGame || p.size < 3 || p[1] == myId) return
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
