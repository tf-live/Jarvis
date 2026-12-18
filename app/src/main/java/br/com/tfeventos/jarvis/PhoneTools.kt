package br.com.tfeventos.jarvis

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.KeyEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/** Resultado de uma ação no celular. [end] = encerrar a conversa depois da resposta (ex.: ao ligar). */
data class ToolResult(val text: String, val end: Boolean = false)

/** As "mãos" do Jarvis: tudo o que ele consegue fazer no celular. */
class PhoneTools(private val context: Context) {

    private val skills = Skills(context)

    private class ToolDef(
        val name: String,
        val description: String,
        val params: JSONObject,
        val required: List<String>
    )

    // Tipos no formato oficial do Gemini (STRING, INTEGER, BOOLEAN, OBJECT)
    private fun prop(type: String, description: String): JSONObject =
        JSONObject().put("type", type.uppercase()).put("description", description)

    private fun enumProp(description: String, values: List<String>): JSONObject =
        prop("string", description).put("format", "enum").put("enum", JSONArray(values))

    private val defs: List<ToolDef> = listOf(
        ToolDef(
            "open_app",
            "Abre um aplicativo instalado no celular pelo nome. Exemplos: Spotify, WhatsApp, YouTube, Instagram, Câmera, Configurações.",
            JSONObject().put("name", prop("string", "Nome do aplicativo, como o usuário falou.")),
            listOf("name")
        ),
        ToolDef(
            "go_home",
            "Volta para a tela inicial do celular. Use quando pedirem para fechar ou sair de um app, porque o Android não deixa um app fechar outro.",
            JSONObject(),
            emptyList()
        ),
        ToolDef(
            "media_control",
            "Controla o que está tocando em qualquer app de música ou vídeo (Spotify, YouTube Music, Deezer...).",
            JSONObject().put(
                "action",
                enumProp(
                    "play = tocar/continuar, pause = pausar, toggle = alternar tocar/pausar, next = próxima música, previous = música anterior, restart = recomeçar a música atual, stop = parar.",
                    listOf("play", "pause", "toggle", "next", "previous", "restart", "stop")
                )
            ),
            listOf("action")
        ),
        ToolDef(
            "play_music",
            "Pede para um app de música tocar algo específico: música, artista, álbum, gênero ou playlist.",
            JSONObject()
                .put("query", prop("string", "O que tocar. Ex.: 'Back in Black AC/DC' ou 'playlist Rock Clássico'."))
                .put("app", enumProp("App de música. Padrão: spotify.", listOf("spotify", "youtube_music", "deezer"))),
            listOf("query")
        ),
        ToolDef(
            "set_volume",
            "Ajusta o volume de mídia do celular (música e vídeos).",
            JSONObject()
                .put(
                    "action",
                    enumProp(
                        "up = aumentar, down = diminuir, set = definir um nível, max = máximo, mute = silenciar, unmute = tirar do silencioso.",
                        listOf("up", "down", "set", "max", "mute", "unmute")
                    )
                )
                .put("level", prop("integer", "Nível de 0 a 10. Só para action = set.")),
            listOf("action")
        ),
        ToolDef(
            "flashlight",
            "Liga ou desliga a lanterna do celular.",
            JSONObject().put("on", prop("boolean", "true para ligar, false para desligar.")),
            listOf("on")
        ),
        ToolDef(
            "set_timer",
            "Cria um timer (contagem regressiva) no app de relógio.",
            JSONObject()
                .put("seconds", prop("integer", "Duração em segundos, de 1 a 86400."))
                .put("label", prop("string", "Nome do timer (opcional).")),
            listOf("seconds")
        ),
        ToolDef(
            "set_alarm",
            "Cria um alarme no app de relógio.",
            JSONObject()
                .put("hour", prop("integer", "Hora, de 0 a 23."))
                .put("minute", prop("integer", "Minutos, de 0 a 59."))
                .put("label", prop("string", "Nome do alarme (opcional).")),
            listOf("hour", "minute")
        ),
        ToolDef(
            "open_in_browser",
            "Abre um site ou uma pesquisa do Google no navegador, para ele ver na tela. Para responder perguntas, use search_web.",
            JSONObject().put("query", prop("string", "Endereço do site ou o que pesquisar.")),
            listOf("query")
        ),
        ToolDef(
            "device_status",
            "Informa a carga da bateria do celular e se está carregando.",
            JSONObject(),
            emptyList()
        ),
        ToolDef(
            "end_conversation",
            "Encerra a conversa e volta a esperar a palavra de ativação. Use quando o usuário se despedir, agradecer encerrando ou pedir para você descansar.",
            JSONObject(),
            emptyList()
        )
    )

    private fun schema(def: ToolDef): JSONObject {
        val s = JSONObject()
            .put("type", "OBJECT")
            .put("properties", JSONObject(def.params.toString()))
        if (def.required.isNotEmpty()) s.put("required", JSONArray(def.required))
        return s
    }

    /** Ferramentas no formato do Gemini (functionDeclarations). compat = sem campos novos, se o servidor recusar. */
    fun geminiDeclarations(compat: Boolean = false): JSONArray {
        val arr = JSONArray()
        for (d in defs) {
            val o = JSONObject().put("name", d.name).put("description", d.description)
            if (d.params.length() > 0) o.put("parameters", schema(d))
            arr.put(o)
        }
        for (o in skills.declarations(compat)) arr.put(o)
        return arr
    }

    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key, "")

    /** Executa uma ferramenta pedida pela IA. Rode na thread principal. */
    suspend fun execute(name: String, args: JSONObject): ToolResult {
        val clockBefore = if (name == "set_alarm" || name == "set_timer") JarvisAccess.instance?.foregroundPackage().orEmpty() else ""
        return try {
            when (name) {
                "open_app" -> openApp(args.text("name"))
                "go_home" -> goHome()
                "media_control" -> mediaControl(args.text("action"))
                "play_music" -> playMusic(args.text("query"), args.text("app"))
                "set_volume" -> setVolume(args.text("action"), args.optInt("level", -1))
                "flashlight" -> flashlight(args.optBoolean("on", true))
                "set_timer" -> setTimer(args.optInt("seconds", 0), args.text("label"), clockBefore)
                "set_alarm" -> setAlarm(args.optInt("hour", -1), args.optInt("minute", 0), args.text("label"), clockBefore)
                "open_in_browser", "web_search" -> webSearch(args.text("query"))
                "device_status" -> deviceStatus()
                else -> skills.execute(name, args)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult("Erro ao executar $name: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Com o Jarvis em segundo plano, o Android só deixa abrir telas se ele puder "aparecer sobre outros apps". */
    private fun backgroundNote(): String =
        if (Hub.uiVisible || Settings.canDrawOverlays(context)) ""
        else " Atenção: o app está em segundo plano sem a permissão 'Aparecer sobre outros apps', então o Android pode ter bloqueado. Peça para ativar nos Ajustes do app, em Permissões."

    // ---------- Abrir apps ----------

    private class AppEntry(val label: String, val pkg: String, val norm: String)

    private val aliases = mapOf(
        "zap" to "whatsapp",
        "zapzap" to "whatsapp",
        "zap zap" to "whatsapp",
        "wpp" to "whatsapp",
        "insta" to "instagram",
        "face" to "facebook",
        "yt" to "youtube",
        "config" to "configuracoes",
        "ajustes" to "configuracoes",
        "configuracao" to "configuracoes",
        "mapa" to "maps",
        "mapas" to "maps"
    )

    private fun normalize(s: String): String {
        val noAccents = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        return noAccents.replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    @Suppress("DEPRECATION")
    private fun launchableApps(): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map {
                val label = it.loadLabel(pm).toString()
                AppEntry(label, it.activityInfo.packageName, normalize(label))
            }
            .filter { it.pkg != context.packageName }
            .distinctBy { it.pkg }
    }

    private fun score(app: String, q: String): Int = when {
        app.isEmpty() -> 0
        app == q -> 100
        q.length >= 2 && app.startsWith(q) -> 85
        app.length >= 3 && q.startsWith(app) -> 80
        q.length >= 3 && app.contains(q) -> 75
        app.length >= 3 && q.contains(app) -> 70
        else -> (similarity(app, q) * 70).toInt()
    }

    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        return 1.0 - levenshtein(a, b).toDouble() / maxOf(a.length, b.length)
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val tmp = prev
            prev = cur
            cur = tmp
        }
        return prev[b.length]
    }

    private fun openApp(name: String): ToolResult {
        var q = normalize(name)
        if (q.isEmpty()) return ToolResult("Nenhum nome de aplicativo foi informado.")
        val alias = aliases[q]
        if (alias != null) q = alias
        val ranked = launchableApps().map { it to score(it.norm, q) }.sortedByDescending { it.second }
        val best = ranked.firstOrNull()
        if (best == null || best.second < 50) {
            val similar = ranked.take(3).joinToString(", ") { it.first.label }
            return ToolResult("Não encontrei um app chamado \"$name\". Os mais parecidos instalados são: $similar.")
        }
        val app = best.first
        val launch = context.packageManager.getLaunchIntentForPackage(app.pkg)
            ?: return ToolResult("O app ${app.label} não pode ser aberto.")
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        context.startActivity(launch)
        return ToolResult("Aplicativo ${app.label} aberto." + backgroundNote())
    }

    private fun goHome(): ToolResult {
        val home = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(home)
        return ToolResult("Voltei para a tela inicial." + backgroundNote())
    }

    // ---------- Música ----------

    private suspend fun mediaControl(action: String): ToolResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        fun press(code: Int) {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        when (action) {
            "play" -> press(KeyEvent.KEYCODE_MEDIA_PLAY)
            "pause" -> press(KeyEvent.KEYCODE_MEDIA_PAUSE)
            "toggle" -> press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next" -> press(KeyEvent.KEYCODE_MEDIA_NEXT)
            "previous" -> {
                // 1º toque volta ao início da música; o 2º vai para a anterior
                press(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                delay(350)
                press(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            }
            "restart" -> press(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "stop" -> press(KeyEvent.KEYCODE_MEDIA_STOP)
            else -> return ToolResult("Ação de mídia desconhecida: $action")
        }
        return ToolResult("Comando de mídia '$action' enviado ao app que está tocando.")
    }

    private fun playMusic(query: String, app: String): ToolResult {
        if (query.isBlank()) return ToolResult("Não sei o que tocar.")
        val pkg: String
        val label: String
        when (app.lowercase()) {
            "youtube_music", "youtube music" -> {
                pkg = "com.google.android.apps.youtube.music"
                label = "YouTube Music"
            }
            "deezer" -> {
                pkg = "deezer.android.app"
                label = "Deezer"
            }
            else -> {
                pkg = "com.spotify.music"
                label = "Spotify"
            }
        }
        val search = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            setPackage(pkg)
            putExtra(SearchManager.QUERY, query)
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(search)
            return ToolResult("Pedi para o $label tocar \"$query\"." + backgroundNote())
        } catch (e: ActivityNotFoundException) {
            // segue para o plano B
        }
        if (pkg == "com.spotify.music") {
            try {
                val view = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:" + Uri.encode(query)))
                    .setPackage(pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(view)
                return ToolResult("Abri a busca do Spotify com \"$query\"; falta tocar em play." + backgroundNote())
            } catch (e: ActivityNotFoundException) {
                // Spotify não instalado
            }
        }
        return ToolResult("O $label não parece estar instalado neste celular.")
    }

    // ---------- Volume e lanterna ----------

    private fun setVolume(action: String, level: Int): ToolResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(stream)
        val steps = maxOf(1, Math.round(max * 0.1f))
        when (action) {
            "up" -> repeat(steps) {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, if (it == steps - 1) AudioManager.FLAG_SHOW_UI else 0)
            }
            "down" -> repeat(steps) {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, if (it == steps - 1) AudioManager.FLAG_SHOW_UI else 0)
            }
            "mute" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            "unmute" -> am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
            "max" -> am.setStreamVolume(stream, max, AudioManager.FLAG_SHOW_UI)
            "set" -> {
                if (level !in 0..10) return ToolResult("Nível de volume inválido; use de 0 a 10.")
                am.setStreamVolume(stream, (level * max + 5) / 10, AudioManager.FLAG_SHOW_UI)
            }
            else -> return ToolResult("Ação de volume desconhecida: $action")
        }
        val now = am.getStreamVolume(stream)
        val pct = if (max > 0) now * 100 / max else 0
        return ToolResult("Volume da mídia agora em $pct%.")
    }

    private fun flashlight(on: Boolean): ToolResult {
        val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return ToolResult("Este celular não tem lanterna disponível.")
        cm.setTorchMode(id, on)
        return ToolResult(if (on) "Lanterna ligada." else "Lanterna desligada.")
    }

    // ---------- Relógio ----------

    private fun formatDuration(total: Int): String {
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        val parts = mutableListOf<String>()
        if (h > 0) parts.add(if (h == 1) "1 hora" else "$h horas")
        if (m > 0) parts.add(if (m == 1) "1 minuto" else "$m minutos")
        if (s > 0) parts.add(if (s == 1) "1 segundo" else "$s segundos")
        return parts.joinToString(" e ")
    }

    private fun isClock(pkg: String): Boolean = pkg.contains("clock", ignoreCase = true) || pkg.contains("alarm", ignoreCase = true)

    /**
     * Alguns relógios (como o da Samsung) abrem a tela deles mesmo pedindo para criar em segundo plano.
     * Com a Acessibilidade ligada, fecha o relógio na hora e volta para onde ele estava.
     */
    private suspend fun closeClock(before: String) {
        val access = JarvisAccess.instance ?: return
        if (isClock(before)) return
        repeat(8) {
            delay(300)
            val now = access.foregroundPackage()
            if (isClock(now)) {
                delay(250)
                access.back()
                delay(450)
                if (isClock(access.foregroundPackage())) access.back()
                return
            }
        }
    }

    private suspend fun setTimer(seconds: Int, label: String, clockBefore: String): ToolResult {
        if (seconds !in 1..86400) return ToolResult("Duração inválida para o timer.")
        if (Alarms.canExact(context)) {
            // o próprio app conta e toca: nada abre na tela
            val t = Alarms.createTimer(context, seconds, label)
            return ToolResult("Timer de ${formatDuration(seconds)} rodando em segundo plano; toca às ${t.time}.")
        }
        val timer = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_HISTORY)
        }
        return try {
            context.startActivity(timer)
            closeClock(clockBefore)
            ToolResult("Timer de ${formatDuration(seconds)} criado." + backgroundNote())
        } catch (e: ActivityNotFoundException) {
            ToolResult("Não encontrei um app de relógio que aceite timers.")
        }
    }

    private suspend fun setAlarm(hour: Int, minute: Int, label: String, clockBefore: String): ToolResult {
        if (hour !in 0..23 || minute !in 0..59) return ToolResult("Horário inválido para o alarme.")
        if (Alarms.canExact(context)) {
            // o próprio app agenda e toca: nada abre na tela
            val a = Alarms.create(context, hour, minute, label)
            return ToolResult(
                "Despertador ativado em segundo plano para ${Alarms.dayWord(a.at)} às ${a.time}" +
                    (if (label.isNotBlank()) " ($label)" else "") + "."
            )
        }
        val alarm = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (label.isNotBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NO_HISTORY)
        }
        val now = java.util.Calendar.getInstance()
        val passed = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE) >= hour * 60 + minute
        val day = if (passed) "amanhã" else "hoje"
        return try {
            context.startActivity(alarm)
            closeClock(clockBefore)
            ToolResult("Despertador ativado para $day às " + String.format("%02d:%02d", hour, minute) + "." + backgroundNote())
        } catch (e: ActivityNotFoundException) {
            ToolResult("Não encontrei um app de relógio que aceite alarmes.")
        }
    }

    // ---------- Internet e bateria ----------

    private fun webSearch(query: String): ToolResult {
        if (query.isBlank()) return ToolResult("Nada para pesquisar.")
        val q = query.trim()
        val uri = if (q.startsWith("http://") || q.startsWith("https://")) Uri.parse(q)
        else Uri.parse("https://www.google.com/search?q=" + Uri.encode(q))
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return ToolResult("Pesquisa aberta no navegador." + backgroundNote())
    }

    private fun deviceStatus(): ToolResult {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        return ToolResult("Bateria em $pct%" + (if (charging) ", carregando." else ", fora da tomada."))
    }
}
