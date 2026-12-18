package br.com.tfeventos.jarvis

import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.content.res.ResourcesCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private val P_CYAN = Color.rgb(0, 229, 255)
private val P_BLUE = Color.rgb(47, 107, 255)
private val P_VIOLET = Color.rgb(155, 92, 255)
private val P_GOLD = Color.rgb(255, 182, 39)

/**
 * A barra de "Ouvindo..." no estilo Bixby: sobe na parte de baixo da tela, por cima de qualquer app,
 * com o reator animado, o que está acontecendo (ouvindo, pensando, falando) e as ondas do som.
 * Tocar abre o TF Jarvis; arrastar para baixo encerra a conversa.
 */
@SuppressLint("ViewConstructor")
class PillView(
    context: Context,
    private val onTap: () -> Unit,
    private val onDismiss: () -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(242, 13, 16, 23) }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.4f)
    }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val core = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(80, 255, 255, 255) }
    private val big = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(232, 238, 242)
        textSize = dp(20f)
        typeface = font(R.font.rajdhani_semibold)
    }
    private val caption = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(232, 238, 242)
        textSize = dp(17f)
        typeface = font(R.font.rajdhani_semibold)
    }
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(9.5f)
        typeface = font(R.font.orbitron)
        letterSpacing = 0.12f
    }

    private val rect = RectF()
    private val arc = RectF()
    private val bars = FloatArray(4)
    private val gradMatrix = Matrix()
    private var gradient: LinearGradient? = null
    private val born = SystemClock.uptimeMillis()
    private var running = false
    private var downX = 0f
    private var downY = 0f

    private fun font(id: Int): Typeface = try {
        ResourcesCompat.getFont(context, id) ?: Typeface.DEFAULT_BOLD
    } catch (e: Exception) {
        Typeface.DEFAULT_BOLD
    }

    fun start() {
        running = true
        postInvalidateOnAnimation()
    }

    fun stop() {
        running = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        gradient = LinearGradient(
            0f, 0f, max(1, w).toFloat(), 0f,
            intArrayOf(P_CYAN, P_BLUE, P_VIOLET, P_CYAN), null, Shader.TileMode.MIRROR
        )
    }

    private fun accent(phase: Phase): Int = when (phase) {
        Phase.THINKING -> P_VIOLET
        Phase.EXECUTING -> P_GOLD
        Phase.CONNECTING -> P_BLUE
        else -> P_CYAN
    }

    private fun status(phase: Phase): String = when (phase) {
        Phase.CONNECTING -> "Conectando..."
        Phase.LISTENING -> "Ouvindo..."
        Phase.THINKING -> "Pensando..."
        Phase.EXECUTING -> "Executando..."
        Phase.SPEAKING -> "Falando..."
        else -> "Em espera"
    }

    override fun onDraw(canvas: Canvas) {
        val t = (SystemClock.uptimeMillis() - born) / 1000f
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(10f)
        rect.set(pad, pad, w - pad, h - pad)
        val r = rect.height() / 2f
        val phase = Hub.phase.value
        val color = accent(phase)
        val level = when (phase) {
            Phase.SPEAKING -> Hub.outLevel.value
            Phase.LISTENING -> Hub.micLevel.value
            else -> 0f
        }.coerceIn(0f, 1f)

        // brilho em volta (degradê ciano > azul > violeta correndo devagar)
        val g = gradient
        if (g != null) {
            gradMatrix.setTranslate((t * dp(60f)) % (w * 2), 0f)
            g.setLocalMatrix(gradMatrix)
            glow.shader = g
            border.shader = g
        }
        val pulse = 0.75f + 0.25f * sin(t * 2.4f) + level * 0.6f
        for ((sw, al) in listOf(dp(9f) to 26, dp(5f) to 54, dp(2.5f) to 110)) {
            glow.strokeWidth = sw
            glow.alpha = (al * pulse).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(rect, r, r, glow)
        }
        canvas.drawRoundRect(rect, r, r, body)
        border.alpha = 230
        canvas.drawRoundRect(rect, r, r, border)

        // alça (como na Bixby)
        val hw = dp(15f)
        canvas.drawRoundRect(w / 2 - hw, rect.top + dp(5f), w / 2 + hw, rect.top + dp(8.5f), dp(2f), dp(2f), handle)

        // mini reator
        val cx = rect.left + r + dp(4f)
        val cy = rect.centerY()
        val rr = r * 0.62f
        ring.color = color
        ring.alpha = 150
        ring.strokeWidth = dp(1.5f)
        canvas.drawCircle(cx, cy, rr, ring)
        ring.alpha = 255
        ring.strokeWidth = dp(2.4f)
        arc.set(cx - rr * 0.74f, cy - rr * 0.74f, cx + rr * 0.74f, cy + rr * 0.74f)
        val spin = (t * (if (phase == Phase.THINKING || phase == Phase.CONNECTING) 260f else 110f)) % 360f
        for (i in 0 until 3) canvas.drawArc(arc, spin + i * 120f, 64f, false, ring)
        val coreR = rr * (0.34f + 0.22f * level + 0.04f * sin(t * 5f))
        core.shader = RadialGradient(
            cx, cy, max(1f, coreR * 1.6f),
            intArrayOf(Color.WHITE, color, Color.TRANSPARENT), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, coreR * 1.6f, core)

        // ondas do som (4 barras)
        val bw = dp(5f)
        val gap = dp(5f)
        val barsRight = rect.right - r * 0.75f
        val barsLeft = barsRight - (bw * 4 + gap * 3)
        val maxH = rect.height() * 0.52f
        val minH = dp(6f)
        val colors = intArrayOf(P_VIOLET, P_BLUE, P_CYAN, P_BLUE)
        for (i in 0 until 4) {
            val wave = 0.55f + 0.45f * sin(t * 9f + i * 1.7f)
            val idle = if (phase == Phase.THINKING || phase == Phase.CONNECTING || phase == Phase.EXECUTING) {
                0.18f + 0.14f * sin(t * 4f + i * 0.9f)
            } else {
                0.05f
            }
            val target = minH + (maxH - minH) * max(idle, level * wave)
            bars[i] += (target - bars[i]) * 0.35f
            val bh = max(minH, bars[i])
            val x = barsLeft + i * (bw + gap)
            bar.color = colors[i]
            canvas.drawRoundRect(x, cy - bh / 2, x + bw, cy + bh / 2, bw / 2, bw / 2, bar)
        }

        // textos
        val textLeft = cx + rr + dp(14f)
        val textWidth = max(dp(40f), barsLeft - dp(12f) - textLeft)
        val user = Hub.userCaption.value
        val said = Hub.jarvisCaption.value
        val cap = when (phase) {
            Phase.SPEAKING -> said
            Phase.LISTENING, Phase.THINKING -> user
            Phase.EXECUTING -> said.ifBlank { user }
            else -> ""
        }.trim()
        if (cap.isEmpty()) {
            val s = TextUtils.ellipsize(status(phase), big, textWidth, TextUtils.TruncateAt.END)
            canvas.drawText(s, 0, s.length, textLeft, cy + big.textSize * 0.34f, big)
        } else {
            small.color = color
            val label = Hub.names.value.short + " · " + status(phase).removeSuffix("...").uppercase()
            val l = TextUtils.ellipsize(label, small, textWidth, TextUtils.TruncateAt.END)
            canvas.drawText(l, 0, l.length, textLeft, cy - dp(5f), small)
            // mostra o fim da frase (as palavras mais recentes), como a Bixby
            val c = TextUtils.ellipsize(cap.replace('\n', ' '), caption, textWidth, TextUtils.TruncateAt.START)
            canvas.drawText(c, 0, c.length, textLeft, cy + dp(15f), caption)
        }

        if (running) postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
            }
            MotionEvent.ACTION_UP -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (dy > dp(28f)) {
                    onDismiss()
                } else if (abs(dx) < dp(14f) && abs(dy) < dp(14f)) {
                    performClick()
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        onTap()
        return true
    }

    companion object {
        /** Altura da barra (com a margem do brilho). */
        fun heightPx(context: Context): Int = (84 * context.resources.displayMetrics.density).toInt()

        @SuppressLint("DiscouragedApi", "InternalInsetResource")
        fun bottomOffsetPx(context: Context): Int {
            val res = context.resources
            val id = res.getIdentifier("navigation_bar_height", "dimen", "android")
            val nav = if (id > 0) res.getDimensionPixelSize(id) else 0
            return nav + (10 * res.displayMetrics.density).toInt()
        }
    }
}

/** Mostra/esconde a barra por cima dos outros apps (precisa de "Aparecer sobre outros apps"). */
class PillOverlay(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var view: PillView? = null

    val showing: Boolean
        get() = view != null

    fun show(onTap: () -> Unit, onDismiss: () -> Unit): Boolean {
        if (view != null) return true
        if (!Settings.canDrawOverlays(context)) return false
        val v = PillView(context, onTap, onDismiss)
        val dm = context.resources.displayMetrics
        val side = (6 * dm.density).toInt()
        val lp = WindowManager.LayoutParams(
            min(dm.widthPixels, dm.heightPixels) - side * 2,
            PillView.heightPx(context),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = PillView.bottomOffsetPx(context)
        }
        return try {
            wm.addView(v, lp)
            view = v
            v.alpha = 0f
            v.translationY = 60 * dm.density
            v.animate().alpha(1f).translationY(0f).setDuration(240).start()
            v.start()
            true
        } catch (e: Exception) {
            false
        }
    }

    fun hide() {
        val v = view ?: return
        view = null
        v.animate().alpha(0f).translationY(60 * context.resources.displayMetrics.density).setDuration(180)
            .withEndAction {
                v.stop()
                try {
                    wm.removeView(v)
                } catch (e: Exception) {
                    // já saiu
                }
            }.start()
    }
}

/**
 * Com o celular bloqueado: acende a tela e mostra a mesma barra por cima da tela de bloqueio.
 * A janela ocupa só a faixa de baixo, então o resto da tela continua funcionando.
 */
class LockPillActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private var pill: PillView? = null
    private var seenLive = false
    private var created = 0L

    private val watcher = object : Runnable {
        override fun run() {
            val live = Hub.isLive
            if (live) seenLive = true
            val km = getSystemService(KeyguardManager::class.java)
            val unlocked = km?.isKeyguardLocked == false
            when {
                seenLive && !live -> finish()
                !seenLive && SystemClock.uptimeMillis() - created > 10000 -> finish()
                unlocked && live -> {
                    // desbloqueou no meio da conversa: passa para a barra flutuante normal
                    try {
                        startService(Intent(this@LockPillActivity, JarvisService::class.java).setAction(JarvisService.ACTION_PILL))
                    } catch (e: Exception) {
                        // ignora
                    }
                    finish()
                }
                else -> handler.postDelayed(this, 300)
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        )
        val dm = resources.displayMetrics
        window.setGravity(Gravity.BOTTOM)
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, PillView.heightPx(this) + PillView.bottomOffsetPx(this))

        val root = FrameLayout(this)
        val v = PillView(this, onTap = { openApp() }, onDismiss = { endTalk() })
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PillView.heightPx(this)).apply {
            gravity = Gravity.TOP
            val side = (6 * dm.density).toInt()
            leftMargin = side
            rightMargin = side
        }
        root.addView(v, lp)
        setContentView(root)
        pill = v
        v.start()
        created = SystemClock.uptimeMillis()
        handler.post(watcher)
    }

    private fun openApp() {
        val km = getSystemService(KeyguardManager::class.java)
        if (km != null && km.isKeyguardLocked) {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    launchMain()
                }
            })
        } else {
            launchMain()
        }
    }

    private fun launchMain() {
        try {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            // ignora
        }
        finish()
    }

    private fun endTalk() {
        try {
            startService(Intent(this, JarvisService::class.java).setAction(JarvisService.ACTION_END))
        } catch (e: Exception) {
            // ignora
        }
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        pill?.stop()
        super.onDestroy()
    }
}
