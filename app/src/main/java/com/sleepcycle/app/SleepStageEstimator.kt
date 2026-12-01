package com.sleepcycle.app

import kotlin.math.sqrt

internal enum class SleepStage { AWAKE, LIGHT, DEEP, REM, UNKNOWN }

internal data class StagePoint(
    val timestamp: Long,
    val stage: SleepStage,
    val confidence: Float,
)

/**
 * A deliberately conservative prototype. It estimates stage-like patterns from
 * phone-mic amplitude envelopes and device motion; it is not a clinical scorer.
 */
internal object SleepStageEstimator {
    fun estimate(
        timestamp: Long,
        sessionStartedAt: Long,
        audioEnvelope: List<Float>,
        motionEvents: Int,
        soundEvents: Int,
        microphoneEnabled: Boolean,
        previous: List<StagePoint>,
    ): StagePoint {
        if (motionEvents >= 4 || soundEvents >= 3) {
            return smooth(StagePoint(timestamp, SleepStage.AWAKE, 0.42f), previous)
        }
        if (!microphoneEnabled || audioEnvelope.size < MIN_AUDIO_SAMPLES) {
            return smooth(StagePoint(timestamp, SleepStage.UNKNOWN, 0.15f), previous)
        }

        val breathing = estimateBreathing(audioEnvelope)
        if (breathing == null) return smooth(StagePoint(timestamp, SleepStage.UNKNOWN, 0.12f), previous)

        val elapsedMinutes = ((timestamp - sessionStartedAt).coerceAtLeast(0L) / 60_000L).toInt()
        val cycleMinute = elapsedMinutes % NOMINAL_CYCLE_MINUTES
        val stage = when {
            motionEvents >= 2 -> SleepStage.LIGHT
            breathing.ratePerMinute <= 15.0 && breathing.regularity >= 0.48f && cycleMinute in 10..55 -> SleepStage.DEEP
            breathing.regularity < 0.34f && elapsedMinutes >= 60 && cycleMinute >= 55 -> SleepStage.REM
            else -> SleepStage.LIGHT
        }
        val confidence = when (stage) {
            SleepStage.DEEP -> minOf(0.58f, 0.32f + breathing.regularity * 0.35f)
            SleepStage.REM -> minOf(0.36f, 0.2f + (0.34f - breathing.regularity).coerceAtLeast(0f))
            SleepStage.LIGHT -> minOf(0.45f, 0.22f + breathing.regularity * 0.2f)
            else -> 0.1f
        }
        return smooth(StagePoint(timestamp, stage, confidence), previous)
    }

    private data class BreathingEstimate(val ratePerMinute: Double, val regularity: Float)

    private fun estimateBreathing(envelope: List<Float>): BreathingEstimate? {
        val mean = envelope.average().toFloat()
        val centered = FloatArray(envelope.size) { envelope[it] - mean }
        val variance = centered.sumOf { it.toDouble() * it.toDouble() } / centered.size
        if (variance < MIN_ENVELOPE_VARIANCE) return null

        val samplesPerSecond = SAMPLE_RATE.toFloat() / FRAME_SAMPLES
        val minLag = (samplesPerSecond * MIN_BREATH_PERIOD_SECONDS).toInt().coerceAtLeast(1)
        val maxLag = (samplesPerSecond * MAX_BREATH_PERIOD_SECONDS).toInt().coerceAtMost(centered.size / 3)
        var bestCorrelation = 0f
        var bestLag = -1
        for (lag in minLag..maxLag) {
            var cross = 0.0
            var left = 0.0
            var right = 0.0
            for (index in 0 until centered.size - lag) {
                val a = centered[index].toDouble()
                val b = centered[index + lag].toDouble()
                cross += a * b
                left += a * a
                right += b * b
            }
            val denominator = sqrt(left * right)
            val correlation = if (denominator > 0.0) (cross / denominator).toFloat() else 0f
            if (correlation > bestCorrelation) {
                bestCorrelation = correlation
                bestLag = lag
            }
        }
        if (bestLag <= 0 || bestCorrelation < MIN_BREATH_CORRELATION) return null
        val periodSeconds = bestLag / samplesPerSecond
        return BreathingEstimate(60.0 / periodSeconds, bestCorrelation)
    }

    private fun smooth(candidate: StagePoint, previous: List<StagePoint>): StagePoint {
        val recent = previous.takeLast(SMOOTHING_EPOCHS).map { it.stage }
        if (candidate.stage == SleepStage.UNKNOWN || recent.size < 2) return candidate
        val repeated = recent.count { it == candidate.stage }
        if (repeated == 0 && candidate.confidence < 0.5f) {
            return candidate.copy(stage = SleepStage.UNKNOWN, confidence = minOf(candidate.confidence, 0.2f))
        }
        return candidate
    }

    private const val SAMPLE_RATE = 16_000f
    private const val FRAME_SAMPLES = 1_024f
    private const val MIN_AUDIO_SAMPLES = 500
    private const val MIN_ENVELOPE_VARIANCE = 0.0000002
    private const val MIN_BREATH_PERIOD_SECONDS = 2.5f
    private const val MAX_BREATH_PERIOD_SECONDS = 8f
    private const val MIN_BREATH_CORRELATION = 0.24f
    private const val NOMINAL_CYCLE_MINUTES = 90
    private const val SMOOTHING_EPOCHS = 3
}
