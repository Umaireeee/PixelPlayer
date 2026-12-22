package com.lostf1sh.pixelplayeross.dj.data.analysis

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.lostf1sh.pixelplayeross.data.model.Song
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Background WorkManager worker that sequentially analyzes local tracks that lack a fresh
 * cached profile. Progress is reported as ("done", "total") pairs for the UI scan banner.
 */
@HiltWorker
class TrackAnalysisWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: DjAnalysisRepository
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        try {
            val pending = pendingSongs()
            val total = pending.size
            if (total == 0) return@withContext Result.success()

            var done = 0
            pending.chunked(BATCH_SIZE).forEach { batch ->
                for (song in batch) {
                    val uriOrPath = song.resolvableUriOrPath()
                    if (uriOrPath.isNotBlank()) {
                        runCatching {
                            repository.analyzeSongNow(
                                songId = song.id,
                                uriOrPath = uriOrPath,
                                durationMs = song.duration
                            )
                        }
                    }
                    done++
                    setProgress(
                        workDataOf(
                            PROGRESS_DONE to done,
                            PROGRESS_TOTAL to total
                        )
                    )
                }
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            Result.failure()
        }
    }

    private suspend fun pendingSongs(): List<Song> {
        return repository.getLocalSongs().filter { song ->
            val uriOrPath = song.resolvableUriOrPath()
            uriOrPath.isNotBlank() &&
                !repository.isAnalysisFresh(
                    songId = song.id,
                    uriOrPath = uriOrPath,
                    durationMs = song.duration
                )
        }
    }

    private fun Song.resolvableUriOrPath(): String {
        return contentUriString.ifBlank { path }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "euphoria_track_analysis"
        private const val PROGRESS_DONE = "done"
        private const val PROGRESS_TOTAL = "total"
        private const val BATCH_SIZE = 4

        fun enqueue(workManager: WorkManager) {
            val request = OneTimeWorkRequestBuilder<TrackAnalysisWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()
            workManager.enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
