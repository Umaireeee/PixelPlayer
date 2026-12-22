package com.lostf1sh.pixelplayeross.dj.data.analysis

import android.content.Context
import android.os.Process
import android.os.SystemClock
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.lostf1sh.pixelplayeross.data.model.Song
import com.lostf1sh.pixelplayeross.dj.data.db.TrackAnalysisEntity
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import timber.log.Timber

/**
 * Entry point used by the worker to resolve its graph without relying on HiltWorkerFactory.
 * WorkManager instantiates this worker via the standard (Context, WorkerParameters) constructor.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface TrackAnalysisWorkerEntryPoint {
    fun djAnalysisRepository(): DjAnalysisRepository
}

/**
 * Background WorkManager worker that analyzes local tracks that lack a fresh cached profile.
 * Each run handles at most [MAX_TRACKS_PER_RUN] tracks and appends a continuation for the rest,
 * keeping each worker well below WorkManager's 10-minute execution limit and avoiding large
 * input Data payloads. Progress is reported as ("done", "total") pairs for the UI scan banner.
 */
class TrackAnalysisWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    private data class PendingTrack(
        val song: Song,
        val existing: TrackAnalysisEntity?
    )

    private val repository: DjAnalysisRepository by lazy {
        EntryPointAccessors.fromApplication(
            applicationContext,
            TrackAnalysisWorkerEntryPoint::class.java
        ).djAnalysisRepository()
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            val requestedIds = parseRequestedSongIds()
            val pending = pendingSongs(requestedIds)
            if (pending.isEmpty()) return@withContext Result.success()

            val chunk = pending.take(MAX_TRACKS_PER_RUN)
            val total = chunk.size
            setProgress(
                workDataOf(
                    PROGRESS_DONE to 0,
                    PROGRESS_TOTAL to total
                )
            )

            val analyzed = AtomicInteger(0)
            val doneCount = AtomicInteger(0)
            val progressMutex = Mutex()
            val upsertMutex = Mutex()
            val upsertBuffer = ArrayList<TrackAnalysisEntity>(BATCH_UPSERT_SIZE)
            val semaphore = Semaphore(
                Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            )
            var lastProgressAtMs = SystemClock.elapsedRealtime()

            coroutineScope {
                chunk.map { item ->
                    async(Dispatchers.Default) {
                        semaphore.withPermit {
                            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                            ensureActive()
                            val song = item.song
                            val uriOrPath = song.resolvableUriOrPath()
                            if (uriOrPath.isNotBlank()) {
                                val entity = try {
                                    repository.analyzeSongForBatch(
                                        songId = song.id,
                                        uriOrPath = uriOrPath,
                                        durationMs = song.duration,
                                        existing = item.existing
                                    )
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (t: Throwable) {
                                    Timber.tag(TAG).e(
                                        t,
                                        "Failed to analyze song %s (%s)",
                                        song.id,
                                        uriOrPath
                                    )
                                    null
                                }
                                if (entity != null) {
                                    analyzed.incrementAndGet()
                                    upsertMutex.withLock {
                                        upsertBuffer.add(entity)
                                        if (upsertBuffer.size >= BATCH_UPSERT_SIZE) {
                                            val batch = upsertBuffer.toList()
                                            repository.upsertAnalyses(batch)
                                            upsertBuffer.clear()
                                        }
                                    }
                                }
                            }
                            progressMutex.withLock {
                                val done = doneCount.incrementAndGet()
                                val now = SystemClock.elapsedRealtime()
                                if (done % PROGRESS_THROTTLE_TRACKS == 0 ||
                                    done == total ||
                                    now - lastProgressAtMs >= PROGRESS_THROTTLE_MS
                                ) {
                                    lastProgressAtMs = now
                                    setProgress(
                                        workDataOf(
                                            PROGRESS_DONE to done,
                                            PROGRESS_TOTAL to total
                                        )
                                    )
                                }
                            }
                        }
                    }
                }.awaitAll()

                upsertMutex.withLock {
                    if (upsertBuffer.isNotEmpty()) {
                        val remainder = upsertBuffer.toList()
                        upsertBuffer.clear()
                        repository.upsertAnalyses(remainder)
                    }
                }
            }

            val analyzedCount = analyzed.get()
            if (analyzedCount > 0 && pending.size > MAX_TRACKS_PER_RUN) {
                val handledIds = chunk.mapTo(HashSet()) { it.song.id }
                val remainingRequested = requestedIds - handledIds
                runCatching {
                    enqueueContinuation(
                        workManager = WorkManager.getInstance(applicationContext),
                        requestedSongIds = remainingRequested
                    )
                }.onFailure { error ->
                    Timber.tag(TAG).w(error, "Failed to enqueue next analysis chunk")
                }
            }

            if (analyzedCount == 0) {
                Result.failure(
                    workDataOf(
                        ERROR_MESSAGE to "Could not decode any of the selected tracks."
                    )
                )
            } else {
                Result.success()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Timber.tag(TAG).e(t, "Track analysis scan failed")
            Result.failure(
                workDataOf(
                    ERROR_MESSAGE to (t.message ?: t.javaClass.simpleName)
                )
            )
        }
    }

    private fun parseRequestedSongIds(): Set<String> {
        return inputData.getString(KEY_SONG_IDS)
            ?.split(SONG_ID_DELIMITER)
            ?.asSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()
    }

    private suspend fun pendingSongs(requestedIds: Set<String>): List<PendingTrack> {
        val localSongs = repository.getLocalSongs()
        val candidates = if (requestedIds.isEmpty()) {
            localSongs.filter { it.resolvableUriOrPath().isNotBlank() }
        } else {
            val targeted = localSongs.filter { song ->
                song.id in requestedIds && song.resolvableUriOrPath().isNotBlank()
            }
            if (targeted.isNotEmpty()) {
                targeted
            } else {
                localSongs.filter { it.resolvableUriOrPath().isNotBlank() }
            }
        }
        if (candidates.isEmpty()) return emptyList()

        val existingBySongId = repository.getExistingAnalyses(candidates.map { it.id })
        return candidates.mapNotNull { song ->
            val uriOrPath = song.resolvableUriOrPath()
            val existing = existingBySongId[song.id]
            val fresh = existing != null &&
                existing.fileHash == repository.computeFileHash(song.duration, uriOrPath) &&
                !existing.needsVibeReanalysis
            if (fresh) null else PendingTrack(song, existing)
        }
    }

    private fun Song.resolvableUriOrPath(): String {
        return contentUriString.ifBlank { path }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "euphoria_track_analysis"
        const val PROGRESS_DONE = "done"
        const val PROGRESS_TOTAL = "total"
        const val ERROR_MESSAGE = "error_message"

        private const val KEY_SONG_IDS = "song_ids"
        private const val SONG_ID_DELIMITER = '\n'
        private const val MAX_INPUT_DATA_BYTES = 8 * 1024
        private const val MAX_TRACKS_PER_RUN = 150
        private const val BATCH_UPSERT_SIZE = 5
        private const val PROGRESS_THROTTLE_TRACKS = 2
        private const val PROGRESS_THROTTLE_MS = 400L
        private const val TAG = "TrackAnalysisWorker"

        fun enqueueIfIdle(workManager: WorkManager) {
            val request = OneTimeWorkRequestBuilder<TrackAnalysisWorker>()
                .setInputData(workDataOf(KEY_SONG_IDS to ""))
                .setConstraints(Constraints.NONE)
                .build()
            workManager.enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }

        fun enqueue(workManager: WorkManager, requestedSongIds: Collection<String> = emptyList()) {
            val encodedIds = encodeSongIds(requestedSongIds)
            val request = OneTimeWorkRequestBuilder<TrackAnalysisWorker>()
                .setInputData(workDataOf(KEY_SONG_IDS to encodedIds))
                .setConstraints(Constraints.NONE)
                .build()
            workManager.enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        private fun enqueueContinuation(
            workManager: WorkManager,
            requestedSongIds: Collection<String>
        ) {
            val encodedIds = encodeSongIds(requestedSongIds)
            val request = OneTimeWorkRequestBuilder<TrackAnalysisWorker>()
                .setInputData(workDataOf(KEY_SONG_IDS to encodedIds))
                .setConstraints(Constraints.NONE)
                .build()
            workManager.enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request
            )
        }

        private fun encodeSongIds(songIds: Collection<String>): String {
            if (songIds.isEmpty()) return ""
            val joined = songIds.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && SONG_ID_DELIMITER !in it }
                .distinct()
                .joinToString(SONG_ID_DELIMITER.toString())
            // Stay safely below WorkManager's 10 KB Data limit; callers fall back to a full
            // local library scan when the playlist targets are too large to pass inline.
            return if (joined.toByteArray(Charsets.UTF_8).size <= MAX_INPUT_DATA_BYTES) joined else ""
        }
    }
}
