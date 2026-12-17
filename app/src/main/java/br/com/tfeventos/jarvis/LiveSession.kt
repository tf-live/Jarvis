package br.com.tfeventos.jarvis

import android.util.Base64
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Conversa de voz em tempo real com o Gemini Live (WebSocket). */
class LiveSession(
    private val apiKey: String,
    private val setup: JSONObject,
    private val listener: Listener
) {
    interface Listener {
        fun onReady()
        fun onAudio(pcm: ByteArray)
        fun onInputText(text: String)
        fun onOutputText(text: String)
        fun onInterrupted()
        fun onTurnComplete()
        fun onToolCall(calls: List<ToolCall>)
        fun onResumeHandle(handle: String)
        fun onGoAway()
        fun onClosed(error: String?, beforeReady: Boolean)
    }

    class ToolCall(val id: String, val name: String, val args: JSONObject)

    private var ws: WebSocket? = null

    @Volatile
    var ready = false
        private set

    @Volatile
    private var finished = false

    @Volatile
    private var closing = false

    fun connect() {
        val url = "$ENDPOINT?key=" + URLEncoder.encode(apiKey, "UTF-8")
        ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(JSONObject().put("setup", setup).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handle(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handle(bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                finish(if (closing || code == 1000) null else "O Gemini encerrou a conexão (código $code). $reason")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                finish(if (closing || code == 1000) null else "Conexão encerrada (código $code). $reason")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                finish(if (closing) null else describe(t, response))
            }
        })
    }

    private fun finish(error: String?) {
        if (finished) return
        finished = true
        listener.onClosed(error, !ready)
    }

    private fun handle(text: String) {
        val msg = try {
            JSONObject(text)
        } catch (e: Exception) {
            return
        }
        if (msg.has("setupComplete")) {
            ready = true
            listener.onReady()
        }
        msg.optJSONObject("serverContent")?.let { sc ->
            val heard = sc.optJSONObject("inputTranscription")?.optString("text").orEmpty()
            if (heard.isNotEmpty()) listener.onInputText(heard)
            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data").orEmpty()
                    if (data.isNotEmpty()) listener.onAudio(Base64.decode(data, Base64.DEFAULT))
                }
            }
            val said = sc.optJSONObject("outputTranscription")?.optString("text").orEmpty()
            if (said.isNotEmpty()) listener.onOutputText(said)
            if (sc.optBoolean("interrupted")) listener.onInterrupted()
            if (sc.optBoolean("turnComplete")) listener.onTurnComplete()
        }
        msg.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { arr ->
            val calls = ArrayList<ToolCall>()
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                calls.add(ToolCall(c.optString("id"), c.optString("name"), c.optJSONObject("args") ?: JSONObject()))
            }
            if (calls.isNotEmpty()) listener.onToolCall(calls)
        }
        msg.optJSONObject("sessionResumptionUpdate")?.let { u ->
            val handle = u.optString("newHandle")
            if (u.optBoolean("resumable") && handle.isNotEmpty()) listener.onResumeHandle(handle)
        }
        if (msg.has("goAway")) listener.onGoAway()
    }

    /** Envia 80 ms de áudio do microfone (PCM 16 bits, 16 kHz). */
    fun sendAudio(frame: ShortArray) {
        if (!ready) return
        val bytes = ByteArray(frame.size * 2)
        for (i in frame.indices) {
            val v = frame[i].toInt()
            bytes[2 * i] = (v and 0xFF).toByte()
            bytes[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        ws?.send("{\"realtimeInput\":{\"audio\":{\"data\":\"$b64\",\"mimeType\":\"audio/pcm;rate=16000\"}}}")
    }

    fun sendText(text: String) {
        ws?.send(JSONObject().put("realtimeInput", JSONObject().put("text", text)).toString())
    }

    /** Devolve o resultado das ações (id, nome, resultado). */
    fun sendToolResponses(responses: List<Triple<String, String, String>>) {
        val arr = JSONArray()
        for ((id, name, result) in responses) {
            val r = JSONObject().put("name", name).put("response", JSONObject().put("result", result))
            if (id.isNotEmpty()) r.put("id", id)
            arr.put(r)
        }
        ws?.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", arr)).toString())
    }

    fun close() {
        closing = true
        ws?.close(1000, "fim")
        ws = null
        finish(null)
    }

    companion object {
        private const val ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build()
        }

        /** Traduz falhas de conexão em mensagens claras (com o detalhe técnico no fim). */
        fun describe(t: Throwable, response: Response?): String {
            val code = response?.code
            val body = try {
                response?.body?.string()?.take(300).orEmpty()
            } catch (e: Exception) {
                ""
            }
            return when {
                code == 400 || code == 401 || code == 403 ->
                    "A chave do Gemini foi recusada (HTTP $code). Confira a chave nos Ajustes. $body"
                code == 404 ->
                    "Modelo não encontrado (HTTP 404). Confira o nome do modelo nos Ajustes. $body"
                code == 429 ->
                    "Limite de uso do Gemini atingido (HTTP 429). Espere um pouco ou ative o faturamento no AI Studio."
                code != null ->
                    "Erro HTTP $code ao conectar no Gemini. $body"
                t is UnknownHostException ->
                    "Sem internet: não achei o servidor do Gemini."
                t is SSLException ->
                    "A conexão segura foi bloqueada (${t.javaClass.simpleName}: ${t.message}). Se usa VPN ou bloqueador de anúncios, desative e teste de novo."
                t is SocketTimeoutException ->
                    "O servidor do Gemini demorou demais para responder."
                else ->
                    "Falha na conexão: ${t.javaClass.simpleName}: ${t.message}"
            }
        }
    }
}
