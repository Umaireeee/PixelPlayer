package com.lostf1sh.pixelplayeross.dj.data.semantic

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import timber.log.Timber

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SemanticEnrichmentWorkerEntryPoint {
    fun djSemanticRepository(): DjSemanticRepository
}

class SemanticEnrichmentWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    private val repository: DjSemanticRepository by lazy {
        EntryPointAccessors.fromApplication(
            applicationContext,
            SemanticEnrichmentWorkerEntryPoint::class.java
        ).djSemanticRepository()
    }

    override suspend fun doWork(): Result {
        try {
            val forceRefresh = inputData.getBoolean(KEY_FORCE_REFRESH, false)
            val pending = repository.findPendingSongs(forceRefresh)
            if (pending.isEmpty()) {
                return Result.success(
                    workDataOf(PROGRESS_DONE to 0, PROGRESS_TOTAL to 0)
                )
            }

            val total = pending.size
            var done = 0
            setProgress(workDataOf(PROGRESS_DONE to 0, PROGRESS_TOTAL to total))

            for (chunk in pending.chunked(BATCH_SIZE)) {
                coroutineContext.ensureActive()
                val batchResult = repository.enrichAndSaveChunk(chunk)
                if (batchResult.isFailure) {
                    val reason = batchResult.exceptionOrNull()?.message
                        ?: "Semantic enrichment failed"
                    Timber.tag(TAG).w("Batch failed after %d/%d tracks: %s", done, total, reason)
                    return Result.failure(
                        workDataOf(
                            PROGRESS_DONE to done,
                            PROGRESS_TOTAL to total,
                            ERROR_MESSAGE to reason
                        )
                    )
                }
                done += chunk.size
                setProgress(workDataOf(PROGRESS_DONE to done, PROGRESS_TOTAL to total))
            }

            return Result.success(
                workDataOf(PROGRESS_DONE to total, PROGRESS_TOTAL to total)
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Timber.tag(TAG).e(t, "Semantic enrichment worker failed")
            return Result.failure(
                workDataOf(ERROR_MESSAGE to (t.message ?: t.javaClass.simpleName))
            )
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "euphoria_semantic_enrichment"
        const val PROGRESS_DONE = "done"
        const val PROGRESS_TOTAL = "total"
        const val ERROR_MESSAGE = "error_message"

        private const val KEY_FORCE_REFRESH = "force_refresh"
        private const val BATCH_SIZE = 25
        private const val TAG = "SemanticEnrichmentWorker"

        fun enqueue(workManager: WorkManager, forceRefresh: Boolean = false) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<SemanticEnrichmentWorker>()
                .setInputData(workDataOf(KEY_FORCE_REFRESH to forceRefresh))
                .setConstraints(constraints)
                .build()
            workManager.enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
