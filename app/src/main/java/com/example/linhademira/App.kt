package com.example.linhademira

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// ---------------------------------------------------------------
// Tela inicial: liga e desliga o overlay
// ---------------------------------------------------------------
class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        val info = TextView(this).apply {
            textSize = 16f
            text = "Linha de mira com rebatidas.\n" +
                "Use em jogos offline, modo treino ou contra a IA.\n\n" +
                "1. Toque em Ativar overlay (na primeira vez, libere " +
                "\"Exibir sobre outros apps\", volte e toque de novo).\n" +
                "2. Abra o jogo.\n" +
                "3. No painel flutuante, toque em Ajustar e arraste:\n" +
                "   - bolinha branca: a bola branca do jogo\n" +
                "   - bolinha verde: a direção da tacada\n" +
                "   - bolinhas azuis: cantos da área jogável da mesa\n" +
                "4. Toque em Jogar: os toques voltam a funcionar no jogo."
        }
        val start = Button(this).apply {
            text = "Ativar overlay"
            setOnClickListener { startOverlay() }
        }
        val stop = Button(this).apply {
            text = "Desativar overlay"
            setOnClickListener {
                stopService(Intent(this@MainActivity, OverlayService::class.java))
            }
        }
        root.addView(info)
        root.addView(start)
        root.addView(stop)
        setContentView(root)
    }

    private fun startOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "Ative \"Exibir sobre outros apps\" para este app e volte.",
                Toast.LENGTH_LONG
            ).show()
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        startForegroundService(Intent(this, OverlayService::class.java))
        Toast.makeText(this, "Overlay ativo. Abra o jogo.", Toast.LENGTH_SHORT).show()
    }
}

// ---------------------------------------------------------------
// Serviço que mantém o overlay e o painel flutuante na tela
// ---------------------------------------------------------------
class OverlayService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.linhademira.STOP"
    }

    private lateinit var wm: WindowManager
    private var aimView: AimOverlayView? = null
    private var panel: View? = null
    private lateinit var aimParams: WindowManager.LayoutParams
    private lateinit var panelParams: WindowManager.LayoutParams
    private var adjust = false

    private val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startAsForeground()
        if (aimView == null) showOverlay()
        return START_NOT_STICKY
    }

    private fun startAsForeground() {
        val channelId = "overlay"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "Overlay", NotificationManager.IMPORTANCE_LOW)
        )
        val stopPi = PendingIntent.getService(
            this, 0,
            Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "Parar",
            stopPi
        ).build()
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("Linha de mira ativa")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .addAction(stopAction)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
    }

    private fun showOverlay() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        // Camada da linha (por padrão não captura toques)
        val view = AimOverlayView(this)
        aimView = view
        aimParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        wm.addView(view, aimParams)

        // Painel de botões
        val themed = ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault)
        val row = LinearLayout(themed).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.argb(150, 0, 0, 0))
        }
        fun mk(label: String, onClick: (Button) -> Unit): Button {
            val b = Button(themed)
            b.text = label
            b.textSize = 12f
            b.setAllCaps(false)
            b.minWidth = 0
            b.minimumWidth = 0
            b.minHeight = 0
            b.minimumHeight = 0
            b.setOnClickListener { onClick(b) }
            row.addView(b)
            return b
        }

        val density = resources.displayMetrics.density
        mk("Ajustar") { b ->
            adjust = !adjust
            view.adjustMode = adjust
            aimParams.flags = if (adjust) baseFlags
            else baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            wm.updateViewLayout(view, aimParams)
            b.text = if (adjust) "Jogar" else "Ajustar"
        }
        mk("-") { view.changeRadius(-1f * density) }
        mk("+") { view.changeRadius(1f * density) }
        mk("\u21C5") {
            panelParams.gravity =
                if (panelParams.gravity and Gravity.BOTTOM == Gravity.BOTTOM)
                    Gravity.TOP or Gravity.START
                else Gravity.BOTTOM or Gravity.START
            wm.updateViewLayout(row, panelParams)
        }
        mk("Sair") { stopSelf() }

        panel = row
        panelParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        wm.addView(row, panelParams)
    }

    override fun onDestroy() {
        aimView?.let { wm.removeView(it) }
        panel?.let { wm.removeView(it) }
        aimView = null
        panel = null
        super.onDestroy()
    }
}

// ---------------------------------------------------------------
// View que calcula e desenha a linha com rebatidas
// ---------------------------------------------------------------
class AimOverlayView(context: Context) : View(context) {

    private val d = resources.displayMetrics.density
    private val prefs = context.getSharedPreferences("aim", Context.MODE_PRIVATE)
    private val maxBounces = 6

    private val ball = PointF()   // centro da bola branca
    private val aim = PointF()    // ponto que define a direção
    private val tl = PointF()     // canto superior esquerdo da área jogável
    private val br = PointF()     // canto inferior direito da área jogável

    var ballRadius = 14f * d
        private set
    private var orient = "P"
    private var dragging: PointF? = null

    var adjustMode = false
        set(value) {
            field = value
            invalidate()
        }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 0, 255, 120)
        strokeWidth = 3f * d
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 255, 255, 255)
        strokeWidth = 2f * d
        style = Paint.Style.STROKE
    }
    private val tablePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 0, 200, 255)
        strokeWidth = 2f * d
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }
    private val ballHandle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 255, 255, 255); style = Paint.Style.FILL
    }
    private val aimHandle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 0, 255, 120); style = Paint.Style.FILL
    }
    private val cornerHandle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 0, 170, 255); style = Paint.Style.FILL
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        orient = if (w > h) "L" else "P"
        load("ball", 0.50f, 0.50f, ball, w, h)
        load("aim", 0.70f, 0.40f, aim, w, h)
        load("tl", 0.12f, 0.20f, tl, w, h)
        load("br", 0.88f, 0.85f, br, w, h)
        ballRadius = prefs.getFloat("${orient}_r", 14f * d)
    }

    private fun load(name: String, dx: Float, dy: Float, p: PointF, w: Int, h: Int) {
        p.set(
            prefs.getFloat("${orient}_$name.x", dx) * w,
            prefs.getFloat("${orient}_$name.y", dy) * h
        )
    }

    private fun save() {
        if (width == 0 || height == 0) return
        val ed = prefs.edit()
        fun put(name: String, p: PointF) {
            ed.putFloat("${orient}_$name.x", p.x / width)
            ed.putFloat("${orient}_$name.y", p.y / height)
        }
        put("ball", ball); put("aim", aim); put("tl", tl); put("br", br)
        ed.putFloat("${orient}_r", ballRadius)
        ed.apply()
    }

    fun changeRadius(delta: Float) {
        ballRadius = max(4f * d, ballRadius + delta)
        save()
        invalidate()
    }

    private fun computePath(sx: Float, sy: Float, dx0: Float, dy0: Float): List<PointF> {
        val l = min(tl.x, br.x) + ballRadius
        val r = max(tl.x, br.x) - ballRadius
        val t = min(tl.y, br.y) + ballRadius
        val b = max(tl.y, br.y) - ballRadius

        var px = sx
        var py = sy
        var dx = dx0
        var dy = dy0
        val out = ArrayList<PointF>()
        out.add(PointF(px, py))

        for (i in 0..maxBounces) {
            val tx = when {
                dx > 1e-6f -> (r - px) / dx
                dx < -1e-6f -> (l - px) / dx
                else -> Float.MAX_VALUE
            }
            val ty = when {
                dy > 1e-6f -> (b - py) / dy
                dy < -1e-6f -> (t - py) / dy
                else -> Float.MAX_VALUE
            }
            val step = min(tx, ty)
            if (step == Float.MAX_VALUE || step < 0f) break

            px += dx * step
            py += dy * step
            out.add(PointF(px, py))

            if (tx <= ty) dx = -dx
            if (ty <= tx) dy = -dy
        }
        return out
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0) return

        if (adjustMode) {
            canvas.drawRect(
                min(tl.x, br.x), min(tl.y, br.y),
                max(tl.x, br.x), max(tl.y, br.y), tablePaint
            )
            canvas.drawCircle(ball.x, ball.y, 22f * d, ballHandle)
            canvas.drawCircle(aim.x, aim.y, 22f * d, aimHandle)
            canvas.drawCircle(tl.x, tl.y, 22f * d, cornerHandle)
            canvas.drawCircle(br.x, br.y, 22f * d, cornerHandle)
        }

        val dx = aim.x - ball.x
        val dy = aim.y - ball.y
        val len = hypot(dx, dy)
        if (len < 1f) return

        val pts = computePath(ball.x, ball.y, dx / len, dy / len)
        for (i in 0 until pts.size - 1) {
            canvas.drawLine(pts[i].x, pts[i].y, pts[i + 1].x, pts[i + 1].y, linePaint)
        }
        for (p in pts) {
            canvas.drawCircle(p.x, p.y, ballRadius, ghostPaint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!adjustMode) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val handles = listOf(ball, aim, tl, br)
                val hit = handles.minByOrNull { hypot(it.x - e.x, it.y - e.y) }
                if (hit != null && hypot(hit.x - e.x, hit.y - e.y) < 60f * d) {
                    dragging = hit
                    return true
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                val p = dragging
                if (p != null) {
                    p.set(e.x, e.y)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging != null) save()
                dragging = null
                return true
            }
        }
        return dragging != null
    }
}
