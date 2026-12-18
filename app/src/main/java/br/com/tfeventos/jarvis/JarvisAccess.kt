package br.com.tfeventos.jarvis

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.text.Normalizer

/** Resultado ao ligar/desligar a chave de uma linha (ex.: um alarme na lista do Relógio). */
enum class SwitchResult { CHANGED, ALREADY, FAILED, NOT_FOUND }

/**
 * "Acesso total aos apps": com a Acessibilidade ligada, o TF Jarvis consegue ler o que está na tela
 * de qualquer app (ex.: tempo e distância no Waze) e tocar nos botões (ex.: enviar no WhatsApp).
 * Só age quando a IA pede, durante uma conversa.
 */
class JarvisAccess : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // não precisa acompanhar eventos: a tela é lida só quando a IA pede
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Janela do app em primeiro plano (ignorando o próprio TF Jarvis). */
    private fun appRoot(pkg: String?): AccessibilityNodeInfo? {
        val others = ArrayList<AccessibilityNodeInfo>()
        try {
            for (w in windows) {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = w.root ?: continue
                val p = root.packageName?.toString().orEmpty()
                if (p == packageName) continue
                if (pkg != null && p != pkg) continue
                if (w.isActive || w.isFocused) return root
                others.add(root)
            }
        } catch (e: Exception) {
            // segue com a janela ativa
        }
        val active = rootInActiveWindow
        if (active != null) {
            val p = active.packageName?.toString().orEmpty()
            if (p != packageName && (pkg == null || p == pkg)) return active
        }
        return others.firstOrNull()
    }

    fun foregroundPackage(): String = appRoot(null)?.packageName?.toString().orEmpty()

    private fun labelOf(n: AccessibilityNodeInfo): String {
        val t = n.text?.toString()?.trim().orEmpty()
        val d = n.contentDescription?.toString()?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= 26) n.hintText?.toString()?.trim().orEmpty() else ""
        return when {
            t.isNotEmpty() && d.isNotEmpty() && d != t -> "$t ($d)"
            t.isNotEmpty() -> t
            d.isNotEmpty() -> d
            else -> hint
        }
    }

    private fun collect(n: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (n == null || depth > 45 || out.size > 900) return
        out.add(n)
        for (i in 0 until n.childCount) {
            collect(
                try {
                    n.getChild(i)
                } catch (e: Exception) {
                    null
                },
                out, depth + 1
            )
        }
    }

    /** Texto visível do app em primeiro plano, uma linha por item, com [botão] e [campo] marcados. */
    fun screenText(pkg: String?, maxChars: Int): String {
        val root = appRoot(pkg) ?: return ""
        val all = ArrayList<AccessibilityNodeInfo>()
        collect(root, all)
        val sb = StringBuilder()
        val seen = HashSet<String>()
        for (n in all) {
            if (!n.isVisibleToUser) continue
            val label = labelOf(n).replace('\n', ' ')
            if (n.isCheckable) {
                // chaves (como a de cada alarme): mostra se está ligada ou desligada
                val state = if (n.isChecked) "[chave ligada]" else "[chave desligada]"
                val line = if (label.isEmpty()) state else "$state $label"
                sb.append(line).append('\n')
                continue
            }
            if (label.isEmpty()) continue
            val tag = when {
                n.isEditable -> "[campo] "
                n.isClickable -> "[botão] "
                else -> ""
            }
            val line = tag + label
            if (seen.add(line)) sb.append(line).append('\n')
            if (sb.length > maxChars) break
        }
        return sb.toString().take(maxChars)
    }

    private fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        var hops = 0
        while (n != null && hops < 6) {
            if (n.isClickable && n.isEnabled) {
                if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                break
            }
            n = n.parent
            hops++
        }
        return tapAt(node)
    }

    /** Toque "de dedo" no centro do item, para apps que não aceitam o clique direto. */
    private fun tapAt(node: AccessibilityNodeInfo): Boolean {
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.isEmpty) return false
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /** Toca no item cujo texto bate com [target] (igual, começa com ou contém). */
    fun tap(target: String): String {
        val root = appRoot(null) ?: return "Não consegui ler a tela agora."
        val q = norm(target)
        if (q.isEmpty()) return "Em que devo tocar?"
        val all = ArrayList<AccessibilityNodeInfo>()
        collect(root, all)
        val labeled = all.filter { it.isVisibleToUser }.map { it to norm(labelOf(it)) }.filter { it.second.isNotEmpty() }
        val hit = labeled.firstOrNull { it.second == q }?.first
            ?: labeled.firstOrNull { it.second.startsWith(q) }?.first
            ?: labeled.firstOrNull { it.second.contains(q) }?.first
            ?: return "Não achei \"$target\" na tela. Itens visíveis: " +
                labeled.take(30).joinToString(", ") { labelOf(it.first).take(40) }
        return if (click(hit)) "Toquei em \"${labelOf(hit).take(60)}\"." else "Achei \"$target\", mas o toque não funcionou."
    }

    /** Toca num botão pelo id (ex.: com.whatsapp:id/send) ou pelo texto exato (ex.: Enviar). */
    fun clickInPackage(pkg: String?, ids: List<String>, labels: List<String>): Boolean {
        val root = appRoot(pkg) ?: return false
        for (id in ids) {
            val nodes = try {
                root.findAccessibilityNodeInfosByViewId(id)
            } catch (e: Exception) {
                emptyList()
            }
            val n = nodes.firstOrNull { it.isVisibleToUser && it.isEnabled }
            if (n != null && click(n)) return true
        }
        if (labels.isEmpty()) return false
        val wanted = labels.map { norm(it) }.toSet()
        val all = ArrayList<AccessibilityNodeInfo>()
        collect(root, all)
        val n = all.firstOrNull { it.isVisibleToUser && it.isEnabled && norm(labelOf(it)) in wanted } ?: return false
        return click(n)
    }

    /** Escreve no campo de texto em foco (ou no primeiro campo visível). */
    fun typeText(text: String, submit: Boolean): String {
        val root = appRoot(null) ?: return "Não consegui ler a tela agora."
        var field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (field == null || !field.isEditable) {
            val all = ArrayList<AccessibilityNodeInfo>()
            collect(root, all)
            field = all.firstOrNull { it.isEditable && it.isVisibleToUser }
        }
        val target = field ?: return "Não achei um campo de texto na tela."
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return "Não consegui escrever no campo."
        if (submit && Build.VERSION.SDK_INT >= 30) {
            target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return if (submit) "Texto escrito e enviado." else "Texto escrito."
    }

    fun back(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    private fun checkables(n: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (depth > 8 || out.size > 60) return
        if (n.isCheckable && n.isVisibleToUser) out.add(n)
        for (i in 0 until n.childCount) {
            val c = try {
                n.getChild(i)
            } catch (e: Exception) {
                null
            } ?: continue
            checkables(c, out, depth + 1)
        }
    }

    /** Acha a linha cujo texto bate com [matcher] (ex.: "09:00") e liga/desliga a chave dela. */
    fun switchInRow(pkg: String?, matcher: (String) -> Boolean, on: Boolean): SwitchResult {
        val root = appRoot(pkg) ?: return SwitchResult.NOT_FOUND
        val all = ArrayList<AccessibilityNodeInfo>()
        collect(root, all)
        for (hit in all.filter { it.isVisibleToUser && matcher(labelOf(it)) }) {
            var row: AccessibilityNodeInfo? = hit
            var hops = 0
            while (row != null && hops < 7) {
                val found = ArrayList<AccessibilityNodeInfo>()
                checkables(row, found)
                if (found.size == 1) {
                    val sw = found[0]
                    if (sw.isChecked == on) return SwitchResult.ALREADY
                    return if (click(sw)) SwitchResult.CHANGED else SwitchResult.FAILED
                }
                if (found.size > 1) break // subiu demais: já é a lista inteira
                row = row.parent
                hops++
            }
        }
        return SwitchResult.NOT_FOUND
    }

    /** Pressiona e segura a linha cujo texto bate com [matcher] (ex.: para selecionar e excluir um alarme). */
    fun longPressRow(pkg: String?, matcher: (String) -> Boolean): Boolean {
        val root = appRoot(pkg) ?: return false
        val all = ArrayList<AccessibilityNodeInfo>()
        collect(root, all)
        for (hit in all.filter { it.isVisibleToUser && matcher(labelOf(it)) }) {
            var n: AccessibilityNodeInfo? = hit
            var hops = 0
            while (n != null && hops < 6) {
                if (n.isLongClickable && n.isEnabled) return n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                n = n.parent
                hops++
            }
        }
        return false
    }

    /** Liga/desliga todas as chaves visíveis (ex.: todos os alarmes). Devolve quantas mudaram. */
    fun switchAll(pkg: String?, on: Boolean): Int {
        val root = appRoot(pkg) ?: return 0
        val found = ArrayList<AccessibilityNodeInfo>()
        checkables(root, found)
        var changed = 0
        for (sw in found) if (sw.isChecked != on && click(sw)) changed++
        return changed
    }

    /** Rola a lista principal da tela. */
    fun scroll(forward: Boolean): String {
        val root = appRoot(null) ?: return "Não consegui ler a tela agora."
        val all = ArrayList<AccessibilityNodeInfo>()
        collect(root, all)
        val r = Rect()
        val target = all.filter { it.isScrollable && it.isVisibleToUser }.maxByOrNull {
            it.getBoundsInScreen(r)
            r.width() * r.height()
        } ?: return "Não há nada para rolar nesta tela."
        val ok = target.performAction(
            if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )
        return if (ok) "Rolei a tela." else "Chegou ao fim da lista."
    }

    companion object {
        @Volatile
        var instance: JarvisAccess? = null

        fun norm(s: String): String =
            Normalizer.normalize(s, Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "")
                .lowercase()
                .replace(Regex("\\s+"), " ")
                .trim()

        /** A Acessibilidade do TF Jarvis está ligada nas configurações? */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            return list.contains(context.packageName + "/", ignoreCase = true)
        }
    }
}
