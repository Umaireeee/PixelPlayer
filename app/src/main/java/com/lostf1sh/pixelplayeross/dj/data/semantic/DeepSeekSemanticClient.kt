package com.lostf1sh.pixelplayeross.dj.data.semantic

import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class SemanticTrackInput(
    val songId: String,
    val title: String,
    val artist: String,
    val filename: String,
    val durationSec: Int,
    val bpm: Int,
    val energy: Float
)

data class SemanticTrackOutput(
    val songId: String,
    val cleanTitle: String,
    val cleanArtist: String,
    val language: String,
    val genre: String,
    val subgenre: String,
    val moodTags: List<String>,
    val isMusicTrack: Boolean,
    val lateNightScore: Float,
    val focusScore: Float,
    val grooveScore: Float,
    val peakScore: Float
)

@Singleton
class DeepSeekSemanticClient @Inject constructor() {

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Serializable
    private data class PromptTrackItem(
        val id: String,
        val title: String,
        val artist: String,
        val file: String,
        val sec: Int,
        val bpm: Int,
        val energy: String
    )

    suspend fun enrichBatch(
        tracks: List<SemanticTrackInput>,
        config: DeepSeekConfig
    ): Result<List<SemanticTrackOutput>> = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext Result.success(emptyList())
        val apiKey = config.apiKey.trim()
        if (apiKey.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("DeepSeek API key is missing."))
        }

        val endpoint = resolveChatCompletionsUrl(config.baseUrl)
        val model = config.model.trim().ifEmpty { DeepSeekConfig.DEFAULT_MODEL }
        val payload = buildRequestPayload(tracks, model, endpoint)
        val mediaType = "application/json; charset=utf-8".toMediaType()

        var lastError: Throwable = IOException("DeepSeek request failed")
        for (attempt in 0..1) {
            try {
                val request = Request.Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer $apiKey")
                    .header("Content-Type", "application/json")
                    .post(payload.toRequestBody(mediaType))
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val code = response.code
                        val snippet = rawBody.take(240).replace('\n', ' ')
                        lastError = IOException("HTTP $code from $endpoint: $snippet")
                        if (attempt == 0 && (code == 429 || code in 500..599)) {
                            delay(1200L)
                            return@use
                        }
                        return@withContext Result.failure(lastError)
                    }

                    val parsed = parseChatCompletionResponse(rawBody)
                    if (parsed.isSuccess) {
                        return@withContext parsed
                    }
                    lastError = parsed.exceptionOrNull() ?: IOException("Invalid JSON response")
                    if (attempt == 0) {
                        delay(600L)
                    }
                }
            } catch (t: Throwable) {
                lastError = t
                if (attempt == 0) delay(600L)
            }
        }
        Result.failure(lastError)
    }

    internal fun buildRequestPayload(
        tracks: List<SemanticTrackInput>,
        model: String,
        endpoint: String
    ): String {
        val items = tracks.map { track ->
            PromptTrackItem(
                id = track.songId,
                title = track.title.take(120),
                artist = track.artist.take(80),
                file = track.filename.take(120),
                sec = track.durationSec.coerceAtLeast(0),
                bpm = track.bpm.coerceAtLeast(0),
                energy = String.format(Locale.US, "%.2f", track.energy.coerceIn(0f, 1f))
            )
        }
        val userPayload = buildJsonObject {
            put("tracks", json.parseToJsonElement(json.encodeToString(items)))
        }.toString()

        val root = buildJsonObject {
            put("model", model)
            put("temperature", 0.2)
            put("max_tokens", 6144)
            put("response_format", buildJsonObject { put("type", "json_object") })
            if (endpoint.contains("deepseek.com", ignoreCase = true)) {
                put("thinking", buildJsonObject { put("type", "disabled") })
            }
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", SYSTEM_PROMPT)
                        }
                    )
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", userPayload)
                        }
                    )
                }
            )
        }
        return root.toString()
    }

    internal fun parseChatCompletionResponse(rawResponse: String): Result<List<SemanticTrackOutput>> {
        return runCatching {
            val root = json.parseToJsonElement(rawResponse).jsonObject
            val choices = root["choices"]?.jsonArray
                ?: throw IOException("Missing choices in chat completion response")
            val first = choices.firstOrNull()?.jsonObject
                ?: throw IOException("Empty choices in chat completion response")
            val message = first["message"]?.jsonObject
                ?: throw IOException("Missing message object")
            val content = message["content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (content.isEmpty()) {
                throw IOException("Empty content returned by model in json_object mode")
            }
            val cleanedJson = stripMarkdownCodeFences(content)
            parseTracksJson(cleanedJson)
        }
    }

    internal fun parseTracksJson(rawJson: String): List<SemanticTrackOutput> {
        val element = json.parseToJsonElement(rawJson)
        val array: JsonArray = when (element) {
            is JsonArray -> element
            is JsonObject -> element["tracks"]?.jsonArray
                ?: throw IOException("Expected 'tracks' array in JSON object")
            else -> throw IOException("Unexpected JSON root")
        }
        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val id = obj.stringOrEmpty("id")
            if (id.isEmpty()) return@mapNotNull null
            val tags = (obj["moodTags"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                ?.take(6)
                .orEmpty()
            SemanticTrackOutput(
                songId = id,
                cleanTitle = obj.stringOrEmpty("cleanTitle"),
                cleanArtist = obj.stringOrEmpty("cleanArtist"),
                language = obj.stringOrEmpty("language"),
                genre = obj.stringOrEmpty("genre"),
                subgenre = obj.stringOrEmpty("subgenre"),
                moodTags = tags,
                isMusicTrack = obj.booleanOrDefault("isMusicTrack", true),
                lateNightScore = obj.floatScore("lateNight", 0.5f),
                focusScore = obj.floatScore("focus", 0.5f),
                grooveScore = obj.floatScore("groove", 0.5f),
                peakScore = obj.floatScore("peak", 0.5f)
            )
        }
    }

    private fun JsonObject.stringOrEmpty(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun JsonObject.booleanOrDefault(key: String, default: Boolean): Boolean =
        (this[key] as? JsonPrimitive)?.booleanOrNull ?: default

    private fun JsonObject.floatScore(key: String, default: Float): Float {
        val raw = (this[key] as? JsonPrimitive)?.floatOrNull ?: default
        return if (raw.isFinite()) raw.coerceIn(0f, 1f) else default
    }

    private fun stripMarkdownCodeFences(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val lastFence = trimmed.lastIndexOf("```")
        return if (firstNewline > 0 && lastFence > firstNewline) {
            trimmed.substring(firstNewline + 1, lastFence).trim()
        } else {
            trimmed
        }
    }

    private fun resolveChatCompletionsUrl(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/').ifEmpty { DeepSeekConfig.DEFAULT_BASE_URL }
        return if (clean.endsWith("/chat/completions")) clean else "$clean/chat/completions"
    }

    companion object {
        private const val SYSTEM_PROMPT = """You are a music metadata and DJ mood classifier. Given a JSON object with a "tracks" array (each item has id, title, artist, file, sec, bpm, energy), return valid json matching this exact schema:
{"tracks":[{"id":"123","cleanTitle":"Balli Aur Mein","cleanArtist":"Talha Anjum","language":"Urdu","genre":"Desi Hip-Hop","subgenre":"Melodic Sad Rap","moodTags":["melancholic","introspective","late-night","soulful"],"isMusicTrack":true,"lateNight":0.86,"focus":0.52,"groove":0.42,"peak":0.18}]}

Rules:
1. Output strictly valid json with root key "tracks" containing one object per input id.
2. Clean download noise (y2mate, y2meta, track numbers, underscores, Official Video/Audio, bitrate tags) to infer cleanTitle, cleanArtist, language, genre, and subgenre.
3. Choose 3-5 lowercase moodTags ONLY from this vocabulary:
   melancholic, romantic, chill, introspective, acoustic, atmospheric, soulful, lo-fi, nostalgic, dreamy, late-night, groovy, upbeat, energetic, dark, anthemic, cinematic, folk
4. If a track is regional or obscure (e.g. Khowar, local folk, untagged), infer language/style from title words and use sec, bpm, and energy to calibrate moodTags and scores accurately.
5. Set isMusicTrack to false ONLY for non-song audio clips (voice notes, raw ringtones, isolated drum loops/SFX, call recordings like BTRecv03 or DHOL K).
6. Score lateNight, focus, groove, and peak independently in 0.0..1.0:
   - lateNight: warm, emotional, acoustic, ghazal, ambient, slow/mid chill (0.75-1.0); stadium rock or loud club bangers (0.0-0.25).
   - focus: smooth, steady, low-distraction, instrumental, lo-fi, ambient, gentle acoustic (0.75-1.0); aggressive rap, stadium rock, or sped-up/hyper tracks (0.0-0.25).
   - groove: rhythmic head-nod, mid-tempo bounce, R&B, melodic hip-hop, indie/funk pop (0.75-1.0).
   - peak: high-energy anthems, party/club bangers, heavy drops, stadium rock (0.75-1.0)."""
    }
}
