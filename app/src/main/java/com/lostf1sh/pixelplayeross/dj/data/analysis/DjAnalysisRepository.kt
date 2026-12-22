package com.lostf1sh.pixelplayeross.dj.data.analysis

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.data.repository.MusicRepository
import com.lostf1sh.pixelplayeross.dj.data.db.TrackAnalysisDao
import com.lostf1sh.pixelplayeross.dj.data.db.TrackAnalysisEntity
import com.lostf1sh.pixelplayeross.dj.domain.CamelotKey
import com.lostf1sh.pixelplayeross.dj.domain.TrackAudioProfile
import com.lostf1sh.pixelplayeross.dj.dsp.PcmTrackAnalyzer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import timber.log.Timber

enum class DjScanStatus { IDLE, ENQUEUED, RUNNING, SUCCEEDED, FAILED }

data class DjScanState(
    val status: DjScanStatus = DjScanStatus.IDLE,
    val done: Int = 0,
    val total: Int = 0,
    val errorMessage: String? = null
) {
    val isActive: Boolean
        get() = status == DjScanStatus.ENQUEUED || status == DjScanStatus.RUNNING
}

/**
 * Single entry point for cached track analysis profiles, on-demand analysis, and the
 * background WorkManager scan. All data is stored in the isolated Euphoria DJ database.
 */
@Singleton
class DjAnalysisRepository @Inject constructor(
    private val trackAnalysisDao: TrackAnalysisDao,
    private val musicRepository: MusicRepository,
    private val pcmDecoder: AndroidPcmDecoder,
    private val pcmTrackAnalyzer: PcmTrackAnalyzer,
    @ApplicationContext private val context: Context
) {

    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }

    fun observeProfiles(): Flow<List<TrackAudioProfile>> {
        return trackAnalysisDao.observeAll().map { entities ->
            entities.map { it.toDomainProfile() }
        }
    }

    suspend fun getProfilesForSongs(songIds: List<String>): Map<String, TrackAudioProfile> {
        if (songIds.isEmpty()) return emptyMap()
        return trackAnalysisDao.getBySongIds(songIds.distinct())
            .associate { entity -> entity.songId to entity.toDomainProfile() }
    }

    /**
     * Loads cached analyses in bounded batches so the background worker does not issue one
     * Room query per song (and stays below SQLite's bind-parameter limit).
     */
    suspend fun getExistingAnalyses(songIds: Collection<String>): Map<String, TrackAnalysisEntity> {
        if (songIds.isEmpty()) return emptyMap()
        return songIds.distinct()
            .chunked(SQLITE_IN_BATCH_SIZE)
            .flatMap { batch -> trackAnalysisDao.getBySongIds(batch) }
            .associateBy { it.songId }
    }

    suspend fun analyzeSongNow(
        songId: String,
        uriOrPath: String,
        durationMs: Long
    ): TrackAudioProfile? = withContext(Dispatchers.Default) {
        val existing = trackAnalysisDao.getBySongId(songId)
        val entity = analyzeSongEntityInternal(songId, uriOrPath, durationMs, existing)
            ?: return@withContext null
        trackAnalysisDao.upsert(entity)
        entity.toDomainProfile()
    }

    /**
     * Decodes and analyzes one track without writing it, so the worker can persist profiles in
     * batches. [existing] is supplied by the worker's batched lookup to avoid an N+1 query.
     */
    suspend fun analyzeSongForBatch(
        songId: String,
        uriOrPath: String,
        durationMs: Long,
        existing: TrackAnalysisEntity?
    ): TrackAnalysisEntity? = withContext(Dispatchers.Default) {
        analyzeSongEntityInternal(songId, uriOrPath, durationMs, existing)
    }

    suspend fun upsertAnalyses(entities: List<TrackAnalysisEntity>) {
        if (entities.isEmpty()) return
        withContext(Dispatchers.IO) {
            entities.chunked(SQLITE_UPSERT_BATCH_SIZE).forEach { batch ->
                trackAnalysisDao.upsertAll(batch)
            }
        }
    }

    private fun analyzeSongEntityInternal(
        songId: String,
        uriOrPath: String,
        durationMs: Long,
        existing: TrackAnalysisEntity?
    ): TrackAnalysisEntity? {
        if (songId.isBlank() || uriOrPath.isBlank()) return null
        val decoded = pcmDecoder.decode(uriOrPath)
        if (decoded == null) {
            Timber.tag(TAG).w(
                "DJ analysis skipped song %s: decoder returned no PCM (%s)",
                songId,
                uriOrPath
            )
            return null
        }
        val effectiveDurationMs = if (durationMs > 0L) durationMs else decoded.durationMs
        val analysis = pcmTrackAnalyzer.analyze(
            monoPcm = decoded.samples,
            sampleRate = decoded.sampleRate,
            durationMs = effectiveDurationMs,
            introPcm = decoded.introSamples,
            introSliceStartMs = decoded.introStartMs,
            outroPcm = decoded.outroSamples,
            outroSliceStartMs = decoded.outroStartMs
        )

        val preserveOverride = existing?.isUserOverridden == true
        return TrackAnalysisEntity(
            songId = songId,
            fileHash = computeFileHash(durationMs, uriOrPath),
            bpm = if (preserveOverride) existing?.bpm ?: analysis.bpm else analysis.bpm,
            camelotKey = if (preserveOverride) {
                existing?.camelotKey
            } else {
                analysis.camelotKey?.label
            },
            energy = analysis.energy,
            lufs = analysis.lufs,
            durationMs = effectiveDurationMs,
            introEndMs = analysis.introEndMs,
            outroStartMs = analysis.outroStartMs,
            peakDropMs = analysis.peakDropMs,
            waveformPeaksCsv = analysis.waveformPeaks.joinToString(","),
            analyzedAtMs = System.currentTimeMillis(),
            isUserOverridden = preserveOverride,
            brightness = analysis.brightness,
            punch = analysis.punch,
            analysisVersion = analysis.analysisVersion,
            audioStartMs = analysis.audioStartMs,
            audioEndMs = analysis.audioEndMs,
            introBeatPhaseMs = analysis.introBeatPhaseMs,
            outroBeatPhaseMs = analysis.outroBeatPhaseMs
        )
    }

    fun triggerBackgroundScan(songIds: Collection<String> = emptyList()) {
        try {
            TrackAnalysisWorker.enqueue(workManager, songIds)
        } catch (t: Throwable) {
            Timber.tag(TAG).e(t, "Failed to enqueue DJ track analysis scan")
        }
    }

    fun triggerBackgroundScanIfNeeded() {
        try {
            TrackAnalysisWorker.enqueueIfIdle(workManager)
        } catch (t: Throwable) {
            Timber.tag(TAG).e(t, "Failed to enqueue idle DJ track analysis scan")
        }
    }

    fun observeScanState(): Flow<DjScanState> = flow {
        val upstream = withContext(Dispatchers.IO) {
            workManager.getWorkInfosForUniqueWorkFlow(TrackAnalysisWorker.UNIQUE_WORK_NAME)
        }
        emitAll(upstream)
    }.map(::toScanState).distinctUntilChanged()

    private fun toScanState(workInfos: List<WorkInfo>): DjScanState {
        val latest = workInfos.maxByOrNull { it.generation } ?: return DjScanState()
        val done = latest.progress.getInt(TrackAnalysisWorker.PROGRESS_DONE, 0)
        val total = latest.progress.getInt(TrackAnalysisWorker.PROGRESS_TOTAL, 0)
        return when (latest.state) {
            WorkInfo.State.ENQUEUED -> DjScanState(
                status = DjScanStatus.ENQUEUED,
                done = done,
                total = total
            )
            WorkInfo.State.RUNNING -> DjScanState(
                status = DjScanStatus.RUNNING,
                done = done,
                total = total
            )
            WorkInfo.State.FAILED -> DjScanState(
                status = DjScanStatus.FAILED,
                errorMessage = latest.outputData.getString(TrackAnalysisWorker.ERROR_MESSAGE)
            )
            WorkInfo.State.SUCCEEDED -> DjScanState(
                status = DjScanStatus.SUCCEEDED,
                done = done,
                total = total
            )
            else -> DjScanState()
        }
    }

    suspend fun saveManualBpmOrKeyOverride(
        songId: String,
        bpm: Float?,
        key: CamelotKey?
    ) {
        if (songId.isBlank()) return
        val existing = trackAnalysisDao.getBySongId(songId)
        val now = System.currentTimeMillis()
        val updated = if (existing != null) {
            existing.copy(
                bpm = bpm ?: existing.bpm,
                camelotKey = key?.label ?: existing.camelotKey,
                isUserOverridden = true,
                analyzedAtMs = now
            )
        } else {
            TrackAnalysisEntity(
                songId = songId,
                fileHash = "",
                bpm = bpm ?: 0f,
                camelotKey = key?.label,
                energy = 0f,
                lufs = DEFAULT_LUFS,
                durationMs = 0L,
                introEndMs = 0L,
                outroStartMs = 0L,
                peakDropMs = 0L,
                waveformPeaksCsv = "",
                analyzedAtMs = now,
                isUserOverridden = true
            )
        }
        trackAnalysisDao.upsert(updated)
    }

    /**
     * Local, decodable library songs for the background analysis worker.
     */
    suspend fun getLocalSongs(): List<Song> {
        return musicRepository.getAllSongsOnce().filter { song ->
            val uri = song.contentUriString
            val isCloud = uri.startsWith("navidrome://") || uri.startsWith("jellyfin://")
            !isCloud && (uri.isNotBlank() || song.path.isNotBlank())
        }
    }

    /**
     * True when the cached analysis was produced for this exact file revision.
     */
    suspend fun isAnalysisFresh(
        songId: String,
        uriOrPath: String,
        durationMs: Long
    ): Boolean {
        val existing = trackAnalysisDao.getBySongId(songId) ?: return false
        return existing.fileHash == computeFileHash(durationMs, uriOrPath) &&
            !existing.needsVibeReanalysis
    }

    /**
     * Stable cache key based on duration plus local file size or URI/path hash.
     */
    fun computeFileHash(durationMs: Long, uriOrPath: String): String {
        val pathCandidate = when {
            uriOrPath.startsWith("file://") -> uriOrPath.removePrefix("file://")
            uriOrPath.startsWith("/") -> uriOrPath
            else -> null
        }
        val fileSizeOrPath: Any = if (pathCandidate != null) {
            val file = File(pathCandidate)
            if (file.exists()) file.length() else pathCandidate
        } else {
            uriOrPath
        }
        return "${durationMs}_${fileSizeOrPath.hashCode()}"
    }

    private fun TrackAnalysisEntity.toDomainProfile(): TrackAudioProfile {
        return TrackAudioProfile(
            songId = songId,
            bpm = bpm,
            camelotKey = CamelotKey.parse(camelotKey),
            energy = energy,
            lufs = lufs,
            durationMs = durationMs,
            introEndMs = introEndMs,
            outroStartMs = outroStartMs,
            peakDropMs = peakDropMs,
            waveformPeaks = parseWaveformPeaks(waveformPeaksCsv),
            brightness = if (brightness.isFinite() && brightness >= 0f) {
                brightness.coerceIn(0f, 1f)
            } else {
                0f
            },
            punch = if (punch.isFinite() && punch >= 0f) {
                punch.coerceIn(0f, 1f)
            } else {
                0f
            },
            analysisVersion = analysisVersion,
            audioStartMs = audioStartMs.coerceAtLeast(0L),
            audioEndMs = audioEndMs.coerceAtLeast(0L),
            introBeatPhaseMs = introBeatPhaseMs,
            outroBeatPhaseMs = outroBeatPhaseMs
        )
    }

    private fun parseWaveformPeaks(csv: String): List<Float> {
        if (csv.isBlank()) return emptyList()
        return csv.split(',').mapNotNull { token ->
            token.trim().toFloatOrNull()?.takeIf { it.isFinite() }
        }
    }

    private companion object {
        const val DEFAULT_LUFS = -14f
        const val SQLITE_IN_BATCH_SIZE = 500
        const val SQLITE_UPSERT_BATCH_SIZE = 100
        const val TAG = "DjAnalysisRepository"
    }
}
