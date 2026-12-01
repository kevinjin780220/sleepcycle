package com.sleepcycle.app

import android.content.Context

internal object MonitorStore {
    private const val PREFS = "sleep_monitor_state"
    const val RUNNING = "running"
    const val STARTED_AT = "started_at"
    const val SESSION_ID = "session_id"
    const val MICROPHONE_ENABLED = "microphone_enabled"
    const val CLIP_SAVING_ENABLED = "clip_saving_enabled"
    const val MOTION_COUNT = "motion_count"
    const val SOUND_EVENT_COUNT = "sound_event_count"
    const val CLIP_COUNT = "clip_count"
    const val LAST_RMS = "last_rms"
    const val HEARTBEAT = "heartbeat"
    const val ERROR = "error"
    const val NOTE = "note"
    const val LATEST_STAGE = "latest_stage"
    const val LATEST_STAGE_CONFIDENCE = "latest_stage_confidence"
    const val LATEST_STAGE_TIME = "latest_stage_time"

    fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
