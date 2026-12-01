package com.sleepcycle.app

import android.app.AlarmManager
import android.app.AlarmManager.AlarmClockInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.app.Service
import android.os.IBinder
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal object AlarmScheduler {
    private const val PREFS = "sleep_settings"
    private const val REQUEST_FINAL = 7201
    private const val REQUEST_SNOOZE = 7202
    private const val NOTIFICATION_ID = 7203
    private const val CHANNEL_ID = "wake_alarm"
    private const val FIRED_DAY = "smart_wake_fired_day"

    const val ALARM_ENABLED = "alarm_enabled"
    const val WAKE_HOUR = "wake_hour"
    const val WAKE_MINUTE = "wake_minute"
    const val SMART_ENABLED = "smart_alarm"
    const val SMART_WINDOW = "smart_window_minutes"

    fun schedule(context: Context, forceTomorrow: Boolean = false) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(ALARM_ENABLED, false)) {
            cancel(context, REQUEST_FINAL, WakeAlarmReceiver.ACTION_FINAL)
            return
        }
        val at = nextWakeTime(
            prefs.getInt(WAKE_HOUR, 7),
            prefs.getInt(WAKE_MINUTE, 0),
            System.currentTimeMillis(),
            forceTomorrow,
        )
        setAlarm(context, at, REQUEST_FINAL, WakeAlarmReceiver.ACTION_FINAL)
    }

    fun scheduleSnooze(context: Context) {
        setAlarm(context, System.currentTimeMillis() + SNOOZE_MS, REQUEST_SNOOZE, WakeAlarmReceiver.ACTION_SNOOZE)
    }

    fun maybeSmartWake(context: Context, estimate: StagePoint) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(ALARM_ENABLED, false) || !prefs.getBoolean(SMART_ENABLED, false)) return
        if (estimate.stage != SleepStage.LIGHT && estimate.stage != SleepStage.AWAKE) return
        if (estimate.confidence < MIN_SMART_WAKE_CONFIDENCE) return
        val now = System.currentTimeMillis()
        val wake = nextWakeTime(prefs.getInt(WAKE_HOUR, 7), prefs.getInt(WAKE_MINUTE, 0), now, false)
        val windowMs = prefs.getInt(SMART_WINDOW, 30).coerceIn(5, 60) * 60_000L
        if (now < wake - windowMs || now >= wake) return

        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(wake))
        if (prefs.getString(FIRED_DAY, "") == day) return
        if (estimate.stage == SleepStage.LIGHT || estimate.stage == SleepStage.AWAKE) {
            prefs.edit().putString(FIRED_DAY, day).apply()
            cancel(context, REQUEST_FINAL, WakeAlarmReceiver.ACTION_FINAL)
            WakeAlarmReceiver.showAlarm(context, smart = true)
            schedule(context, forceTomorrow = true)
        }
    }

    internal fun setAlarm(context: Context, triggerAt: Long, requestCode: Int, action: String) {
        val operation = alarmPendingIntent(context, requestCode, action)
        val showIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        alarmManager.setAlarmClock(AlarmClockInfo(triggerAt, showIntent), operation)
    }

    internal fun cancel(context: Context, requestCode: Int, action: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pending = alarmPendingIntent(context, requestCode, action)
        alarmManager.cancel(pending)
        pending.cancel()
    }

    private fun alarmPendingIntent(context: Context, requestCode: Int, action: String) = PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(context, WakeAlarmReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun nextWakeTime(hour: Int, minute: Int, now: Long, forceTomorrow: Boolean): Long {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (forceTomorrow || timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
        }
        return calendar.timeInMillis
    }

    private const val SNOOZE_MS = 10 * 60_000L
    private const val MIN_SMART_WAKE_CONFIDENCE = 0.34f
}

internal class WakeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_FINAL -> {
                showAlarm(context, smart = false)
                AlarmScheduler.schedule(context, forceTomorrow = true)
            }
            ACTION_SNOOZE -> showAlarm(context, smart = false, snoozed = true)
            ACTION_SMART -> showAlarm(context, smart = true)
            ACTION_SNOOZE_BUTTON -> {
                context.stopService(Intent(context, WakeAlarmService::class.java))
                context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                AlarmScheduler.scheduleSnooze(context)
            }
            ACTION_DISMISS -> {
                context.stopService(Intent(context, WakeAlarmService::class.java))
                context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
            }
        }
    }

    companion object {
        const val ACTION_FINAL = "com.sleepcycle.app.alarm.FINAL"
        const val ACTION_SNOOZE = "com.sleepcycle.app.alarm.SNOOZE"
        const val ACTION_SMART = "com.sleepcycle.app.alarm.SMART"
        const val ACTION_SNOOZE_BUTTON = "com.sleepcycle.app.alarm.SNOOZE_BUTTON"
        const val ACTION_DISMISS = "com.sleepcycle.app.alarm.DISMISS"
        private const val CHANNEL_ID = "wake_alarm"
        private const val NOTIFICATION_ID = 7203

        fun showAlarm(context: Context, smart: Boolean, snoozed: Boolean = false) {
            val serviceIntent = Intent(context, WakeAlarmService::class.java)
                .setAction(WakeAlarmService.ACTION_START)
                .putExtra(WakeAlarmService.EXTRA_SMART, smart)
                .putExtra(WakeAlarmService.EXTRA_SNOOZED, snoozed)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(serviceIntent) else context.startService(serviceIntent)
            }.onSuccess { return }
            showFallbackNotification(context, smart, snoozed)
        }

        private fun showFallbackNotification(context: Context, smart: Boolean, snoozed: Boolean) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) {
                val channel = NotificationChannel(CHANNEL_ID, "起床闹铃", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "固定起床时间和智能唤醒通知"
                    setSound(Settings.System.DEFAULT_ALARM_ALERT_URI, Notification.AUDIO_ATTRIBUTES_DEFAULT)
                    enableVibration(true)
                }
                manager.createNotificationChannel(channel)
            }
            fun actionIntent(action: String, request: Int): PendingIntent = PendingIntent.getBroadcast(
                context,
                request,
                Intent(context, WakeAlarmReceiver::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val title = when {
                smart -> "智能唤醒时间到了"
                snoozed -> "稍后提醒时间到了"
                else -> "起床时间到了"
            }
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(if (smart) "监测到一段活动信号，尝试在起床窗口内唤醒。" else "这是你设置的起床提醒。")
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_MAX)
                .setOngoing(true)
                .setAutoCancel(false)
                .addAction(Notification.Action.Builder(null, "稍后 10 分钟", actionIntent(ACTION_SNOOZE_BUTTON, 7204)).build())
                .addAction(Notification.Action.Builder(null, "关闭", actionIntent(ACTION_DISMISS, 7205)).build())
                .build()
            runCatching { manager.notify(NOTIFICATION_ID, notification) }
        }
    }
}

internal class WakeAlarmService : Service() {
    private var ringtone: Ringtone? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAlarm()
            return START_NOT_STICKY
        }
        val smart = intent?.getBooleanExtra(EXTRA_SMART, false) ?: false
        val snoozed = intent?.getBooleanExtra(EXTRA_SNOOZED, false) ?: false
        try {
            startForeground(NOTIFICATION_ID, createNotification(smart, snoozed), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            if (ringtone?.isPlaying != true) startRingtone()
        } catch (_: Exception) {
            stopAlarm()
        }
        return START_NOT_STICKY
    }

    private fun startRingtone() {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        ringtone = uri?.let { RingtoneManager.getRingtone(this, it) }
        ringtone?.audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        if (Build.VERSION.SDK_INT >= 28) ringtone?.isLooping = true
        ringtone?.play()
    }

    private fun createNotification(smart: Boolean, snoozed: Boolean): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "起床闹铃", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "正在响铃的起床闹铃"
                setSound(null, null)
                enableVibration(true)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        fun button(action: String, request: Int) = PendingIntent.getBroadcast(
            this,
            request,
            Intent(this, WakeAlarmReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = when {
            smart -> "智能唤醒时间到了"
            snoozed -> "稍后提醒时间到了"
            else -> "起床时间到了"
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText("闹铃正在响。选择稍后提醒或关闭。")
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setAutoCancel(false)
            .addAction(Notification.Action.Builder(null, "稍后 10 分钟", button(WakeAlarmReceiver.ACTION_SNOOZE_BUTTON, 7204)).build())
            .addAction(Notification.Action.Builder(null, "关闭", button(WakeAlarmReceiver.ACTION_DISMISS, 7205)).build())
            .build()
    }

    private fun stopAlarm() {
        ringtone?.stop()
        ringtone = null
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        ringtone?.stop()
        ringtone = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.sleepcycle.app.alarm.START_RINGING"
        const val ACTION_STOP = "com.sleepcycle.app.alarm.STOP_RINGING"
        const val EXTRA_SMART = "smart_alarm_trigger"
        const val EXTRA_SNOOZED = "snoozed_alarm_trigger"
        private const val CHANNEL_ID = "wake_alarm_ringing"
        private const val NOTIFICATION_ID = 7203
    }
}

internal class AlarmBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == "android.intent.action.BOOT_COMPLETED") AlarmScheduler.schedule(context)
    }
}
