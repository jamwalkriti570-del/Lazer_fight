package com.example.lasertag

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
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

class Peer(var name: String, var kills: Int = 0, var deaths: Int = 0, var lastSeen: Long = 0L)

/** Draws crosshair, detected-person box, HP, scoreboard and hit effects on top of the camera. */
class Overlay(ctx: Context) : View(ctx) {
    var box: RectF? = null
    var imgW = 1
    var imgH = 1
    var onTarget = false
    var hitUntil = 0L
    var flashUntil = 0L
    var lines: List<String> = emptyList()
    var msg = ""
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val now = SystemClock.uptimeMillis()

        box?.let { b ->
            // camera image is shown with "fill center": scale and crop to the view
            val s = maxOf(w / imgW, h / imgH)
            val dx = (w - imgW * s) / 2f
            val dy = (h - imgH * s) / 2f
            p.style = Paint.Style.STROKE
            p.strokeWidth = 5f
            p.color = if (onTarget) Color.GREEN else Color.YELLOW
            c.drawRect(b.left * s + dx, b.top * s + dy, b.right * s + dx, b.bottom * s + dy, p)
        }

        // crosshair
        val cx = w / 2f
        val cy = h / 2f
        p.style = Paint.Style.STROKE
        p.strokeWidth = 4f
        p.color = if (now < hitUntil) Color.RED else Color.WHITE
        c.drawCircle(cx, cy, 40f, p)
        c.drawLine(cx - 70f, cy, cx - 20f, cy, p)
        c.drawLine(cx + 20f, cy, cx + 70f, cy, p)
        c.drawLine(cx, cy - 70f, cx, cy - 20f, p)
        c.drawLine(cx, cy + 20f, cx, cy + 70f, p)

        if (now < flashUntil) {
            p.style = Paint.Style.FILL
            p.color = Color.argb(110, 255, 0, 0)
            c.drawRect(0f, 0f, w, h, p)
        }

        p.style = Paint.Style.FILL
        p.color = Color.WHITE
        p.textSize = 38f
        p.setShadowLayer(6f, 0f, 0f, Color.BLACK)
        var y = 70f
        for (l in lines) {
            c.drawText(l, 24f, y, p)
            y += 46f
        }
        if (msg.isNotEmpty()) {
            p.textAlign = Paint.Align.CENTER
            p.textSize = 46f
            c.drawText(msg, w / 2f, h * 0.25f, p)
            p.textAlign = Paint.Align.LEFT
        }
    }
}

class MainActivity : ComponentActivity() {
    private val port = 24681
    private val myId = UUID.randomUUID().toString().substring(0, 6)
    private val myName = "Player" + Random.nextInt(10, 99)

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
    private lateinit var targetBtn: Button
    private lateinit var weaponBtn: Button
    private val handler = Handler(Looper.getMainLooper())
    private var tick = 0

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startCamera() else Toast.makeText(this, "Camera permission is needed", Toast.LENGTH_LONG).show()
        }

    private val detector = PoseDetection.getClient(
        PoseDetectorOptions.Builder().setDetectorMode(PoseDetectorOptions.STREAM_MODE).build()
    )

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = FrameLayout(this)
        previewView = PreviewView(this)
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        overlay = Overlay(this)
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        val fire = Button(this).apply {
            text = "FIRE"
            textSize = 24f
            setOnTouchListener { _, e ->
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        firing = true
                        tryFire()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> firing = false
                }
                true
            }
        }
        root.addView(fire, FrameLayout.LayoutParams(dp(130), dp(130), Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, dp(24), dp(40))
        })

        weaponBtn = Button(this).apply {
            text = weapons[weapon].name
            setOnClickListener {
                weapon = (weapon + 1) % weapons.size
                text = weapons[weapon].name
            }
        }
        root.addView(weaponBtn, FrameLayout.LayoutParams(dp(130), dp(56), Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(24), 0, 0, dp(110))
        })

        targetBtn = Button(this).apply {
            text = "Target: -"
            setOnClickListener { cycleTarget() }
        }
        root.addView(targetBtn, FrameLayout.LayoutParams(dp(130), dp(56), Gravity.BOTTOM or Gravity.START).apply {
            setMargins(dp(24), 0, 0, dp(40))
        })

        setContentView(root)

        startNet()
        handler.post(object : Runnable {
            override fun run() {
                loop()
                if (running) handler.postDelayed(this, 50)
            }
        })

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
        val now = SystemClock.uptimeMillis()
        val w = weapons[weapon]
        if (!alive || now < nextShot) return
        nextShot = now + w.cdMs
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
        if (firing && weapons[weapon].auto) tryFire()

        if (tick % 30 == 0) send("HI|$myId|$myName")
        peers.entries.removeIf { now - it.value.lastSeen > 6000 }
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
        lines.add("HP $hp   ${weapons[weapon].name}")
        lines.add("$myName  $kills / $deaths")
        for ((_, p) in peers) lines.add("${p.name}  ${p.kills} / ${p.deaths}")
        if (peers.isEmpty()) lines.add("Waiting for players on same Wi-Fi...")
        overlay.lines = lines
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
            }
            "HIT" -> {
                if (p.size < 4 || p[2] != myId || !alive) return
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
                if (p.size < 3 || p[1] == myId) return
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
    private fun send(msg: String) {
        netExec.execute {
            try {
                val d = msg.toByteArray()
                socket?.send(DatagramPacket(d, d.size, InetAddress.getByName("255.255.255.255"), port))
            } catch (_: Exception) {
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
                bind(InetSocketAddress(port))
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
