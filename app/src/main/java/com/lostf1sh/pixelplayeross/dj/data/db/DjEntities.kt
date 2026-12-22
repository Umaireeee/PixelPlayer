package com.lostf1sh.pixelplayeross.dj.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.lostf1sh.pixelplayeross.dj.domain.CamelotKey
import com.lostf1sh.pixelplayeross.dj.domain.DJ_ANALYSIS_VERSION
import com.lostf1sh.pixelplayeross.dj.domain.TrackAudioProfile

@Entity(tableName = "track_analysis")
data class TrackAnalysisEntity(
    @PrimaryKey val songId: String,
    val fileHash: String,
    val bpm: Float,
    val camelotKey: String?,
    val energy: Float,
    val lufs: Float,
    val durationMs: Long,
    val introEndMs: Long,
    val outroStartMs: Long,
    val peakDropMs: Long,
    val waveformPeaksCsv: String,
    val analyzedAtMs: Long,
    val isUserOverridden: Boolean = false,
    @ColumnInfo(defaultValue = "-1.0")
    val brightness: Float = MISSING_TEXTURE_VALUE,
    @ColumnInfo(defaultValue = "-1.0")
    val punch: Float = MISSING_TEXTURE_VALUE,
    @ColumnInfo(defaultValue = "1")
    val analysisVersion: Int = LEGACY_ANALYSIS_VERSION
) {
    /** True when this row predates the vibe feature pass or lacks brightness/punch values. */
    val needsVibeReanalysis: Boolean
        get() = analysisVersion < DJ_ANALYSIS_VERSION ||
            !brightness.isFinite() || brightness < 0f ||
            !punch.isFinite() || punch < 0f

    fun toDomain(): TrackAudioProfile = TrackAudioProfile(
        songId = songId,
        bpm = if (bpm.isFinite()) bpm else 0f,
        camelotKey = CamelotKey.parse(camelotKey),
        energy = if (energy.isFinite()) energy.coerceIn(0f, 1f) else 0f,
        lufs = if (lufs.isFinite()) lufs else -14f,
        durationMs = durationMs.coerceAtLeast(0L),
        introEndMs = introEndMs.coerceAtLeast(0L),
        outroStartMs = outroStartMs.coerceAtLeast(0L),
        peakDropMs = peakDropMs.coerceAtLeast(0L),
        waveformPeaks = parseWaveformPeaks(waveformPeaksCsv),
        brightness = normalizeTexture(brightness),
        punch = normalizeTexture(punch),
        analysisVersion = analysisVersion
    )

    companion object {
        const val MISSING_TEXTURE_VALUE = -1f
        const val LEGACY_ANALYSIS_VERSION = 1
        const val CURRENT_ANALYSIS_VERSION = DJ_ANALYSIS_VERSION

        private fun normalizeTexture(value: Float): Float =
            if (value.isFinite() && value >= 0f) value.coerceIn(0f, 1f) else 0f
        private fun parseWaveformPeaks(csv: String): List<Float> {
            if (csv.isBlank()) return emptyList()
            return csv.split(',')
                .mapNotNull { token ->
                    val parsed = token.trim().toFloatOrNull()
                    if (parsed != null && parsed.isFinite()) parsed.coerceIn(0f, 1f) else null
                }
        }
    }
}

@Entity(tableName = "custom_transitions", primaryKeys = ["fromSongId", "toSongId"])
data class CustomTransitionEntity(
    val fromSongId: String,
    val toSongId: String,
    val preset: String,
    val overlapBars: Int,
    val fromOutroOffsetMs: Long,
    val toIntroOffsetMs: Long,
    val beatMatchEnabled: Boolean,
    val bassSwapEnabled: Boolean,
    val updatedAtMs: Long
)

@Entity(tableName = "discovery_feedback")
data class DiscoveryFeedbackEntity(
    @PrimaryKey val trackKey: String,
    val title: String,
    val artist: String,
    val bucket: String,
    val action: String,
    val previewUrl: String?,
    val artworkUrl: String?,
    val reason: String,
    val createdAtMs: Long
) {
    companion object {
        const val ACTION_KEEP = "KEEP"
        const val ACTION_PASS = "PASS"
    }
}

@Entity(tableName = "device_mix_profiles")
data class DeviceMixProfileEntity(
    @PrimaryKey val deviceKey: String,
    val deviceName: String,
    val mixEnabled: Boolean,
    val defaultPreset: String,
    val bassSwapEnabled: Boolean,
    val beatMatchEnabled: Boolean,
    val targetLufs: Float
)
