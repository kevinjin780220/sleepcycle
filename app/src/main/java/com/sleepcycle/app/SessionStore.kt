package com.sleepcycle.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class SleepSession(
    val id: String,
    val startedAt: Long,
    val endedAt: Long,
    val motionCount: Int,
    val soundEventCount: Int,
    val microphoneEnabled: Boolean,
    val error: String,
    val clips: List<String>,
    val stages: List<StagePoint>,
) {
    val durationMs: Long get() = (endedAt - startedAt).coerceAtLeast(0L)
}

internal object SessionStore {
    private const val PREFS = "sleep_sessions"
    private const val RECORDS = "records"

    fun read(context: Context): List<SleepSession> {
        val source = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(RECORDS, "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(source)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val clipsJson = item.optJSONArray("clips") ?: JSONArray()
                val stagesJson = item.optJSONArray("stages") ?: JSONArray()
                SleepSession(
                    id = item.optString("id"),
                    startedAt = item.optLong("startedAt"),
                    endedAt = item.optLong("endedAt"),
                    motionCount = item.optInt("motionCount"),
                    soundEventCount = item.optInt("soundEventCount"),
                    microphoneEnabled = item.optBoolean("microphoneEnabled"),
                    error = item.optString("error"),
                    clips = (0 until clipsJson.length()).map { clipsJson.optString(it) },
                    stages = (0 until stagesJson.length()).mapNotNull { stageIndex ->
                        val point = stagesJson.optJSONObject(stageIndex) ?: return@mapNotNull null
                        val stage = runCatching { SleepStage.valueOf(point.optString("stage")) }.getOrNull() ?: SleepStage.UNKNOWN
                        StagePoint(point.optLong("timestamp"), stage, point.optDouble("confidence").toFloat())
                    },
                )
            }.sortedByDescending { it.startedAt }
        }.getOrDefault(emptyList())
    }

    fun append(context: Context, session: SleepSession) {
        val all = (listOf(session) + read(context)).distinctBy { it.id }.take(90)
        val array = JSONArray()
        all.forEach { record ->
            val clips = JSONArray().apply { record.clips.forEach(::put) }
            val stages = stagesJson(record.stages)
            array.put(JSONObject()
                .put("id", record.id)
                .put("startedAt", record.startedAt)
                .put("endedAt", record.endedAt)
                .put("motionCount", record.motionCount)
                .put("soundEventCount", record.soundEventCount)
                .put("microphoneEnabled", record.microphoneEnabled)
                .put("error", record.error)
                .put("clips", clips)
                .put("stages", stages))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(RECORDS, array.toString()).apply()
    }

    fun delete(context: Context, session: SleepSession) {
        session.clips.forEach { name -> File(File(context.filesDir, "sound-events"), name).delete() }
        val remaining = read(context).filterNot { it.id == session.id }
        write(context, remaining)
    }

    fun deleteAll(context: Context) {
        File(context.filesDir, "sound-events").deleteRecursively()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun write(context: Context, records: List<SleepSession>) {
        val array = JSONArray()
        records.forEach { record ->
            array.put(JSONObject()
                .put("id", record.id)
                .put("startedAt", record.startedAt)
                .put("endedAt", record.endedAt)
                .put("motionCount", record.motionCount)
                .put("soundEventCount", record.soundEventCount)
                .put("microphoneEnabled", record.microphoneEnabled)
                .put("error", record.error)
                .put("clips", JSONArray().apply { record.clips.forEach(::put) })
                .put("stages", stagesJson(record.stages)))
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(RECORDS, array.toString()).apply()
    }

    private fun stagesJson(points: List<StagePoint>) = JSONArray().apply {
        points.forEach { point ->
            put(JSONObject()
                .put("timestamp", point.timestamp)
                .put("stage", point.stage.name)
                .put("confidence", point.confidence.toDouble()))
        }
    }
}
