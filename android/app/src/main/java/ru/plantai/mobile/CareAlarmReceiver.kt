package ru.plantai.mobile

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.Executors

private const val CARE_ACTION = "ru.plantai.mobile.CARE_REMINDER"
private const val CHANNEL = "plant-care"
internal const val OPEN_PLANT = "open_plant"

class CareAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        worker.execute {
            try {
                synchronized(CareAlarms) {
                    val state = LocalStore(context).readState()
                    if (intent.action != CARE_ACTION || state == null) {
                        CareAlarms.reconcile(context, state, force = true)
                    } else {
                        CareAlarms.deliver(context, state, intent.getStringExtra("task").orEmpty())
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        private val worker = Executors.newSingleThreadExecutor()
    }
}

internal object CareAlarms {
    private fun preferences(context: Context) = context.getSharedPreferences("plantai-alarms", Context.MODE_PRIVATE)

    fun allowed(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) && manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun alarmIntent(context: Context, taskId: String, flags: Int): PendingIntent? =
        PendingIntent.getBroadcast(context, 0, Intent(context, CareAlarmReceiver::class.java).apply {
            action = CARE_ACTION
            data = Uri.Builder().scheme("plantai").authority("care").appendPath(taskId).build()
            putExtra("task", taskId)
        }, PendingIntent.FLAG_IMMUTABLE or flags)

    @Synchronized fun reconcile(context: Context, state: JSONObject?, force: Boolean = false) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val prefs = preferences(context)
        val previous = prefs.getStringSet("scheduled", emptySet()).orEmpty().toSet()
        val profile = state?.optJSONObject("profile")
        val active = profile?.optBoolean("remindersEnabled") == true && allowed(context)
        val zone = runCatching { ZoneId.of(profile?.optString("timeZone")) }.getOrDefault(ZoneId.systemDefault())
        val time = runCatching { LocalTime.parse(profile?.optString("reminderTime")) }.getOrDefault(LocalTime.of(9, 0))
        val now = Instant.now()
        val today = now.atZone(zone).toLocalDate()
        val tasks = state?.objects("tasks").orEmpty()
        val visibleIds = if (active) tasks.filter {
            runCatching { !LocalDate.parse(it.optString("dueDate")).isAfter(today) }.getOrDefault(false)
        }.map { it.optString("id") }.toSet() else emptySet()
        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.activeNotifications
            .filter { it.notification.channelId == CHANNEL && it.tag !in visibleIds }
            .forEach { notifications.cancel(it.tag, it.id) }
        val planned = mutableSetOf<String>()
        val delivered = prefs.getStringSet("delivered", emptySet()).orEmpty()
        val currentDeliveries = mutableSetOf<String>()
        if (active) {
            for (task in tasks) {
                val id = task.optString("id")
                val day = runCatching { LocalDate.parse(task.optString("dueDate")) }.getOrNull() ?: continue
                if (id.isBlank() || day.isBefore(today)) continue
                val at = day.atTime(time).atZone(zone).toInstant()
                val signature = "$id|${at.toEpochMilli()}"
                if (signature in delivered) currentDeliveries += signature else planned += signature
            }
        }
        val changed = previous - planned
        changed.forEach {
            alarmIntent(context, it.substringBefore('|'), PendingIntent.FLAG_NO_CREATE)?.let { token ->
                alarms.cancel(token)
                token.cancel()
            }
        }
        for (signature in if (force) planned else planned - previous) {
            val id = signature.substringBefore('|')
            val target = signature.substringAfter('|').toLong()
            val token = alarmIntent(context, id, PendingIntent.FLAG_UPDATE_CURRENT) ?: continue
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(now.toEpochMilli() + 1500, target), token)
        }
        prefs.edit().putStringSet("scheduled", planned).putStringSet("delivered", currentDeliveries).apply()
    }

    fun deliver(context: Context, state: JSONObject, taskId: String) {
        val profile = state.optJSONObject("profile") ?: return
        if (!allowed(context) || !profile.optBoolean("remindersEnabled")) return
        val prefs = preferences(context)
        val scheduled = prefs.getStringSet("scheduled", emptySet()).orEmpty().toSet()
        val signature = scheduled.firstOrNull { it.substringBefore('|') == taskId } ?: return
        if (Instant.now().toEpochMilli() + 2000 < signature.substringAfter('|').toLong()) return
        val task = state.objects("tasks").firstOrNull { it.optString("id") == taskId } ?: return
        val plantId = task.optString("plantId")
        val plant = state.objects("plants").firstOrNull { it.optString("id") == plantId } ?: return
        val title = when (task.optString("type")) {
            "water" -> "Пора проверить полив"
            "feed" -> "Пора подкормить растение"
            else -> "Проверьте, нужна ли пересадка"
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Уход за растениями", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).apply {
            data = Uri.Builder().scheme("plantai").authority("open").appendPath(taskId).build()
            putExtra(OPEN_PLANT, plantId)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(taskId, 1, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_leaf).setContentTitle(title)
            .setContentText(plant.optString("name")).setContentIntent(open).setAutoCancel(true).build())
        val delivered = prefs.getStringSet("delivered", emptySet()).orEmpty().toSet()
        prefs.edit().putStringSet("scheduled", scheduled - signature)
            .putStringSet("delivered", delivered + signature).apply()
    }
}
