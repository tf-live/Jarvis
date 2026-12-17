package br.com.tfeventos.jarvis

import android.content.Context

/** Ajustes do Jarvis, guardados só neste celular. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    private fun str(key: String, def: String): String = sp.getString(key, def) ?: def
    private fun putStr(key: String, value: String) {
        sp.edit().putString(key, value).apply()
    }

    var provider: String
        get() = str("provider", PROVIDER_GEMINI)
        set(value) = putStr("provider", value)

    var geminiKey: String
        get() = str("gemini_key", "")
        set(value) = putStr("gemini_key", value.trim())

    var geminiModel: String
        get() = str("gemini_model", DEFAULT_GEMINI_MODEL)
        set(value) = putStr("gemini_model", value.trim().ifEmpty { DEFAULT_GEMINI_MODEL })

    var claudeKey: String
        get() = str("claude_key", "")
        set(value) = putStr("claude_key", value.trim())

    var claudeModel: String
        get() = str("claude_model", DEFAULT_CLAUDE_MODEL)
        set(value) = putStr("claude_model", value.trim().ifEmpty { DEFAULT_CLAUDE_MODEL })

    var claudeWorkspace: String
        get() = str("claude_workspace", "")
        set(value) = putStr("claude_workspace", value.trim())

    var userName: String
        get() = str("user_name", "Tiago")
        set(value) = putStr("user_name", value.trim())

    var continuous: Boolean
        get() = sp.getBoolean("continuous", false)
        set(value) {
            sp.edit().putBoolean("continuous", value).apply()
        }

    var voiceName: String
        get() = str("voice_name", "")
        set(value) = putStr("voice_name", value)

    val hasKey: Boolean
        get() = if (provider == PROVIDER_CLAUDE) claudeKey.isNotBlank() else geminiKey.isNotBlank()

    companion object {
        const val PROVIDER_GEMINI = "gemini"
        const val PROVIDER_CLAUDE = "claude"
        const val DEFAULT_GEMINI_MODEL = "gemini-flash-latest"
        const val DEFAULT_CLAUDE_MODEL = "claude-haiku-5-5"
    }
}
