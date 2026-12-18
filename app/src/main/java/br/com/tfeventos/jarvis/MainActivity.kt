package br.com.tfeventos.jarvis

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private var perms by mutableStateOf(PermState())
    private var pendingTalk = false
    private var pendingWake = false

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshPerms()
        if (pendingTalk) {
            pendingTalk = false
            if (perms.mic) command(JarvisService.ACTION_TALK)
        }
        if (pendingWake) {
            pendingWake = false
            if (perms.mic) command(JarvisService.ACTION_START)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Hub.refreshNames(prefs)
        refreshPerms()

        val actions = Actions(
            talk = { talk() },
            endTalk = { command(JarvisService.ACTION_END) },
            sendText = { text -> if (ensureMic(false)) command(JarvisService.ACTION_TEXT, text) },
            setWake = { on -> setWake(on) },
            settingsChanged = { if (Hub.serviceOn.value) command(JarvisService.ACTION_REFRESH) },
            setRoute = { route ->
                prefs.audioRoute = route
                if (Hub.serviceOn.value) command(JarvisService.ACTION_REFRESH)
            },
            testVoice = { if (ensureMic(false)) command(JarvisService.ACTION_TEST) },
            voiceChanged = {
                // conversa retomada mantém a voz antiga: a próxima começa do zero, já com a voz nova
                prefs.forgetConversation()
            },
            identityChanged = {
                prefs.forgetConversation()
                Hub.clearConversation()
                Hub.refreshNames(prefs)
                if (prefs.syncLauncher) LauncherIcon.apply(this, Identity.of(prefs.identity))
                // a conversa em andamento era com a identidade antiga: encerra
                if (Hub.isLive) command(JarvisService.ACTION_END)
                if (Hub.serviceOn.value) command(JarvisService.ACTION_REFRESH)
            },
            launcherChanged = {
                LauncherIcon.apply(this, if (prefs.syncLauncher) Identity.of(prefs.identity) else Identity.JARVIS)
            },
            wakeChanged = {
                Hub.refreshNames(prefs)
                if (Hub.serviceOn.value) command(JarvisService.ACTION_REFRESH)
            },
            openExactAlarms = {
                if (Build.VERSION.SDK_INT >= 31) openAppSettingsScreen(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            },
            openFullScreen = {
                if (Build.VERSION.SDK_INT >= 34) openAppSettingsScreen(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
            },
            askContacts = {
                permLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE))
            },
            askCalendar = {
                permLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
            },
            openAccessibility = { openAccessibility() },
            openAppInfo = { openAppSettingsScreen(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) },
            testVmix = {
                Hub.notice.value = "Testando o vMix…"
                lifecycleScope.launch { Hub.notice.value = Vmix.status(prefs.vmixHost) }
            },
            runRoutine = { name ->
                if (ensureMic(false)) command(JarvisService.ACTION_TEXT, "Execute a rotina \"$name\".")
            },
            newChat = {
                prefs.forgetConversation()
                Hub.clearConversation()
                if (Hub.isLive) command(JarvisService.ACTION_END)
            },
            openUrl = { url -> openUrl(url) },
            askPermissions = { askPerms() },
            openOverlay = { openAppSettingsScreen(Settings.ACTION_MANAGE_OVERLAY_PERMISSION) },
            openBattery = { openBattery() },
            openAssistant = { openAssistant() },
            dismissError = {
                Hub.error.value = null
                Hub.notice.value = null
            }
        )

        setContent { JarvisApp(prefs, perms, actions) }

        addOnNewIntentListener { newIntent ->
            setIntent(newIntent)
            handleIntent(newIntent)
        }
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        Hub.uiVisible = true
        refreshPerms()
        if (prefs.wakeEnabled && perms.mic && !Hub.serviceOn.value) command(JarvisService.ACTION_START)
        // com o app aberto, a barra flutuante some
        if (Hub.isLive && Hub.serviceOn.value) command(JarvisService.ACTION_PILL)
    }

    override fun onPause() {
        Hub.uiVisible = false
        // saiu do app no meio da conversa: a barra flutuante aparece
        if (Hub.isLive && Hub.serviceOn.value) command(JarvisService.ACTION_PILL)
        super.onPause()
    }

    /** Aberto pelo atalho de assistente (botão lateral) ou pelo botão do fone: já começa a conversa. */
    private fun handleIntent(launch: Intent?) {
        val action = launch?.action ?: return
        if (action == Intent.ACTION_ASSIST || action == Intent.ACTION_VOICE_COMMAND) {
            window.decorView.post { talk() }
        }
    }

    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun talk() {
        if (!ensureMic(true)) return
        command(JarvisService.ACTION_TALK)
    }

    private fun ensureMic(talkAfter: Boolean): Boolean {
        if (hasMic()) return true
        pendingTalk = talkAfter
        askPerms()
        return false
    }

    private fun askPerms() {
        val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) list.add(Manifest.permission.POST_NOTIFICATIONS)
        permLauncher.launch(list.toTypedArray())
    }

    private fun setWake(on: Boolean) {
        prefs.wakeEnabled = on
        if (on) {
            if (!hasMic()) {
                pendingWake = true
                askPerms()
                return
            }
            command(JarvisService.ACTION_START)
        } else if (Hub.serviceOn.value) {
            command(JarvisService.ACTION_REFRESH)
        }
    }

    private fun command(action: String, text: String? = null) {
        val intent = Intent(this, JarvisService::class.java).setAction(action)
        if (text != null) intent.putExtra(JarvisService.EXTRA_TEXT, text)
        try {
            if (Hub.serviceOn.value) startService(intent) else ContextCompat.startForegroundService(this, intent)
        } catch (e: Exception) {
            Hub.error.value = "Não consegui iniciar ${Identity.of(prefs.identity).article} ${Identity.of(prefs.identity).display}: ${e.javaClass.simpleName}: ${e.message}"
        }
    }

    private fun refreshPerms() {
        val power = getSystemService(PowerManager::class.java)
        val assistant = if (Build.VERSION.SDK_INT >= 29) {
            try {
                getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
            } catch (e: Exception) {
                false
            }
        } else {
            false
        }
        fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
        perms = PermState(
            exactAlarms = Alarms.canExact(this),
            fullScreen = Build.VERSION.SDK_INT < 34 ||
                getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true,
            contacts = granted(Manifest.permission.READ_CONTACTS) && granted(Manifest.permission.CALL_PHONE),
            calendar = granted(Manifest.permission.READ_CALENDAR) && granted(Manifest.permission.WRITE_CALENDAR),
            access = JarvisAccess.isEnabled(this),
            mic = hasMic(),
            notifications = Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            overlay = Settings.canDrawOverlays(this),
            battery = power?.isIgnoringBatteryOptimizations(packageName) == true,
            assistant = assistant
        )
    }

    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Hub.error.value = "Não consegui abrir o navegador."
        }
    }

    private fun openAppSettingsScreen(action: String) {
        try {
            startActivity(Intent(action, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (ex: Exception) {
                Hub.error.value = "Não consegui abrir essa configuração."
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (ex: Exception) {
                Hub.error.value = "Não consegui abrir a configuração de bateria."
            }
        }
    }

    private fun openAccessibility() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (e: Exception) {
            Hub.error.value = "Não consegui abrir a Acessibilidade. Abra Configurações > Acessibilidade > Apps instalados > TF Assistente · acesso aos apps."
        }
    }

    private fun openAssistant() {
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
}
