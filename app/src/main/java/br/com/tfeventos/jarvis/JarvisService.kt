package br.com.tfeventos.jarvis

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.KeyguardManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * O motor do Jarvis. Fica em primeiro plano (com notificação) para:
 *  - ouvir "Hey Jarvis" em segundo plano (detector offline, sem internet);
 *  - conversar por voz em tempo real com o Gemini Live (viva-voz com cancelamento de eco);
 *  - executar as ações no celular que a IA pedir.
 */
class JarvisService : Service() {

    private enum class Engine { OFF, WAKE, LIVE }

    private lateinit var prefs: Prefs
    private lateinit var tools: PhoneTools
    private lateinit var audio: AudioManager
    private lateinit var mic: Mic
    private lateinit var player: Player
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile
    private var engine = Engine.OFF
    private var wake: WakeWord? = null
    private var wakeAsset = ""
    private lateinit var pill: PillOverlay
    private var session: LiveSession? = null

    @Volatile
    private var sessionToken = 0
    private val backlog = ArrayDeque<ShortArray>()

    private var pendingText: String? = null
    private var safeLevel = 0
    private var triedFresh = false
    private var reconnects = 0
    private var firstError: String? = null
    private var endRequested = false
    private var endAfterTurn = false

    @Volatile
    private var lastActivity = 0L
    private var sessionStart = 0L
    private var lastInputAt = 0L

    @Volatile
    private var lastTrigger = 0L

    private val userBuf = StringBuilder()
    private val jarvisBuf = StringBuilder()

    private var focusRequest: AudioFocusRequest? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var proximityLock: PowerManager.WakeLock? = null
    private var foreground = false
    private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        tools = PhoneTools(this)
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        mic = Mic({ frame -> onMicFrame(frame) }, { msg -> main.post { onMicError(msg) } })
        player = Player({ lvl -> Hub.outLevel.value = lvl }, { main.post { playbackIdle() } })
        createChannel()
        pill = PillOverlay(this)
        Hub.refreshNames(prefs)
        Hub.serviceOn.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopping = false
        if (!goForeground()) return START_NOT_STICKY
        val text = intent?.getStringExtra(EXTRA_TEXT)
        when (intent?.action) {
            ACTION_STOP -> {
                prefs.wakeEnabled = false
                shutdown()
                return START_NOT_STICKY
            }
            ACTION_TALK -> startLive(text)
            ACTION_TEXT -> sendOrStart(text.orEmpty())
            ACTION_END -> endLive(null)
            ACTION_TEST -> {
                if (engine == Engine.LIVE) endLive(null, keepAlive = true)
                // o teste é sempre numa conversa nova, para ouvir a voz escolhida agora
                prefs.forgetConversation()
                startLive("Apresente-se em uma frase curta, com o seu estilo.")
            }
            // mudou um ajuste: no meio da conversa, troca a saída da voz na hora
            ACTION_REFRESH -> {
                Hub.refreshNames(prefs)
                createChannel()
                if (engine == Engine.LIVE) {
                    applyRoute()
                    player.setGain(prefs.voiceVolume / 100f)
                } else {
                    applyWake()
                }
            }
            // a tela do app abriu/fechou no meio da conversa: esconde/mostra a barra flutuante
            ACTION_PILL -> if (engine == Engine.LIVE && !Hub.uiVisible) showPill() else pill.hide()
            else -> applyWake()
        }
        if (engine == Engine.OFF) shutdown()
        return START_NOT_STICKY
    }

    // ---------- Primeiro plano e notificação ----------

    private fun goForeground(): Boolean {
        if (foreground) {
            refreshNotification()
            return true
        }
        return try {
            val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(), type)
            foreground = true
            true
        } catch (e: Exception) {
            Hub.error.value = "O Android não deixou ${Hub.names.value.display} usar o microfone (${e.javaClass.simpleName}). Abra o app e tente de novo."
            stopSelf()
            false
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val label = Identity.of(prefs.identity).appLabel
            val channel = NotificationChannel(CHANNEL, label, NotificationManager.IMPORTANCE_LOW).apply {
                description = "$label ouvindo e conversando"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun servicePending(action: String, code: Int): PendingIntent =
        PendingIntent.getService(
            this, code,
            Intent(this, JarvisService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = when (engine) {
            Engine.LIVE -> "Conversando com você…"
            Engine.WAKE -> "Diga “${WakeWord.option(prefs.wakeModel).phrase}” para falar comigo"
            Engine.OFF -> "Iniciando…"
        }
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle(Identity.of(prefs.identity).appLabel + " · " + Identity.of(prefs.identity).title)
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (engine == Engine.LIVE) {
            builder.addAction(0, "Encerrar", servicePending(ACTION_END, 1))
        } else {
            builder.addAction(0, "Falar", servicePending(ACTION_TALK, 2))
        }
        builder.addAction(0, "Desligar", servicePending(ACTION_STOP, 3))
        return builder.build()
    }

    private fun refreshNotification() {
        if (!foreground) return
        try {
            NotificationManagerCompat.from(this).notify(NOTIF_ID, buildNotification())
        } catch (e: SecurityException) {
            // sem permissão de notificação: o serviço continua funcionando
        }
    }

    // ---------- Modo "Hey Jarvis" ----------

    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun applyWake() {
        when (engine) {
            Engine.LIVE -> return
            Engine.WAKE -> if (!prefs.wakeEnabled) {
                stopWake()
            } else if (WakeWord.option(prefs.wakeModel).asset != wakeAsset) {
                // trocou a palavra de ativação: recarrega o detector
                stopWake()
                startWake()
            }
            Engine.OFF -> if (prefs.wakeEnabled) startWake()
        }
        if (engine != Engine.OFF) refreshNotification()
    }

    private fun startWake() {
        if (!hasMic()) {
            Hub.error.value = "${Identity.of(prefs.identity).subject} precisa da permissão do microfone."
            return
        }
        val option = WakeWord.option(prefs.wakeModel)
        if (wake != null && wakeAsset != option.asset) {
            wake?.close()
            wake = null
        }
        if (wake == null) {
            wake = try {
                WakeWord(this, option.asset).also { wakeAsset = option.asset }
            } catch (e: Throwable) {
                Hub.error.value = "Não consegui carregar o detector de “${option.phrase}”: ${e.javaClass.simpleName}: ${e.message}"
                null
            }
        }
        val w = wake ?: return
        w.reset()
        engine = Engine.WAKE
        mic.start(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        acquireWakeLock()
        Hub.phase.value = Phase.STANDBY
        refreshNotification()
    }

    private fun stopWake() {
        mic.stop()
        engine = Engine.OFF
        releaseWakeLock()
        Hub.phase.value = Phase.OFF
        Hub.micLevel.value = 0f
    }

    /** Roda na thread do microfone. */
    private fun onMicFrame(frame: ShortArray) {
        when (engine) {
            Engine.WAKE -> {
                Hub.micLevel.value = Mic.level(Mic.rms(frame)) * 0.6f
                val w = wake ?: return
                val score = try {
                    w.process(frame)
                } catch (e: Throwable) {
                    0f
                }
                if (score >= prefs.wakeThreshold) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTrigger > 2500) {
                        lastTrigger = now
                        main.post { onWakeWord() }
                    }
                }
            }
            Engine.LIVE -> {
                val gated = player.isPlaying && !prefs.bargeIn
                val level = if (gated) 0f else Mic.level(Mic.rms(frame))
                Hub.micLevel.value = level
                if (level > 0.45f) lastActivity = SystemClock.elapsedRealtime()
                val out = if (gated) SILENCE else frame
                val s = session
                synchronized(backlog) {
                    if (s == null || !s.ready) {
                        backlog.addLast(out)
                        while (backlog.size > 60) backlog.removeFirst()
                    } else {
                        while (backlog.isNotEmpty()) s.sendAudio(backlog.removeFirst())
                        s.sendAudio(out)
                    }
                }
            }
            Engine.OFF -> Unit
        }
    }

    private fun onMicError(msg: String) {
        Hub.error.value = msg
        if (engine == Engine.LIVE) endLive(msg) else shutdown()
    }

    private fun onWakeWord() {
        if (engine != Engine.WAKE) return
        vibrate()
        Chime.listen()
        if (prefs.flashOnWake) blinkFlash()
        startLive(null)
    }

    // ---------- Conversa em tempo real ----------

    private fun startLive(text: String?) {
        if (engine == Engine.LIVE) {
            if (!text.isNullOrBlank()) sendOrStart(text)
            return
        }
        if (!hasMic()) {
            Hub.error.value = "${Identity.of(prefs.identity).subject} precisa da permissão do microfone."
            return
        }
        if (prefs.geminiKey.isBlank()) {
            Hub.error.value = "Falta a chave do Gemini: abra os Ajustes e cole a chave."
            Chime.error()
            return
        }
        Hub.error.value = null
        Hub.notice.value = null
        pendingText = text?.takeIf { it.isNotBlank() }
        safeLevel = 0
        triedFresh = false
        reconnects = 0
        firstError = null
        endRequested = false
        endAfterTurn = false
        userBuf.setLength(0)
        jarvisBuf.setLength(0)
        Hub.userCaption.value = ""
        Hub.jarvisCaption.value = ""
        synchronized(backlog) { backlog.clear() }

        mic.stop()
        engine = Engine.LIVE
        sessionStart = SystemClock.elapsedRealtime()
        lastActivity = sessionStart
        lastInputAt = 0L
        Hub.phase.value = Phase.CONNECTING
        enterCallAudio()
        player.start(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        player.setGain(prefs.voiceVolume / 100f)
        mic.start(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        acquireWakeLock()
        openSession(prefs.validResumeHandle())
        refreshNotification()
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 500)
        showVisuals()
    }

    private fun sendOrStart(text: String) {
        if (text.isBlank()) return
        val s = session
        if (engine == Engine.LIVE && s != null && s.ready) {
            s.sendText(text)
            Hub.addLine(true, text)
            lastActivity = SystemClock.elapsedRealtime()
            Hub.phase.value = Phase.THINKING
        } else if (engine == Engine.LIVE) {
            pendingText = text
        } else {
            startLive(text)
        }
    }

    private fun openSession(handle: String?) {
        val old = session
        sessionToken++
        old?.close()
        val s = LiveSession(prefs.geminiKey, buildSetup(handle), Callbacks(sessionToken))
        session = s
        s.connect()
    }

    /**
     * Nível 0: tudo. Nível 1: sem os campos mais novos (caso o servidor recuse algum).
     * Nível 2: sem as ferramentas. A voz escolhida vai em todos os níveis.
     */
    private fun buildSetup(handle: String?): JSONObject {
        val generation = JSONObject()
            .put("responseModalities", JSONArray().put("AUDIO"))
            .put(
                "speechConfig",
                JSONObject().put(
                    "voiceConfig",
                    JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", prefs.voice))
                )
            )
        val setup = JSONObject()
            .put("model", "models/" + prefs.liveModel.removePrefix("models/"))
            .put("generationConfig", generation)
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", Persona.prompt(prefs)))))
        if (safeLevel < 2) {
            setup.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools.geminiDeclarations(compat = safeLevel >= 1))))
            setup.put("inputAudioTranscription", JSONObject())
            setup.put("outputAudioTranscription", JSONObject())
        }
        if (safeLevel == 0) {
            val detection = JSONObject()
                // espera ele terminar de falar: pausas curtas no meio da frase não viram "fim da fala"
                .put("endOfSpeechSensitivity", if (prefs.listenPatience == 0) "END_SENSITIVITY_HIGH" else "END_SENSITIVITY_LOW")
                .put("silenceDurationMs", prefs.silenceMs)
                .put("prefixPaddingMs", 300)
            // com o viva-voz, uma sensibilidade menor evita que o eco da própria voz interrompa o Jarvis
            if (prefs.bargeIn) detection.put("startOfSpeechSensitivity", "START_SENSITIVITY_LOW")
            setup.put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", detection))
            setup.put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
            setup.put("sessionResumption", if (handle != null) JSONObject().put("handle", handle) else JSONObject())
        }
        return setup
    }

    private inner class Callbacks(private val token: Int) : LiveSession.Listener {
        private fun onMain(block: () -> Unit) {
            main.post { if (token == sessionToken && engine == Engine.LIVE) block() }
        }

        override fun onReady() = onMain { sessionReady() }

        override fun onAudio(pcm: ByteArray) {
            if (token == sessionToken) player.enqueue(pcm)
            onMain { modelAudio() }
        }

        override fun onInputText(text: String) = onMain { userText(text) }

        override fun onOutputText(text: String) = onMain { jarvisText(text) }

        override fun onInterrupted() = onMain { modelInterrupted() }

        override fun onTurnComplete() = onMain { turnDone() }

        override fun onToolCall(calls: List<LiveSession.ToolCall>) = onMain { runTools(calls) }

        override fun onResumeHandle(handle: String) {
            if (token != sessionToken) return
            prefs.saveResume(handle)
        }

        override fun onGoAway() = onMain { endAfterTurn = true }

        override fun onClosed(error: String?, beforeReady: Boolean) = onMain { sessionClosed(error, beforeReady) }
    }

    private fun sessionReady() {
        Hub.phase.value = Phase.LISTENING
        lastActivity = SystemClock.elapsedRealtime()
        if (safeLevel > 0) {
            val what = if (safeLevel >= 2) "sem as ações no celular" else "com a configuração mínima"
            Hub.notice.value = "Modo de compatibilidade ($what). O servidor recusou: ${firstError.orEmpty()}"
        }
        val text = pendingText
        pendingText = null
        if (text != null) {
            session?.sendText(text)
            Hub.addLine(true, text)
            Hub.phase.value = Phase.THINKING
        }
    }

    private fun modelAudio() {
        lastActivity = SystemClock.elapsedRealtime()
        finishUserLine()
        if (Hub.phase.value != Phase.SPEAKING) Hub.phase.value = Phase.SPEAKING
    }

    private fun userText(text: String) {
        if (jarvisBuf.isNotEmpty() && !player.isPlaying) finishJarvisLine(false)
        userBuf.append(text)
        Hub.userCaption.value = userBuf.toString().trim()
        lastInputAt = SystemClock.elapsedRealtime()
        lastActivity = lastInputAt
        if (!player.isPlaying) Hub.phase.value = Phase.LISTENING
    }

    private fun jarvisText(text: String) {
        finishUserLine()
        jarvisBuf.append(text)
        Hub.jarvisCaption.value = jarvisBuf.toString().trim()
        lastActivity = SystemClock.elapsedRealtime()
    }

    private fun finishUserLine() {
        if (userBuf.isNotBlank()) Hub.addLine(true, userBuf.toString())
        userBuf.setLength(0)
    }

    private fun finishJarvisLine(interrupted: Boolean) {
        if (jarvisBuf.isNotBlank()) Hub.addLine(false, jarvisBuf.toString().trim() + if (interrupted) "…" else "")
        jarvisBuf.setLength(0)
    }

    private fun modelInterrupted() {
        player.flush()
        finishJarvisLine(true)
        Hub.phase.value = Phase.LISTENING
    }

    private fun turnDone() {
        finishJarvisLine(false)
        lastActivity = SystemClock.elapsedRealtime()
        if (!player.isPlaying && Hub.phase.value != Phase.EXECUTING) Hub.phase.value = Phase.LISTENING
        maybeEnd()
    }

    private fun playbackIdle() {
        if (engine != Engine.LIVE) return
        Hub.outLevel.value = 0f
        lastActivity = SystemClock.elapsedRealtime()
        if (Hub.phase.value == Phase.SPEAKING) Hub.phase.value = Phase.LISTENING
        maybeEnd()
    }

    private fun maybeEnd() {
        if ((endRequested || endAfterTurn) && !player.isPlaying) {
            main.postDelayed({
                if (engine == Engine.LIVE && !player.isPlaying && (endRequested || endAfterTurn)) endLive(null)
            }, 700)
        }
    }

    private fun runTools(calls: List<LiveSession.ToolCall>) {
        finishUserLine()
        Hub.phase.value = Phase.EXECUTING
        lastActivity = SystemClock.elapsedRealtime()
        val token = sessionToken
        scope.launch {
            val results = ArrayList<Triple<String, String, String>>()
            for (call in calls) {
                val result = if (call.name == "end_conversation") {
                    endRequested = true
                    ToolResult("Ok. Despeça-se em poucas palavras; a conversa vai ser encerrada.")
                } else {
                    tools.execute(call.name, call.args)
                }
                if (result.end) endRequested = true
                results.add(Triple(call.id, call.name, result.text))
            }
            if (token == sessionToken && engine == Engine.LIVE) {
                session?.sendToolResponses(results)
                lastActivity = SystemClock.elapsedRealtime()
                if (Hub.phase.value == Phase.EXECUTING) Hub.phase.value = Phase.THINKING
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (engine != Engine.LIVE) return
            val now = SystemClock.elapsedRealtime()
            if (player.isPlaying) lastActivity = now
            if (Hub.phase.value == Phase.LISTENING && userBuf.isNotEmpty() && now - lastInputAt > 800) {
                Hub.phase.value = Phase.THINKING
            }
            val connecting = Hub.phase.value == Phase.CONNECTING
            val limit = when {
                endRequested -> 3000L
                connecting -> 20000L
                else -> IDLE_MS
            }
            if (now - lastActivity > limit && !player.isPlaying) {
                endLive(if (connecting) "O Gemini não respondeu a tempo. Verifique a internet e tente de novo." else null)
                return
            }
            if (now - sessionStart > MAX_SESSION_MS) {
                endLive(null)
                return
            }
            main.postDelayed(this, 500)
        }
    }

    private fun sessionClosed(error: String?, beforeReady: Boolean) {
        if (error == null) {
            endLive(null)
            return
        }
        if (beforeReady) {
            // 1) a conversa salva pode ter expirado: tenta uma conversa nova
            if (!triedFresh && prefs.validResumeHandle() != null) {
                triedFresh = true
                prefs.forgetConversation()
                openSession(null)
                return
            }
            // 2) o servidor recusou algum ajuste: tenta a configuração mínima e, depois, sem as ferramentas
            if (safeLevel < 2 && !keyProblem(error)) {
                safeLevel++
                if (firstError == null) firstError = error
                openSession(null)
                return
            }
        } else {
            // caiu no meio da conversa: reconecta e continua de onde parou
            val handle = prefs.validResumeHandle()
            if (handle != null && reconnects < 2 && !keyProblem(error)) {
                reconnects++
                Hub.phase.value = Phase.CONNECTING
                lastActivity = SystemClock.elapsedRealtime()
                synchronized(backlog) { backlog.clear() }
                openSession(handle)
                return
            }
        }
        endLive(error)
    }

    private fun keyProblem(e: String): Boolean =
        e.contains("chave", true) || e.contains("API key", true) ||
            e.contains("API_KEY", true) || e.contains("PERMISSION_DENIED", true)

    private fun endLive(error: String?, keepAlive: Boolean = false) {
        if (engine != Engine.LIVE) return
        pill.hide()
        clearHeardNotice()
        main.removeCallbacks(ticker)
        sessionToken++
        session?.close()
        session = null
        mic.stop()
        player.stop()
        exitCallAudio()
        finishUserLine()
        finishJarvisLine(false)
        Hub.micLevel.value = 0f
        Hub.outLevel.value = 0f
        synchronized(backlog) { backlog.clear() }
        pendingText = null
        engine = Engine.OFF
        Hub.phase.value = Phase.OFF
        if (error != null) {
            Hub.error.value = error
            Chime.error()
        }
        if (keepAlive) return
        if (prefs.wakeEnabled && hasMic()) startWake() else shutdown()
    }

    // ---------- Áudio de viva-voz ----------

    private fun enterCallAudio() {
        try {
            // modo "ligação": usa o cancelamento de eco do celular, como numa chamada no viva-voz
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            applyRoute()
            // não força mais o volume do aparelho: só tira do mudo (o volume da voz fica nos Ajustes)
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)
            val cur = audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            if (cur <= 0) audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, maxOf(1, max * 4 / 10), 0)
        } catch (e: Exception) {
            // segue com o áudio padrão
        }
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
        focusRequest = request
        try {
            audio.requestAudioFocus(request)
        } catch (e: Exception) {
            // ignora
        }
    }

    /**
     * Escolhe por onde o Jarvis fala (Ajustes > Saída da voz):
     *  - viva-voz: sempre no alto-falante, mesmo com fone ou Bluetooth conectado;
     *  - ouvido (modo telefone): no alto-falante de ligação, e a tela apaga ao encostar no rosto;
     *  - automático: fone/Bluetooth se estiver conectado; se não, viva-voz.
     */
    private fun applyRoute() {
        try {
            val route = prefs.audioRoute
            val earpiece = route == Prefs.ROUTE_EARPIECE
            val speaker = when (route) {
                Prefs.ROUTE_SPEAKER -> true
                Prefs.ROUTE_EARPIECE -> false
                else -> !headsetConnected()
            }
            if (Build.VERSION.SDK_INT >= 31) {
                val devices = audio.availableCommunicationDevices
                val target = when {
                    speaker -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    earpiece -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                    else -> null
                }
                if (target != null) audio.setCommunicationDevice(target) else audio.clearCommunicationDevice()
            } else {
                setSpeaker(speaker)
            }
            if (earpiece) acquireProximity() else releaseProximity()
        } catch (e: Exception) {
            // segue com a saída padrão
        }
    }

    private fun acquireProximity() {
        if (proximityLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return
        proximityLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "Jarvis:ouvido").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseProximity() {
        try {
            proximityLock?.let { if (it.isHeld) it.release(PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY) }
        } catch (e: Exception) {
            // ignora
        }
        proximityLock = null
    }

    private fun exitCallAudio() {
        releaseProximity()
        try {
            if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice() else setSpeaker(false)
            audio.mode = AudioManager.MODE_NORMAL
        } catch (e: Exception) {
            // ignora
        }
        focusRequest?.let {
            try {
                audio.abandonAudioFocusRequest(it)
            } catch (e: Exception) {
                // ignora
            }
        }
        focusRequest = null
    }

    @Suppress("DEPRECATION")
    private fun setSpeaker(on: Boolean) {
        audio.isSpeakerphoneOn = on
    }

    private fun headsetConnected(): Boolean =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }

    @Suppress("DEPRECATION")
    private fun vibrate() {
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: Exception) {
            // ignora
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Jarvis:escuta").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            // ignora
        }
        wakeLock = null
    }

    // ---------- Sinal visual (estilo Bixby) ----------

    /** Mostra que ouviu: barra flutuante por cima dos apps ou, com o celular bloqueado, acende a tela com a barra. */
    private fun showVisuals() {
        if (Hub.uiVisible) return
        val km = getSystemService(KeyguardManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val locked = km?.isKeyguardLocked == true
        val screenOff = pm?.isInteractive == false
        if (locked || screenOff) {
            if (prefs.wakeScreen) {
                wakeScreen()
                showLockPill()
            }
            if (!locked) showPill()
        } else if (!showPill()) {
            // sem a permissão "Aparecer sobre outros apps": pelo menos um aviso no topo da tela
            heardNotice(fullScreen = false)
        }
    }

    /** Tela bloqueada/apagada: acende e mostra a barra por cima da tela de bloqueio. */
    private fun showLockPill() {
        val intent = Intent(this, LockPillActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            // o Android pode bloquear; a notificação de tela cheia abaixo cobre esse caso
        }
        // o jeito oficial do Android para aparecer sobre a tela bloqueada (como uma ligação chegando)
        heardNotice(fullScreen = true)
    }

    private fun heardNotice(fullScreen: Boolean) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm != null && nm.getNotificationChannel(HEARD_CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(HEARD_CHANNEL, "Sinal de que ouviu", NotificationManager.IMPORTANCE_HIGH).apply {
                        description = "Aparece quando o assistente ouve o nome de ativação"
                        setSound(null, null)
                        enableVibration(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
                )
            }
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val lock = PendingIntent.getActivity(
                this, 77,
                Intent(this, LockPillActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
                flags
            )
            val app = PendingIntent.getActivity(
                this, 78,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                flags
            )
            val names = Hub.names.value
            val builder = NotificationCompat.Builder(this, HEARD_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_jarvis)
                .setContentTitle(names.title)
                .setContentText("Ouvindo…")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setSilent(true)
                .setAutoCancel(true)
                .setTimeoutAfter(20000)
                .setContentIntent(if (fullScreen) lock else app)
            if (fullScreen) builder.setFullScreenIntent(lock, true)
            NotificationManagerCompat.from(this).notify(HEARD_ID, builder.build())
        } catch (e: Exception) {
            // sem permissão de notificação
        }
    }

    private fun clearHeardNotice() {
        try {
            NotificationManagerCompat.from(this).cancel(HEARD_ID)
        } catch (e: Exception) {
            // ignora
        }
    }

    /** true = a barra está na tela (ou não precisa dela agora). */
    private fun showPill(): Boolean {
        if (!prefs.overlayHud || Hub.uiVisible || engine != Engine.LIVE) return true
        return pill.show(onTap = { openApp() }, onDismiss = { endLive(null) })
    }

    private fun openApp() {
        pill.hide()
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        } catch (e: Exception) {
            // ignora
        }
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        try {
            val pm = getSystemService(PowerManager::class.java) ?: return
            if (pm.isInteractive) return
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "Jarvis:tela"
            ).apply {
                setReferenceCounted(false)
                acquire(8000)
            }
        } catch (e: Exception) {
            // ignora
        }
    }

    /** Pisca o flash duas vezes ao ouvir a palavra de ativação. */
    private fun blinkFlash() {
        try {
            val cm = getSystemService(CameraManager::class.java) ?: return
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return
            longArrayOf(0L, 120L, 240L, 360L).forEachIndexed { i, at ->
                main.postDelayed({
                    try {
                        cm.setTorchMode(id, i % 2 == 0)
                    } catch (e: Exception) {
                        // câmera em uso
                    }
                }, at)
            }
        } catch (e: Exception) {
            // ignora
        }
    }

    // ---------- Desligar ----------

    private fun shutdown() {
        if (stopping) return
        stopping = true
        pill.hide()
        main.removeCallbacks(ticker)
        sessionToken++
        session?.close()
        session = null
        mic.stop()
        player.stop()
        if (engine == Engine.LIVE) exitCallAudio()
        engine = Engine.OFF
        releaseWakeLock()
        Hub.phase.value = Phase.OFF
        Hub.micLevel.value = 0f
        Hub.outLevel.value = 0f
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            // ignora
        }
        foreground = false
        stopSelf()
    }

    override fun onDestroy() {
        pill.hide()
        main.removeCallbacksAndMessages(null)
        sessionToken++
        session?.close()
        session = null
        mic.stop()
        player.stop()
        if (engine == Engine.LIVE) exitCallAudio()
        engine = Engine.OFF
        releaseWakeLock()
        wake?.close()
        wake = null
        scope.cancel()
        Hub.phase.value = Phase.OFF
        Hub.serviceOn.value = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "br.com.tfeventos.jarvis.START"
        const val ACTION_TALK = "br.com.tfeventos.jarvis.TALK"
        const val ACTION_TEXT = "br.com.tfeventos.jarvis.TEXT"
        const val ACTION_END = "br.com.tfeventos.jarvis.END"
        const val ACTION_TEST = "br.com.tfeventos.jarvis.TEST"
        const val ACTION_REFRESH = "br.com.tfeventos.jarvis.REFRESH"
        const val ACTION_STOP = "br.com.tfeventos.jarvis.STOP"
        const val ACTION_PILL = "br.com.tfeventos.jarvis.PILL"
        private const val HEARD_CHANNEL = "ouvindo"
        private const val HEARD_ID = 43
        const val EXTRA_TEXT = "text"

        private const val CHANNEL = "jarvis"
        private const val NOTIF_ID = 42
        private const val IDLE_MS = 15000L
        private const val MAX_SESSION_MS = 14 * 60 * 1000L
        private val SILENCE = ShortArray(Mic.FRAME)
    }
}
