package com.lostf1sh.pixelplayeross.dj.domain

data class PlaybackContext(
    val isAlbumOrder: Boolean,
    val folderPath: String?,
    val genre: String?,
    val durationMs: Long
)

object MixGuardrails {

    private const val MAX_MIX_DURATION_MS = 900_000L

    private val bypassKeywords = listOf(
        "podcast",
        "audiobook",
        "audio book",
        "speech",
        "spoken"
    )

    fun shouldBypassMix(ctx: PlaybackContext): Boolean {
        if (ctx.isAlbumOrder) return true
        if (ctx.durationMs > MAX_MIX_DURATION_MS) return true
        return matchesBypassKeyword(ctx.folderPath) || matchesBypassKeyword(ctx.genre)
    }

    private fun matchesBypassKeyword(value: String?): Boolean {
        if (value.isNullOrBlank()) return false
        return bypassKeywords.any { keyword -> value.contains(keyword, ignoreCase = true) }
    }
}
