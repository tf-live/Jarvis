package br.com.tfeventos.jarvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Ajustes do TF Jarvis, guardados só neste aparelho (cada aparelho tem os seus). */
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

    /** Quem responde neste aparelho: J.A.R.V.I.S., F.R.I.D.A.Y. ou A.L.F.R.E.D. */
    var identity: Int
        get() = sp.getInt("identity", IDENT_JARVIS).coerceIn(IDENT_JARVIS, IDENT_ALFRED)
        set(value) {
            sp.edit().putInt("identity", value.coerceIn(IDENT_JARVIS, IDENT_ALFRED)).apply()
        }

    /** O ícone e o nome do app na tela inicial acompanham a identidade. */
    var syncLauncher: Boolean
        get() = sp.getBoolean("sync_launcher", true)
        set(value) = putBool("sync_launcher", value)

    /** Por onde a voz sai: viva-voz (padrão), no ouvido (modo telefone) ou automático. */
    var audioRoute: Int
        get() = sp.getInt("audio_route", ROUTE_SPEAKER)
        set(value) {
            sp.edit().putInt("audio_route", value.coerceIn(0, 2)).apply()
        }

    var liveModel: String
        get() = str("live_model", DEFAULT_MODEL)
        set(value) = putStr("live_model", value.trim().ifEmpty { DEFAULT_MODEL })

    var voice: String
        get() = str("live_voice", defaultVoice(identity))
        set(value) = putStr("live_voice", value)

    var userName: String
        get() = str("user_name", "Tiago")
        set(value) = putStr("user_name", value.trim())

    /** Cidade, para clima, notícias e trânsito. */
    var city: String
        get() = str("city", "")
        set(value) = putStr("city", value.trim())

    /** Endereço do computador com o vMix na rede (ex.: 192.168.0.10 ou 192.168.0.10:8088). */
    var vmixHost: String
        get() = str("vmix_host", "")
        set(value) = putStr("vmix_host", value.trim())

    var wakeEnabled: Boolean
        get() = sp.getBoolean("wake_enabled", false)
        set(value) = putBool("wake_enabled", value)

    /**
     * Palavra de ativação deste aparelho: é sempre a da identidade
     * ("Hey Jarvis" chama o Jarvis, "Hey Friday" a Friday, "Alfred" o Alfred).
     */
    val wakeModel: String
        get() = defaultWake(identity)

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

    /** Volume da voz, de 10 a 100%. */
    var voiceVolume: Int
        get() = sp.getInt("voice_volume", 60)
        set(value) {
            sp.edit().putInt("voice_volume", value.coerceIn(10, 100)).apply()
        }

    /** Quanto silêncio esperar antes de responder: 0 = rápido, 1 = normal, 2 = paciente. */
    var listenPatience: Int
        get() = sp.getInt("listen_patience", 1)
        set(value) {
            sp.edit().putInt("listen_patience", value.coerceIn(0, 2)).apply()
        }

    val silenceMs: Int
        get() = when (listenPatience) {
            0 -> 700
            2 -> 2000
            else -> 1200
        }

    /** Permite interromper a voz falando por cima. */
    var bargeIn: Boolean
        get() = sp.getBoolean("barge_in", true)
        set(value) = putBool("barge_in", value)

    // ---------- Sinal visual ao ouvir ----------

    /** Painel flutuante por cima dos outros apps durante a conversa. */
    var overlayHud: Boolean
        get() = sp.getBoolean("overlay_hud", true)
        set(value) = putBool("overlay_hud", value)

    /** Acende a tela e mostra o HUD na tela de bloqueio. */
    var wakeScreen: Boolean
        get() = sp.getBoolean("wake_screen", true)
        set(value) = putBool("wake_screen", value)

    /** Pisca o flash da câmera quando ouvir a palavra de ativação. */
    var flashOnWake: Boolean
        get() = sp.getBoolean("flash_on_wake", false)
        set(value) = putBool("flash_on_wake", value)

    // ---------- Memória e rotinas ----------

    var memories: List<String>
        get() = try {
            val a = JSONArray(str("memories", "[]"))
            List(a.length()) { a.optString(it) }.filter { it.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        }
        set(value) = putStr("memories", JSONArray(value.takeLast(MAX_MEMORIES)).toString())

    /** Rotinas: nome -> passos (em linguagem natural; a IA executa com as ferramentas). */
    var routines: Map<String, String>
        get() = try {
            val o = JSONObject(str("routines", "{}"))
            val map = LinkedHashMap<String, String>()
            for (k in o.keys()) map[k] = o.optString(k)
            map
        } catch (e: Exception) {
            emptyMap()
        }
        set(value) {
            val o = JSONObject()
            for ((k, v) in value) o.put(k, v)
            putStr("routines", o.toString())
        }

    // ---------- Retomar a conversa ----------

    var resumeHandle: String
        get() = str("resume_handle", "")
        set(value) = putStr("resume_handle", value)

    var resumeTime: Long
        get() = sp.getLong("resume_time", 0L)
        set(value) {
            sp.edit().putLong("resume_time", value).apply()
        }

    /** Com quais ajustes a conversa salva foi criada (voz, identidade, modelo). */
    var resumeSig: String
        get() = str("resume_sig", "")
        set(value) = putStr("resume_sig", value)

    /** Uma conversa retomada mantém a voz antiga; por isso, mudou a voz/identidade, começa outra. */
    fun sessionSignature(): String = "$voice|$identity|$liveModel|v3"

    /** Retoma a conversa anterior se ela foi há menos de 1 hora e com os mesmos ajustes. */
    fun validResumeHandle(): String? {
        val h = resumeHandle
        val fresh = System.currentTimeMillis() - resumeTime < 60 * 60 * 1000L
        return if (h.isNotEmpty() && fresh && resumeSig == sessionSignature()) h else null
    }

    fun saveResume(handle: String) {
        resumeHandle = handle
        resumeTime = System.currentTimeMillis()
        resumeSig = sessionSignature()
    }

    fun forgetConversation() {
        resumeHandle = ""
        resumeTime = 0L
        resumeSig = ""
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-3.8-live"
        const val DEFAULT_VOICE = "Charon"
        const val MAX_MEMORIES = 60

        const val IDENT_JARVIS = 0
        const val IDENT_FRIDAY = 1
        const val IDENT_ALFRED = 2

        const val ROUTE_SPEAKER = 0
        const val ROUTE_EARPIECE = 1
        const val ROUTE_AUTO = 2

        fun defaultVoice(identity: Int): String = Identity.of(identity).defaultVoice
        fun defaultWake(identity: Int): String = Identity.of(identity).defaultWake
        fun identityTitle(identity: Int): String = Identity.of(identity).title
        fun identityShort(identity: Int): String = Identity.of(identity).short

        fun routeName(route: Int): String = when (route) {
            ROUTE_EARPIECE -> "OUVIDO"
            ROUTE_AUTO -> "AUTO"
            else -> "VIVA-VOZ"
        }

        /** Tira espaços, quebras de linha e caracteres invisíveis que às vezes vêm junto ao copiar a chave. */
        fun cleanKey(raw: String): String = raw.filter { it.code in 33..126 }
    }
}
