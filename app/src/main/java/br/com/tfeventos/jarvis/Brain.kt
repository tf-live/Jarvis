package br.com.tfeventos.jarvis

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Answer(val text: String, val leftApp: Boolean)

class ApiException(val code: Int, val body: String) : Exception("HTTP $code")

/** O "cérebro" do Jarvis: conversa com a IA (Gemini ou Claude) e usa as ferramentas do celular. */
class Brain(private val prefs: Prefs, private val tools: PhoneTools) {

    private var claudeHistory = JSONArray()
    private var geminiHistory = JSONArray()

    fun reset() {
        claudeHistory = JSONArray()
        geminiHistory = JSONArray()
    }

    /** Faz acesso à internet: chame fora da thread principal. */
    suspend fun ask(text: String, runTool: suspend (String, JSONObject) -> ToolResult): Answer =
        if (prefs.provider == Prefs.PROVIDER_CLAUDE) askClaude(text, runTool) else askGemini(text, runTool)

    private fun systemPrompt(): String {
        val locale = Locale.forLanguageTag("pt-BR")
        val now = SimpleDateFormat("EEEE, d 'de' MMMM 'de' yyyy, HH:mm", locale).format(Date())
        val name = prefs.userName.ifBlank { "o usuário" }
        return """
            Você é o J.A.R.V.I.S., o assistente pessoal por voz de $name, inspirado no JARVIS dos filmes do Homem de Ferro.
            Personalidade: educado, calmo, inteligente e com um humor sutil e elegante. Trate o usuário por "senhor" na maior parte das vezes e, às vezes, pelo nome.
            Você roda num celular Android e pode agir nele com as ferramentas disponíveis.

            Regras:
            - Responda sempre em português do Brasil.
            - Suas respostas são faladas em voz alta: seja breve, no máximo 2 ou 3 frases curtas. Não use markdown, listas, emojis nem símbolos.
            - Quando o pedido for uma ação no celular, use a ferramenta certa e depois confirme em poucas palavras.
            - Se precisar, use várias ferramentas em sequência (por exemplo, abrir um app e depois ajustar o volume).
            - Nunca diga que fez algo se a ferramenta não confirmou. Se algo falhar, explique em uma frase e sugira uma alternativa.
            - "Fechar" um app: o Android não deixa um app fechar outro, então use go_home para voltar à tela inicial.
            - "Voltar a música" ou "música anterior" é media_control com previous; "recomeçar a música" é restart.
            - Você ainda não controla o vMix, as câmeras PTZ, mensagens, ligações nem a casa; isso vem em versões futuras. Diga isso com naturalidade se pedirem.
            - Para perguntas gerais (curiosidades, contas, ideias), responda direto, sem ferramentas.

            Agora é $now.
        """.trimIndent()
    }

    // ---------- Claude (Anthropic) ----------

    private suspend fun askClaude(text: String, runTool: suspend (String, JSONObject) -> ToolResult): Answer {
        val backup = JSONArray(claudeHistory.toString())
        try {
            claudeHistory.put(JSONObject().put("role", "user").put("content", text))
            var leftApp = false
            for (step in 0 until MAX_STEPS) {
                val body = JSONObject()
                    .put("model", prefs.claudeModel)
                    .put("max_tokens", 1024)
                    .put("system", systemPrompt())
                    .put("tools", tools.claudeTools())
                    .put("messages", claudeHistory)
                val headers = mutableMapOf(
                    "x-api-key" to prefs.claudeKey,
                    "anthropic-version" to "2026-10-21"
                )
                if (prefs.claudeWorkspace.isNotBlank()) headers["anthropic-workspace-id"] = prefs.claudeWorkspace
                val resp = postJson("https://api.anthropic.com/v1/messages", headers, body)

                var content = resp.optJSONArray("content") ?: JSONArray()
                if (content.length() == 0) {
                    content = JSONArray().put(JSONObject().put("type", "text").put("text", "Pronto."))
                }
                claudeHistory.put(JSONObject().put("role", "assistant").put("content", content))

                val calls = objects(content).filter { it.optString("type") == "tool_use" }
                if (calls.isEmpty()) {
                    val reply = objects(content)
                        .filter { it.optString("type") == "text" }
                        .joinToString(" ") { it.optString("text") }
                        .trim()
                    claudeHistory = trimHistory(claudeHistory) { it.optString("role") == "user" && it.opt("content") is String }
                    return Answer(reply.ifEmpty { "Pronto, senhor." }, leftApp)
                }

                val results = JSONArray()
                for (call in calls) {
                    val r = runTool(call.optString("name"), call.optJSONObject("input") ?: JSONObject())
                    if (r.leftApp) leftApp = true
                    results.put(
                        JSONObject()
                            .put("type", "tool_result")
                            .put("tool_use_id", call.optString("id"))
                            .put("content", r.text)
                    )
                }
                claudeHistory.put(JSONObject().put("role", "user").put("content", results))
            }
            return Answer("Desculpe, senhor, esse pedido ficou complicado demais para mim.", leftApp)
        } catch (e: Exception) {
            claudeHistory = backup
            throw e
        }
    }

    // ---------- Gemini (Google) ----------

    private suspend fun askGemini(text: String, runTool: suspend (String, JSONObject) -> ToolResult): Answer {
        val backup = JSONArray(geminiHistory.toString())
        try {
            geminiHistory.put(
                JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", text)))
            )
            var leftApp = false
            for (step in 0 until MAX_STEPS) {
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt()))))
                    .put("contents", geminiHistory)
                    .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools.geminiDeclarations())))
                val model = prefs.geminiModel.removePrefix("models/")
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
                val resp = postJson(url, mapOf("x-goog-api-key" to prefs.geminiKey), body)

                val candidate = resp.optJSONArray("candidates")?.optJSONObject(0)
                val content = candidate?.optJSONObject("content")
                val parts = content?.optJSONArray("parts")
                if (content == null || parts == null || parts.length() == 0) {
                    geminiHistory = backup
                    val reason = candidate?.optString("finishReason")?.ifBlank { null }
                        ?: resp.optJSONObject("promptFeedback")?.optString("blockReason")?.ifBlank { null }
                        ?: "desconhecido"
                    return Answer("Não consegui responder isso, senhor. Motivo: $reason.", leftApp)
                }
                // Guarda a resposta inteira (inclusive as "assinaturas de pensamento" que o Gemini exige de volta)
                content.put("role", "model")
                geminiHistory.put(content)

                val calls = objects(parts).mapNotNull { it.optJSONObject("functionCall") }
                if (calls.isEmpty()) {
                    val reply = objects(parts)
                        .filter { it.has("text") && !it.optBoolean("thought") }
                        .joinToString(" ") { it.optString("text") }
                        .trim()
                    geminiHistory = trimHistory(geminiHistory) { it.optString("role") == "user" && isTextTurn(it) }
                    return Answer(reply.ifEmpty { "Pronto, senhor." }, leftApp)
                }

                val responses = JSONArray()
                for (call in calls) {
                    val name = call.optString("name")
                    val r = runTool(name, call.optJSONObject("args") ?: JSONObject())
                    if (r.leftApp) leftApp = true
                    val fr = JSONObject()
                        .put("name", name)
                        .put("response", JSONObject().put("result", r.text))
                    if (call.has("id")) fr.put("id", call.optString("id"))
                    responses.put(JSONObject().put("functionResponse", fr))
                }
                geminiHistory.put(JSONObject().put("role", "user").put("parts", responses))
            }
            return Answer("Desculpe, senhor, esse pedido ficou complicado demais para mim.", leftApp)
        } catch (e: Exception) {
            geminiHistory = backup
            throw e
        }
    }

    private fun isTextTurn(o: JSONObject): Boolean {
        val first = o.optJSONArray("parts")?.optJSONObject(0) ?: return false
        return first.has("text")
    }

    // ---------- Utilidades ----------

    private fun objects(arr: JSONArray): List<JSONObject> = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }

    /** Mantém só as últimas conversas (para não ficar lento nem caro). */
    private fun trimHistory(history: JSONArray, isUserText: (JSONObject) -> Boolean): JSONArray {
        val list = objects(history)
        val starts = list.indices.filter { isUserText(list[it]) }
        if (starts.size <= MAX_TURNS) return history
        val from = starts[starts.size - MAX_TURNS]
        return JSONArray(list.subList(from, list.size))
    }

    private fun postJson(url: String, headers: Map<String, String>, body: JSONObject): JSONObject {
        val conn = URI.create(url).toURL().openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("content-type", "application/json; charset=utf-8")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw ApiException(code, responseText)
            return JSONObject(responseText)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val MAX_STEPS = 6
        private const val MAX_TURNS = 12
    }
}

/** Traduz erros técnicos em frases curtas (faladas) e um detalhe (mostrado na tela). */
object Errors {
    fun describe(e: Throwable, prefs: Prefs): Pair<String, String> {
        val ia = if (prefs.provider == Prefs.PROVIDER_CLAUDE) "Claude" else "Gemini"
        return when (e) {
            is ApiException -> {
                val spoken = when {
                    e.body.contains("anthropic-workspace-id") ->
                        "Sua chave do Claude precisa de um workspace. Crie a chave escolhendo o workspace Default, ou preencha o ID do workspace nos Ajustes."
                    e.body.contains("credit balance", ignoreCase = true) ->
                        "A conta do Claude está sem créditos, senhor."
                    e.code == 401 || e.code == 403 || e.body.contains("API_KEY_INVALID") || e.body.contains("API key not valid") ->
                        "A chave do $ia foi recusada. Confira nos Ajustes."
                    e.code == 429 ->
                        "Bati no limite de uso do $ia por agora. Tente de novo em um minuto."
                    e.code == 404 ->
                        "Não encontrei o modelo de IA configurado. Confira o nome do modelo nos Ajustes."
                    e.code >= 500 ->
                        "O servidor do $ia está com problemas agora. Tente de novo daqui a pouco."
                    else ->
                        "O $ia recusou o pedido. O detalhe está na tela."
                }
                spoken to "Erro ${e.code} do $ia: ${apiMessage(e.body)}"
            }
            is UnknownHostException -> "Estou sem internet, senhor." to "Sem conexão com a internet."
            is SocketTimeoutException -> "A IA demorou demais para responder." to "Tempo esgotado esperando a IA."
            else -> "Algo deu errado, senhor." to (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun apiMessage(body: String): String = try {
        val msg = JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        msg.ifBlank { body.take(300) }
    } catch (ex: Exception) {
        body.take(300)
    }
}
