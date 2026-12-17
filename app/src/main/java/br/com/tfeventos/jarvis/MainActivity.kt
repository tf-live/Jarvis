package br.com.tfeventos.jarvis

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private lateinit var tools: PhoneTools
    private lateinit var brain: Brain
    private val ui = UiState()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var thinkingJob: Job? = null

    private var lastLeftApp = false
    private var listenAfterSpeech = false
    private var utteranceCount = 0
    private var currentUtterance = ""

    private val audioManager: AudioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private var focusRequest: AudioFocusRequest? = null
    private val speechAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startListening() else ui.hint = "Preciso da permissão do microfone para te ouvir."
    }

    // Plano B: tela de voz do Google, se o reconhecimento direto não existir no celular
    private val voiceActivity = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (result.resultCode == Activity.RESULT_OK && !text.isNullOrBlank()) {
            handleUserText(text)
        } else {
            ui.mode = Mode.IDLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        tools = PhoneTools(this)
        brain = Brain(prefs, tools)
        if (!prefs.hasKey) ui.hint = "Abra os Ajustes e cole a chave da IA para começar."
        initTts()

        setContent {
            JarvisApp(
                ui = ui,
                prefs = prefs,
                onOrb = { onOrbTap() },
                onSend = { handleUserText(it) },
                onNewChat = { newChat() },
                voices = { voiceNames() },
                onTestVoice = { testVoice(it) },
                onSaveSettings = { onSettingsSaved() },
                onOpenUrl = { openUrl(it) },
                onAssistantSettings = { openAssistantSettings() }
            )
        }

        addOnNewIntentListener { newIntent ->
            setIntent(newIntent)
            handleLaunchIntent(newIntent)
        }
        if (savedInstanceState == null) handleLaunchIntent(intent)
    }

    /** Aberto pelo atalho de assistente (botão lateral) ou pelo botão do fone: já começa ouvindo. */
    private fun handleLaunchIntent(launch: Intent?) {
        val action = launch?.action ?: return
        if (action == Intent.ACTION_ASSIST || action == Intent.ACTION_VOICE_COMMAND) {
            ui.showSettings = false
            window.decorView.post { startListening() }
        }
    }

    private fun onOrbTap() {
        when (ui.mode) {
            Mode.LISTENING -> recognizer?.stopListening()
            Mode.SPEAKING -> stopSpeaking()
            Mode.THINKING -> {
                thinkingJob?.cancel()
                ui.mode = Mode.IDLE
                ui.hint = "Cancelado."
            }
            Mode.IDLE -> startListening()
        }
    }

    // ---------- Ouvir ----------

    private fun recognizerIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        putExtra(RecognizerIntent.EXTRA_PROMPT, "Pode falar, senhor")
    }

    private fun startListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        stopSpeaking()
        ui.partial = ""
        ui.hint = ""
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            try {
                ui.mode = Mode.LISTENING
                voiceActivity.launch(recognizerIntent())
            } catch (e: Exception) {
                ui.mode = Mode.IDLE
                ui.hint = "Este celular não tem reconhecimento de voz. Instale ou atualize o app Google."
            }
            return
        }
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
        r.cancel()
        ui.mode = Mode.LISTENING
        r.startListening(recognizerIntent())
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            ui.mode = Mode.LISTENING
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
            ui.level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            ui.level = 0f
        }

        override fun onError(error: Int) {
            ui.level = 0f
            if (ui.mode == Mode.LISTENING) ui.mode = Mode.IDLE
            ui.hint = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Não ouvi nada. Toque no círculo para falar."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Sem internet para reconhecer a voz."
                SpeechRecognizer.ERROR_AUDIO -> "Erro no microfone."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Sem permissão de microfone."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "O reconhecimento de voz está ocupado. Tente de novo."
                SpeechRecognizer.ERROR_CLIENT -> "Toque no círculo para falar."
                else -> "Erro no reconhecimento de voz (código $error)."
            }
        }

        override fun onResults(results: Bundle?) {
            ui.level = 0f
            ui.partial = ""
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isBlank()) {
                ui.mode = Mode.IDLE
                ui.hint = "Não entendi. Tente de novo."
                return
            }
            handleUserText(text)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            ui.partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    // ---------- Pensar ----------

    private fun handleUserText(raw: String) {
        val text = raw.trim()
        if (text.isEmpty()) return
        ui.input = ""
        ui.partial = ""
        ui.log.add(ChatLine(fromUser = true, text = text))
        lastLeftApp = false
        if (!prefs.hasKey) {
            ui.hint = "Configure a chave da IA em Ajustes."
            speak("Preciso de uma chave de IA para pensar, senhor. Abra os Ajustes e cole a chave.", allowListen = false)
            return
        }
        ui.mode = Mode.THINKING
        ui.hint = ""
        thinkingJob?.cancel()
        thinkingJob = lifecycleScope.launch {
            try {
                val answer = withContext(Dispatchers.IO) {
                    brain.ask(text) { name, args -> withContext(Dispatchers.Main) { tools.execute(name, args) } }
                }
                lastLeftApp = answer.leftApp
                speak(answer.text, allowListen = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val (spoken, detail) = Errors.describe(e, prefs)
                lastLeftApp = false
                speak(spoken, allowListen = false)
                ui.hint = detail
            }
        }
    }

    // ---------- Falar ----------

    private fun initTts() {
        tts = TextToSpeech(this) { status -> onTtsInit(status) }
    }

    private fun onTtsInit(status: Int) {
        val engine = tts
        if (status != TextToSpeech.SUCCESS || engine == null) {
            ui.hint = "Não consegui iniciar a voz do celular."
            return
        }
        val result = engine.setLanguage(Locale.forLanguageTag("pt-BR"))
        ttsReady = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
        if (!ttsReady) ui.hint = "Instale a voz em português nas configurações de texto para fala do celular."
        engine.setAudioAttributes(speechAttributes)
        engine.setPitch(0.92f)
        engine.setSpeechRate(1.05f)
        applyVoice(prefs.voiceName)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}

            override fun onDone(utteranceId: String?) {
                runOnUiThread { finishSpeaking(utteranceId, completed = true) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                runOnUiThread { finishSpeaking(utteranceId, completed = false) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                runOnUiThread { finishSpeaking(utteranceId, completed = false) }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                runOnUiThread { finishSpeaking(utteranceId, completed = false) }
            }
        })
    }

    private fun cleanForSpeech(text: String): String =
        text.replace(Regex("[*#_`>~]"), " ").replace(Regex("\\s+"), " ").trim()

    private fun speak(text: String, allowListen: Boolean, addToLog: Boolean = true, voice: String? = null) {
        if (addToLog) ui.log.add(ChatLine(fromUser = false, text = text))
        listenAfterSpeech = allowListen && !lastLeftApp && (prefs.continuous || text.trimEnd().endsWith("?"))
        val engine = tts
        if (engine == null || !ttsReady) {
            ui.mode = Mode.IDLE
            return
        }
        applyVoice(voice ?: prefs.voiceName)
        utteranceCount++
        currentUtterance = "jarvis-$utteranceCount"
        ui.mode = Mode.SPEAKING
        duckOthers()
        engine.speak(cleanForSpeech(text), TextToSpeech.QUEUE_FLUSH, null, currentUtterance)
    }

    private fun stopSpeaking() {
        currentUtterance = ""
        tts?.stop()
        releaseFocus()
        if (ui.mode == Mode.SPEAKING) ui.mode = Mode.IDLE
    }

    private fun finishSpeaking(utteranceId: String?, completed: Boolean) {
        if (utteranceId == null || utteranceId != currentUtterance) return
        currentUtterance = ""
        releaseFocus()
        if (ui.mode == Mode.SPEAKING) ui.mode = Mode.IDLE
        if (completed && listenAfterSpeech && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            startListening()
        }
    }

    /** Abaixa a música enquanto o Jarvis fala. */
    private fun duckOthers() {
        if (focusRequest != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(speechAttributes)
            .build()
        focusRequest = request
        audioManager.requestAudioFocus(request)
    }

    private fun releaseFocus() {
        val request = focusRequest ?: return
        audioManager.abandonAudioFocusRequest(request)
        focusRequest = null
    }

    // ---------- Vozes ----------

    private fun ptVoices(): List<Voice> {
        var all: Set<Voice>? = null
        try {
            all = tts?.voices
        } catch (e: Exception) {
            // alguns motores de voz falham ao listar
        }
        val list = all ?: return emptyList()
        return list
            .filter { it.locale.language == "pt" && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareBy<Voice>({ it.locale.country != "BR" }, { it.isNetworkConnectionRequired }, { it.name }))
    }

    private fun voiceNames(): List<String> = ptVoices().map { it.name }

    private fun applyVoice(name: String) {
        val engine = tts ?: return
        if (name.isEmpty()) {
            engine.setLanguage(Locale.forLanguageTag("pt-BR"))
            return
        }
        val chosen = ptVoices().firstOrNull { it.name == name } ?: return
        engine.setVoice(chosen)
    }

    private fun testVoice(name: String) {
        lastLeftApp = false
        val who = prefs.userName.ifBlank { "senhor" }
        speak("Às suas ordens, $who. Esta é a minha voz.", allowListen = false, addToLog = false, voice = name)
    }

    // ---------- Outros ----------

    private fun newChat() {
        thinkingJob?.cancel()
        recognizer?.cancel()
        stopSpeaking()
        brain.reset()
        ui.log.clear()
        ui.mode = Mode.IDLE
        ui.hint = "Nova conversa. Toque no círculo para falar."
    }

    private fun onSettingsSaved() {
        brain.reset()
        applyVoice(prefs.voiceName)
        ui.hint = if (prefs.hasKey) "Tudo pronto, senhor. Toque no círculo para falar." else "Falta colar a chave da IA nos Ajustes."
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            ui.hint = "Não consegui abrir o navegador."
        }
    }

    private fun openAssistantSettings() {
        val options = listOf(
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (option in options) {
            try {
                startActivity(option)
                return
            } catch (e: Exception) {
                // tenta a próxima tela
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (ui.mode == Mode.LISTENING) {
            recognizer?.cancel()
            ui.mode = Mode.IDLE
            ui.level = 0f
        }
    }

    override fun onDestroy() {
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        tts = null
        releaseFocus()
        super.onDestroy()
    }
}
