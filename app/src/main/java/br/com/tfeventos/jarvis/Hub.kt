package br.com.tfeventos.jarvis

import kotlinx.coroutines.flow.MutableStateFlow

/** Fases do Jarvis, mostradas no HUD. */
enum class Phase { OFF, STANDBY, CONNECTING, LISTENING, THINKING, EXECUTING, SPEAKING }

data class ChatLine(val fromUser: Boolean, val text: String)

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
