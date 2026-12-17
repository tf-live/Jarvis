package br.com.tfeventos.jarvis

import android.content.Context
import android.os.BatteryManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PermState(
    val mic: Boolean = false,
    val notifications: Boolean = false,
    val overlay: Boolean = false,
    val battery: Boolean = false,
    val assistant: Boolean = false
)

class Actions(
    val talk: () -> Unit,
    val endTalk: () -> Unit,
    val sendText: (String) -> Unit,
    val setWake: (Boolean) -> Unit,
    val settingsChanged: () -> Unit,
    val setRoute: (Int) -> Unit,
    val testVoice: () -> Unit,
    val newChat: () -> Unit,
    val openUrl: (String) -> Unit,
    val askPermissions: () -> Unit,
    val openOverlay: () -> Unit,
    val openBattery: () -> Unit,
    val openAssistant: () -> Unit,
    val dismissError: () -> Unit
)

/** Vozes do Gemini Live com um jeito "de mordomo" no topo. */
private val VOICES = listOf(
    "Charon" to "Grave e calmo (estilo Jarvis)",
    "Orus" to "Firme e confiante",
    "Iapetus" to "Claro e sereno",
    "Sadaltager" to "Culto e ponderado",
    "Fenrir" to "Enérgico",
    "Puck" to "Animado",
    "Kore" to "Feminina, firme",
    "Aoede" to "Feminina, leve",
    "Zephyr" to "Feminina, brilhante"
)

/** Por onde o Jarvis fala. */
private val ROUTES = listOf(
    Triple(Prefs.ROUTE_SPEAKER, "Viva-voz do celular", "Sempre pelo alto-falante, como uma ligação no viva-voz (mesmo com fone conectado)."),
    Triple(Prefs.ROUTE_EARPIECE, "No ouvido (modo telefone)", "Pelo alto-falante de ligação, como uma chamada normal. A tela apaga ao encostar no rosto."),
    Triple(Prefs.ROUTE_AUTO, "Automático", "Fone ou Bluetooth quando estiverem conectados; senão, viva-voz.")
)

@Composable
fun JarvisApp(prefs: Prefs, perms: PermState, actions: Actions) {
    var screen by remember { mutableIntStateOf(0) }
    val clock = rememberClock()
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Cyan,
            onPrimary = Color.Black,
            background = Bg0,
            onBackground = TextMain,
            surface = BgPanel,
            onSurface = TextMain
        )
    ) {
        BackHandler(enabled = screen != 0) { screen = 0 }
        Box(
            Modifier
                .fillMaxSize()
                .background(Bg0)
        ) {
            HudBackground(clock)
            Box(
                Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .imePadding()
            ) {
                if (screen == 1) {
                    SettingsScreen(prefs, perms, actions, onBack = { screen = 0 })
                } else {
                    MainScreen(prefs, perms, actions, clock, onSettings = { screen = 1 })
                }
            }
        }
    }
}

// ---------- Tela principal ----------

@Composable
private fun MainScreen(
    prefs: Prefs,
    perms: PermState,
    actions: Actions,
    clock: State<Float>,
    onSettings: () -> Unit
) {
    val phase by Hub.phase.collectAsState()
    val mic by Hub.micLevel.collectAsState()
    val out by Hub.outLevel.collectAsState()
    val userCap by Hub.userCaption.collectAsState()
    val jarvisCap by Hub.jarvisCaption.collectAsState()
    val lines by Hub.lines.collectAsState()
    val error by Hub.error.collectAsState()
    val notice by Hub.notice.collectAsState()

    var booted by remember { mutableStateOf(false) }
    val boot by animateFloatAsState(
        if (booted) 1f else 0f,
        tween(1400, easing = FastOutSlowInEasing),
        label = "boot"
    )
    LaunchedEffect(Unit) { booted = true }

    var showKeyboard by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    var wakeOn by remember { mutableStateOf(prefs.wakeEnabled) }
    var route by remember { mutableIntStateOf(prefs.audioRoute) }

    val live = phase == Phase.CONNECTING || phase == Phase.LISTENING || phase == Phase.THINKING ||
        phase == Phase.EXECUTING || phase == Phase.SPEAKING
    val accent = phaseColor(phase)
    val level = when (phase) {
        Phase.SPEAKING -> out
        Phase.LISTENING, Phase.STANDBY -> mic
        else -> 0f
    }
    val needsSetup = prefs.geminiKey.isBlank() || !perms.mic

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 8.dp)
        ) {
            TopBar(phase, onSettings)
            Telemetry(phase)

            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                val side = minOf(maxWidth, maxHeight) * 0.94f
                Box(Modifier.size(side), contentAlignment = Alignment.Center) {
                    HudFrame(accent.copy(alpha = 0.45f), Modifier.fillMaxSize())
                    Reactor(
                        phase = phase,
                        level = level,
                        boot = boot,
                        clock = clock,
                        modifier = Modifier.fillMaxSize(0.9f),
                        onClick = { if (live) actions.endTalk() else actions.talk() }
                    )
                    CornerLabel("MIC 16 kHz", Modifier.align(Alignment.TopStart))
                    CornerLabel("SAÍDA · " + Prefs.routeName(route), Modifier.align(Alignment.TopEnd))
                    CornerLabel("GEMINI 3.8 LIVE", Modifier.align(Alignment.BottomStart))
                    CornerLabel(if (wakeOn) "HEY JARVIS · ON" else "HEY JARVIS · OFF", Modifier.align(Alignment.BottomEnd))
                }
            }

            StatusLine(phase, boot)
            Spacer(Modifier.height(8.dp))

            Box(
                Modifier
                    .fillMaxWidth()
                    .height(132.dp)
            ) {
                if (needsSetup) {
                    SetupCard(prefs, perms, actions, onSettings)
                } else {
                    Captions(live, userCap, jarvisCap, lines, wakeOn)
                }
            }

            if (showKeyboard) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.weight(1f)) {
                        HudField(
                            value = typed,
                            onChange = { typed = it },
                            label = "Digite um comando",
                            imeAction = ImeAction.Send,
                            onDone = {
                                if (typed.isNotBlank()) {
                                    actions.sendText(typed)
                                    typed = ""
                                }
                            }
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    HudIconButton(Glyph.SEND) {
                        if (typed.isNotBlank()) {
                            actions.sendText(typed)
                            typed = ""
                        }
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
            ) {
                HudChip(if (wakeOn) "HEY JARVIS · ON" else "HEY JARVIS · OFF", wakeOn) {
                    wakeOn = !wakeOn
                    actions.setWake(wakeOn)
                }
                HudChip("SAÍDA · " + Prefs.routeName(route), true) {
                    route = (route + 1) % 3
                    actions.setRoute(route)
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                HudIconButton(Glyph.KEYBOARD, if (showKeyboard) Gold else Cyan) { showKeyboard = !showKeyboard }
                TalkButton(live, accent) { if (live) actions.endTalk() else actions.talk() }
                HudIconButton(Glyph.LOG) { showLog = true }
            }
        }

        val banner = error ?: notice
        if (banner != null) {
            Banner(
                text = banner,
                color = if (error != null) Alert else Gold,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp, start = 14.dp, end = 14.dp),
                onDismiss = actions.dismissError
            )
        }

        if (showLog) {
            LogPanel(lines, onNewChat = actions.newChat, onClose = { showLog = false })
        }
    }
}

@Composable
private fun TopBar(phase: Phase, onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                "J.A.R.V.I.S.",
                color = Cyan,
                fontFamily = Orbitron,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                letterSpacing = 3.sp,
                maxLines = 1
            )
            Text(
                "JUST A RATHER VERY INTELLIGENT SYSTEM",
                color = TextDim,
                fontFamily = Rajdhani,
                fontWeight = FontWeight.SemiBold,
                fontSize = 10.sp,
                letterSpacing = 1.5.sp,
                maxLines = 1
            )
        }
        Box(
            Modifier
                .size(10.dp)
                .clip(CutCornerShape(3.dp))
                .background(if (phase == Phase.OFF) Steel else phaseColor(phase))
        )
        Spacer(Modifier.width(12.dp))
        HudIconButton(Glyph.GEAR, size = 44.dp, onClick = onSettings)
    }
}

@Composable
private fun Telemetry(phase: Phase) {
    val context = LocalContext.current
    val now by produceState(initialValue = clockText()) {
        while (true) {
            value = clockText()
            delay(1000)
        }
    }
    val battery by produceState(initialValue = batteryPct(context)) {
        while (true) {
            value = batteryPct(context)
            delay(30_000)
        }
    }
    val status = when (phase) {
        Phase.OFF -> "SYS · ESPERA"
        Phase.STANDBY -> "SYS · VIGÍLIA"
        else -> "SYS · ONLINE"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        TeleText(status)
        TeleText("BAT $battery%")
        TeleText(now)
    }
}

@Composable
private fun TeleText(text: String) {
    Text(text, color = CyanDim, fontFamily = Orbitron, fontSize = 10.sp, letterSpacing = 1.sp)
}

private fun clockText(): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

private fun batteryPct(context: Context): Int = try {
    (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
} catch (e: Exception) {
    0
}

@Composable
private fun CornerLabel(text: String, modifier: Modifier) {
    Text(
        text,
        modifier = modifier.padding(6.dp),
        color = CyanDim,
        fontFamily = Orbitron,
        fontSize = 8.sp,
        letterSpacing = 1.sp
    )
}

@Composable
private fun StatusLine(phase: Phase, boot: Float) {
    val text = if (boot < 0.97f) {
        "INICIALIZANDO SISTEMAS" + ".".repeat(((boot * 9).toInt() % 4))
    } else {
        when (phase) {
            Phase.OFF -> "EM ESPERA · TOQUE NO REATOR"
            Phase.STANDBY -> "AGUARDANDO “HEY JARVIS”"
            Phase.CONNECTING -> "ESTABELECENDO CONEXÃO"
            Phase.LISTENING -> "OUVINDO"
            Phase.THINKING -> "PROCESSANDO"
            Phase.EXECUTING -> "EXECUTANDO COMANDO"
            Phase.SPEAKING -> "RESPONDENDO"
        }
    }
    Text(
        text,
        modifier = Modifier.fillMaxWidth(),
        textAlign = TextAlign.Center,
        color = phaseColor(phase),
        fontFamily = Orbitron,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        letterSpacing = 3.sp
    )
}

@Composable
private fun Captions(live: Boolean, userCap: String, jarvisCap: String, lines: List<ChatLine>, wakeOn: Boolean) {
    val lastUser = lines.lastOrNull { it.fromUser }?.text.orEmpty()
    val lastJarvis = lines.lastOrNull { !it.fromUser }?.text.orEmpty()
    val user = if (live) userCap else lastUser
    val jarvis = if (live) jarvisCap else lastJarvis
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (user.isBlank() && jarvis.isBlank()) {
            Text(
                if (wakeOn) "Diga “Hey Jarvis” ou toque no reator." else "Toque no reator para conversar.",
                color = TextDim,
                fontFamily = Rajdhani,
                fontWeight = FontWeight.Medium,
                fontSize = 17.sp,
                textAlign = TextAlign.Center
            )
        } else {
            if (user.isNotBlank()) {
                Text(
                    "“" + user.takeLast(160) + "”",
                    color = TextDim,
                    fontFamily = Rajdhani,
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
            }
            if (jarvis.isNotBlank()) {
                Text(
                    jarvis.takeLast(240),
                    color = Ice,
                    fontFamily = Rajdhani,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 19.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SetupCard(prefs: Prefs, perms: PermState, actions: Actions, onSettings: () -> Unit) {
    HudPanel("Configuração inicial", accent = Gold) {
        SetupRow("1 · Chave do Gemini (grátis)", prefs.geminiKey.isNotBlank(), "Ajustes", onSettings)
        SetupRow("2 · Microfone e notificações", perms.mic, "Permitir", actions.askPermissions)
    }
}

@Composable
private fun SetupRow(label: String, done: Boolean, button: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            (if (done) "✓  " else "•  ") + label,
            color = if (done) Cyan else TextMain,
            fontFamily = Rajdhani,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            modifier = Modifier.weight(1f)
        )
        if (!done) HudButton(button, color = Gold, onClick = onClick)
    }
}

@Composable
private fun HudChip(text: String, on: Boolean, onClick: () -> Unit) {
    val shape = CutCornerShape(6.dp)
    val color = if (on) Cyan else Steel
    Box(
        Modifier
            .clip(shape)
            .border(1.dp, color.copy(alpha = 0.7f), shape)
            .background(color.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(
            text,
            color = if (on) Cyan else TextDim,
            fontFamily = Orbitron,
            fontSize = 10.sp,
            letterSpacing = 1.2.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun TalkButton(live: Boolean, accent: Color, onClick: () -> Unit) {
    val shape = CutCornerShape(22.dp)
    val color = if (live) accent else Cyan
    Box(
        Modifier
            .size(78.dp)
            .clip(shape)
            .border(1.5.dp, color, shape)
            .background(color.copy(alpha = if (live) 0.18f else 0.10f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        HudIcon(if (live) Glyph.STOP else Glyph.MIC, color, 34.dp)
    }
}

@Composable
private fun Banner(text: String, color: Color, modifier: Modifier, onDismiss: () -> Unit) {
    val shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .border(1.dp, color, shape)
            .background(Bg0.copy(alpha = 0.94f))
            .clickable(onClick = onDismiss)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text,
            color = color,
            fontFamily = Rajdhani,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        HudIcon(Glyph.CLOSE, color, 18.dp)
    }
}

@Composable
private fun LogPanel(lines: List<ChatLine>, onNewChat: () -> Unit, onClose: () -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.scrollToItem(lines.size - 1)
    }
    val blocker = remember { MutableInteractionSource() }
    Box(
        Modifier
            .fillMaxSize()
            .background(Bg0.copy(alpha = 0.96f))
            .clickable(interactionSource = blocker, indication = null, onClick = {})
            .padding(16.dp)
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "REGISTRO DA CONVERSA",
                    color = Cyan,
                    fontFamily = Orbitron,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    letterSpacing = 2.sp,
                    modifier = Modifier.weight(1f)
                )
                HudIconButton(Glyph.CLOSE, size = 40.dp, onClick = onClose)
            }
            Spacer(Modifier.height(10.dp))
            LazyColumn(
                Modifier
                    .fillMaxWidth()
                    .weight(1f),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (lines.isEmpty()) {
                    item {
                        Text("Nada por aqui ainda.", color = TextDim, fontFamily = Rajdhani, fontSize = 16.sp)
                    }
                }
                items(lines) { line ->
                    Column(Modifier.fillMaxWidth()) {
                        Text(
                            if (line.fromUser) "VOCÊ" else "JARVIS",
                            color = if (line.fromUser) TextDim else Cyan,
                            fontFamily = Orbitron,
                            fontSize = 9.sp,
                            letterSpacing = 1.5.sp
                        )
                        Text(
                            line.text,
                            color = if (line.fromUser) TextMain else Ice,
                            fontFamily = Rajdhani,
                            fontWeight = FontWeight.Medium,
                            fontSize = 17.sp
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            HudButton("Nova conversa", modifier = Modifier.fillMaxWidth(), onClick = onNewChat)
        }
    }
}

// ---------- Ajustes ----------

@Composable
private fun SettingsScreen(prefs: Prefs, perms: PermState, actions: Actions, onBack: () -> Unit) {
    var key by remember { mutableStateOf(prefs.geminiKey) }
    var showKey by remember { mutableStateOf(false) }
    var voice by remember { mutableStateOf(prefs.voice) }
    var name by remember { mutableStateOf(prefs.userName) }
    var wake by remember { mutableStateOf(prefs.wakeEnabled) }
    var sensitivity by remember { mutableIntStateOf(prefs.wakeSensitivity) }
    var barge by remember { mutableStateOf(prefs.bargeIn) }
    var model by remember { mutableStateOf(prefs.liveModel) }
    var route by remember { mutableIntStateOf(prefs.audioRoute) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HudIconButton(Glyph.BACK, size = 44.dp, onClick = onBack)
            Spacer(Modifier.width(12.dp))
            Text(
                "AJUSTES DO SISTEMA",
                color = Cyan,
                fontFamily = Orbitron,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                letterSpacing = 2.sp
            )
        }

        HudPanel("Cérebro · Gemini 3.8 Live") {
            Hint("Cole a chave da API do Gemini. Ela é grátis no Google AI Studio e fica guardada só neste celular.")
            HudField(
                value = key,
                onChange = {
                    key = it
                    prefs.geminiKey = it
                },
                label = "Chave da API do Gemini",
                secret = !showKey
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HudButton("Pegar chave grátis") { actions.openUrl("https://aistudio.google.com/apikey") }
                HudButton(if (showKey) "Ocultar" else "Mostrar", color = TextDim) { showKey = !showKey }
            }
        }

        HudPanel("Voz do Jarvis") {
            for ((id, description) in VOICES) {
                VoiceRow(id, description, voice == id) {
                    voice = id
                    prefs.voice = id
                }
            }
            HudButton("Testar voz", modifier = Modifier.fillMaxWidth()) { actions.testVoice() }
        }

        HudPanel("Saída da voz") {
            for ((id, title, description) in ROUTES) {
                VoiceRow(title, description, route == id) {
                    route = id
                    actions.setRoute(id)
                }
            }
            Hint("Dá para trocar também no atalho “SAÍDA” da tela principal, até no meio da conversa.")
        }

        HudPanel("Você") {
            HudField(
                value = name,
                onChange = {
                    name = it
                    prefs.userName = it
                },
                label = "Seu nome"
            )
        }

        HudPanel("Ativação por voz") {
            ToggleRow("Ouvir “Hey Jarvis” em segundo plano", wake) {
                wake = it
                actions.setWake(it)
            }
            Hint("Sensibilidade do “Hey Jarvis”")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Baixa", "Normal", "Alta").forEachIndexed { index, label ->
                    HudButton(label, color = if (sensitivity == index) Cyan else TextDim) {
                        sensitivity = index
                        prefs.wakeSensitivity = index
                        actions.settingsChanged()
                    }
                }
            }
            Hint("Fica um ícone fixo na notificação e gasta um pouco mais de bateria. Depois de reiniciar o celular, abra o Jarvis uma vez.")
        }

        HudPanel("Conversa") {
            ToggleRow("Interromper o Jarvis falando por cima", barge) {
                barge = it
                prefs.bargeIn = it
            }
            Hint("Se no viva-voz o Jarvis se interromper sozinho, desligue esta opção.")
            HudButton("Esquecer a conversa", color = Gold) { actions.newChat() }
        }

        HudPanel("Permissões") {
            PermRow("Microfone e notificações", perms.mic && perms.notifications, "Permitir", actions.askPermissions)
            PermRow("Abrir apps em segundo plano", perms.overlay, "Ativar", actions.openOverlay)
            PermRow("Bateria sem restrição", perms.battery, "Ativar", actions.openBattery)
            PermRow("Assistente padrão (botão lateral)", perms.assistant, "Abrir", actions.openAssistant)
        }

        HudPanel("Avançado") {
            HudField(
                value = model,
                onChange = {
                    model = it
                    prefs.liveModel = it
                },
                label = "Modelo do Gemini"
            )
            Hint("Padrão: ${Prefs.DEFAULT_MODEL}")
        }

        Text(
            "J.A.R.V.I.S. · versão ${BuildConfig.VERSION_NAME} · TF Eventos",
            color = TextDim,
            fontFamily = Orbitron,
            fontSize = 9.sp,
            letterSpacing = 1.sp,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = TextDim, fontFamily = Rajdhani, fontWeight = FontWeight.Medium, fontSize = 15.sp)
}

@Composable
private fun HudField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    secret: Boolean = false,
    imeAction: ImeAction = ImeAction.Done,
    onDone: (() -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        label = { Text(label, fontFamily = Rajdhani) },
        textStyle = TextStyle(fontFamily = Rajdhani, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, color = TextMain),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text,
            imeAction = imeAction
        ),
        keyboardActions = KeyboardActions(
            onDone = { onDone?.invoke() },
            onSend = { onDone?.invoke() }
        ),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Cyan,
            unfocusedBorderColor = CyanDim,
            focusedLabelColor = Cyan,
            unfocusedLabelColor = TextDim,
            cursorColor = Cyan,
            focusedTextColor = TextMain,
            unfocusedTextColor = TextMain,
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent
        ),
        shape = CutCornerShape(6.dp),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun VoiceRow(id: String, description: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            colors = RadioButtonDefaults.colors(selectedColor = Cyan, unselectedColor = TextDim)
        )
        Column {
            Text(id.uppercase(), color = if (selected) Cyan else TextMain, fontFamily = Orbitron, fontSize = 12.sp, letterSpacing = 1.sp)
            Text(description, color = TextDim, fontFamily = Rajdhani, fontWeight = FontWeight.Medium, fontSize = 14.sp)
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            color = TextMain,
            fontFamily = Rajdhani,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Bg0,
                checkedTrackColor = Cyan,
                uncheckedThumbColor = TextDim,
                uncheckedTrackColor = BgPanel,
                uncheckedBorderColor = CyanDim
            )
        )
    }
}

@Composable
private fun PermRow(label: String, ok: Boolean, button: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            (if (ok) "✓  " else "!  ") + label,
            color = if (ok) Cyan else Gold,
            fontFamily = Rajdhani,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            modifier = Modifier.weight(1f)
        )
        if (!ok) HudButton(button, color = Gold, onClick = onClick)
    }
}
