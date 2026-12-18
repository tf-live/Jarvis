package br.com.tfeventos.jarvis

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.provider.AlarmClock
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

/**
 * "Cortina": cobre a tela com o HUD enquanto o assistente mexe no app Relógio por trás,
 * para parecer que tudo aconteceu em segundo plano.
 */
class Curtain(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: FrameLayout? = null
    private var pill: PillView? = null

    fun show(): Boolean {
        if (root != null) return true
        if (!Settings.canDrawOverlays(context)) return false
        val frame = FrameLayout(context).apply { setBackgroundColor(Color.argb(252, 2, 5, 10)) }
        val p = PillView(context, onTap = {}, onDismiss = {})
        val side = (6 * context.resources.displayMetrics.density).toInt()
        frame.addView(
            p,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PillView.heightPx(context)).apply {
                gravity = Gravity.CENTER
                leftMargin = side
                rightMargin = side
            }
        )
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        return try {
            wm.addView(frame, lp)
            p.start()
            root = frame
            pill = p
            true
        } catch (e: Exception) {
            false
        }
    }

    fun hide() {
        val r = root ?: return
        pill?.stop()
        root = null
        pill = null
        try {
            wm.removeView(r)
        } catch (e: Exception) {
            // já saiu
        }
    }
}

/**
 * Despertadores e timers no app Relógio do próprio aparelho (Samsung, Google...).
 * O Android não deixa outro app mexer nos alarmes do Relógio sem abrir a tela dele;
 * com a Acessibilidade ligada, o assistente abre o Relógio por trás da cortina, faz o que foi pedido e fecha.
 */
object ClockApp {
    fun isClock(pkg: String): Boolean = pkg.contains("clock", ignoreCase = true) || pkg.contains("alarm", ignoreCase = true)

    private const val NEEDS_ACCESS =
        " (Com a Acessibilidade do app ligada, isso acontece escondido, sem o Relógio aparecer na tela.)"

    private fun time(hour: Int, minute: Int) = String.format(Locale.US, "%02d:%02d", hour, minute)

    private fun dayWord(hour: Int, minute: Int): String {
        val now = Calendar.getInstance()
        val passed = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE) >= hour * 60 + minute
        return if (passed) "amanhã" else "hoje"
    }

    private suspend fun fg(access: JarvisAccess): String = withContext(Dispatchers.Default) { access.foregroundPackage() }

    /**
     * Abre uma tela do Relógio por trás da cortina, faz [work] e fecha o Relógio, voltando para onde ele estava.
     * Devolve null se a Acessibilidade estiver desligada (aí não dá para esconder nem fechar).
     */
    private suspend fun <T> behindCurtain(ctx: Context, intent: Intent, work: suspend (JarvisAccess, String) -> T): T? {
        val access = JarvisAccess.instance ?: return null
        val before = fg(access)
        val curtain = Curtain(ctx.applicationContext)
        withContext(Dispatchers.Main) { curtain.show() }
        try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            var clock = ""
            for (i in 0 until 15) {
                delay(300)
                val now = fg(access)
                if (isClock(now)) {
                    clock = now
                    break
                }
            }
            if (clock.isNotEmpty()) delay(500)
            val result = work(access, clock)
            // fecha o Relógio e volta para onde estava
            if (!isClock(before)) {
                for (i in 0 until 3) {
                    if (!isClock(fg(access))) break
                    access.back()
                    delay(450)
                }
            }
            return result
        } finally {
            withContext(Dispatchers.Main) { curtain.hide() }
        }
    }

    suspend fun setAlarm(ctx: Context, hour: Int, minute: Int, label: String): String {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        }
        val done = "Despertador criado no Relógio para ${dayWord(hour, minute)} às ${time(hour, minute)}" +
            (if (label.isNotBlank()) " ($label)" else "") + "."
        return try {
            val hidden = behindCurtain(ctx, intent) { access, clock ->
                // se o Relógio abriu a tela de edição em vez de salvar direto, toca em Salvar
                if (clock.isNotEmpty()) {
                    withContext(Dispatchers.Default) {
                        access.clickInPackage(clock, emptyList(), listOf("Salvar", "Save", "Concluído", "Done"))
                    }
                    delay(400)
                }
                true
            }
            if (hidden != null) {
                done
            } else {
                ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                done + NEEDS_ACCESS
            }
        } catch (e: ActivityNotFoundException) {
            "Não encontrei um app de Relógio que aceite despertadores."
        }
    }

    suspend fun setTimer(ctx: Context, seconds: Int, label: String, spoken: String): String {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        }
        return try {
            val hidden = behindCurtain(ctx, intent) { access, clock ->
                if (clock.isNotEmpty()) {
                    withContext(Dispatchers.Default) {
                        access.clickInPackage(clock, emptyList(), listOf("Iniciar", "Start"))
                    }
                    delay(300)
                }
                true
            }
            if (hidden != null) {
                "Timer de $spoken rodando no Relógio."
            } else {
                ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Timer de $spoken criado no Relógio.$NEEDS_ACCESS"
            }
        } catch (e: ActivityNotFoundException) {
            "Não encontrei um app de Relógio que aceite timers."
        }
    }

    private fun patterns(hour: Int, minute: Int): List<Regex> {
        val mm = String.format(Locale.US, "%02d", minute)
        val list = ArrayList<Regex>()
        list.add(Regex("(^|[^0-9])0?$hour[:hH]$mm([^0-9]|$)"))
        val h12 = if (hour % 12 == 0) 12 else hour % 12
        if (h12 != hour) list.add(Regex("(^|[^0-9])0?$h12[:hH]$mm([^0-9]|$)"))
        return list
    }

    /** Desativa ou reativa um despertador do Relógio (pelo horário) ou todos. */
    suspend fun switchAlarm(ctx: Context, hour: Int, minute: Int, all: Boolean, on: Boolean): String {
        val verb = if (on) "ativado" else "desativado"
        val result = behindCurtain(ctx, Intent(AlarmClock.ACTION_SHOW_ALARMS)) { access, clock ->
            if (clock.isEmpty()) return@behindCurtain "Não consegui abrir a lista de alarmes do Relógio."
            if (all) {
                val n = withContext(Dispatchers.Default) { access.switchAll(clock, on) }
                return@behindCurtain if (n > 0) "$n alarme(s) $verb(s) no Relógio." else "Nenhum alarme precisou mudar."
            }
            var r = SwitchResult.NOT_FOUND
            loop@ for (attempt in 0 until 4) {
                for (p in patterns(hour, minute)) {
                    r = withContext(Dispatchers.Default) { access.switchInRow(clock, { t -> p.containsMatchIn(t) }, on) }
                    if (r != SwitchResult.NOT_FOUND) break@loop
                }
                withContext(Dispatchers.Default) { access.scroll(true) }
                delay(500)
            }
            when (r) {
                SwitchResult.CHANGED -> "Despertador das ${time(hour, minute)} $verb no Relógio."
                SwitchResult.ALREADY -> "O despertador das ${time(hour, minute)} já estava $verb."
                SwitchResult.FAILED -> "Achei o despertador das ${time(hour, minute)}, mas a chave não respondeu."
                SwitchResult.NOT_FOUND -> "Não achei nenhum despertador às ${time(hour, minute)} no Relógio."
            }
        }
        return result ?: noAccessFallback(ctx, Intent(AlarmClock.ACTION_SHOW_ALARMS), "tocar na chave do despertador")
    }

    /** Apaga um despertador do Relógio (pelo horário). */
    suspend fun deleteAlarm(ctx: Context, hour: Int, minute: Int): String {
        val result = behindCurtain(ctx, Intent(AlarmClock.ACTION_SHOW_ALARMS)) { access, clock ->
            if (clock.isEmpty()) return@behindCurtain "Não consegui abrir a lista de alarmes do Relógio."
            var pressed = false
            for (p in patterns(hour, minute)) {
                pressed = withContext(Dispatchers.Default) { access.longPressRow(clock) { t -> p.containsMatchIn(t) } }
                if (pressed) break
            }
            if (!pressed) return@behindCurtain "Não achei nenhum despertador às ${time(hour, minute)} no Relógio."
            delay(700)
            val labels = listOf("Excluir", "Apagar", "Delete", "Remover")
            val deleted = withContext(Dispatchers.Default) { access.clickInPackage(clock, emptyList(), labels) }
            delay(600)
            // algumas versões pedem confirmação
            withContext(Dispatchers.Default) { access.clickInPackage(clock, emptyList(), labels) }
            delay(400)
            if (deleted) "Despertador das ${time(hour, minute)} apagado do Relógio."
            else "Selecionei o despertador das ${time(hour, minute)}, mas não achei o botão Excluir."
        }
        return result ?: noAccessFallback(ctx, Intent(AlarmClock.ACTION_SHOW_ALARMS), "apagar o despertador")
    }

    /** Lê a lista de despertadores do Relógio. */
    suspend fun listAlarms(ctx: Context): String {
        val result = behindCurtain(ctx, Intent(AlarmClock.ACTION_SHOW_ALARMS)) { access, clock ->
            if (clock.isEmpty()) return@behindCurtain "Não consegui abrir a lista de alarmes do Relógio."
            val text = withContext(Dispatchers.Default) { access.screenText(clock, 2500) }
            "Tela de alarmes do Relógio (cada horário seguido da chave ligada/desligada):\n$text"
        }
        return result ?: noAccessFallback(ctx, Intent(AlarmClock.ACTION_SHOW_ALARMS), "ver os despertadores")
    }

    /** Cancela o timer que está rodando no Relógio. */
    suspend fun cancelTimer(ctx: Context): String {
        val intent = Intent(AlarmClock.ACTION_SHOW_TIMERS)
        val result = behindCurtain(ctx, intent) { access, clock ->
            if (clock.isEmpty()) return@behindCurtain "Não consegui abrir os timers do Relógio."
            val ok = withContext(Dispatchers.Default) {
                access.clickInPackage(clock, emptyList(), listOf("Cancelar", "Cancel", "Excluir", "Delete", "Redefinir", "Reset", "Parar", "Stop"))
            }
            delay(400)
            if (ok) "Timer cancelado." else "Não achei o botão de cancelar o timer."
        }
        return result ?: noAccessFallback(ctx, intent, "cancelar o timer")
    }

    /** Para o despertador que está tocando (ou soneca). */
    suspend fun stopRinging(ctx: Context, snooze: Boolean): String {
        return try {
            ctx.startActivity(
                Intent(if (snooze) AlarmClock.ACTION_SNOOZE_ALARM else AlarmClock.ACTION_DISMISS_ALARM)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            if (snooze) "Soneca ativada." else "Despertador desligado."
        } catch (e: ActivityNotFoundException) {
            val access = JarvisAccess.instance ?: return "O Relógio não aceitou o comando; é preciso tocar no alarme."
            val labels = if (snooze) listOf("Soneca", "Adiar", "Snooze") else listOf("Dispensar", "Parar", "Desligar", "Dismiss", "Stop")
            val ok = withContext(Dispatchers.Default) { access.clickInPackage(null, emptyList(), labels) }
            if (ok) "Pronto." else "Não achei o botão do alarme na tela."
        }
    }

    private fun noAccessFallback(ctx: Context, intent: Intent, what: String): String {
        return try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Abri o Relógio; falta $what na tela. Com a Acessibilidade do app ligada, eu faço isso sozinho e escondido."
        } catch (e: ActivityNotFoundException) {
            "Não encontrei um app de Relógio."
        }
    }
}
