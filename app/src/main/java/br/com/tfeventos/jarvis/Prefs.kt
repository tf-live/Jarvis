package br.com.tfeventos.jarvis

import android.content.Context

/** Ajustes do Jarvis, guardados só neste celular. */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    private fun str(key: String, def: String): String = sp.getString(key, def) ?: def
    private fun putStr(key: String, value: String) {
        sp.edit().putString(key, value).apply()
    }

    private fun putBool(key: String, value: Boolean) {
        sp.edit().putBoolean(key, value).apply()
    }

    /** Chave da API do Gemini (a mesma da V1 continua valendo). */
    var geminiKey: String
        get() = cleanKey(str("gemini_key", ""))
        set(value) = putStr("gemini_key", cleanKey(value))

    /** Por onde o Jarvis fala: viva-voz (padrão), no ouvido (modo telefone) ou automático. */
    var audioRoute: Int
        get() = sp.getInt("audio_route", ROUTE_SPEAKER)
        set(value) {
            sp.edit().putInt("audio_route", value.coerceIn(0, 2)).apply()
        }

    var liveModel: String
        get() = str("live_model", DEFAULT_MODEL)
        set(value) = putStr("live_model", value.trim().ifEmpty { DEFAULT_MODEL })

    var voice: String
        get() = str("live_voice", DEFAULT_VOICE)
        set(value) = putStr("live_voice", value)

    var userName: String
        get() = str("user_name", "Tiago")
        set(value) = putStr("user_name", value.trim())

    var wakeEnabled: Boolean
        get() = sp.getBoolean("wake_enabled", false)
        set(value) = putBool("wake_enabled", value)

    /** 0 = baixa, 1 = normal, 2 = alta */
    var wakeSensitivity: Int
        get() = sp.getInt("wake_sensitivity", 1)
        set(value) {
            sp.edit().putInt("wake_sensitivity", value.coerceIn(0, 2)).apply()
        }

    val wakeThreshold: Float
        get() = when (wakeSensitivity) {
            0 -> 0.65f
            2 -> 0.35f
            else -> 0.5f
        }

    /** Permite interromper o Jarvis falando por cima dele. */
    var bargeIn: Boolean
        get() = sp.getBoolean("barge_in", true)
        set(value) = putBool("barge_in", value)

    var resumeHandle: String
        get() = str("resume_handle", "")
        set(value) = putStr("resume_handle", value)

    var resumeTime: Long
        get() = sp.getLong("resume_time", 0L)
        set(value) {
            sp.edit().putLong("resume_time", value).apply()
        }

    /** Retoma a conversa anterior se ela foi há menos de 1 hora. */
    fun validResumeHandle(): String? {
        val h = resumeHandle
        return if (h.isNotEmpty() && System.currentTimeMillis() - resumeTime < 60 * 60 * 1000L) h else null
    }

    fun forgetConversation() {
        resumeHandle = ""
        resumeTime = 0L
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-3.8-live"
        const val DEFAULT_VOICE = "Charon"

        const val ROUTE_SPEAKER = 0
        const val ROUTE_EARPIECE = 1
        const val ROUTE_AUTO = 2

        fun routeName(route: Int): String = when (route) {
            ROUTE_EARPIECE -> "OUVIDO"
            ROUTE_AUTO -> "AUTO"
            else -> "VIVA-VOZ"
        }

        /** Tira espaços, quebras de linha e caracteres invisíveis que às vezes vêm junto ao copiar a chave. */
        fun cleanKey(raw: String): String = raw.filter { it.code in 33..126 }
    }
}
