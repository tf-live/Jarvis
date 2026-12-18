package br.com.tfeventos.jarvis

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * As identidades do assistente. Cada aparelho escolhe a sua e tudo acompanha:
 * sigla e significado no HUD, nome nas legendas, voz, palavra de ativação, personalidade,
 * notificação e (opcional) o ícone e o nome do app na tela inicial.
 */
enum class Identity(
    /** Sigla no topo do HUD. */
    val title: String,
    /** Significado da sigla, embaixo do nome. */
    val subtitle: String,
    /** Nome curto em maiúsculas (legendas, barra "Ouvindo..."). */
    val short: String,
    /** Nome em texto corrido. */
    val display: String,
    /** Artigo: "o" Jarvis, "a" Friday. */
    val article: String,
    /** Nome do app na tela inicial. */
    val appLabel: String,
    val defaultVoice: String,
    val defaultWake: String,
    /** activity-alias do ícone na tela inicial. */
    val alias: String
) {
    JARVIS(
        "J.A.R.V.I.S.", "JUST A RATHER VERY INTELLIGENT SYSTEM", "JARVIS", "Jarvis", "o",
        "TF Jarvis", "Charon", "hey_jarvis", "LauncherJarvis"
    ),
    FRIDAY(
        "F.R.I.D.A.Y.", "FEMALE REPLACEMENT INTELLIGENT DIGITAL ASSISTANT YOUTH", "FRIDAY", "Friday", "a",
        "TF Friday", "Kore", "hey_friday", "LauncherFriday"
    ),
    ALFRED(
        "A.L.F.R.E.D.", "ADVANCED LOGIC FOR REAL-TIME EXECUTION & DIALOGUE", "ALFRED", "Alfred", "o",
        "TF Alfred", "Sadaltager", "alfred", "LauncherAlfred"
    );

    /** "O Jarvis", "A Friday" (começo de frase). */
    val subject: String
        get() = article.uppercase() + " " + display

    companion object {
        fun of(id: Int): Identity = values().getOrElse(id) { JARVIS }

        /** Quem atende a cada palavra de ativação. */
        fun forWake(wakeId: String): Identity = values().firstOrNull { it.defaultWake == wakeId } ?: JARVIS
    }
}

/** Troca o ícone e o nome do app na tela inicial (TF Jarvis / TF Friday / TF Alfred). */
object LauncherIcon {
    fun apply(context: Context, identity: Identity) {
        val pm = context.packageManager
        val pkg = context.packageName
        try {
            // liga o novo primeiro, para nunca ficar sem ícone
            pm.setComponentEnabledSetting(
                ComponentName(pkg, "$pkg.${identity.alias}"),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            for (other in Identity.values()) {
                if (other == identity) continue
                pm.setComponentEnabledSetting(
                    ComponentName(pkg, "$pkg.${other.alias}"),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
        } catch (e: Exception) {
            // se o Android recusar, o ícone atual continua
        }
    }
}
