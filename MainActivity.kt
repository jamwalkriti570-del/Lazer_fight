package com.example.lasertag

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG)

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
        when (weapon) {
            0 -> { // pistol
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
            c.drawCircle(cx, by + (muzzleY - 14f) * s, 30f * s, p)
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
        c.drawCircle(cx, cy, 36f * s, p)
        c.drawLine(cx - 64f * s, cy, cx - 18f * s, cy, p)
        c.drawLine(cx + 18f * s, cy, cx + 64f * s, cy, p)
        c.drawLine(cx, cy - 64f * s, cx, cy - 18f * s, p)
        c.drawLine(cx, cy + 18f * s, cx, cy + 64f * s, p)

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
                    tryFire()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> firing = false
            }
            true
        }
        return b
    }

    private fun selectWeapon(i: Int) {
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
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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

    private fun tryFire() {
        if (!inGame) return
        val now = SystemClock.uptimeMillis()
        val w = weapons[weapon]
        if (!alive || now < nextShot) return
        nextShot = now + w.cdMs
        overlay.fireAt = now
        vibrate(25)
        val b = lastBox
        val tgt = targetId
        if (b != null && tgt != null && now - lastBoxTime < 500) {
            val r = RectF(b)
            r.inset(-r.width() * w.margin, -r.height() * w.margin)
            if (r.contains(lastW / 2f, lastH / 2f)) {
                overlay.hitUntil = now + 150
                send("HIT|$myId|$tgt|${w.dmg}")
            }
        }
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

        if (firing && weapons[weapon].auto) tryFire()
        if (targetId == null || !peers.containsKey(targetId!!)) targetId = peers.keys.sorted().firstOrNull()

        val b = lastBox
        if (b != null && now - lastBoxTime < 500) {
            overlay.box = b
            overlay.imgW = lastW
            overlay.imgH = lastH
            val r = RectF(b)
            val m = weapons[weapon].margin
            r.inset(-r.width() * m, -r.height() * m)
            overlay.onTarget = r.contains(lastW / 2f, lastH / 2f)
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
                    deaths++
                    val killer = p[1]
                    peers[killer]?.let { it.kills++ }
                    send("DEAD|$myId|$killer")
                    say("You got tagged! Respawning...")
                    handler.postDelayed({
                        hp = 100
                        alive = true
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
        try { socket?.close() } catch (_: Exception) {}
        detector.close()
        super.onDestroy()
    }
}
