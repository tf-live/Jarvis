package br.com.tfeventos.jarvis

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// ---------- Paleta e fontes (padrão Stark) ----------

val Bg0 = Color(0xFF02050A)
val BgPanel = Color(0xFF07131F)
val Cyan = Color(0xFF00E5FF)
val CyanDim = Color(0xFF0B7285)
val Ice = Color(0xFFD6FBFF)
val Gold = Color(0xFFFFB627)
val Alert = Color(0xFFFF3B4E)
val Steel = Color(0xFF3C5A6B)
val TextMain = Color(0xFFDDF6FF)
val TextDim = Color(0xFF6A8FA0)
private val GridColor = Color(0x1000E5FF)

val Orbitron = FontFamily(
    Font(R.font.orbitron, FontWeight.Medium),
    Font(R.font.orbitron, FontWeight.Bold)
)

val Rajdhani = FontFamily(
    Font(R.font.rajdhani_medium, FontWeight.Medium),
    Font(R.font.rajdhani_semibold, FontWeight.SemiBold)
)

fun phaseColor(p: Phase): Color = when (p) {
    Phase.OFF -> Steel
    Phase.STANDBY, Phase.CONNECTING, Phase.LISTENING -> Cyan
    Phase.THINKING, Phase.EXECUTING -> Gold
    Phase.SPEAKING -> Ice
}

/** Relógio da animação (em segundos). Lido só dentro do desenho, para redesenhar sem recompor a tela. */
@Composable
fun rememberClock(): State<Float> = produceState(0f) {
    val start = withFrameNanos { it }
    while (true) {
        withFrameNanos { now -> value = (now - start) / 1_000_000_000f }
    }
}

// ---------- Fundo: grade holográfica + varredura ----------

@Composable
fun HudBackground(clock: State<Float>) {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(
            Brush.radialGradient(
                listOf(Color(0xFF0A1C2E), Bg0),
                center = Offset(size.width / 2f, size.height * 0.38f),
                radius = size.maxDimension * 0.75f
            )
        )
        val step = 28.dp.toPx()
        var x = 0f
        while (x < size.width) {
            drawLine(GridColor, Offset(x, 0f), Offset(x, size.height), 1f)
            x += step
        }
        var y = 0f
        while (y < size.height) {
            drawLine(GridColor, Offset(0f, y), Offset(size.width, y), 1f)
            y += step
        }
        val t = clock.value
        val scanY = ((t % 7f) / 7f) * size.height
        drawRect(
            Brush.verticalGradient(
                listOf(Color.Transparent, Cyan.copy(alpha = 0.05f), Color.Transparent),
                startY = scanY - 80f,
                endY = scanY + 80f
            ),
            topLeft = Offset(0f, scanY - 80f),
            size = Size(size.width, 160f)
        )
    }
}

// ---------- Reator central (reage à voz) ----------

@Composable
fun Reactor(
    phase: Phase,
    level: Float,
    boot: Float,
    clock: State<Float>,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val color by animateColorAsState(phaseColor(phase), tween(450), label = "cor")
    val lvl by animateFloatAsState(level, tween(110), label = "nivel")
    val intensity by animateFloatAsState(
        when (phase) {
            Phase.OFF -> 0.45f
            Phase.STANDBY -> 0.65f
            else -> 1f
        },
        tween(500),
        label = "intensidade"
    )
    val interaction = remember { MutableInteractionSource() }
    Canvas(modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)) {
        drawReactor(clock.value, color, lvl, intensity, boot, phase)
    }
}

private fun DrawScope.drawReactor(t: Float, c: Color, level: Float, intensity: Float, boot: Float, phase: Phase) {
    val o = center
    val r = size.minDimension / 2f * (0.55f + 0.45f * boot)
    val a = (intensity * boot).coerceIn(0f, 1f)
    val deg = PI.toFloat() / 180f

    // brilho
    drawCircle(
        Brush.radialGradient(listOf(c.copy(alpha = 0.30f * a * (0.6f + level)), Color.Transparent), o, r),
        r,
        o
    )

    // marcações externas
    for (i in 0 until 120) {
        val ang = i * 3f * deg
        val long = i % 10 == 0
        val r1 = r * if (long) 0.90f else 0.935f
        val r2 = r * 0.965f
        drawLine(
            c.copy(alpha = (if (long) 0.6f else 0.25f) * a),
            Offset(o.x + cos(ang) * r1, o.y + sin(ang) * r1),
            Offset(o.x + cos(ang) * r2, o.y + sin(ang) * r2),
            strokeWidth = if (long) 3f else 1.5f
        )
    }

    // arcos externos girando
    val ro = r * 0.84f
    rotate(t * 14f, o) {
        for (k in 0 until 3) {
            drawArc(
                c.copy(alpha = 0.85f * a),
                k * 120f, 64f, false,
                Offset(o.x - ro, o.y - ro), Size(ro * 2f, ro * 2f),
                style = Stroke(r * 0.03f, cap = StrokeCap.Round)
            )
        }
    }
    drawCircle(c.copy(alpha = 0.35f * a), r * 0.78f, o, style = Stroke(1.5f))

    // barras de áudio
    val bars = 72
    val rb = r * 0.58f
    for (i in 0 until bars) {
        val ang = (i * 360f / bars + t * 6f) * deg
        val wobble = 0.5f + 0.5f * sin(i * 0.7f + t * 7f) * sin(i * 0.23f - t * 3f)
        val len = r * (0.025f + level * 0.17f * (0.35f + 0.65f * wobble))
        drawLine(
            c.copy(alpha = (0.35f + 0.6f * level) * a),
            Offset(o.x + cos(ang) * rb, o.y + sin(ang) * rb),
            Offset(o.x + cos(ang) * (rb + len), o.y + sin(ang) * (rb + len)),
            strokeWidth = r * 0.012f,
            cap = StrokeCap.Round
        )
    }

    // anel tracejado (gira ao contrário)
    rotate(-t * 22f, o) {
        drawCircle(
            c.copy(alpha = 0.5f * a),
            r * 0.52f,
            o,
            style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)))
        )
    }

    // bobinas do reator
    val rc = r * 0.40f
    rotate(t * 8f, o) {
        for (k in 0 until 10) {
            drawArc(
                c.copy(alpha = 0.55f * a),
                k * 36f + 4f, 26f, false,
                Offset(o.x - rc, o.y - rc), Size(rc * 2f, rc * 2f),
                style = Stroke(r * 0.09f)
            )
        }
    }
    drawCircle(c.copy(alpha = 0.8f * a), r * 0.30f, o, style = Stroke(2f))

    // processando: arco girando rápido
    if (phase == Phase.THINKING || phase == Phase.EXECUTING || phase == Phase.CONNECTING) {
        val rs = r * 0.70f
        rotate(t * 260f, o) {
            drawArc(
                Brush.sweepGradient(listOf(Color.Transparent, c.copy(alpha = 0.95f)), o),
                0f, 110f, false,
                Offset(o.x - rs, o.y - rs), Size(rs * 2f, rs * 2f),
                style = Stroke(r * 0.022f, cap = StrokeCap.Round)
            )
        }
    }

    // núcleo
    val pulse = 1f + 0.06f * sin(t * 3f) + level * 0.28f
    val core = r * 0.22f * pulse
    drawCircle(
        Brush.radialGradient(listOf(Color.White.copy(alpha = a), c.copy(alpha = 0.9f * a), c.copy(alpha = 0f)), o, core),
        core,
        o
    )
}

// ---------- Moldura com cantos de HUD ----------

@Composable
fun HudFrame(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val l = 22.dp.toPx()
        val w = 2f
        val right = size.width
        val bottom = size.height
        drawLine(color, Offset(0f, 0f), Offset(l, 0f), w)
        drawLine(color, Offset(0f, 0f), Offset(0f, l), w)
        drawLine(color, Offset(right, 0f), Offset(right - l, 0f), w)
        drawLine(color, Offset(right, 0f), Offset(right, l), w)
        drawLine(color, Offset(0f, bottom), Offset(l, bottom), w)
        drawLine(color, Offset(0f, bottom), Offset(0f, bottom - l), w)
        drawLine(color, Offset(right, bottom), Offset(right - l, bottom), w)
        drawLine(color, Offset(right, bottom), Offset(right, bottom - l), w)
    }
}

// ---------- Ícones desenhados (traço fino, estilo holográfico) ----------

enum class Glyph { GEAR, KEYBOARD, LOG, MIC, STOP, POWER, CLOSE, BACK, SEND }

@Composable
fun HudIcon(glyph: Glyph, color: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) { drawGlyph(glyph, color) }
}

private fun DrawScope.drawGlyph(glyph: Glyph, c: Color) {
    val s = size.minDimension
    val w = s * 0.08f
    val cx = size.width / 2f
    val cy = size.height / 2f
    when (glyph) {
        Glyph.GEAR -> {
            drawCircle(c, s * 0.22f, Offset(cx, cy), style = Stroke(w))
            for (i in 0 until 8) {
                val ang = i * PI.toFloat() / 4f
                drawLine(
                    c,
                    Offset(cx + cos(ang) * s * 0.30f, cy + sin(ang) * s * 0.30f),
                    Offset(cx + cos(ang) * s * 0.44f, cy + sin(ang) * s * 0.44f),
                    w * 1.3f,
                    StrokeCap.Round
                )
            }
            drawCircle(c, s * 0.07f, Offset(cx, cy))
        }
        Glyph.KEYBOARD -> {
            drawRoundRect(c, Offset(s * 0.08f, s * 0.24f), Size(s * 0.84f, s * 0.52f), CornerRadius(s * 0.08f), style = Stroke(w))
            for (row in 0 until 2) {
                for (col in 0 until 5) {
                    drawCircle(c, s * 0.035f, Offset(s * (0.22f + col * 0.14f), s * (0.38f + row * 0.13f)))
                }
            }
            drawLine(c, Offset(s * 0.32f, s * 0.64f), Offset(s * 0.68f, s * 0.64f), w, StrokeCap.Round)
        }
        Glyph.LOG -> {
            for (i in 0 until 3) {
                val y = s * (0.28f + i * 0.22f)
                drawCircle(c, s * 0.045f, Offset(s * 0.16f, y))
                drawLine(c, Offset(s * 0.30f, y), Offset(s * 0.86f, y), w, StrokeCap.Round)
            }
        }
        Glyph.MIC -> {
            drawRoundRect(c, Offset(s * 0.36f, s * 0.10f), Size(s * 0.28f, s * 0.46f), CornerRadius(s * 0.14f), style = Stroke(w))
            drawArc(c, 0f, 180f, false, Offset(s * 0.24f, s * 0.26f), Size(s * 0.52f, s * 0.44f), style = Stroke(w, cap = StrokeCap.Round))
            drawLine(c, Offset(cx, s * 0.70f), Offset(cx, s * 0.88f), w, StrokeCap.Round)
            drawLine(c, Offset(s * 0.34f, s * 0.88f), Offset(s * 0.66f, s * 0.88f), w, StrokeCap.Round)
        }
        Glyph.STOP -> {
            drawRoundRect(c, Offset(s * 0.28f, s * 0.28f), Size(s * 0.44f, s * 0.44f), CornerRadius(s * 0.06f))
        }
        Glyph.POWER -> {
            drawArc(c, -60f, 300f, false, Offset(s * 0.18f, s * 0.20f), Size(s * 0.64f, s * 0.64f), style = Stroke(w, cap = StrokeCap.Round))
            drawLine(c, Offset(cx, s * 0.10f), Offset(cx, s * 0.46f), w, StrokeCap.Round)
        }
        Glyph.CLOSE -> {
            drawLine(c, Offset(s * 0.25f, s * 0.25f), Offset(s * 0.75f, s * 0.75f), w, StrokeCap.Round)
            drawLine(c, Offset(s * 0.75f, s * 0.25f), Offset(s * 0.25f, s * 0.75f), w, StrokeCap.Round)
        }
        Glyph.BACK -> {
            drawLine(c, Offset(s * 0.62f, s * 0.20f), Offset(s * 0.32f, s * 0.50f), w, StrokeCap.Round)
            drawLine(c, Offset(s * 0.32f, s * 0.50f), Offset(s * 0.62f, s * 0.80f), w, StrokeCap.Round)
        }
        Glyph.SEND -> {
            drawLine(c, Offset(s * 0.18f, s * 0.50f), Offset(s * 0.82f, s * 0.50f), w, StrokeCap.Round)
            drawLine(c, Offset(s * 0.58f, s * 0.26f), Offset(s * 0.82f, s * 0.50f), w, StrokeCap.Round)
            drawLine(c, Offset(s * 0.58f, s * 0.74f), Offset(s * 0.82f, s * 0.50f), w, StrokeCap.Round)
        }
    }
}

// ---------- Botões e painéis ----------

@Composable
fun HudButton(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Cyan,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val shape = CutCornerShape(8.dp)
    Box(
        modifier
            .clip(shape)
            .border(1.dp, color.copy(alpha = if (enabled) 0.8f else 0.3f), shape)
            .background(color.copy(alpha = 0.08f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text.uppercase(),
            color = color.copy(alpha = if (enabled) 1f else 0.4f),
            fontFamily = Orbitron,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            letterSpacing = 1.5.sp
        )
    }
}

@Composable
fun HudIconButton(glyph: Glyph, color: Color = Cyan, size: Dp = 48.dp, onClick: () -> Unit) {
    val shape = CutCornerShape(10.dp)
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .border(1.dp, color.copy(alpha = 0.6f), shape)
            .background(color.copy(alpha = 0.06f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        HudIcon(glyph, color, size * 0.48f)
    }
}

@Composable
fun HudPanel(
    title: String,
    modifier: Modifier = Modifier,
    accent: Color = Cyan,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = CutCornerShape(topStart = 14.dp, bottomEnd = 14.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, accent.copy(alpha = 0.45f), shape)
            .background(BgPanel.copy(alpha = 0.88f))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            title.uppercase(),
            color = accent,
            fontFamily = Orbitron,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp,
            letterSpacing = 2.sp
        )
        content()
    }
}
