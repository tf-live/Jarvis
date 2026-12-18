package br.com.tfeventos.jarvis

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.util.Xml
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

private val PT: Locale = Locale.forLanguageTag("pt-BR")

/**
 * Os poderes da V3: pesquisa na internet, memória, rotinas, ligações, WhatsApp/SMS, agenda,
 * rotas no Waze, controle da tela de qualquer app (Acessibilidade) e o vMix.
 */
class Skills(private val context: Context) {
    private val prefs = Prefs(context)
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // ---------- Declarações para o Gemini ----------

    private class Def(
        val name: String,
        val description: String,
        val params: JSONObject,
        val required: List<String>,
        val blocking: Boolean
    )

    private fun prop(type: String, description: String): JSONObject =
        JSONObject().put("type", type.uppercase()).put("description", description)

    private fun enumProp(description: String, values: List<String>): JSONObject =
        prop("string", description).put("format", "enum").put("enum", JSONArray(values))

    private val defs = listOf(
        Def(
            "search_web",
            "Pesquisa no Google e devolve a resposta: clima, notícias, resultados de jogos, cotações, trânsito, horários, endereços e qualquer fato atual.",
            JSONObject().put("query", prop("string", "O que pesquisar, com cidade e data quando fizer sentido.")),
            listOf("query"), true
        ),
        Def(
            "navigate",
            "Abre o Waze (ou o Google Maps) com a rota até o destino, saindo da localização atual, e lê na tela o tempo de viagem, a distância e a chegada prevista.",
            JSONObject()
                .put("destination", prop("string", "Endereço ou lugar de destino, como ele falou. Ex.: 'Avenida Paulista, 1009, São Paulo'."))
                .put("app", enumProp("App de navegação. Padrão: waze.", listOf("waze", "google_maps"))),
            listOf("destination"), true
        ),
        Def(
            "call_contact",
            "Liga para um contato da agenda do celular (ou para um número).",
            JSONObject().put("contact", prop("string", "Nome do contato ou número de telefone.")),
            listOf("contact"), true
        ),
        Def(
            "send_whatsapp",
            "Envia uma mensagem de WhatsApp para um contato. Confirme o contato e o texto com ele antes, a não ser que ele mande enviar direto.",
            JSONObject()
                .put("contact", prop("string", "Nome do contato ou número."))
                .put("message", prop("string", "Texto da mensagem.")),
            listOf("contact", "message"), true
        ),
        Def(
            "send_sms",
            "Envia um SMS para um contato. Confirme o contato e o texto com ele antes, a não ser que ele mande enviar direto.",
            JSONObject()
                .put("contact", prop("string", "Nome do contato ou número."))
                .put("message", prop("string", "Texto da mensagem.")),
            listOf("contact", "message"), true
        ),
        Def(
            "agenda",
            "Lê os compromissos da agenda do celular.",
            JSONObject()
                .put("days", prop("integer", "Quantos dias olhar (1 = só um dia, 7 = uma semana)."))
                .put("from_tomorrow", prop("boolean", "true para começar amanhã; false (padrão) para começar hoje.")),
            emptyList(), true
        ),
        Def(
            "create_event",
            "Cria um compromisso na agenda do celular, com lembrete 15 minutos antes.",
            JSONObject()
                .put("title", prop("string", "Título do compromisso."))
                .put("start", prop("string", "Início no formato AAAA-MM-DDTHH:MM (ex.: 2026-12-18T15:00)."))
                .put("duration_minutes", prop("integer", "Duração em minutos. Padrão: 60."))
                .put("location", prop("string", "Local (opcional).")),
            listOf("title", "start"), true
        ),
        Def(
            "alarm_control",
            "Mexe nos despertadores e timers já criados, em segundo plano: desativar, reativar, apagar ou listar (pelo horário ou todos), parar o que está tocando, soneca e cancelar timers.",
            JSONObject()
                .put(
                    "action",
                    enumProp(
                        "off = desativar, on = reativar, delete = apagar, list = listar os despertadores e timers, stop_ringing = parar o que está tocando, snooze = soneca, cancel_timer = cancelar timers.",
                        listOf("off", "on", "delete", "list", "stop_ringing", "snooze", "cancel_timer")
                    )
                )
                .put("hour", prop("integer", "Hora do alarme, de 0 a 23 (para off/on de um alarme)."))
                .put("minute", prop("integer", "Minutos do alarme, de 0 a 59."))
                .put("all", prop("boolean", "true para todos os alarmes.")),
            listOf("action"), true
        ),
        Def(
            "read_screen",
            "Lê o texto e os botões que estão na tela do app aberto agora. Use para operar apps e conferir o resultado de uma ação.",
            JSONObject(), emptyList(), true
        ),
        Def(
            "tap_on_screen",
            "Toca num botão ou item da tela do app aberto, pelo texto que aparece nele.",
            JSONObject().put("target", prop("string", "Texto do botão ou item. Ex.: 'Enviar', 'Ir agora', 'Aceitar'.")),
            listOf("target"), true
        ),
        Def(
            "type_text",
            "Escreve um texto no campo em foco do app aberto (ex.: caixa de busca ou de mensagem).",
            JSONObject()
                .put("text", prop("string", "Texto a escrever."))
                .put("submit", prop("boolean", "true para confirmar/enviar depois de escrever.")),
            listOf("text"), true
        ),
        Def(
            "go_back",
            "Volta uma tela (como o botão voltar do celular).",
            JSONObject(), emptyList(), false
        ),
        Def(
            "scroll",
            "Rola a tela do app aberto.",
            JSONObject().put("direction", enumProp("down = para baixo, up = para cima.", listOf("down", "up"))),
            listOf("direction"), true
        ),
        Def(
            "remember",
            "Guarda um fato na memória permanente (ex.: preferências, senhas de Wi-Fi de eventos, nomes, datas).",
            JSONObject().put("fact", prop("string", "O fato, numa frase curta.")),
            listOf("fact"), false
        ),
        Def(
            "forget",
            "Apaga um fato da memória permanente.",
            JSONObject().put("fact", prop("string", "O fato a esquecer (pode ser parte dele).")),
            listOf("fact"), false
        ),
        Def(
            "save_routine",
            "Cria ou atualiza uma rotina com nome e passos (ex.: 'Bom dia': dizer a previsão do tempo, ler a agenda do dia e tocar a playlist Manhã).",
            JSONObject()
                .put("name", prop("string", "Nome da rotina."))
                .put("steps", prop("string", "Os passos, em ordem, numa frase ou lista curta.")),
            listOf("name", "steps"), false
        ),
        Def(
            "run_routine",
            "Busca uma rotina salva pelo nome e devolve os passos para você executar agora.",
            JSONObject().put("name", prop("string", "Nome da rotina.")),
            listOf("name"), true
        ),
        Def(
            "delete_routine",
            "Apaga uma rotina salva.",
            JSONObject().put("name", prop("string", "Nome da rotina.")),
            listOf("name"), false
        ),
        Def(
            "vmix_status",
            "Consulta o vMix: entradas (número e nome), o que está no programa e no preview, e se está gravando ou transmitindo.",
            JSONObject(), emptyList(), true
        ),
        Def(
            "vmix_function",
            "Executa uma função da API do vMix. Ex.: Cut, Fade (com duration), PreviewInput, ActiveInput, QuickPlay, StartRecording, StopRecording, StartStreaming, StopStreaming, StartExternal, OverlayInput1In, OverlayInput1Out, SetVolume, AudioOn, AudioOff, FadeToBlack.",
            JSONObject()
                .put("function", prop("string", "Nome exato da função da API do vMix."))
                .put("input", prop("string", "Número, nome ou chave da entrada (opcional)."))
                .put("value", prop("string", "Valor extra da função (opcional)."))
                .put("duration", prop("integer", "Duração em milissegundos, para transições (opcional).")),
            listOf("function"), true
        )
    )

    /** compat = true tira campos novos (behavior), caso o servidor recuse. */
    fun declarations(compat: Boolean): List<JSONObject> = defs.map { d ->
        val o = JSONObject().put("name", d.name).put("description", d.description)
        if (d.params.length() > 0) {
            val s = JSONObject().put("type", "OBJECT").put("properties", JSONObject(d.params.toString()))
            if (d.required.isNotEmpty()) s.put("required", JSONArray(d.required))
            o.put("parameters", s)
        }
        if (d.blocking && !compat) o.put("behavior", "BLOCKING")
        o
    }

    fun handles(name: String): Boolean = defs.any { it.name == name }

    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key, "").trim()

    suspend fun execute(name: String, args: JSONObject): ToolResult = when (name) {
        "search_web" -> searchWeb(args.text("query"))
        "navigate" -> navigate(args.text("destination"), args.text("app"))
        "call_contact" -> callContact(args.text("contact"))
        "send_whatsapp" -> sendWhatsapp(args.text("contact"), args.text("message"))
        "send_sms" -> sendSms(args.text("contact"), args.text("message"))
        "agenda" -> agenda(args.optInt("days", 1), args.optBoolean("from_tomorrow", false))
        "create_event" -> createEvent(args.text("title"), args.text("start"), args.optInt("duration_minutes", 60), args.text("location"))
        "alarm_control" -> alarmControl(args.text("action"), args.optInt("hour", -1), args.optInt("minute", 0), args.optBoolean("all", false))
        "read_screen" -> readScreen()
        "tap_on_screen" -> withAccess { it.tap(args.text("target")) }
        "type_text" -> withAccess { it.typeText(args.text("text"), args.optBoolean("submit", false)) }
        "go_back" -> withAccess { if (it.back()) "Voltei uma tela." else "Não consegui voltar." }
        "scroll" -> withAccess { it.scroll(args.text("direction") != "up") }
        "remember" -> remember(args.text("fact"))
        "forget" -> forget(args.text("fact"))
        "save_routine" -> saveRoutine(args.text("name"), args.text("steps"))
        "run_routine" -> runRoutine(args.text("name"))
        "delete_routine" -> deleteRoutine(args.text("name"))
        "vmix_status" -> ToolResult(Vmix.status(prefs.vmixHost))
        "vmix_function" -> ToolResult(
            Vmix.call(prefs.vmixHost, args.text("function"), args.text("input"), args.text("value"), args.optInt("duration", 0))
        )
        else -> ToolResult("Ferramenta desconhecida: $name")
    }

    // ---------- Utilidades ----------

    private fun has(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun installed(pkg: String): Boolean = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: Exception) {
        false
    }

    private fun start(intent: Intent) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun backgroundNote(): String =
        if (Hub.uiVisible || Settings.canDrawOverlays(context)) ""
        else " Atenção: sem a permissão 'Aparecer sobre outros apps' o Android pode ter bloqueado a abertura em segundo plano."

    private fun noAccess(): String =
        "A Acessibilidade do app (acesso aos apps) está desligada; sem ela não consigo ler nem tocar na tela. " +
            "Peça para ativar em Ajustes do app > Permissões > Acesso total aos apps."

    private suspend fun withAccess(block: (JarvisAccess) -> String): ToolResult {
        val access = JarvisAccess.instance ?: return ToolResult(noAccess())
        return ToolResult(withContext(Dispatchers.Default) { block(access) })
    }

    private fun digits(s: String): String = s.filter { it.isDigit() }

    private fun now(pattern: String): String = SimpleDateFormat(pattern, PT).format(Date())

    // ---------- Pesquisa na internet (Gemini + Google Search) ----------

    private suspend fun searchWeb(query: String): ToolResult = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext ToolResult("Nada para pesquisar.")
        val key = prefs.geminiKey
        if (key.isBlank()) return@withContext ToolResult("Falta a chave do Gemini nos Ajustes.")
        val city = prefs.city
        val system = "Você pesquisa no Google para um assistente de voz. Responda em português do Brasil, em até 4 frases curtas e diretas, " +
            "com os fatos principais (números, horários, nomes, placares, temperaturas). Agora é ${now("EEEE, d 'de' MMMM 'de' yyyy, HH:mm")}." +
            (if (city.isNotBlank()) " O usuário está em $city." else "")
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put(
                "contents",
                JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", query))))
            )
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            .toString()
        var last = ""
        for (model in SEARCH_MODELS) {
            val (code, text) = post(
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
                body, key
            )
            if (code in 200..299) {
                val answer = parseAnswer(text)
                if (answer.isNotBlank()) return@withContext ToolResult("Resultado da pesquisa: $answer")
                last = "resposta vazia"
            } else if (code == 429) {
                return@withContext ToolResult("O limite grátis de pesquisas do Gemini acabou por agora. Tente de novo mais tarde.")
            } else if (code == 400 && text.contains("API key", ignoreCase = true)) {
                return@withContext ToolResult("A chave do Gemini foi recusada na pesquisa.")
            } else {
                last = if (code > 0) "HTTP $code" else text
            }
        }
        ToolResult("Não consegui pesquisar agora ($last).")
    }

    private fun post(url: String, body: String, key: String): Pair<Int, String> = try {
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", key)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { r -> r.code to (r.body?.string().orEmpty()) }
    } catch (e: Exception) {
        0 to (e.javaClass.simpleName + ": " + (e.message ?: ""))
    }

    private fun parseAnswer(json: String): String = try {
        val parts = JSONObject(json).optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")
        val sb = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                sb.append(parts.optJSONObject(i)?.optString("text").orEmpty())
            }
        }
        sb.toString().trim()
    } catch (e: Exception) {
        ""
    }

    // ---------- Rotas ----------

    private suspend fun navigate(destination: String, app: String): ToolResult {
        if (destination.isBlank()) return ToolResult("Para onde é a rota?")
        val hasWaze = installed(WAZE)
        val useMaps = app == "google_maps" || !hasWaze
        val pkg = if (useMaps) MAPS else WAZE
        val appName = if (useMaps) "Google Maps" else "Waze"
        val intent = if (useMaps) {
            Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(destination) + "&mode=d")).setPackage(MAPS)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?q=" + Uri.encode(destination) + "&navigate=yes")).setPackage(WAZE)
        }
        try {
            start(intent)
        } catch (e: ActivityNotFoundException) {
            val web = "https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=" + Uri.encode(destination)
            start(Intent(Intent.ACTION_VIEW, Uri.parse(web)))
            return ToolResult("Waze e Google Maps não encontrados; abri a rota no navegador.")
        }
        val clock = now("HH:mm")
        val access = JarvisAccess.instance
            ?: return ToolResult(
                "Rota para \"$destination\" aberta no $appName, saindo da localização atual. Agora são $clock. " +
                    "Não consigo ler tempo, distância e chegada porque a Acessibilidade do app (acesso aos apps) está desligada " +
                    "(Ajustes do app > Permissões > Acesso total aos apps)." + backgroundNote()
            )
        // espera o app calcular a rota e lê a tela
        delay(2500)
        var info = ""
        val until = System.currentTimeMillis() + 14000
        while (System.currentTimeMillis() < until) {
            val text = withContext(Dispatchers.Default) { access.screenText(pkg, 3000) }
            if (text.isNotBlank()) info = text
            if (looksLikeTrip(text)) break
            delay(900)
        }
        // se aparecer o botão de iniciar a navegação, toca nele
        val started = withContext(Dispatchers.Default) { access.clickInPackage(pkg, emptyList(), GO_LABELS) }
        if (started) {
            delay(2500)
            val after = withContext(Dispatchers.Default) { access.screenText(pkg, 3000) }
            if (looksLikeTrip(after)) info = after
        }
        val trip = tripLines(info)
        return if (trip.isNotBlank()) {
            ToolResult(
                "Rota para \"$destination\" no $appName, saindo da localização atual. Agora são $clock. " +
                    "Dados lidos na tela do $appName: $trip. Diga o tempo de viagem, os quilômetros e o horário previsto de chegada " +
                    "(se a chegada não aparecer, some o tempo de viagem ao horário de agora)."
            )
        } else {
            ToolResult(
                "Rota para \"$destination\" aberta no $appName, mas não consegui ler os dados da viagem na tela. " +
                    "Agora são $clock. O que apareceu: ${info.take(500).ifBlank { "nada (o app ainda estava carregando)" }}"
            )
        }
    }

    private fun looksLikeTrip(t: String): Boolean {
        val s = t.lowercase()
        return Regex("\\d+\\s*(min|h)").containsMatchIn(s) &&
            (Regex("\\d+([.,]\\d+)?\\s*km").containsMatchIn(s) || Regex("\\d{1,2}:\\d{2}").containsMatchIn(s))
    }

    private fun tripLines(t: String): String =
        t.lines().map { it.removePrefix("[botão] ").trim() }
            .filter { line -> line.isNotEmpty() && line.length < 90 && line.any { it.isDigit() } }
            .distinct().take(20).joinToString(" | ")

    private suspend fun readScreen(): ToolResult {
        val access = JarvisAccess.instance ?: return ToolResult(noAccess())
        val (pkg, text) = withContext(Dispatchers.Default) { access.foregroundPackage() to access.screenText(null, 3500) }
        return if (text.isBlank()) ToolResult("Não há texto legível na tela agora ($pkg).")
        else ToolResult("Tela do app $pkg:\n$text")
    }

    // ---------- Alarmes já criados ----------

    private fun isClock(pkg: String): Boolean = pkg.contains("clock", ignoreCase = true) || pkg.contains("alarm", ignoreCase = true)

    /** Reconhece o horário na tela do Relógio: "09:00", "9:00", "21:00" (e "9:00" no formato de 12 horas). */
    private fun timeRegex(hour: Int, minute: Int): Regex {
        val mm = String.format(Locale.US, "%02d", minute)
        return Regex("(^|[^0-9])0?$hour[:hH]$mm([^0-9]|$)")
    }

    private suspend fun alarmControl(action: String, hour: Int, minute: Int, all: Boolean): ToolResult {
        // 1) os despertadores do próprio app: tudo em segundo plano
        val mine = Alarms.all(context)
        val m0 = minute.coerceIn(0, 59)
        when (action) {
            "list" -> {
                if (mine.isEmpty()) return ToolResult("Nenhum despertador ou timer criado pelo app.")
                return ToolResult(
                    "Despertadores e timers: " + mine.joinToString("; ") {
                        (if (it.timer) "timer até ${it.time}" else "${it.time} (${Alarms.dayWord(it.at)})") +
                            (if (it.label.isNotBlank() && !it.timer) " ${it.label}" else "") +
                            (if (it.enabled) " ativo" else " desativado")
                    }
                )
            }
            "stop_ringing" -> {
                val n = Alarms.stopAll(context)
                if (n > 0) return ToolResult("Despertador desligado.")
            }
            "snooze" -> {
                val id = Alarms.ringing(context).firstOrNull()
                if (id != null && Alarms.snooze(context, id)) return ToolResult("Soneca de 5 minutos.")
            }
            "cancel_timer" -> {
                val timers = mine.filter { it.timer }
                if (timers.isEmpty()) return ToolResult("Não há timer rodando.")
                for (t in timers) Alarms.delete(context, t.id)
                return ToolResult(if (timers.size == 1) "Timer cancelado." else "${timers.size} timers cancelados.")
            }
            "off", "on", "delete" -> {
                val targets = mine.filter { !it.timer && (all || (it.hour == hour && it.minute == m0)) }
                if (targets.isNotEmpty()) {
                    for (t in targets) {
                        if (action == "delete") Alarms.delete(context, t.id) else Alarms.setEnabled(context, t.id, action == "on")
                    }
                    val done = when (action) {
                        "delete" -> "apagado"
                        "on" -> "ativado"
                        else -> "desativado"
                    }
                    return ToolResult(
                        if (targets.size == 1) "Despertador das ${targets[0].time} $done."
                        else "${targets.size} despertadores ${done}s."
                    )
                }
                if (action == "delete") return ToolResult("Não achei esse despertador entre os criados pelo app.")
            }
        }
        // 2) alarmes antigos, criados no app Relógio: só dá abrindo o Relógio rapidinho
        if (action == "stop_ringing" || action == "snooze") {
            val snooze = action == "snooze"
            try {
                start(Intent(if (snooze) AlarmClock.ACTION_SNOOZE_ALARM else AlarmClock.ACTION_DISMISS_ALARM))
                return ToolResult(if (snooze) "Alarme adiado (soneca)." else "Alarme desligado.")
            } catch (e: ActivityNotFoundException) {
                val access = JarvisAccess.instance ?: return ToolResult("O relógio não aceitou o comando; ele precisa tocar no alarme.")
                val labels = if (snooze) listOf("Soneca", "Adiar", "Snooze") else listOf("Dispensar", "Parar", "Desligar", "Dismiss", "Stop")
                val ok = withContext(Dispatchers.Default) { access.clickInPackage(null, emptyList(), labels) }
                return ToolResult(if (ok) "Pronto." else "Não achei o botão do alarme na tela.")
            }
        }
        val on = action == "on"
        val m = minute.coerceIn(0, 59)
        if (!all && hour !in 0..23) return ToolResult("Qual é o horário do alarme?")
        val what = if (all) "todos os alarmes" else "o alarme das " + String.format(Locale.US, "%02d:%02d", hour, m)
        val verb = if (on) "ativado" else "desativado"
        val access = JarvisAccess.instance
        if (access == null) {
            // sem a Acessibilidade: usa o pedido oficial do Android (o relógio pode pedir confirmação na tela)
            if (!on) {
                val dismiss = Intent(AlarmClock.ACTION_DISMISS_ALARM).apply {
                    if (all) {
                        putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_ALL)
                    } else {
                        putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
                        putExtra(AlarmClock.EXTRA_HOUR, hour)
                        putExtra(AlarmClock.EXTRA_MINUTES, m)
                        putExtra(AlarmClock.EXTRA_IS_PM, hour >= 12)
                    }
                }
                try {
                    start(dismiss)
                    return ToolResult("Pedi ao Relógio para desativar $what; ele pode pedir confirmação na tela. Com a Acessibilidade do app ligada, eu desativo direto.")
                } catch (e: ActivityNotFoundException) {
                    // segue para abrir a lista
                }
            }
            start(Intent(AlarmClock.ACTION_SHOW_ALARMS))
            return ToolResult("Abri a lista de alarmes; falta tocar na chave de $what. Com a Acessibilidade do app ligada, eu faço isso sozinho.")
        }

        val before = withContext(Dispatchers.Default) { access.foregroundPackage() }
        start(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        var clock = ""
        for (i in 0 until 15) {
            delay(300)
            val fg = withContext(Dispatchers.Default) { access.foregroundPackage() }
            if (isClock(fg)) {
                clock = fg
                break
            }
        }
        if (clock.isEmpty()) return ToolResult("Abri o Relógio, mas não consegui ver a lista de alarmes.")
        delay(600)

        val text = if (all) {
            val n = withContext(Dispatchers.Default) { access.switchAll(clock, on) }
            if (n > 0) "$n alarme(s) $verb(s)." else "Nenhum alarme precisou mudar."
        } else {
            val h12 = if (hour % 12 == 0) 12 else hour % 12
            val patterns = ArrayList<Regex>()
            patterns.add(timeRegex(hour, m))
            if (h12 != hour) patterns.add(timeRegex(h12, m))
            var result = SwitchResult.NOT_FOUND
            loop@ for (attempt in 0 until 4) {
                for (p in patterns) {
                    result = withContext(Dispatchers.Default) { access.switchInRow(clock, { t -> p.containsMatchIn(t) }, on) }
                    if (result != SwitchResult.NOT_FOUND) break@loop
                }
                withContext(Dispatchers.Default) { access.scroll(true) }
                delay(500)
            }
            when (result) {
                SwitchResult.CHANGED -> "Alarme das " + String.format(Locale.US, "%02d:%02d", hour, m) + " $verb."
                SwitchResult.ALREADY -> "O alarme das " + String.format(Locale.US, "%02d:%02d", hour, m) + " já estava $verb."
                SwitchResult.FAILED -> "Achei o alarme, mas a chave não respondeu. Peça para ele conferir no Relógio."
                SwitchResult.NOT_FOUND -> "Não achei nenhum alarme às " + String.format(Locale.US, "%02d:%02d", hour, m) + " no Relógio."
            }
        }
        // volta para onde ele estava
        delay(500)
        if (!isClock(before)) {
            if (isClock(withContext(Dispatchers.Default) { access.foregroundPackage() })) access.back()
            delay(450)
            if (isClock(withContext(Dispatchers.Default) { access.foregroundPackage() })) access.back()
        }
        return ToolResult(text)
    }

    // ---------- Contatos, ligações e mensagens ----------

    private sealed class Who {
        class Found(val name: String, val number: String) : Who()
        class Many(val names: List<String>) : Who()
        object NotFound : Who()
        object NoPermission : Who()
    }

    private class Entry(val name: String, val number: String, val mobile: Boolean)

    private fun resolve(query: String): Who {
        val q = query.trim()
        if (digits(q).length >= 8 && q.none { it.isLetter() }) return Who.Found(q, q)
        if (!has(Manifest.permission.READ_CONTACTS)) return Who.NoPermission
        val nq = JarvisAccess.norm(q)
        if (nq.isEmpty()) return Who.NotFound
        val found = ArrayList<Entry>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE
            ),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val number = c.getString(1) ?: continue
                val n = JarvisAccess.norm(name)
                if (n == nq || n.split(" ").contains(nq) || n.contains(nq)) {
                    found.add(Entry(name, number, c.getInt(2) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE))
                }
            }
        }
        if (found.isEmpty()) return Who.NotFound
        // prioridade: nome exato > primeiro nome igual > contém
        fun rank(e: Entry): Int {
            val n = JarvisAccess.norm(e.name)
            return when {
                n == nq -> 0
                n.startsWith("$nq ") -> 1
                else -> 2
            }
        }
        val best = found.minOf { rank(it) }
        val top = found.filter { rank(it) == best }
        val names = top.map { it.name.trim() }.distinctBy { JarvisAccess.norm(it) }
        if (names.size > 1) return Who.Many(names.take(6))
        val pick = top.firstOrNull { it.mobile } ?: top.first()
        return Who.Found(pick.name.trim(), pick.number)
    }

    private fun whoProblem(who: Who, query: String): ToolResult = when (who) {
        is Who.Many -> ToolResult("Encontrei mais de um contato: ${who.names.joinToString(", ")}. Pergunte qual deles.")
        Who.NoPermission -> ToolResult("Não tenho permissão para ler os contatos. Peça para ativar em Ajustes do app > Permissões > Contatos e ligações.")
        else -> ToolResult("Não achei \"$query\" nos contatos.")
    }

    private fun callContact(query: String): ToolResult {
        if (query.isBlank()) return ToolResult("Para quem devo ligar?")
        val who = resolve(query)
        if (who !is Who.Found) return whoProblem(who, query)
        val uri = Uri.parse("tel:" + Uri.encode(who.number))
        val canCall = has(Manifest.permission.CALL_PHONE)
        start(Intent(if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL, uri))
        return if (canCall) {
            ToolResult("Ligando para ${who.name}. Despeça-se em poucas palavras; a conversa vai ser encerrada para a ligação." + backgroundNote(), end = true)
        } else {
            ToolResult("Abri o discador com o número de ${who.name}; falta tocar em ligar (com a permissão de Ligações eu ligo direto)." + backgroundNote(), end = true)
        }
    }

    /** Número no formato internacional do WhatsApp (Brasil por padrão). */
    private fun waNumber(raw: String): String {
        val plus = raw.trim().startsWith("+")
        var d = digits(raw)
        if (plus) return d
        if (d.startsWith("00")) return d.drop(2)
        if (d.startsWith("0")) d = if (d.length >= 12) d.drop(3) else d.drop(1)
        return if (d.length in 10..11) "55$d" else d
    }

    private suspend fun sendWhatsapp(query: String, message: String): ToolResult {
        if (message.isBlank()) return ToolResult("Qual é a mensagem?")
        val who = resolve(query)
        if (who !is Who.Found) return whoProblem(who, query)
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { installed(it) }
            ?: return ToolResult("O WhatsApp não está instalado.")
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=" + waNumber(who.number) + "&text=" + Uri.encode(message))
        start(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))
        val access = JarvisAccess.instance
            ?: return ToolResult(
                "Abri a conversa com ${who.name} no WhatsApp com a mensagem pronta; falta tocar em enviar. " +
                    "Com a Acessibilidade do app (acesso aos apps) ligada, eu envio sozinho." + backgroundNote()
            )
        val sent = clickWhenReady(access, pkg, listOf("$pkg:id/send"), listOf("Enviar", "Send"))
        return if (sent) ToolResult("Mensagem enviada no WhatsApp para ${who.name}: \"$message\".")
        else ToolResult("Abri a conversa com ${who.name} com a mensagem pronta, mas não achei o botão de enviar. Peça para ele tocar em enviar.")
    }

    private suspend fun sendSms(query: String, message: String): ToolResult {
        if (message.isBlank()) return ToolResult("Qual é a mensagem?")
        val who = resolve(query)
        if (who !is Who.Found) return whoProblem(who, query)
        start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(who.number))).putExtra("sms_body", message))
        val access = JarvisAccess.instance
            ?: return ToolResult("Abri o SMS para ${who.name} com o texto pronto; falta tocar em enviar." + backgroundNote())
        val sent = clickWhenReady(
            access, null, emptyList(),
            listOf("Enviar", "Send", "Enviar SMS", "Send SMS", "Enviar mensagem", "Send message")
        )
        return if (sent) ToolResult("SMS enviado para ${who.name}: \"$message\".")
        else ToolResult("Abri o SMS para ${who.name} com o texto pronto, mas não achei o botão de enviar. Peça para ele tocar em enviar.")
    }

    private suspend fun clickWhenReady(access: JarvisAccess, pkg: String?, ids: List<String>, labels: List<String>): Boolean {
        delay(1300)
        val until = System.currentTimeMillis() + 6000
        while (System.currentTimeMillis() < until) {
            if (withContext(Dispatchers.Default) { access.clickInPackage(pkg, ids, labels) }) return true
            delay(450)
        }
        return false
    }

    // ---------- Agenda ----------

    private fun agenda(days: Int, fromTomorrow: Boolean): ToolResult {
        if (!has(Manifest.permission.READ_CALENDAR)) {
            return ToolResult("Não tenho permissão para ler a agenda. Peça para ativar em Ajustes do app > Permissões > Agenda.")
        }
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (fromTomorrow) add(Calendar.DAY_OF_MONTH, 1)
        }
        val begin = cal.timeInMillis
        cal.add(Calendar.DAY_OF_MONTH, days.coerceIn(1, 31))
        val end = cal.timeInMillis
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, begin)
        ContentUris.appendId(builder, end)
        val day = SimpleDateFormat("EEE dd/MM", PT)
        val dayUtc = SimpleDateFormat("EEE dd/MM", PT).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val hour = SimpleDateFormat("HH:mm", PT)
        val items = ArrayList<String>()
        context.contentResolver.query(
            builder.build(),
            arrayOf(
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.EVENT_LOCATION
            ),
            null, null, CalendarContract.Instances.BEGIN + " ASC"
        )?.use { c ->
            while (c.moveToNext() && items.size < 30) {
                val title = c.getString(0)?.ifBlank { null } ?: "(sem título)"
                val b = c.getLong(1)
                val e = c.getLong(2)
                val allDay = c.getInt(3) == 1
                val loc = c.getString(4).orEmpty()
                val whenText = if (allDay) dayUtc.format(Date(b)) + " (dia todo)"
                else day.format(Date(b)) + " " + hour.format(Date(b)) + "–" + hour.format(Date(e))
                items.add("$whenText: $title" + if (loc.isNotBlank()) " ($loc)" else "")
            }
        }
        return if (items.isEmpty()) ToolResult("Nenhum compromisso nesse período.")
        else ToolResult("Compromissos: " + items.joinToString("; "))
    }

    private fun parseStart(s: String): Long? {
        val clean = s.trim().replace(" ", "T")
        for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd")) {
            try {
                val f = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
                val d = f.parse(clean.take(pattern.replace("'", "").length))
                if (d != null) return d.time
            } catch (e: Exception) {
                // tenta o próximo formato
            }
        }
        return null
    }

    private fun primaryCalendar(): Long? {
        var best: Long? = null
        var bestScore = -1
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.IS_PRIMARY,
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.VISIBLE
            ),
            null, null, null
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getInt(2) < CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) continue
                val score = (if (c.getInt(1) == 1) 4 else 0) +
                    (if (c.getString(3) == "com.google") 2 else 0) +
                    (if (c.getInt(4) == 1) 1 else 0)
                if (score > bestScore) {
                    bestScore = score
                    best = c.getLong(0)
                }
            }
        }
        return best
    }

    private fun createEvent(title: String, startText: String, minutes: Int, location: String): ToolResult {
        if (title.isBlank()) return ToolResult("Qual é o título do compromisso?")
        val begin = parseStart(startText) ?: return ToolResult("Data e hora inválidas: use AAAA-MM-DDTHH:MM.")
        val duration = (if (minutes > 0) minutes else 60).coerceIn(5, 24 * 60)
        val end = begin + duration * 60_000L
        val label = SimpleDateFormat("EEEE, dd/MM 'às' HH:mm", PT).format(Date(begin))
        if (has(Manifest.permission.WRITE_CALENDAR) && has(Manifest.permission.READ_CALENDAR)) {
            val calendarId = primaryCalendar()
            if (calendarId != null) {
                val values = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, calendarId)
                    put(CalendarContract.Events.TITLE, title)
                    put(CalendarContract.Events.DTSTART, begin)
                    put(CalendarContract.Events.DTEND, end)
                    put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                    put(CalendarContract.Events.HAS_ALARM, 1)
                    if (location.isNotBlank()) put(CalendarContract.Events.EVENT_LOCATION, location)
                }
                val id = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)?.lastPathSegment?.toLongOrNull()
                if (id != null) {
                    try {
                        context.contentResolver.insert(
                            CalendarContract.Reminders.CONTENT_URI,
                            ContentValues().apply {
                                put(CalendarContract.Reminders.EVENT_ID, id)
                                put(CalendarContract.Reminders.MINUTES, 15)
                                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                            }
                        )
                    } catch (e: Exception) {
                        // o evento já foi criado
                    }
                    return ToolResult("Compromisso criado: $title, $label, $duration minutos, com lembrete 15 minutos antes.")
                }
            }
        }
        start(
            Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                .putExtra(CalendarContract.Events.TITLE, title)
                .putExtra(CalendarContract.Events.EVENT_LOCATION, location)
        )
        return ToolResult("Abri a agenda com o compromisso preenchido ($label); falta tocar em salvar. Com a permissão de Agenda eu salvo direto." + backgroundNote())
    }

    // ---------- Memória e rotinas ----------

    private fun remember(fact: String): ToolResult {
        if (fact.isBlank()) return ToolResult("O que devo guardar?")
        val list = prefs.memories.toMutableList()
        if (list.none { JarvisAccess.norm(it) == JarvisAccess.norm(fact) }) list.add(fact)
        prefs.memories = list
        return ToolResult("Guardado na memória: $fact")
    }

    private fun forget(fact: String): ToolResult {
        val q = JarvisAccess.norm(fact)
        val list = prefs.memories.toMutableList()
        val hit = list.firstOrNull { JarvisAccess.norm(it) == q }
            ?: list.firstOrNull { q.isNotEmpty() && (JarvisAccess.norm(it).contains(q) || q.contains(JarvisAccess.norm(it))) }
            ?: return ToolResult("Não achei isso na memória. O que está guardado: " + list.joinToString("; ").ifEmpty { "nada" })
        list.remove(hit)
        prefs.memories = list
        return ToolResult("Esquecido: $hit")
    }

    private fun findRoutine(name: String): Map.Entry<String, String>? {
        val q = JarvisAccess.norm(name)
        if (q.isEmpty()) return null
        val all = prefs.routines.entries
        return all.firstOrNull { JarvisAccess.norm(it.key) == q }
            ?: all.firstOrNull { JarvisAccess.norm(it.key).contains(q) || q.contains(JarvisAccess.norm(it.key)) }
    }

    private fun saveRoutine(name: String, steps: String): ToolResult {
        if (name.isBlank() || steps.isBlank()) return ToolResult("Preciso do nome e dos passos da rotina.")
        val map = LinkedHashMap(prefs.routines)
        map.keys.firstOrNull { JarvisAccess.norm(it) == JarvisAccess.norm(name) }?.let { map.remove(it) }
        map[name] = steps
        prefs.routines = map
        return ToolResult("Rotina \"$name\" salva. Para usar, é só pedir pelo nome.")
    }

    private fun runRoutine(name: String): ToolResult {
        val routine = findRoutine(name)
            ?: return ToolResult("Não existe rotina com esse nome. Rotinas salvas: " + prefs.routines.keys.joinToString(", ").ifEmpty { "nenhuma" })
        return ToolResult(
            "Rotina \"${routine.key}\". Execute agora estes passos, em ordem, usando as ferramentas, e no fim diga um resumo curto: ${routine.value}"
        )
    }

    private fun deleteRoutine(name: String): ToolResult {
        val routine = findRoutine(name) ?: return ToolResult("Não achei essa rotina.")
        val map = LinkedHashMap(prefs.routines)
        map.remove(routine.key)
        prefs.routines = map
        return ToolResult("Rotina \"${routine.key}\" apagada.")
    }

    companion object {
        private const val WAZE = "com.waze"
        private const val MAPS = "com.google.android.apps.maps"
        private val GO_LABELS = listOf("Ir agora", "Ir", "Go now", "Go", "Iniciar", "Iniciar navegação", "Partiu")
        private val SEARCH_MODELS = listOf("gemini-flash-latest", "gemini-2.5-flash", "gemini-flash-lite-latest")
    }
}

/** Controle do vMix pela Web API (http://IP:8088/api), na mesma rede Wi-Fi. */
object Vmix {
    private val http = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    private fun base(host: String): String? {
        val h = host.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        if (h.isEmpty()) return null
        return if (h.contains(":")) "http://$h" else "http://$h:8088"
    }

    private const val NO_HOST = "O endereço do vMix não está configurado. Coloque o IP do computador em Ajustes do app > vMix."

    suspend fun status(host: String): String = withContext(Dispatchers.IO) {
        val b = base(host) ?: return@withContext NO_HOST
        try {
            http.newCall(Request.Builder().url("$b/api").build()).execute().use { r ->
                if (r.isSuccessful) summarize(r.body?.string().orEmpty()) else "O vMix respondeu HTTP ${r.code}."
            }
        } catch (e: Exception) {
            "Não consegui falar com o vMix em $b (${e.javaClass.simpleName}). Confira se o celular está no mesmo Wi-Fi e se o Web Controller do vMix está ligado."
        }
    }

    suspend fun call(host: String, function: String, input: String, value: String, duration: Int): String =
        withContext(Dispatchers.IO) {
            val b = base(host) ?: return@withContext NO_HOST
            if (function.isBlank()) return@withContext "Qual função do vMix?"
            val url = StringBuilder("$b/api/?Function=").append(Uri.encode(function))
            if (input.isNotBlank()) url.append("&Input=").append(Uri.encode(input))
            if (value.isNotBlank()) url.append("&Value=").append(Uri.encode(value))
            if (duration > 0) url.append("&Duration=").append(duration)
            try {
                http.newCall(Request.Builder().url(url.toString()).build()).execute().use { r ->
                    if (r.isSuccessful) "vMix: $function executado" + (if (input.isNotBlank()) " (entrada $input)." else ".")
                    else "O vMix recusou $function (HTTP ${r.code}): ${r.body?.string().orEmpty().take(160)}"
                }
            } catch (e: Exception) {
                "Não consegui falar com o vMix em $b (${e.javaClass.simpleName})."
            }
        }

    private fun summarize(xml: String): String = try {
        val p = Xml.newPullParser()
        p.setInput(StringReader(xml))
        val inputs = LinkedHashMap<String, String>()
        val top = HashMap<String, String>()
        val stack = ArrayList<String>()
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    stack.add(p.name)
                    if (p.name == "input" && stack.size == 3 && stack[1] == "inputs") {
                        val number = p.getAttributeValue(null, "number").orEmpty()
                        val title = p.getAttributeValue(null, "title").orEmpty()
                        val type = p.getAttributeValue(null, "type").orEmpty()
                        if (number.isNotEmpty()) inputs[number] = "$title ($type)"
                    }
                }
                XmlPullParser.TEXT -> {
                    val t = p.text?.trim().orEmpty()
                    if (t.isNotEmpty() && stack.size == 2) top[stack[1]] = t
                }
                XmlPullParser.END_TAG -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
            }
            event = p.next()
        }
        fun yes(k: String) = if (top[k].equals("True", ignoreCase = true)) "sim" else "não"
        val active = top["active"].orEmpty()
        val preview = top["preview"].orEmpty()
        "vMix ${top["version"].orEmpty()} ${top["edition"].orEmpty()}. " +
            "No programa: entrada $active (${inputs[active] ?: "?"}). Preview: entrada $preview (${inputs[preview] ?: "?"}). " +
            "Gravando: ${yes("recording")}. Transmitindo: ${yes("streaming")}. External: ${yes("external")}. " +
            "Entradas: " + inputs.entries.take(40).joinToString("; ") { "${it.key}: ${it.value}" }
    } catch (e: Exception) {
        "O vMix respondeu, mas não consegui ler o status (${e.javaClass.simpleName})."
    }
}
