package com.lostf1sh.pixelplayeross.dj.data.analysis

import android.content.Context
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
 * Background WorkManager worker that analyzes local tracks (up to two concurrently) that lack
 * a fresh cached profile. Progress is reported as ("done", "total") pairs for the UI scan banner.
 */
class TrackAnalysisWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    private val repository: DjAnalysisRepository by lazy {
        EntryPointAccessors.fromApplication(
            applicationContext,
            TrackAnalysisWorkerEntryPoint::class.java
        ).djAnalysisRepository()
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        try {
            val requestedIds = parseRequestedSongIds()
            val pending = pendingSongs(requestedIds)
            val total = pending.size
            if (total == 0) return@withContext Result.success()

            setProgress(
                workDataOf(
                    PROGRESS_DONE to 0,
                    PROGRESS_TOTAL to total
                )
            )

            val analyzed = AtomicInteger(0)
            val doneCount = AtomicInteger(0)
            val progressMutex = Mutex()
            val semaphore = Semaphore(MAX_CONCURRENT_ANALYSES)

            coroutineScope {
                pending.map { song ->
                    async(Dispatchers.Default) {
                        semaphore.withPermit {
                            ensureActive()
                            val uriOrPath = song.resolvableUriOrPath()
                            if (uriOrPath.isNotBlank()) {
                                // analyzeSongNow persists each completed profile into DjDatabase.
                                val profile = try {
                                    repository.analyzeSongNow(
                                        songId = song.id,
                                        uriOrPath = uriOrPath,
                                        durationMs = song.duration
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
                                if (profile != null) analyzed.incrementAndGet()
                            }
                            progressMutex.withLock {
                                val done = doneCount.incrementAndGet()
                                setProgress(
                                    workDataOf(
                                        PROGRESS_DONE to done,
                                        PROGRESS_TOTAL to total
                                    )
                                )
                            }
                        }
                    }
                }.awaitAll()
            }
            if (analyzed.get() == 0) {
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

    private suspend fun pendingSongs(requestedIds: Set<String>): List<Song> {
        val localSongs = repository.getLocalSongs()
        val pendingFromLibrary = localSongs.filter { song ->
            val uriOrPath = song.resolvableUriOrPath()
            uriOrPath.isNotBlank() &&
                !repository.isAnalysisFresh(
                    songId = song.id,
                    uriOrPath = uriOrPath,
                    durationMs = song.duration
                )
        }
        if (requestedIds.isEmpty()) return pendingFromLibrary

        val targeted = localSongs.filter { song ->
            song.id in requestedIds && song.resolvableUriOrPath().isNotBlank()
        }
        return targeted.ifEmpty { pendingFromLibrary }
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
        private const val MAX_CONCURRENT_ANALYSES = 2
        private const val TAG = "TrackAnalysisWorker"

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
