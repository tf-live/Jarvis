package br.com.tfeventos.jarvis

import kotlinx.coroutines.flow.MutableStateFlow

/** Fases do Jarvis, mostradas no HUD. */
enum class Phase { OFF, STANDBY, CONNECTING, LISTENING, THINKING, EXECUTING, SPEAKING }

data class ChatLine(val fromUser: Boolean, val text: String)

/** Nomes mostrados no HUD: muda com a identidade (Jarvis / Sexta-Feira) e a palavra de ativação. */
data class Names(
    val title: String = "J.A.R.V.I.S.",
    val short: String = "JARVIS",
    val wake: String = "Hey Jarvis",
    val subtitle: String = "JUST A RATHER VERY INTELLIGENT SYSTEM",
    val display: String = "Jarvis",
    val subject: String = "O Jarvis",
    val appLabel: String = "TF Jarvis"
)

/** Estado compartilhado entre o serviço (motor de voz) e a tela. */
object Hub {
    val phase = MutableStateFlow(Phase.OFF)
    val micLevel = MutableStateFlow(0f)
    val outLevel = MutableStateFlow(0f)
    val userCaption = MutableStateFlow("")
    val jarvisCaption = MutableStateFlow("")
    val lines = MutableStateFlow<List<ChatLine>>(emptyList())
    val error = MutableStateFlow<String?>(null)
    val notice = MutableStateFlow<String?>(null)
    val serviceOn = MutableStateFlow(false)
    val names = MutableStateFlow(Names())

    /** Muda quando os despertadores mudam (para a lista nos Ajustes se atualizar). */
    val alarmsTick = MutableStateFlow(0)

    fun refreshNames(prefs: Prefs) {
        val id = Identity.of(prefs.identity)
        names.value = Names(
            title = id.title,
            short = id.short,
            wake = WakeWord.option(prefs.wakeModel).phrase,
            subtitle = id.subtitle,
            display = id.display,
            subject = id.subject,
            appLabel = id.appLabel
        )
    }

    @Volatile
    var uiVisible = false

    fun addLine(fromUser: Boolean, text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        lines.value = (lines.value + ChatLine(fromUser, t)).takeLast(80)
    }

    fun clearConversation() {
        lines.value = emptyList()
        userCaption.value = ""
        jarvisCaption.value = ""
    }

    val isLive: Boolean
        get() = when (phase.value) {
            Phase.CONNECTING, Phase.LISTENING, Phase.THINKING, Phase.EXECUTING, Phase.SPEAKING -> true
            else -> false
        }
}
