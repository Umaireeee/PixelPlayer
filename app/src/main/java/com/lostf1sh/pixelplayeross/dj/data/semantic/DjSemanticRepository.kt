package com.lostf1sh.pixelplayeross.dj.data.semantic

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.dj.data.analysis.DjAnalysisRepository
import com.lostf1sh.pixelplayeross.dj.data.db.TrackSemanticDao
import com.lostf1sh.pixelplayeross.dj.data.db.TrackSemanticEntity
import com.lostf1sh.pixelplayeross.dj.domain.DJ_SEMANTIC_VERSION
import com.lostf1sh.pixelplayeross.dj.domain.TrackSemanticProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import timber.log.Timber

enum class SemanticScanStatus { IDLE, ENQUEUED, RUNNING, SUCCEEDED, FAILED }

data class SemanticEnrichmentState(
    val hasApiKey: Boolean = false,
    val baseUrl: String = DeepSeekConfig.DEFAULT_BASE_URL,
    val model: String = DeepSeekConfig.DEFAULT_MODEL,
    val status: SemanticScanStatus = SemanticScanStatus.IDLE,
    val cachedCount: Int = 0,
    val done: Int = 0,
    val total: Int = 0,
    val errorMessage: String? = null
) {
    val isActive: Boolean
        get() = status == SemanticScanStatus.ENQUEUED || status == SemanticScanStatus.RUNNING
}

@Singleton
class DjSemanticRepository @Inject constructor(
    private val trackSemanticDao: TrackSemanticDao,
    private val djAnalysisRepository: DjAnalysisRepository,
    private val preferences: DjSemanticPreferences,
    private val client: DeepSeekSemanticClient,
    @ApplicationContext private val context: Context
) {
    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }

    val configFlow: Flow<DeepSeekConfig> = preferences.configFlow

    suspend fun setApiKey(apiKey: String) = preferences.setApiKey(apiKey)

    suspend fun setBaseUrl(baseUrl: String) = preferences.setBaseUrl(baseUrl)

    suspend fun setModel(model: String) = preferences.setModel(model)

    fun observeSemanticProfiles(): Flow<Map<String, TrackSemanticProfile>> {
        return trackSemanticDao.observeAll().map { list ->
            list.associate { it.songId to it.toDomain() }
        }
    }

    suspend fun getSemanticProfilesForSongs(songIds: List<String>): Map<String, TrackSemanticProfile> {
        if (songIds.isEmpty()) return emptyMap()
        return songIds.distinct()
            .chunked(SQLITE_IN_BATCH_SIZE)
            .flatMap { batch -> trackSemanticDao.getBySongIds(batch) }
            .associate { it.songId to it.toDomain() }
    }

    fun observeEnrichmentState(): Flow<SemanticEnrichmentState> {
        val workFlow: Flow<List<WorkInfo>> = flow {
            val upstream = withContext(Dispatchers.IO) {
                workManager.getWorkInfosForUniqueWorkFlow(SemanticEnrichmentWorker.UNIQUE_WORK_NAME)
            }
            emitAll(upstream)
        }
        return combine(
            preferences.configFlow,
            trackSemanticDao.observeFreshCount(DJ_SEMANTIC_VERSION),
            workFlow
        ) { config, cachedCount, workInfos ->
            val latest = workInfos.maxByOrNull { it.generation }
            val isTerminal = latest?.state == WorkInfo.State.SUCCEEDED ||
                latest?.state == WorkInfo.State.FAILED
            val done = if (isTerminal) {
                latest?.outputData?.getInt(SemanticEnrichmentWorker.PROGRESS_DONE, 0) ?: 0
            } else {
                latest?.progress?.getInt(SemanticEnrichmentWorker.PROGRESS_DONE, 0) ?: 0
            }
            val total = if (isTerminal) {
                latest?.outputData?.getInt(SemanticEnrichmentWorker.PROGRESS_TOTAL, 0) ?: 0
            } else {
                latest?.progress?.getInt(SemanticEnrichmentWorker.PROGRESS_TOTAL, 0) ?: 0
            }
            val status = when (latest?.state) {
                WorkInfo.State.ENQUEUED -> SemanticScanStatus.ENQUEUED
                WorkInfo.State.RUNNING -> SemanticScanStatus.RUNNING
                WorkInfo.State.SUCCEEDED -> SemanticScanStatus.SUCCEEDED
                WorkInfo.State.FAILED -> SemanticScanStatus.FAILED
                else -> SemanticScanStatus.IDLE
            }
            val error = if (status == SemanticScanStatus.FAILED) {
                latest?.outputData?.getString(SemanticEnrichmentWorker.ERROR_MESSAGE)
            } else {
                null
            }
            SemanticEnrichmentState(
                hasApiKey = config.isConfigured,
                baseUrl = config.baseUrl,
                model = config.model,
                status = status,
                cachedCount = cachedCount,
                done = done,
                total = total,
                errorMessage = error
            )
        }.distinctUntilChanged()
    }

    fun triggerEnrichment(forceRefresh: Boolean = false) {
        try {
            SemanticEnrichmentWorker.enqueue(workManager, forceRefresh)
        } catch (t: Throwable) {
            Timber.tag(TAG).e(t, "Failed to enqueue DeepSeek semantic enrichment worker")
        }
    }

    suspend fun clearCachedTags() {
        withContext(Dispatchers.IO) {
            trackSemanticDao.deleteAll()
        }
    }

    suspend fun findPendingSongs(forceRefresh: Boolean): List<Song> {
        val localSongs = djAnalysisRepository.getLocalSongs()
        if (localSongs.isEmpty()) return emptyList()
        if (forceRefresh) return localSongs

        val existingById = localSongs.map { it.id }
            .distinct()
            .chunked(SQLITE_IN_BATCH_SIZE)
            .flatMap { batch -> trackSemanticDao.getBySongIds(batch) }
            .associateBy { it.songId }

        return localSongs.filter { song ->
            val existing = existingById[song.id]
            existing == null ||
                existing.needsRefresh ||
                existing.metadataHash != computeMetadataHash(song)
        }
    }

    suspend fun enrichAndSaveChunk(songs: List<Song>): Result<Int> {
        if (songs.isEmpty()) return Result.success(0)
        val config = preferences.getConfig()
        if (!config.isConfigured) {
            return Result.failure(IllegalStateException("Add your DeepSeek API key in Settings first."))
        }
        val audioProfiles = djAnalysisRepository.getProfilesForSongs(songs.map { it.id })
        val inputs = songs.map { song ->
            val audio = audioProfiles[song.id]
            val filename = song.path.takeIf { it.isNotBlank() }
                ?.let { File(it).name }
                .orEmpty()
            SemanticTrackInput(
                songId = song.id,
                title = song.title,
                artist = song.artist,
                filename = filename,
                durationSec = (song.duration / 1000L).toInt().coerceAtLeast(0),
                bpm = audio?.bpm?.takeIf { it.isFinite() && it > 0f }?.roundToInt() ?: 0,
                energy = audio?.energy?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.5f
            )
        }

        val response = client.enrichBatch(inputs, config)
        val outputs = response.getOrElse { return Result.failure(it) }
        val songsById = songs.associateBy { it.id }
        val now = System.currentTimeMillis()
        val entities = outputs.mapNotNull { out ->
            val song = songsById[out.songId] ?: return@mapNotNull null
            TrackSemanticEntity(
                songId = song.id,
                metadataHash = computeMetadataHash(song),
                cleanTitle = out.cleanTitle.ifBlank { song.title },
                cleanArtist = out.cleanArtist.ifBlank { song.artist },
                language = out.language,
                genre = out.genre,
                subgenre = out.subgenre,
                moodTagsCsv = out.moodTags.joinToString(","),
                isMusicTrack = out.isMusicTrack,
                lateNightScore = out.lateNightScore,
                focusScore = out.focusScore,
                grooveScore = out.grooveScore,
                peakScore = out.peakScore,
                semanticVersion = DJ_SEMANTIC_VERSION,
                enrichedAtMs = now
            )
        }
        if (entities.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                trackSemanticDao.upsertAll(entities)
            }
        }
        return Result.success(entities.size)
    }

    fun computeMetadataHash(song: Song): String {
        val raw = "${song.title.trim()}|${song.artist.trim()}|${song.duration}"
        return raw.hashCode().toString()
    }

    private companion object {
        const val SQLITE_IN_BATCH_SIZE = 500
        const val TAG = "DjSemanticRepository"
    }
}
