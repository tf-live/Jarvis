package br.com.tfeventos.jarvis

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// ---------- Estado da tela ----------

enum class Mode { IDLE, LISTENING, THINKING, SPEAKING }

data class ChatLine(val fromUser: Boolean, val text: String)

class UiState {
    var mode by mutableStateOf(Mode.IDLE)
    var level by mutableFloatStateOf(0f)
    var partial by mutableStateOf("")
    var hint by mutableStateOf("Toque no círculo para falar.")
    var input by mutableStateOf("")
    var showSettings by mutableStateOf(false)
    val log = mutableStateListOf<ChatLine>()
}

// ---------- Cores ----------

private val Bg = Color(0xFF05070D)
private val Panel = Color(0xFF0C1422)
private val Cyan = Color(0xFF00E5FF)
private val CyanSoft = Color(0xFF7FEFFF)
private val Dim = Color(0xFF6E8A9A)
private val TextMain = Color(0xFFE6F7FF)

@Composable
private fun JarvisTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Cyan,
            onPrimary = Color.Black,
            secondary = CyanSoft,
            onSecondary = Color.Black,
            background = Bg,
            onBackground = TextMain,
            surface = Panel,
            onSurface = TextMain,
            surfaceVariant = Panel,
            onSurfaceVariant = Dim,
            outline = Dim
        ),
        content = content
    )
}

// ---------- App ----------

@Composable
fun JarvisApp(
    ui: UiState,
    prefs: Prefs,
    onOrb: () -> Unit,
    onSend: (String) -> Unit,
    onNewChat: () -> Unit,
    voices: () -> List<String>,
    onTestVoice: (String) -> Unit,
    onSaveSettings: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onAssistantSettings: () -> Unit
) {
    JarvisTheme {
        BackHandler(enabled = ui.showSettings) { ui.showSettings = false }
        Box(
            Modifier
                .fillMaxSize()
                .background(Bg)
                .systemBarsPadding()
                .imePadding()
        ) {
            if (ui.showSettings) {
                SettingsScreen(
                    prefs = prefs,
                    voices = voices,
                    onTestVoice = onTestVoice,
                    onOpenUrl = onOpenUrl,
                    onAssistantSettings = onAssistantSettings,
                    onSave = {
                        onSaveSettings()
                        ui.showSettings = false
                    },
                    onBack = { ui.showSettings = false }
                )
            } else {
                MainScreen(
                    ui = ui,
                    onOrb = onOrb,
                    onSend = onSend,
                    onNewChat = onNewChat,
                    onSettings = { ui.showSettings = true }
                )
            }
        }
    }
}

// ---------- Tela principal ----------

@Composable
private fun MainScreen(
    ui: UiState,
    onOrb: () -> Unit,
    onSend: (String) -> Unit,
    onNewChat: () -> Unit,
    onSettings: () -> Unit
) {
    val listState = rememberLazyListState()
    LaunchedEffect(ui.log.size) {
        if (ui.log.isNotEmpty()) listState.animateScrollToItem(ui.log.size - 1)
    }
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "J.A.R.V.I.S.",
                color = Cyan,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 4.sp,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onNewChat) { Text("Nova conversa", color = Dim, fontSize = 13.sp) }
            TextButton(onClick = onSettings) { Text("Ajustes", color = Cyan) }
        }

        BoxWithConstraints(
            Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            val side = minOf(maxWidth, maxHeight) * 0.85f
            ArcReactor(ui.mode, ui.level, Modifier.size(side), onOrb)
        }

        val status = when (ui.mode) {
            Mode.LISTENING -> ui.partial.ifEmpty { "Ouvindo..." }
            Mode.THINKING -> "Pensando..."
            Mode.SPEAKING -> "Falando..."
            Mode.IDLE -> ui.hint
        }
        Text(
            status,
            color = if (ui.mode == Mode.IDLE) Dim else CyanSoft,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp)
        )

        LazyColumn(
            Modifier
                .fillMaxWidth()
                .weight(1f),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(ui.log) { line -> ChatBubble(line) }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = ui.input,
                onValueChange = { ui.input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Digite um comando...", color = Dim) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (ui.input.isNotBlank()) onSend(ui.input) })
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { if (ui.input.isNotBlank()) onSend(ui.input) }, enabled = ui.input.isNotBlank()) {
                Text("Enviar")
            }
        }
    }
}

@Composable
private fun ChatBubble(line: ChatLine) {
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (line.fromUser) Alignment.End else Alignment.Start
    ) {
        Text(if (line.fromUser) "Você" else "Jarvis", color = Dim, fontSize = 11.sp)
        Text(
            line.text,
            color = if (line.fromUser) TextMain else CyanSoft,
            fontSize = 15.sp,
            modifier = Modifier
                .background(if (line.fromUser) Panel else Color(0xFF071A24), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

// ---------- Reator arc animado ----------

@Composable
private fun ArcReactor(mode: Mode, level: Float, modifier: Modifier, onClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "arc")
    val spin by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(14000, easing = LinearEasing)),
        label = "spin"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )
    val target = when (mode) {
        Mode.IDLE -> 0.45f
        Mode.LISTENING -> 0.7f + 0.3f * level
        Mode.THINKING -> 0.85f
        Mode.SPEAKING -> 1f
    }
    val glow by animateFloatAsState(targetValue = target, animationSpec = tween(250), label = "glow")
    val interaction = remember { MutableInteractionSource() }

    Canvas(modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)) {
        val c = center
        val r = size.minDimension / 2f

        // brilho de fundo
        drawCircle(
            brush = Brush.radialGradient(listOf(Cyan.copy(alpha = 0.35f * glow), Color.Transparent), center = c, radius = r),
            radius = r,
            center = c
        )

        // anel externo em segmentos (gira)
        val outer = r * 0.78f
        rotate(spin, c) {
            for (i in 0 until 12) {
                drawArc(
                    color = Cyan.copy(alpha = 0.35f + 0.55f * glow),
                    startAngle = i * 30f,
                    sweepAngle = 20f,
                    useCenter = false,
                    topLeft = Offset(c.x - outer, c.y - outer),
                    size = Size(outer * 2f, outer * 2f),
                    style = Stroke(width = r * 0.06f, cap = StrokeCap.Round)
                )
            }
        }

        // anel do meio (gira ao contrário)
        val mid = r * 0.56f
        rotate(-spin * 1.6f, c) {
            for (i in 0 until 3) {
                drawArc(
                    color = CyanSoft.copy(alpha = 0.3f + 0.6f * glow),
                    startAngle = i * 120f,
                    sweepAngle = 80f,
                    useCenter = false,
                    topLeft = Offset(c.x - mid, c.y - mid),
                    size = Size(mid * 2f, mid * 2f),
                    style = Stroke(width = r * 0.035f, cap = StrokeCap.Round)
                )
            }
        }

        // anel interno fino
        drawCircle(
            color = Cyan.copy(alpha = 0.5f + 0.4f * glow),
            radius = r * 0.40f,
            center = c,
            style = Stroke(width = r * 0.015f)
        )

        // núcleo
        val beat = if (mode == Mode.IDLE) 1f else pulse
        val core = r * 0.28f * beat * (0.85f + 0.15f * glow)
        drawCircle(
            brush = Brush.radialGradient(listOf(Color.White, Cyan, Cyan.copy(alpha = 0.05f)), center = c, radius = core),
            radius = core,
            center = c
        )
    }
}

// ---------- Ajustes ----------

@Composable
private fun SettingsScreen(
    prefs: Prefs,
    voices: () -> List<String>,
    onTestVoice: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onAssistantSettings: () -> Unit,
    onSave: () -> Unit,
    onBack: () -> Unit
) {
    var provider by remember { mutableStateOf(prefs.provider) }
    var geminiKey by remember { mutableStateOf(prefs.geminiKey) }
    var geminiModel by remember { mutableStateOf(prefs.geminiModel) }
    var claudeKey by remember { mutableStateOf(prefs.claudeKey) }
    var claudeModel by remember { mutableStateOf(prefs.claudeModel) }
    var claudeWorkspace by remember { mutableStateOf(prefs.claudeWorkspace) }
    var userName by remember { mutableStateOf(prefs.userName) }
    var continuous by remember { mutableStateOf(prefs.continuous) }
    var voice by remember { mutableStateOf(prefs.voiceName) }
    val voiceList = remember { voices() }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Ajustes", color = Cyan, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = onBack) { Text("Voltar", color = Dim) }
        }

        SectionTitle("Cérebro (IA)")
        ProviderOption("Gemini (Google): grátis, com limite de uso", provider == Prefs.PROVIDER_GEMINI) {
            provider = Prefs.PROVIDER_GEMINI
        }
        ProviderOption("Claude (Anthropic): pago por uso, centavos", provider == Prefs.PROVIDER_CLAUDE) {
            provider = Prefs.PROVIDER_CLAUDE
        }

        if (provider == Prefs.PROVIDER_GEMINI) {
            KeyField("Chave do Gemini", geminiKey) { geminiKey = it }
            OutlinedButton(onClick = { onOpenUrl("https://aistudio.google.com/apikey") }) {
                Text("Pegar chave grátis no Google AI Studio")
            }
            TextLine("Modelo", geminiModel) { geminiModel = it }
        } else {
            KeyField("Chave do Claude", claudeKey) { claudeKey = it }
            OutlinedButton(onClick = { onOpenUrl("https://platform.claude.com/settings/keys") }) {
                Text("Pegar chave no Claude Console")
            }
            TextLine("Modelo", claudeModel) { claudeModel = it }
            TextLine("ID do workspace (só se o Jarvis pedir)", claudeWorkspace) { claudeWorkspace = it }
        }

        SectionTitle("Você")
        TextLine("Seu nome", userName) { userName = it }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Conversa contínua: ouvir de novo depois de cada resposta",
                color = TextMain,
                modifier = Modifier.weight(1f)
            )
            Switch(checked = continuous, onCheckedChange = { continuous = it })
        }

        SectionTitle("Voz do Jarvis")
        Text(if (voice.isEmpty()) "Voz padrão do celular" else voice, color = TextMain)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { voice = cycleVoice(voiceList, voice, -1) }, enabled = voiceList.isNotEmpty()) {
                Text("◀")
            }
            OutlinedButton(onClick = { voice = cycleVoice(voiceList, voice, 1) }, enabled = voiceList.isNotEmpty()) {
                Text("▶")
            }
            Button(onClick = { onTestVoice(voice) }) { Text("Testar voz") }
        }
        Text("${voiceList.size} vozes em português encontradas neste celular.", color = Dim, fontSize = 12.sp)

        SectionTitle("Atalho do celular")
        Text(
            "Escolha o Jarvis como assistente digital padrão. Aí, segurar o botão lateral (ou fazer o gesto de assistente) abre o Jarvis já ouvindo.",
            color = Dim,
            fontSize = 13.sp
        )
        OutlinedButton(onClick = onAssistantSettings) { Text("Abrir configuração de assistente padrão") }

        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                prefs.provider = provider
                prefs.geminiKey = geminiKey
                prefs.geminiModel = geminiModel
                prefs.claudeKey = claudeKey
                prefs.claudeModel = claudeModel
                prefs.claudeWorkspace = claudeWorkspace
                prefs.userName = userName
                prefs.continuous = continuous
                prefs.voiceName = voice
                onSave()
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Salvar") }
        Text(
            "Jarvis versão ${BuildConfig.VERSION_NAME}. As chaves ficam guardadas só neste celular.",
            color = Dim,
            fontSize = 12.sp
        )
    }
}

private fun cycleVoice(list: List<String>, current: String, dir: Int): String {
    if (list.isEmpty()) return ""
    val all = listOf("") + list // "" = voz padrão
    val index = all.indexOf(current).let { if (it < 0) 0 else it }
    return all[(index + dir + all.size) % all.size]
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title.uppercase(),
        color = Cyan,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 2.sp,
        modifier = Modifier.padding(top = 10.dp)
    )
}

@Composable
private fun ProviderOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label, color = TextMain)
    }
}

@Composable
private fun TextLine(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun KeyField(label: String, value: String, onChange: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            TextButton(onClick = { show = !show }) { Text(if (show) "ocultar" else "ver", fontSize = 12.sp) }
        }
    )
}
