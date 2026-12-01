package com.sleepcycle.app

import android.Manifest
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import java.io.File
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Night = Color(0xFF09121F)
private val Panel = Color(0xFF142235)
private val Mint = Color(0xFF9BE7D1)
private val Lavender = Color(0xFFB6AAFF)
private val Sky = Color(0xFF77C9E8)
private val Muted = Color(0xFF91A1B5)
private val MainText = Color(0xFFF3F6FA)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SleepApp() }
    }
}

private enum class Tab { Tonight, Trends, Settings }

@Composable
private fun SleepApp() {
    val context = LocalContext.current
    val settings = remember { context.getSharedPreferences("sleep_settings", Context.MODE_PRIVATE) }
    var tab by remember { mutableStateOf(Tab.Tonight) }
    var monitorState by remember { mutableStateOf(readMonitorState(context)) }
    var sessions by remember { mutableStateOf(SessionStore.read(context)) }
    var micEnabled by remember { mutableStateOf(settings.getBoolean(MonitorStore.MICROPHONE_ENABLED, true)) }
    var saveClips by remember { mutableStateOf(settings.getBoolean(MonitorStore.CLIP_SAVING_ENABLED, true)) }
    var alarmEnabled by remember { mutableStateOf(settings.getBoolean(AlarmScheduler.ALARM_ENABLED, false)) }
    var wakeHour by remember { mutableIntStateOf(settings.getInt(AlarmScheduler.WAKE_HOUR, 7)) }
    var wakeMinute by remember { mutableIntStateOf(settings.getInt(AlarmScheduler.WAKE_MINUTE, 0)) }
    var smartAlarm by remember { mutableStateOf(settings.getBoolean(AlarmScheduler.SMART_ENABLED, true)) }
    var smartWindow by remember { mutableIntStateOf(settings.getInt(AlarmScheduler.SMART_WINDOW, 30)) }
    var requestAlarmEnable by remember { mutableStateOf(false) }
    var operationMessage by remember { mutableStateOf("") }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val microphoneGranted = !micEnabled || context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!microphoneGranted) {
            operationMessage = "麦克风权限未授予。可在设置中关闭声音监测后使用动作监测。"
        } else {
            val notificationsGranted = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!notificationsGranted) operationMessage = "通知权限未开启；监测可以继续，但状态通知可能不会显示在通知栏。"
            else operationMessage = "正在启动夜间监测…"
            launchMonitorService(context, micEnabled, saveClips)
        }
    }

    val alarmPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && requestAlarmEnable) {
            alarmEnabled = true
            settings.edit().putBoolean(AlarmScheduler.ALARM_ENABLED, true).apply()
            AlarmScheduler.schedule(context)
            operationMessage = "起床闹铃已开启。"
        } else if (requestAlarmEnable) {
            operationMessage = "需要允许通知，起床闹铃才能提醒你。"
        }
        requestAlarmEnable = false
    }

    fun changeAlarmEnabled(enabled: Boolean) {
        if (enabled && Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestAlarmEnable = true
            alarmPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        alarmEnabled = enabled
        settings.edit().putBoolean(AlarmScheduler.ALARM_ENABLED, enabled).apply()
        AlarmScheduler.schedule(context)
    }

    fun changeWakeTime(hour: Int, minute: Int) {
        wakeHour = hour
        wakeMinute = minute
        settings.edit().putInt(AlarmScheduler.WAKE_HOUR, hour).putInt(AlarmScheduler.WAKE_MINUTE, minute).apply()
        if (alarmEnabled) AlarmScheduler.schedule(context)
    }

    fun beginMonitoring() {
        val permissions = buildList {
            if (micEnabled && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (permissions.isEmpty()) {
            launchMonitorService(context, micEnabled, saveClips)
            operationMessage = "正在启动夜间监测…"
        } else {
            permissionLauncher.launch(permissions.toTypedArray())
        }
    }

    fun stopMonitoring() {
        context.startService(Intent(context, SleepMonitoringService::class.java).setAction(SleepMonitoringService.ACTION_STOP))
        operationMessage = "正在结束监测…"
    }

    fun toggleMicrophone(enabled: Boolean) {
        micEnabled = enabled
        settings.edit().putBoolean(MonitorStore.MICROPHONE_ENABLED, enabled).apply()
    }

    fun toggleClipSaving(enabled: Boolean) {
        saveClips = enabled
        settings.edit().putBoolean(MonitorStore.CLIP_SAVING_ENABLED, enabled).apply()
        if (monitorState.running) {
            context.startService(
                Intent(context, SleepMonitoringService::class.java)
                    .setAction(SleepMonitoringService.ACTION_SET_CLIP_SAVING)
                    .putExtra(SleepMonitoringService.EXTRA_SAVE_CLIPS, enabled),
            )
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val prefs = MonitorStore.prefs(context)
            val running = prefs.getBoolean(MonitorStore.RUNNING, false)
            val heartbeat = prefs.getLong(MonitorStore.HEARTBEAT, 0L)
            if (running && heartbeat > 0L && System.currentTimeMillis() - heartbeat > SERVICE_STALE_AFTER_MS) {
                prefs.edit().putBoolean(MonitorStore.RUNNING, false).putString(MonitorStore.ERROR, "监测服务没有响应，记录可能不完整。请重新开始。\n").apply()
            }
            val latest = readMonitorState(context)
            monitorState = latest
            sessions = SessionStore.read(context)
            if (latest.running && operationMessage == "正在启动夜间监测…") operationMessage = ""
            if (!latest.running && operationMessage == "正在结束监测…") operationMessage = ""
            delay(1_000L)
        }
    }

    MaterialTheme {
        Surface(Modifier.fillMaxSize(), color = Night) {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (tab) {
                        Tab.Tonight -> TonightScreen(
                            state = monitorState,
                            sessions = sessions,
                            operationMessage = operationMessage,
                            onStartMonitoring = ::beginMonitoring,
                            onStopMonitoring = ::stopMonitoring,
                        )
                        Tab.Trends -> TrendsScreen(
                            sessions = sessions,
                            onDelete = { session ->
                                SessionStore.delete(context, session)
                                sessions = SessionStore.read(context)
                            },
                        )
                        Tab.Settings -> SettingsScreen(
                            mic = micEnabled,
                            onMic = ::toggleMicrophone,
                            monitoring = monitorState.running,
                            saveClips = saveClips,
                            onSaveClips = ::toggleClipSaving,
                            alarmEnabled = alarmEnabled,
                            onAlarmEnabled = ::changeAlarmEnabled,
                            wakeHour = wakeHour,
                            wakeMinute = wakeMinute,
                            onWakeTime = ::changeWakeTime,
                            smart = smartAlarm,
                            onSmart = {
                                smartAlarm = it
                                settings.edit().putBoolean(AlarmScheduler.SMART_ENABLED, it).apply()
                            },
                            smartWindow = smartWindow,
                            onSmartWindow = {
                                smartWindow = it
                                settings.edit().putInt(AlarmScheduler.SMART_WINDOW, it).apply()
                            },
                            onDeleteAll = {
                                SessionStore.deleteAll(context)
                                sessions = emptyList()
                            },
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().background(Color(0xFF0D1927)).windowInsetsPadding(WindowInsets.navigationBars).padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    NavItem("☾", "今晚", tab == Tab.Tonight) { tab = Tab.Tonight }
                    NavItem("◷", "趋势", tab == Tab.Trends) { tab = Tab.Trends }
                    NavItem("⚙", "设置", tab == Tab.Settings) { tab = Tab.Settings }
                }
            }
        }
    }
}

private const val SERVICE_STALE_AFTER_MS = 30_000L

private data class MonitorUiState(
    val running: Boolean,
    val microphoneEnabled: Boolean,
    val motionCount: Int,
    val soundEventCount: Int,
    val clipCount: Int,
    val lastRms: Float,
    val note: String,
    val error: String,
)

private fun readMonitorState(context: Context): MonitorUiState {
    val prefs = MonitorStore.prefs(context)
    return MonitorUiState(
        running = prefs.getBoolean(MonitorStore.RUNNING, false),
        microphoneEnabled = prefs.getBoolean(MonitorStore.MICROPHONE_ENABLED, true),
        motionCount = prefs.getInt(MonitorStore.MOTION_COUNT, 0),
        soundEventCount = prefs.getInt(MonitorStore.SOUND_EVENT_COUNT, 0),
        clipCount = prefs.getInt(MonitorStore.CLIP_COUNT, 0),
        lastRms = prefs.getFloat(MonitorStore.LAST_RMS, 0f),
        note = prefs.getString(MonitorStore.NOTE, "") ?: "",
        error = prefs.getString(MonitorStore.ERROR, "") ?: "",
    )
}

private fun launchMonitorService(context: Context, microphoneEnabled: Boolean, saveClips: Boolean) {
    val intent = Intent(context, SleepMonitoringService::class.java)
        .setAction(SleepMonitoringService.ACTION_START)
        .putExtra(SleepMonitoringService.EXTRA_MICROPHONE, microphoneEnabled)
        .putExtra(SleepMonitoringService.EXTRA_SAVE_CLIPS, saveClips)
    context.startForegroundService(intent)
}

@Composable
private fun TonightScreen(
    state: MonitorUiState,
    sessions: List<SleepSession>,
    operationMessage: String,
    onStartMonitoring: () -> Unit,
    onStopMonitoring: () -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(22.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item {
            Text("晚安，今晚也照顾好自己", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(5.dp))
            Text("睡眠记录", color = MainText, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
        }
        item { MonitorCard(state, operationMessage, onStartMonitoring, onStopMonitoring) }
        item { LatestReportCard(sessions.firstOrNull(), state.running) }
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Panel).padding(20.dp)) {
                Text("关于阶段估算", color = MainText, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(8.dp))
                Text("本版使用手机麦克风音量节律和手机活动做启发式估算，不是经过睡眠实验室数据训练的模型。REM 尤其难以由手机信号判断；信号不足时会标为未知。请先观察多晚趋势，不用于医疗判断。", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
        item { Text("睡眠阶段和质量是手机信号的估算，仅供个人趋势参考。", color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun LatestReportCard(session: SleepSession?, running: Boolean) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Panel).padding(20.dp)) {
        Text("最近一晚", color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        if (session == null) {
            Text(if (running) "监测正在进行，结束后会生成记录。" else "还没有监测记录。完成并停止一晚监测后，报告会显示在这里。", color = MainText, fontSize = 14.sp, lineHeight = 21.sp)
        } else {
            Text(formatMoment(session.startedAt), color = MainText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text("监测时长 ${formatDuration(session.durationMs)}", color = Mint, fontSize = 16.sp)
            Spacer(Modifier.height(8.dp))
            Text("手机活动 ${session.motionCount} 次 · 声音事件 ${session.soundEventCount} 个 · 片段 ${session.clips.size} 个", color = Muted, fontSize = 12.sp)
            Text(if (session.microphoneEnabled) "声音与动作信号" else "仅动作信号", color = Muted, fontSize = 11.sp)
            if (session.stages.isNotEmpty()) StageTimeline(session.stages)
            if (session.error.isNotBlank()) Text("记录异常：${session.error}", color = Color(0xFFFFAA9C), fontSize = 11.sp)
        }
    }
}

private fun formatMoment(timestamp: Long): String = SimpleDateFormat("MM月dd日 HH:mm", Locale.getDefault()).format(Date(timestamp))

private fun formatDuration(durationMs: Long): String {
    val minutes = durationMs / 60_000L
    return if (minutes < 60) "$minutes 分钟" else "${minutes / 60}小时${minutes % 60}分"
}

@Composable
private fun MonitorCard(state: MonitorUiState, operationMessage: String, onStart: () -> Unit, onStop: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(
            Brush.linearGradient(listOf(Color(0xFF1B3448), Color(0xFF17263A), Color(0xFF222344)))
        ).padding(22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(if (state.running) "今晚监测已开启" else "准备好进入宁静夜晚了吗？", color = MainText, fontSize = 18.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(7.dp))
        Text(
            if (state.running) "锁屏后保持运行 · ${if (state.microphoneEnabled) "声音与动作" else "仅动作"}监测"
            else "默认融合声音与动作 · 数据仅在本机分析",
            color = Muted,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier.size(136.dp).clip(CircleShape).background(Color(0x3375CBB0)).clickable(onClick = if (state.running) onStop else onStart),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(110.dp).clip(CircleShape).background(Color(0x556FBBA9)), contentAlignment = Alignment.Center) {
                Box(Modifier.size(88.dp).clip(CircleShape).background(if (state.running) Color(0xFFFFC98B) else Mint), contentAlignment = Alignment.Center) {
                    Text(if (state.running) "结束\n监测" else "开始\n监测", color = Color(0xFF0A2020), fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            if (state.running) "检测到 ${state.motionCount} 次手机活动 · ${state.soundEventCount} 个声音事件 · ${state.clipCount} 个本地片段"
            else "手机放在床边稳定处。动作记录反映手机运动，不一定代表身体动作。",
            color = Muted,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
        )
        if (state.running && state.microphoneEnabled) {
            Spacer(Modifier.height(6.dp))
            Text(
                "麦克风输入音量：${(state.lastRms * 100).toInt().coerceIn(0, 100)}%（拍手或说话时观察数值变化）",
                color = Sky,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
            )
        }
        if (operationMessage.isNotBlank()) {
            Spacer(Modifier.height(9.dp))
            Text(operationMessage, color = Sky, fontSize = 11.sp, textAlign = TextAlign.Center)
        }
        if (state.note.isNotBlank()) {
            Spacer(Modifier.height(7.dp))
            Text(state.note, color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
        }
        if (state.error.isNotBlank()) {
            Spacer(Modifier.height(7.dp))
            Text(state.error, color = Color(0xFFFFAA9C), fontSize = 11.sp, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            if (state.microphoneEnabled) "麦克风持续分析声音；仅保存超过阈值的短片段。可在设置中关闭。"
            else "已关闭麦克风，只记录手机动作信号。",
            color = Muted,
            fontSize = 10.sp,
            lineHeight = 15.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun StageBars(modifier: Modifier = Modifier) {
    val values = listOf(.42f, .7f, .55f, .32f, .64f, .8f, .48f, .28f, .62f, .74f, .42f, .31f, .68f, .54f, .25f, .46f, .72f, .39f, .58f, .77f)
    Canvas(modifier) {
        val gap = 4.dp.toPx()
        val width = (size.width - gap * (values.size - 1)) / values.size
        values.forEachIndexed { i, level ->
            val h = size.height * level
            val color = when { level < .34f -> Color(0xFFFFC98B); level > .68f -> Lavender; else -> Sky }
            drawRoundRect(color.copy(alpha = .86f), Offset(i * (width + gap), (size.height - h) / 2), Size(width, h), CornerRadius(width, width))
        }
    }
}

@Composable
private fun WeekBars() {
    val heights = listOf(.53f, .7f, .61f, .83f, .68f, .92f, .75f)
    val days = listOf("一", "二", "三", "四", "五", "六", "日")
    Row(Modifier.fillMaxWidth().height(86.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
        heights.forEachIndexed { i, h ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                Box(Modifier.width(22.dp).height((54 * h).dp).clip(RoundedCornerShape(8.dp)).background(if (i == 5) Mint else Color(0xFF26374D)))
                Spacer(Modifier.height(7.dp))
                Text(days[i], color = Muted, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun TrendsScreen(sessions: List<SleepSession>, onDelete: (SleepSession) -> Unit) {
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<SleepSession?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Text("睡眠趋势", color = MainText, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
            Text("只汇总实际保存的监测记录", color = Muted, fontSize = 13.sp)
        }
        if (sessions.isNotEmpty()) {
            val recent = sessions.take(7)
            val average = recent.map { it.durationMs }.average().toLong()
            item {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Panel).padding(20.dp)) {
                    Text("最近 ${recent.size} 次平均监测时长", color = Muted, fontSize = 13.sp)
                    Text(formatDuration(average), color = MainText, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(14.dp))
                    SessionBars(recent)
                    Text("监测时长不等于实际睡眠时长。", color = Muted, fontSize = 11.sp)
                }
            }
        } else {
            item {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Panel).padding(18.dp)) {
                    Text("暂无历史记录", color = MainText, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    Text("完成并停止监测后，逐夜记录会显示在这里。", color = Muted, fontSize = 12.sp)
                }
            }
        }
        item { Text("每晚记录", color = MainText, fontSize = 17.sp, fontWeight = FontWeight.Medium) }
        items(sessions, key = { it.id }) { session ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Panel).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(formatMoment(session.startedAt), color = MainText, fontSize = 14.sp)
                        Text("监测 ${formatDuration(session.durationMs)} · ${if (session.microphoneEnabled) "声音与动作" else "仅动作"}", color = Muted, fontSize = 12.sp)
                    }
                    Text("删除", Modifier.clickable { pendingDelete = session }.padding(8.dp), color = Color(0xFFFFAA9C), fontSize = 12.sp)
                }
                Text("手机活动 ${session.motionCount} 次 · 声音事件 ${session.soundEventCount} 个", color = Muted, fontSize = 12.sp)
                if (session.stages.isNotEmpty()) StageTimeline(session.stages)
                if (session.error.isNotBlank()) Text("记录异常：${session.error}", color = Color(0xFFFFAA9C), fontSize = 11.sp)
                val clips = session.clips.mapNotNull { name -> File(context.filesDir, "sound-events/$name").takeIf { it.isFile } }
                if (clips.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text("识别到的声音片段 · 仅保存在本机", color = Muted, fontSize = 12.sp)
                    clips.forEachIndexed { index, file -> ClipPlaybackRow(index + 1, file) }
                } else if (session.soundEventCount > 0) {
                    Text("检测到声音事件，但没有可回听的片段（可能关闭了片段保存）。", color = Muted, fontSize = 11.sp)
                }
            }
        }
    }
    pendingDelete?.let { session ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除这晚记录？") },
            text = { Text("相关的声音片段也会从手机删除。此操作无法撤销。") },
            confirmButton = { TextButton(onClick = { onDelete(session); pendingDelete = null }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun StageTimeline(points: List<StagePoint>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("睡眠阶段估算 · 每分钟一个判断", color = Muted, fontSize = 11.sp)
        Canvas(Modifier.fillMaxWidth().height(28.dp)) {
            if (points.isEmpty()) return@Canvas
            val segment = size.width / points.size
            points.forEachIndexed { index, point ->
                val width = (segment + 1f).coerceAtLeast(1f)
                val left = index * segment
                val alpha = (0.35f + point.confidence).coerceIn(0.35f, 0.9f)
                drawRoundRect(
                    stageColor(point.stage).copy(alpha = alpha),
                    Offset(left, 1f),
                    Size(width, size.height - 2f),
                    CornerRadius(3.dp.toPx(), 3.dp.toPx()),
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(SleepStage.AWAKE, SleepStage.LIGHT, SleepStage.DEEP, SleepStage.REM, SleepStage.UNKNOWN).forEach { stage ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(stageColor(stage)))
                    Text(stageLabel(stage), color = Muted, fontSize = 9.sp)
                }
            }
        }
    }
}

private fun stageLabel(stage: SleepStage): String = when (stage) {
    SleepStage.AWAKE -> "清醒迹象"
    SleepStage.LIGHT -> "浅睡估算"
    SleepStage.DEEP -> "深睡估算"
    SleepStage.REM -> "可能 REM"
    SleepStage.UNKNOWN -> "未知"
}

private fun stageColor(stage: SleepStage): Color = when (stage) {
    SleepStage.AWAKE -> Color(0xFFFFA899)
    SleepStage.LIGHT -> Sky
    SleepStage.DEEP -> Lavender
    SleepStage.REM -> Mint
    SleepStage.UNKNOWN -> Color(0xFF617186)
}

@Composable
private fun SessionBars(sessions: List<SleepSession>) {
    val max = sessions.maxOfOrNull { it.durationMs }?.coerceAtLeast(1L) ?: 1L
    Row(Modifier.fillMaxWidth().height(82.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
        sessions.asReversed().forEach { session ->
            val height = (session.durationMs.toFloat() / max).coerceIn(0.08f, 1f)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                Box(Modifier.width(22.dp).height((56 * height).dp).clip(RoundedCornerShape(8.dp)).background(Mint.copy(alpha = .8f)))
                Spacer(Modifier.height(6.dp))
                Text(SimpleDateFormat("MM/dd", Locale.getDefault()).format(Date(session.startedAt)), color = Muted, fontSize = 9.sp)
            }
        }
    }
}

@Composable
private fun ClipPlaybackRow(index: Int, file: File) {
    var playing by remember(file.absolutePath) { mutableStateOf(false) }
    var player by remember(file.absolutePath) { mutableStateOf<MediaPlayer?>(null) }
    DisposableEffect(file.absolutePath) {
        onDispose { player?.release(); player = null }
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF1C2C40)).clickable {
        if (playing) {
            player?.pause()
            playing = false
        } else {
            runCatching {
                player?.release()
                player = MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    setOnPreparedListener { it.start(); playing = true }
                    setOnCompletionListener { playing = false; it.seekTo(0) }
                    prepareAsync()
                }
            }.onFailure { playing = false }
        }
    }.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("片段 $index", color = MainText, fontSize = 12.sp)
        Text(if (playing) "暂停" else "▶ 回听", color = Mint, fontSize = 12.sp)
    }
}

@Composable
private fun SettingsScreen(
    mic: Boolean,
    onMic: (Boolean) -> Unit,
    monitoring: Boolean,
    saveClips: Boolean,
    onSaveClips: (Boolean) -> Unit,
    alarmEnabled: Boolean,
    onAlarmEnabled: (Boolean) -> Unit,
    wakeHour: Int,
    wakeMinute: Int,
    onWakeTime: (Int, Int) -> Unit,
    smart: Boolean,
    onSmart: (Boolean) -> Unit,
    smartWindow: Int,
    onSmartWindow: (Int) -> Unit,
    onDeleteAll: () -> Unit,
) {
    val context = LocalContext.current
    var confirmDeleteAll by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Text("设置", color = MainText, fontSize = 27.sp, fontWeight = FontWeight.SemiBold)
            Text("按照你的习惯调整睡眠记录", color = Muted, fontSize = 13.sp)
        }
        item {
            SettingsGroup("监测与提醒") {
                SwitchRow("声音监测", if (monitoring) "监测进行中，结束后可调整" else "用于分析夜间声音事件", mic, onMic, enabled = !monitoring)
                SwitchRow("保存声音片段", "仅保存识别到的短片段，供回听", saveClips, onSaveClips)
                SwitchRow("开启起床闹铃", "每天在设定时间提醒；需要允许通知", alarmEnabled, onAlarmEnabled)
                Row(Modifier.fillMaxWidth().clickable {
                    TimePickerDialog(context, { _, hour, minute -> onWakeTime(hour, minute) }, wakeHour, wakeMinute, true).show()
                }.padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("固定起床时间", color = MainText, fontSize = 13.sp)
                    Text(String.format(Locale.getDefault(), "%02d:%02d", wakeHour, wakeMinute), color = Mint, fontSize = 13.sp)
                }
                SwitchRow("智能唤醒", "窗口内估算为浅睡或清醒迹象时尝试提前提醒；无法判断则固定时间兜底", smart, onSmart, enabled = alarmEnabled)
                Row(Modifier.fillMaxWidth().clickable { onSmartWindow(if (smartWindow >= 45) 15 else smartWindow + 15) }.padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("智能唤醒窗口", color = if (alarmEnabled && smart) MainText else Muted, fontSize = 13.sp)
                    Text("${smartWindow} 分钟（点击切换）", color = Muted, fontSize = 12.sp)
                }
            }
        }
        item {
            SettingsGroup("隐私与数据") {
                TextRow("声音片段位置", "应用本地存储")
                TextRow("睡眠数据", "仅保存在本机")
                Row(Modifier.fillMaxWidth().clickable { confirmDeleteAll = true }.padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("删除所有记录", color = Color(0xFFFFAA9C), fontSize = 13.sp)
                    Text("›", color = Muted, fontSize = 16.sp)
                }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Panel).padding(18.dp)) {
                Text("关于睡眠估算", color = MainText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(7.dp))
                Text("阶段和睡眠质量是手机信号的算法估算，仅供个人趋势参考，不用于医疗诊断。", color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
    }
    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text("删除所有本地记录？") },
            text = { Text("所有睡眠记录和已保存的声音片段都会删除，且无法恢复。") },
            confirmButton = { TextButton(onClick = { onDeleteAll(); confirmDeleteAll = false }) { Text("全部删除") } },
            dismissButton = { TextButton(onClick = { confirmDeleteAll = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Panel).padding(horizontal = 18.dp, vertical = 16.dp)) {
        Text(title, color = MainText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(8.dp)); content()
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) { Text(title, color = MainText, fontSize = 13.sp); Text(subtitle, color = Muted, fontSize = 11.sp) }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun TextRow(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, color = MainText, fontSize = 13.sp); Text(value, color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun NavItem(symbol: String, label: String, selected: Boolean, onClick: () -> Unit) {
    Column(Modifier.width(80.dp).clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(symbol, color = if (selected) Mint else Muted, fontSize = 20.sp)
        Text(label, color = if (selected) Mint else Muted, fontSize = 10.sp)
    }
}
