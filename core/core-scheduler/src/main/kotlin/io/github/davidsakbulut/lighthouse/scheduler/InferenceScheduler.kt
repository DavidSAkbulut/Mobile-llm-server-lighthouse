package io.github.davidsakbulut.lighthouse.scheduler

import io.github.davidsakbulut.lighthouse.inference.EmbeddingRequest
import io.github.davidsakbulut.lighthouse.inference.EmbeddingResult
import io.github.davidsakbulut.lighthouse.inference.GenerationEvent
import io.github.davidsakbulut.lighthouse.inference.GenerationRequest
import kotlinx.coroutines.flow.Flow

interface InferenceScheduler {

    fun schedule(request: GenerationRequest): Flow<GenerationEvent>

    /** Runs under the same queue and concurrency limit as generations: both use the one model. */
    suspend fun embed(request: EmbeddingRequest): EmbeddingResult

    suspend fun cancel(requestId: String)

    suspend fun getQueueSize(): Int

    suspend fun getActiveRequests(): List<String>
}

data class SchedulerPolicy(
    val maxConcurrent: Int = 1,
    val queueCapacity: Int = 10,
    val thermalThrottleTemp: Float = 42f,
    val criticalTempDropThreshold: Float = 45f,
)
