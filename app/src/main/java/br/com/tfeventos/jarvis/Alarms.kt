package br.com.tfeventos.jarvis

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * Despertadores e timers do próprio app: criados, desligados e tocados em segundo plano,
 * sem abrir o app Relógio. Tocam com o som de alarme do aparelho e acendem a tela com Parar/Soneca.
 */
object Alarms {
    data class Alarm(
        val id: Int,
        val hour: Int,
        val minute: Int,
        val label: String,
        val enabled: Boolean,
        val timer: Boolean,
        val at: Long
    ) {
        val time: String
            get() = String.format(Locale.US, "%02d:%02d", hour, minute)
    }

    private const val KEY = "alarms"
    private const val CHANNEL = "despertador_v1"
    private const val NOTIF_BASE = 5000
    const val ACTION_FIRE = "br.com.tfeventos.jarvis.ALARM_FIRE"
    const val ACTION_STOP = "br.com.tfeventos.jarvis.ALARM_STOP"
    const val ACTION_SNOOZE = "br.com.tfeventos.jarvis.ALARM_SNOOZE"
    const val EXTRA_ID = "alarm_id"

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("jarvis", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Alarm> = try {
        val a = JSONArray(sp(ctx).getString(KEY, "[]") ?: "[]")
        List(a.length()) { i ->
            val o = a.getJSONObject(i)
            Alarm(
                o.getInt("id"), o.getInt("hour"), o.getInt("minute"), o.optString("label"),
                o.optBoolean("enabled", true), o.optBoolean("timer", false), o.optLong("at", 0L)
            )
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun save(ctx: Context, list: List<Alarm>) {
        val a = JSONArray()
        for (x in list) {
            a.put(
                JSONObject().put("id", x.id).put("hour", x.hour).put("minute", x.minute).put("label", x.label)
                    .put("enabled", x.enabled).put("timer", x.timer).put("at", x.at)
            )
        }
        sp(ctx).edit().putString(KEY, a.toString()).apply()
        Hub.alarmsTick.value = Hub.alarmsTick.value + 1
    }

    /** O Android deixa agendar no horário exato? (necessário para despertador confiável) */
    fun canExact(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return false
        return am.canScheduleExactAlarms()
    }

    fun nextAt(hour: Int, minute: Int): Long {
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, hour)
        c.set(Calendar.MINUTE, minute)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis <= System.currentTimeMillis() + 1000) c.add(Calendar.DAY_OF_MONTH, 1)
        return c.timeInMillis
    }

    /** "hoje" ou "amanhã" (ou a data) para um horário. */
    fun dayWord(at: Long): String {
        val target = Calendar.getInstance().apply { timeInMillis = at }
        val today = Calendar.getInstance()
        val days = target.get(Calendar.DAY_OF_YEAR) - today.get(Calendar.DAY_OF_YEAR) +
            365 * (target.get(Calendar.YEAR) - today.get(Calendar.YEAR))
        return when (days) {
            0 -> "hoje"
            1 -> "amanhã"
            else -> String.format(Locale.US, "%02d/%02d", target.get(Calendar.DAY_OF_MONTH), target.get(Calendar.MONTH) + 1)
        }
    }

    private fun newId(list: List<Alarm>) = (list.maxOfOrNull { it.id } ?: 0) + 1

    fun create(ctx: Context, hour: Int, minute: Int, label: String): Alarm {
        val list = all(ctx).toMutableList()
        val same = list.indexOfFirst { !it.timer && it.hour == hour && it.minute == minute }
        val alarm: Alarm
        if (same >= 0) {
            alarm = list[same].copy(enabled = true, label = label.ifBlank { list[same].label }, at = nextAt(hour, minute))
            list[same] = alarm
        } else {
            alarm = Alarm(newId(list), hour, minute, label, true, false, nextAt(hour, minute))
            list.add(alarm)
        }
        save(ctx, list)
        schedule(ctx, alarm)
        return alarm
    }

    fun createTimer(ctx: Context, seconds: Int, label: String): Alarm {
        val list = all(ctx).toMutableList()
        val at = System.currentTimeMillis() + seconds * 1000L
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val alarm = Alarm(
            newId(list), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE),
            label.ifBlank { "Timer" }, true, true, at
        )
        list.add(alarm)
        save(ctx, list)
        schedule(ctx, alarm)
        return alarm
    }

    fun setEnabled(ctx: Context, id: Int, on: Boolean): Alarm? {
        val list = all(ctx).toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return null
        val old = list[i]
        val a = old.copy(enabled = on, at = if (on && !old.timer) nextAt(old.hour, old.minute) else old.at)
        list[i] = a
        save(ctx, list)
        if (on) schedule(ctx, a) else cancel(ctx, a)
        return a
    }

    fun delete(ctx: Context, id: Int) {
        val list = all(ctx).toMutableList()
        val a = list.firstOrNull { it.id == id } ?: return
        cancel(ctx, a)
        stop(ctx, id)
        list.removeAll { it.id == id }
        save(ctx, list)
    }

    private fun firePending(ctx: Context, id: Int): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, id,
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_FIRE).putExtra(EXTRA_ID, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun showPending(ctx: Context): PendingIntent =
        PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    @SuppressLint("MissingPermission", "ScheduleExactAlarm")
    fun schedule(ctx: Context, a: Alarm) {
        if (!a.enabled) return
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        try {
            if (canExact(ctx)) {
                am.setAlarmClock(AlarmManager.AlarmClockInfo(a.at, showPending(ctx)), firePending(ctx, a.id))
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, a.at, firePending(ctx, a.id))
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, a.at, firePending(ctx, a.id))
        }
    }

    fun cancel(ctx: Context, a: Alarm) {
        try {
            ctx.getSystemService(AlarmManager::class.java)?.cancel(firePending(ctx, a.id))
        } catch (e: Exception) {
            // ignora
        }
    }

    /** Depois de reiniciar o aparelho, mudar a hora ou atualizar o app: agenda tudo de novo. */
    fun rescheduleAll(ctx: Context) {
        val now = System.currentTimeMillis()
        val list = all(ctx).map { a ->
            when {
                !a.enabled -> a
                a.timer && a.at < now -> a.copy(enabled = false)
                !a.timer && a.at < now -> a.copy(at = nextAt(a.hour, a.minute))
                else -> a
            }
        }
        save(ctx, list)
        for (a in list) if (a.enabled) schedule(ctx, a)
    }

    // ---------- Tocar ----------

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val channel = NotificationChannel(CHANNEL, "Despertador e timer", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Toca os despertadores e timers criados por voz"
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 600, 400, 600, 400)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    fun fire(ctx: Context, id: Int) {
        val list = all(ctx).toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return
        val a = list[i]
        if (!a.enabled) return
        // como no Relógio: um despertador sem repetição desliga depois de tocar
        list[i] = a.copy(enabled = false)
        save(ctx, list)
        ring(ctx, a)
    }

    @SuppressLint("MissingPermission")
    private fun ring(ctx: Context, a: Alarm) {
        ensureChannel(ctx)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val screen = PendingIntent.getActivity(
            ctx, a.id,
            Intent(ctx, AlarmActivity::class.java).putExtra(EXTRA_ID, a.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            flags
        )
        val stop = PendingIntent.getBroadcast(
            ctx, 10000 + a.id,
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_STOP).putExtra(EXTRA_ID, a.id), flags
        )
        val snooze = PendingIntent.getBroadcast(
            ctx, 20000 + a.id,
            Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_SNOOZE).putExtra(EXTRA_ID, a.id), flags
        )
        val builder = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle(if (a.timer) "Timer: ${a.label}" else "Despertador ${a.time}")
            .setContentText(if (a.timer) "O tempo acabou." else a.label.ifBlank { "Hora de acordar." })
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setFullScreenIntent(screen, true)
            .setContentIntent(screen)
            .setOngoing(true)
            .setAutoCancel(false)
            .setTimeoutAfter(10 * 60 * 1000L)
            .addAction(0, "Parar", stop)
        if (!a.timer) builder.addAction(0, "Soneca 5 min", snooze)
        val n = builder.build()
        // repete o som até parar (como um despertador de verdade)
        n.flags = n.flags or Notification.FLAG_INSISTENT
        try {
            NotificationManagerCompat.from(ctx).notify(NOTIF_BASE + a.id, n)
        } catch (e: SecurityException) {
            // sem permissão de notificação
        }
    }

    /** Ids dos despertadores tocando agora. */
    fun ringing(ctx: Context): List<Int> = try {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm?.activeNotifications.orEmpty().map { it.id - NOTIF_BASE }.filter { it in 1 until 5000 }
    } catch (e: Exception) {
        emptyList()
    }

    fun stop(ctx: Context, id: Int) {
        NotificationManagerCompat.from(ctx).cancel(NOTIF_BASE + id)
        val list = all(ctx)
        val done = list.filter { it.id == id && it.timer && !it.enabled }
        if (done.isNotEmpty()) save(ctx, list.filter { it !in done })
    }

    fun stopAll(ctx: Context): Int {
        val ids = ringing(ctx)
        for (id in ids) stop(ctx, id)
        return ids.size
    }

    fun snooze(ctx: Context, id: Int, minutes: Int = 5): Boolean {
        val a = all(ctx).firstOrNull { it.id == id } ?: return false
        NotificationManagerCompat.from(ctx).cancel(NOTIF_BASE + id)
        val list = all(ctx).toMutableList()
        val i = list.indexOfFirst { it.id == id }
        val s = a.copy(enabled = true, at = System.currentTimeMillis() + minutes * 60_000L)
        if (i >= 0) list[i] = s else list.add(s)
        save(ctx, list)
        schedule(ctx, s)
        return true
    }
}

/** Recebe o horário do despertador e os botões Parar/Soneca da notificação. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(Alarms.EXTRA_ID, -1)
        when (intent.action) {
            Alarms.ACTION_FIRE -> Alarms.fire(context, id)
            Alarms.ACTION_STOP -> Alarms.stop(context, id)
            Alarms.ACTION_SNOOZE -> Alarms.snooze(context, id)
        }
    }
}

/** Depois de reiniciar, atualizar o app ou mudar a hora: reagenda os despertadores. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Alarms.rescheduleAll(context)
    }
}

/** Tela do despertador tocando: aparece por cima da tela de bloqueio. */
class AlarmActivity : ComponentActivity() {
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = intent.getIntExtra(Alarms.EXTRA_ID, -1)
        val alarm = Alarms.all(this).firstOrNull { it.id == id }
        val timer = alarm?.timer == true
        val now = Calendar.getInstance()
        val clock = String.format(Locale.US, "%02d:%02d", now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE))
        setContent {
            AlarmScreen(
                title = if (timer) "TIMER" else "DESPERTADOR",
                time = clock,
                label = alarm?.label?.ifBlank { null } ?: if (timer) "O tempo acabou" else "Hora de acordar",
                showSnooze = !timer,
                onStop = {
                    Alarms.stop(this, id)
                    finish()
                },
                onSnooze = {
                    Alarms.snooze(this, id)
                    finish()
                }
            )
        }
    }
}

@Composable
private fun AlarmScreen(
    title: String,
    time: String,
    label: String,
    showSnooze: Boolean,
    onStop: () -> Unit,
    onSnooze: () -> Unit
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Bg0)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text(title, color = Cyan, fontFamily = Orbitron, fontWeight = FontWeight.Bold, fontSize = 16.sp, letterSpacing = 4.sp)
            Text(time, color = TextMain, fontFamily = Orbitron, fontWeight = FontWeight.Bold, fontSize = 64.sp)
            Text(label, color = TextDim, fontFamily = Rajdhani, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                HudButton("PARAR", onClick = onStop)
                if (showSnooze) HudButton("SONECA 5 MIN", color = Gold, onClick = onSnooze)
            }
        }
    }
}
