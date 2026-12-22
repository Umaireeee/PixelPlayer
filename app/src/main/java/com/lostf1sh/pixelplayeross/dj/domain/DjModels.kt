package com.lostf1sh.pixelplayeross.dj.domain

/** Bumped whenever the PCM analyzer gains new cached features that require a refresh. */
const val DJ_ANALYSIS_VERSION = 4

/** Bumped whenever the semantic enrichment prompt/schema changes and requires re-tagging. */
const val DJ_SEMANTIC_VERSION = 1

data class TrackSemanticProfile(
    val songId: String,
    val cleanTitle: String = "",
    val cleanArtist: String = "",
    val language: String = "",
    val genre: String = "",
    val subgenre: String = "",
    val moodTags: List<String> = emptyList(),
    val isMusicTrack: Boolean = true,
    val lateNightScore: Float = 0.5f,
    val focusScore: Float = 0.5f,
    val grooveScore: Float = 0.5f,
    val peakScore: Float = 0.5f,
    val semanticVersion: Int = DJ_SEMANTIC_VERSION
)

enum class CamelotMode { A, B }

data class CamelotKey(val number: Int, val mode: CamelotMode) {
    init {
        require(number in 1..12) { "Camelot key number must be in 1..12, was $number" }
    }

    val label: String
        get() = "$number${mode.name}"

    companion object {
        fun parse(raw: String?): CamelotKey? {
            val trimmed = raw?.trim()?.uppercase().orEmpty()
            if (trimmed.length < 2) return null

            val mode = when (trimmed.last()) {
                'A' -> CamelotMode.A
                'B' -> CamelotMode.B
                else -> return null
            }

            val numberPart = trimmed.dropLast(1)
            if (numberPart.isEmpty() || numberPart.any { !it.isDigit() }) return null

            val number = numberPart.toIntOrNull() ?: return null
            if (number !in 1..12) return null

            return CamelotKey(number, mode)
        }
    }
}

enum class FlowMode { SMOOTH, BUILD, WIND_DOWN, WAVE_ARC }

enum class TransitionPreset { AUTO, BLEND, RISE, FADE, SLAM }

data class TrackAudioProfile(
    val songId: String,
    val bpm: Float,
    val camelotKey: CamelotKey?,
    val energy: Float,
    val lufs: Float,
    val durationMs: Long,
    val introEndMs: Long,
    val outroStartMs: Long,
    val peakDropMs: Long,
    val waveformPeaks: List<Float> = emptyList(),
    val artist: String = "",
    val title: String = "",
    val filePath: String = "",
    val brightness: Float = 0f,
    val punch: Float = 0f,
    val analysisVersion: Int = DJ_ANALYSIS_VERSION,
    val audioStartMs: Long = 0L,
    val audioEndMs: Long = 0L,
    val introBeatPhaseMs: Long = -1L,
    val outroBeatPhaseMs: Long = -1L
)

data class SmartReorderConfig(
    val flowMode: FlowMode = FlowMode.SMOOTH,
    val maxBpmDelta: Float = 12f,
    val allowHalfDoubleTime: Boolean = true,
    val bpmWeight: Float = 0.55f,
    val keyWeight: Float = 0.35f,
    val energyWeight: Float = 0.10f
)
