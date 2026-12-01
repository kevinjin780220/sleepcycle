package com.sleepcycle.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.content.pm.ServiceInfo
import android.util.Log
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.math.sqrt

class SleepMonitoringService : Service(), SensorEventListener {
    private val state by lazy { MonitorStore.prefs(this) }
    private var sensorManager: SensorManager? = null
    private var accelerometer: Sensor? = null
    private var audioRecord: AudioRecord? = null
    @Volatile private var running = false
    @Volatile private var saveClips = false
    private var audioThread: Thread? = null
    private var lastAcceleration: FloatArray? = null
    private var lastMotionAt = 0L
    private var lastUiWriteAt = 0L
    private var lastRms = 0f
    private var noiseFloorRms = INITIAL_NOISE_FLOOR_RMS
    private var motionCount = 0
    private var soundEventCount = 0
    private var clipCount = 0
    private var sessionId = ""
    private var sessionStartedAt = 0L
    private var lastStageAt = 0L
    private var lastStageMotionCount = 0
    private var lastStageSoundCount = 0
    private val audioEnvelope = ConcurrentLinkedDeque<Float>()
    private val stagePoints = mutableListOf<StagePoint>()
    private val heartbeatHandler = Handler(Looper.getMainLooper())
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            updateState()
            recordStageEpoch(System.currentTimeMillis())
            heartbeatHandler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                finishMonitoring(null)
                return START_NOT_STICKY
            }
            ACTION_SET_CLIP_SAVING -> {
                saveClips = intent.getBooleanExtra(EXTRA_SAVE_CLIPS, false)
                state.edit().putBoolean(MonitorStore.CLIP_SAVING_ENABLED, saveClips).apply()
                return START_NOT_STICKY
            }
            ACTION_START -> startMonitoring(intent)
            else -> return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    private fun startMonitoring(intent: Intent) {
        if (running) return
        val microphoneEnabled = intent.getBooleanExtra(EXTRA_MICROPHONE, true)
        saveClips = intent.getBooleanExtra(EXTRA_SAVE_CLIPS, true)
        try {
            createNotificationChannel()
            val notification = buildNotification("正在启动睡眠监测…")
            if (Build.VERSION.SDK_INT >= 34) {
                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                if (microphoneEnabled) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                startForeground(NOTIFICATION_ID, notification, types)
            } else if (microphoneEnabled) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }

            running = true
            sessionStartedAt = System.currentTimeMillis()
            sessionId = sessionStartedAt.toString()
            lastStageAt = sessionStartedAt
            lastStageMotionCount = 0
            lastStageSoundCount = 0
            stagePoints.clear()
            audioEnvelope.clear()
            motionCount = 0
            soundEventCount = 0
            clipCount = 0
            lastAcceleration = null
            lastMotionAt = 0L
            noiseFloorRms = INITIAL_NOISE_FLOOR_RMS
            heartbeatHandler.removeCallbacks(heartbeatRunnable)
            heartbeatHandler.post(heartbeatRunnable)
            state.edit()
                .putBoolean(MonitorStore.RUNNING, true)
                .putLong(MonitorStore.STARTED_AT, System.currentTimeMillis())
                .putString(MonitorStore.SESSION_ID, sessionId)
                .putBoolean(MonitorStore.MICROPHONE_ENABLED, microphoneEnabled)
                .putBoolean(MonitorStore.CLIP_SAVING_ENABLED, saveClips)
                .putInt(MonitorStore.MOTION_COUNT, 0)
                .putInt(MonitorStore.SOUND_EVENT_COUNT, 0)
                .putInt(MonitorStore.CLIP_COUNT, 0)
                .putFloat(MonitorStore.LAST_RMS, 0f)
                .putLong(MonitorStore.HEARTBEAT, System.currentTimeMillis())
                .putString(MonitorStore.ERROR, "")
                .putString(MonitorStore.NOTE, "")
                .apply()

            startMotionSampling()
            if (microphoneEnabled) startAudioSampling()
            updateNotification()
        } catch (security: SecurityException) {
            Log.e(TAG, "Permission blocked monitoring start", security)
            finishMonitoring("系统未授予麦克风或后台监测权限，请检查应用权限后重试。")
        } catch (error: Exception) {
            Log.e(TAG, "Monitoring start failed", error)
            finishMonitoring("监测启动失败：${error.localizedMessage ?: "设备暂不可用"}")
        }
    }

    private fun startMotionSampling() {
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val sensor = accelerometer
        if (sensor == null) {
            state.edit().putString(MonitorStore.NOTE, "此设备没有可用的加速度传感器，当前仅记录声音。先把手机放在床边稳定处。\n").apply()
            return
        }
        sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun startAudioSampling() {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) error("设备不支持麦克风采集格式")
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuffer, FRAME_SAMPLES * 4),
        )
        check(recorder.state == AudioRecord.STATE_INITIALIZED) { "麦克风初始化失败" }
        recorder.startRecording()
        audioRecord = recorder
        audioThread = Thread({ readAudio(recorder) }, "sleep-audio-reader").apply { start() }
    }

    private fun readAudio(recorder: AudioRecord) {
        val buffer = ShortArray(FRAME_SAMPLES)
        val preRoll = ArrayDeque<ShortArray>()
        var currentClip: MutableList<ShortArray>? = null
        var clipUntil = 0L
        var lastEventAt = 0L
        var aboveThreshold = 0
        var lastSavedAt = 0L
        try {
            while (running) {
                val count = recorder.read(buffer, 0, buffer.size)
                if (count <= 0) {
                    if (count == AudioRecord.ERROR_DEAD_OBJECT || count == AudioRecord.ERROR_INVALID_OPERATION) {
                        failFromAudio("麦克风采集被系统中断。请检查权限，并重新开始监测。")
                        return
                    }
                    continue
                }
                val frame = buffer.copyOf(count)
                val rms = rms(frame)
                lastRms = rms
                audioEnvelope.addLast(rms)
                while (audioEnvelope.size > MAX_AUDIO_ENVELOPE_SAMPLES) audioEnvelope.pollFirst()
                val now = System.currentTimeMillis()
                val eventThreshold = maxOf(MIN_SOUND_THRESHOLD, noiseFloorRms * NOISE_FLOOR_MULTIPLIER)
                if (rms >= eventThreshold) {
                    aboveThreshold++
                } else {
                    aboveThreshold = 0
                    noiseFloorRms = noiseFloorRms * (1f - NOISE_FLOOR_ADAPT_RATE) + rms * NOISE_FLOOR_ADAPT_RATE
                }

                if (saveClips) {
                    preRoll.addLast(frame)
                    while (preRoll.size > PRE_ROLL_FRAMES) preRoll.removeFirst()
                }

                if (currentClip != null) {
                    currentClip.add(frame)
                    if (now >= clipUntil) {
                        saveClip(currentClip)
                        currentClip = null
                    }
                } else if (aboveThreshold >= EVENT_THRESHOLD_FRAMES && now - lastEventAt > EVENT_COOLDOWN_MS) {
                    soundEventCount++
                    lastEventAt = now
                    if (saveClips && now - lastSavedAt > CLIP_COOLDOWN_MS) {
                        currentClip = preRoll.toMutableList()
                        clipUntil = now + CLIP_POST_ROLL_MS
                        lastSavedAt = now
                    }
                    updateStateAndNotification()
                }

                if (now - lastUiWriteAt >= STATE_UPDATE_INTERVAL_MS) {
                    lastUiWriteAt = now
                    updateState()
                }
            }
        } catch (security: SecurityException) {
            failFromAudio("麦克风权限已被系统撤销，监测已停止。")
        } catch (error: Exception) {
            Log.e(TAG, "Audio read failed", error)
            failFromAudio("麦克风采集异常，监测已停止。")
        } finally {
            currentClip?.let { if (it.isNotEmpty()) saveClip(it) }
        }
    }

    private fun saveClip(frames: List<ShortArray>) {
        if (frames.isEmpty() || !saveClips) return
        try {
            val directory = File(filesDir, "sound-events").apply { mkdirs() }
            val file = File(directory, "sound-$sessionId-${System.currentTimeMillis()}.wav")
            BufferedOutputStream(FileOutputStream(file)).use { output ->
                val dataSize = frames.sumOf { it.size } * 2
                writeWavHeader(output, dataSize)
                val bytes = ByteBuffer.allocate(FRAME_SAMPLES * 2).order(ByteOrder.LITTLE_ENDIAN)
                frames.forEach { frame ->
                    bytes.clear()
                    frame.forEach(bytes::putShort)
                    output.write(bytes.array(), 0, frame.size * 2)
                }
            }
            clipCount++
            updateStateAndNotification()
        } catch (error: Exception) {
            Log.e(TAG, "Could not save sound event clip", error)
            state.edit().putString(MonitorStore.NOTE, "声音事件片段未能保存；监测仍在继续。\n").apply()
        }
    }

    private fun writeWavHeader(output: BufferedOutputStream, dataSize: Int) {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize + 36)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(SAMPLE_RATE)
        header.putInt(SAMPLE_RATE * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)
        output.write(header.array())
    }

    private fun rms(frame: ShortArray): Float {
        var sum = 0.0
        for (sample in frame) {
            val value = sample.toDouble()
            sum += value * value
        }
        return (sqrt(sum / frame.size) / Short.MAX_VALUE).toFloat()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!running || event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val current = event.values.copyOf()
        val previous = lastAcceleration
        lastAcceleration = current
        if (previous != null) {
            val dx = current[0] - previous[0]
            val dy = current[1] - previous[1]
            val dz = current[2] - previous[2]
            val delta = sqrt(dx * dx + dy * dy + dz * dz)
            val now = System.currentTimeMillis()
            if (delta >= MOTION_THRESHOLD && now - lastMotionAt >= MOTION_COOLDOWN_MS) {
                motionCount++
                lastMotionAt = now
                updateStateAndNotification()
            }
        }
        val now = System.currentTimeMillis()
        if (now - lastUiWriteAt >= STATE_UPDATE_INTERVAL_MS) {
            lastUiWriteAt = now
            updateState()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun recordStageEpoch(now: Long) {
        if (!running || now - lastStageAt < STAGE_EPOCH_MS) return
        val motionDelta = (motionCount - lastStageMotionCount).coerceAtLeast(0)
        val soundDelta = (soundEventCount - lastStageSoundCount).coerceAtLeast(0)
        lastStageMotionCount = motionCount
        lastStageSoundCount = soundEventCount
        lastStageAt = now
        val envelope = audioEnvelope.toList().takeLast(MAX_EPOCH_AUDIO_SAMPLES)
        val result = SleepStageEstimator.estimate(
            timestamp = now,
            sessionStartedAt = sessionStartedAt,
            audioEnvelope = envelope,
            motionEvents = motionDelta,
            soundEvents = soundDelta,
            microphoneEnabled = state.getBoolean(MonitorStore.MICROPHONE_ENABLED, true),
            previous = stagePoints,
        )
        stagePoints.add(result)
        if (stagePoints.size > MAX_STAGE_POINTS) stagePoints.removeAt(0)
        AlarmScheduler.maybeSmartWake(this, result)
        state.edit()
            .putString(MonitorStore.LATEST_STAGE, result.stage.name)
            .putFloat(MonitorStore.LATEST_STAGE_CONFIDENCE, result.confidence)
            .putLong(MonitorStore.LATEST_STAGE_TIME, result.timestamp)
            .apply()
    }

    private fun updateState() {
        state.edit()
            .putInt(MonitorStore.MOTION_COUNT, motionCount)
            .putInt(MonitorStore.SOUND_EVENT_COUNT, soundEventCount)
            .putInt(MonitorStore.CLIP_COUNT, clipCount)
            .putFloat(MonitorStore.LAST_RMS, lastRms)
            .putLong(MonitorStore.HEARTBEAT, System.currentTimeMillis())
            .apply()
    }

    private fun updateStateAndNotification() {
        updateState()
        if (running) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(notificationText()))
        }
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(notificationText()))
    }

    private fun notificationText(): String {
        val source = if (state.getBoolean(MonitorStore.MICROPHONE_ENABLED, true)) "声音与动作" else "仅动作"
        return "${source}监测中 · 声音事件 $soundEventCount · 手机活动 $motionCount"
    }

    private fun buildNotification(content: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, SleepMonitoringService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("安睡正在监测")
            .setContentText(content)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "睡眠监测", NotificationManager.IMPORTANCE_LOW).apply {
                description = "显示正在进行的夜间睡眠监测状态"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun failFromAudio(message: String) {
        state.edit().putString(MonitorStore.ERROR, message).apply()
        finishMonitoring(message)
    }

    private fun finishMonitoring(error: String?) {
        if (!running && sessionStartedAt == 0L) return
        running = false
        heartbeatHandler.removeCallbacks(heartbeatRunnable)
        sensorManager?.unregisterListener(this)
        sensorManager = null
        val reader = audioThread
        audioRecord?.let { recorder ->
            try { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() } catch (_: Exception) { }
        }
        if (reader != null && reader !== Thread.currentThread()) {
            reader.interrupt()
            runCatching { reader.join(1_000L) }
        }
        audioRecord?.let { recorder ->
            recorder.release()
        }
        audioRecord = null
        audioThread = null
        val startedAt = sessionStartedAt
        val finishedAt = System.currentTimeMillis()
        val clips = File(filesDir, "sound-events").listFiles()
            ?.filter { it.isFile && it.name.startsWith("sound-$sessionId-") }
            ?.map { it.name }
            .orEmpty()
        if (startedAt > 0L) {
            SessionStore.append(
                this,
                SleepSession(
                    id = sessionId,
                    startedAt = startedAt,
                    endedAt = finishedAt,
                    motionCount = motionCount,
                    soundEventCount = soundEventCount,
                    microphoneEnabled = state.getBoolean(MonitorStore.MICROPHONE_ENABLED, true),
                    error = error ?: "",
                    clips = clips,
                    stages = stagePoints.toList(),
                ),
            )
        }
        sessionStartedAt = 0L
        state.edit()
            .putBoolean(MonitorStore.RUNNING, false)
            .putInt(MonitorStore.MOTION_COUNT, motionCount)
            .putInt(MonitorStore.SOUND_EVENT_COUNT, soundEventCount)
            .putInt(MonitorStore.CLIP_COUNT, clipCount)
            .putString(MonitorStore.SESSION_ID, "")
            .putLong(MonitorStore.HEARTBEAT, System.currentTimeMillis())
            .putString(MonitorStore.ERROR, error ?: "")
            .apply()
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        if (running) finishMonitoring("监测服务意外结束，记录可能不完整。")
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.sleepcycle.app.action.START_MONITORING"
        const val ACTION_STOP = "com.sleepcycle.app.action.STOP_MONITORING"
        const val ACTION_SET_CLIP_SAVING = "com.sleepcycle.app.action.SET_CLIP_SAVING"
        const val EXTRA_MICROPHONE = "microphone_enabled"
        const val EXTRA_SAVE_CLIPS = "save_clips"
        private const val TAG = "SleepMonitoring"
        private const val CHANNEL_ID = "sleep_monitoring"
        private const val NOTIFICATION_ID = 1001
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 1_024
        private const val INITIAL_NOISE_FLOOR_RMS = 0.004f
        private const val MIN_SOUND_THRESHOLD = 0.012f
        private const val NOISE_FLOOR_MULTIPLIER = 3.5f
        private const val NOISE_FLOOR_ADAPT_RATE = 0.01f
        private const val EVENT_THRESHOLD_FRAMES = 1
        private const val PRE_ROLL_FRAMES = 30
        private const val CLIP_POST_ROLL_MS = 2_000L
        private const val EVENT_COOLDOWN_MS = 10_000L
        private const val CLIP_COOLDOWN_MS = 15_000L
        private const val STATE_UPDATE_INTERVAL_MS = 1_000L
        private const val HEARTBEAT_INTERVAL_MS = 10_000L
        private const val MOTION_THRESHOLD = 1.2f
        private const val MOTION_COOLDOWN_MS = 1_000L
        private const val STAGE_EPOCH_MS = 60_000L
        private const val MAX_EPOCH_AUDIO_SAMPLES = 1_100
        private const val MAX_AUDIO_ENVELOPE_SAMPLES = 1_600
        private const val MAX_STAGE_POINTS = 1_000
    }
}
